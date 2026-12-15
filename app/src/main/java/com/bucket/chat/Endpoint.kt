package com.bucket.chat

import com.bucket.data.providers.ProviderUrls
import com.bucket.data.transfer.Attachment
import com.bucket.data.transfer.AttachmentStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

data class ChatTurn(val role: String, val content: String, val attachments: List<Attachment> = emptyList())

data class EndpointConfig(
    val apiUrl: String,
    val apiKey: String = "",
    val model: String = "",
    val temperature: String = "",
    val topP: String = "",
    val extraBody: String = "",
)

data class RawRequest(val url: String, val body: JsonObject, val wireBody: JsonObject = body)

data class AiResult(val content: String, val request: RawRequest, val ttfbMs: Long, val totalMs: Long)

data class CatReply(val words: List<String>, val delayMs: Long? = null, val error: String? = null)

class EndpointException(message: String) : Exception(message)

class NetworkException(message: String) : IOException(message)

/** Reasoning deltas are wrapped into the content as `<think>…</think>`, which is how messages store them. */
class Endpoint(
    private val attachmentStore: AttachmentStore? = null,
    http: OkHttpClient? = null,
) {
    @Volatile
    var verboseLogger: ((isError: Boolean, text: String) -> Unit)? = null

    private val http: OkHttpClient = (http ?: OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        // Without a read timeout a stalled 2xx stream hangs until the user cancels.
        .readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS)
        .build())
        .newBuilder()
        .addInterceptor { chain ->
            val logger = verboseLogger ?: return@addInterceptor chain.proceed(chain.request())
            val req = chain.request()
            val id = Integer.toHexString((req.hashCode() xor System.nanoTime().toInt())).take(6)
            val t0 = System.nanoTime()
            logger(false, "[$id] >>> ${req.method} ${req.url}")
            val auth = req.header("Authorization")
            if (auth != null) {
                val redacted = if (auth.length > 12) auth.take(12) + "..." else "..."
                logger(false, "[$id] >>> Authorization: $redacted")
            }
            try {
                val resp = chain.proceed(req)
                val ms = (System.nanoTime() - t0) / 1_000_000
                logger(false, "[$id] <<< ${resp.code} ${resp.message} in ${ms}ms")
                resp
            } catch (e: Exception) {
                val ms = (System.nanoTime() - t0) / 1_000_000
                logger(true, "[$id] <<< ERR ${e.message} in ${ms}ms")
                throw e
            }
        }
        .build()

    fun rawHttpClient(): OkHttpClient = http
    fun buildRequest(messages: List<ChatTurn>, config: EndpointConfig, stream: Boolean = true): RawRequest {
        val configured = config.apiUrl.trim()
        if (configured.isEmpty()) throw EndpointException("No API URL configured. Set apiUrl in Prompt Settings.")
        val url = ProviderUrls.normalize(configured)
        val expanded = if (attachmentStore != null && messages.any { it.attachments.isNotEmpty() }) {
            attachmentStore.expandMessages(messages)
        } else {
            null
        }
        val body = LinkedHashMap<String, JsonElement>()
        body["model"] = JsonPrimitive(config.model.ifEmpty { "gpt-4o" })
        body["messages"] = expanded?.display ?: buildJsonArray {
            messages.forEach { add(buildJsonObject { put("role", it.role); put("content", it.content) }) }
        }
        body["stream"] = JsonPrimitive(stream)
        jsNumber(config.temperature)?.takeIf { config.temperature != "" && it in 0.0..2.0 }?.let { body["temperature"] = num(it) }
        jsNumber(config.topP)?.takeIf { config.topP != "" && it in 0.0..1.0 }?.let { body["top_p"] = num(it) }
        val extra = config.extraBody.trim()
        if (extra.isNotEmpty()) {
            val parsed = try {
                Json.parseToJsonElement(extra)
            } catch (_: Exception) {
                throw EndpointException("Extra body must be valid JSON")
            }
            if (parsed !is JsonObject) throw EndpointException("Extra body must be a valid JSON object")
            // Object.assign: existing keys keep their position, new ones append.
            parsed.forEach { (k, v) -> body[k] = v }
        }
        val displayObj = JsonObject(body)
        val wireObj = if (expanded != null) {
            JsonObject(LinkedHashMap(body).apply { put("messages", expanded.api) })
        } else {
            displayObj
        }
        return RawRequest(url, displayObj, wireObj)
    }

    suspend fun stream(request: RawRequest, apiKey: String, userText: String, onToken: (String) -> Unit): AiResult {
        val t0 = System.nanoTime()
        if (ProviderUrls.isCatApi(request.url)) {
            val reply = catReply(userText)
            reply.error?.let { throw EndpointException(it) }
            val content = streamCatSounds(reply.words, reply.delayMs, onToken)
            val total = (System.nanoTime() - t0) / 1_000_000
            return AiResult(content, request, 30, total)
        }
        val acc = StreamAccumulator(onToken, t0)
        val httpRequest = buildHttpRequest(request, apiKey)
        val call = http.newCall(httpRequest)
        val response = try {
            call.await()
        } catch (e: NetworkException) {
            throw EndpointException("Network error: ${e.message}")
        }
        withContext(Dispatchers.IO) {
            response.use { resp ->
                if (!resp.isSuccessful) {
                    throw EndpointException("API error ${resp.code}: ${resp.body.string()}")
                }
                val source = resp.body.source()
                try {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val line = source.readUtf8Line() ?: break
                        if (acc.handleLine(line)) break
                    }
                    acc.finish()
                } catch (e: SocketTimeoutException) {
                    throw EndpointException("Network error: no data from the server for ${READ_TIMEOUT_S / 60} minutes${acc.cutOffNote()}")
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    throw EndpointException("Network error: ${e.message ?: e.javaClass.simpleName}${acc.cutOffNote()}")
                }
            }
        }
        val total = (System.nanoTime() - t0) / 1_000_000
        return AiResult(acc.content.toString(), request, acc.ttfbMs, total)
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(NetworkException(e.message ?: e.javaClass.simpleName))
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    /** Non-streaming `getAIResponse(streaming = false)`; reasoning arrives wrapped as a `<think>` block. */
    suspend fun complete(request: RawRequest, apiKey: String, userText: String, timeoutMs: Long = 120_000L): String {
        if (ProviderUrls.isCatApi(request.url)) {
            val reply = catReply(userText)
            reply.error?.let { throw EndpointException(it) }
            return reply.words.joinToString(" ")
        }
        val (code, text) = try {
            postJson(request, apiKey, timeoutMs)
        } catch (e: NetworkException) {
            throw EndpointException("Network error: ${e.message}")
        } catch (e: Exception) {
            throw EndpointException("Network error: ${e.message ?: e.javaClass.simpleName}")
        }
        if (code !in 200..299) throw EndpointException("API error $code: $text")
        val message = (((runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull())?.get("choices") as? JsonArray)
            ?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject
        val content = (message?.get("content") as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val reasoning = listOf("reasoning_content", "reasoning").firstNotNullOfOrNull { key ->
            (message?.get(key) as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content
        } ?: return content
        return buildString {
            append(THINK_OPEN).append(reasoning).append(THINK_CLOSE).append(content)
        }
    }

    /** `getEmbeddings`: batches of 32, response items ordered by `index`. */
    suspend fun embeddings(inputs: List<String>, model: String, apiUrl: String, apiKey: String): List<DoubleArray> {
        val configured = apiUrl.trim()
        if (configured.isEmpty()) throw EndpointException("No API URL configured. Set apiUrl in Prompt Settings.")
        if (ProviderUrls.isCatApi(configured)) throw EndpointException("Embeddings network error: cat's api has no embeddings endpoint")
        val url = ProviderUrls.embeddingsUrl(configured)
        val vectors = ArrayList<DoubleArray>(inputs.size)
        for (batch in inputs.chunked(EMBED_BATCH_SIZE)) {
            val body = JsonObject(
                linkedMapOf(
                    "model" to JsonPrimitive(model),
                    "input" to JsonArray(batch.map { JsonPrimitive(it) }),
                ),
            )
            val (code, text) = try {
                postJson(RawRequest(url, body), apiKey, EMBED_TIMEOUT_MS)
            } catch (e: NetworkException) {
                throw EndpointException("Embeddings network error: ${e.message}")
            } catch (e: Exception) {
                throw EndpointException("Embeddings network error: ${e.message ?: e.javaClass.simpleName}")
            }
            if (code !in 200..299) throw EndpointException("Embeddings API error $code: $text")
            val data = ((runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull())?.get("data") as? JsonArray)
                ?: throw EndpointException("Embeddings response missing vector data")
            val items = data.filterIsInstance<JsonObject>()
                .sortedBy { (it["index"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 0.0 }
            for (item in items) {
                val arr = item["embedding"] as? JsonArray ?: throw EndpointException("Embeddings response missing vector data")
                vectors += DoubleArray(arr.size) { i -> (arr[i] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 0.0 }
            }
        }
        if (vectors.size != inputs.size) {
            throw EndpointException("Embeddings API returned ${vectors.size} vectors for ${inputs.size} inputs")
        }
        return vectors
    }

    private suspend fun postJson(request: RawRequest, apiKey: String, timeoutMs: Long): Pair<Int, String> {
        val client = http.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        val httpRequest = buildHttpRequest(request, apiKey)
        val response = client.newCall(httpRequest).await()
        return withContext(Dispatchers.IO) { response.use { it.code to it.body.string() } }
    }

    private fun buildHttpRequest(request: RawRequest, apiKey: String): Request = try {
        Request.Builder()
            .url(request.url)
            .header("Content-Type", "application/json")
            .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer ${apiKey.trim()}") }
            .post(request.wireBody.toString().toRequestBody("application/json".toMediaType()))
            .build()
    } catch (_: IllegalArgumentException) {
        throw EndpointException("Invalid API URL: ${request.url}")
    }

    companion object {
        const val READ_TIMEOUT_S = 300L
        private const val EMBED_BATCH_SIZE = 32
        private const val EMBED_TIMEOUT_MS = 60_000L
        private const val THINK_OPEN = "\u003cthink\u003e"
        private const val THINK_CLOSE = "\u003c/think\u003e"
        private val CAT_SOUNDS = listOf("meow", "merp", "nya", "purr")
        private const val MAX_CAT_SOUNDS = 10_000

        /** JS `Number(s)`: blank → 0, NaN → null. */
        fun jsNumber(s: String): Double? {
            val t = s.trim()
            if (t.isEmpty()) return 0.0
            return t.toDoubleOrNull()?.takeIf { it.isFinite() }
        }

        /** JSON.stringify-style number: 1 not 1.0. */
        private fun num(d: Double): JsonPrimitive =
            if (d == Math.floor(d) && Math.abs(d) < 1e15) JsonPrimitive(d.toLong()) else JsonPrimitive(d)

        /** Stored (encrypted) as the message's requestInfo. */
        fun serializeRequest(request: RawRequest, rag: RetrievalInfo? = null): String = buildJsonObject {
            put("url", request.url)
            put("body", JsonObject(request.body.filterKeys { it != "stream" }))
            if (rag != null) {
                put(
                    "rag",
                    buildJsonObject {
                        put("ms", rag.ms)
                        put(
                            "results",
                            buildJsonArray { rag.results.forEach { add(JsonPrimitive(it)) } },
                        )
                    },
                )
            }
        }.toString()

        fun parseThinkCommand(content: String): Pair<Int, Int>? {
            val m = Regex("""\bthink\b(?:\s+(\d+)(?:\s+(\d+))?)?""", RegexOption.IGNORE_CASE).find(content) ?: return null
            val think = m.groupValues[1].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 3
            val answer = m.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 3
            return think to answer
        }

        fun catReply(lastUserText: String, random: Random = Random): CatReply {
            fun sounds(n: Int) = List(n.coerceIn(0, MAX_CAT_SOUNDS)) { CAT_SOUNDS[random.nextInt(CAT_SOUNDS.size)] }
            val delayMs = Regex("""\bdelay\s+(\d+)""", RegexOption.IGNORE_CASE).find(lastUserText)?.groupValues?.get(1)
                ?.toLongOrNull()?.coerceIn(0L, 60_000L)
            if (Regex("""\berror\b""", RegexOption.IGNORE_CASE).containsMatchIn(lastUserText)) {
                return CatReply(emptyList(), delayMs, "cat's api error: the cat knocked it off the table")
            }
            if (Regex("""\bempty\b""", RegexOption.IGNORE_CASE).containsMatchIn(lastUserText)) {
                return CatReply(emptyList(), delayMs)
            }
            parseThinkCommand(lastUserText)?.let { (think, answer) ->
                return CatReply(listOf(THINK_OPEN) + sounds(think) + THINK_CLOSE + sounds(answer), delayMs)
            }
            val cleaned = lastUserText.replace(Regex("""\bdelay\s+\d+""", RegexOption.IGNORE_CASE), "")
            val n = Regex("""\d+""").find(cleaned)?.value?.toIntOrNull()?.takeIf { it > 0 } ?: 3
            return CatReply(sounds(n), delayMs)
        }

        fun catWords(lastUserText: String, random: Random = Random): List<String> = catReply(lastUserText, random).words

        private suspend fun streamCatSounds(words: List<String>, fixedDelayMs: Long?, onToken: (String) -> Unit): String {
            val sb = StringBuilder()
            words.forEachIndexed { i, w ->
                val token = w + if (i < words.size - 1) " " else ""
                sb.append(token)
                onToken(token)
                delay(fixedDelayMs ?: (30L + Random.nextLong(50)))
            }
            return sb.toString()
        }
    }
}

class StreamAccumulator(private val onToken: (String) -> Unit, private val t0: Long = System.nanoTime()) {
    val content = StringBuilder()
    var ttfbMs = 0L
        private set
    private var first = true
    private var thinkOpened = false
    private var thinkClosed = false

    private fun emit(text: String) {
        if (text.isEmpty()) return
        if (first) {
            ttfbMs = (System.nanoTime() - t0) / 1_000_000
            first = false
        }
        content.append(text)
        onToken(text)
    }

    private fun pushReasoning(text: String) {
        if (!thinkOpened || thinkClosed) {
            emit("<think>")
            thinkOpened = true
            thinkClosed = false
        }
        emit(text)
    }

    private fun pushContent(text: String) {
        if (thinkOpened && !thinkClosed) {
            emit("</think>")
            thinkClosed = true
        }
        emit(text)
    }

    fun finish() {
        if (thinkOpened && !thinkClosed) {
            emit("</think>")
            thinkClosed = true
        }
    }

    fun cutOffNote() = if (content.isNotEmpty()) " (the reply was cut off)" else ""

    /** True on `[DONE]`. */
    fun handleLine(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.startsWith("data:")) return false
        val data = trimmed.substring(5).trimStart()
        if (data == "[DONE]") return true
        val parsed = try {
            Json.parseToJsonElement(data) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return false
        parsed["error"]?.takeIf(::jsTruthy)?.let { throw EndpointException(streamError(it)) }
        val delta = ((parsed["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("delta") as? JsonObject ?: return false
        val rc = delta["reasoning_content"] as? JsonPrimitive
        val r = delta["reasoning"] as? JsonPrimitive
        val reasoning = when {
            rc != null && rc.isString -> rc.content
            r != null && r.isString -> r.content
            else -> ""
        }
        if (reasoning.isNotEmpty()) pushReasoning(reasoning)
        val c = delta["content"] as? JsonPrimitive
        if (c != null && c.isString && c.content.isNotEmpty()) pushContent(c.content)
        return false
    }

    /** JS truthiness, for RN's `if (parsed?.error)`. */
    private fun jsTruthy(el: JsonElement): Boolean = when (el) {
        is JsonObject, is JsonArray -> true
        is JsonPrimitive -> when {
            el is kotlinx.serialization.json.JsonNull -> false
            el.isString -> el.content.isNotEmpty()
            el.content == "false" -> false
            else -> el.content.toDoubleOrNull()?.let { it != 0.0 && !it.isNaN() } ?: true
        }
    }

    private fun streamError(err: JsonElement): String {
        val obj = err as? JsonObject
        val msgEl = obj?.get("message") as? JsonPrimitive
        val message = when {
            err is JsonPrimitive && err.isString -> err.content
            msgEl != null && msgEl.isString && msgEl.content.isNotEmpty() -> msgEl.content
            else -> err.toString()
        }
        val codeEl = obj?.get("code") as? JsonPrimitive
        val code = when {
            codeEl == null -> ""
            !codeEl.isString && codeEl.contentOrNull?.toDoubleOrNull() != null -> "${codeEl.content} "
            codeEl.isString && codeEl.content.isNotEmpty() -> "${codeEl.content} "
            else -> ""
        }
        return "API error ${code}in stream: $message${cutOffNote()}"
    }
}
