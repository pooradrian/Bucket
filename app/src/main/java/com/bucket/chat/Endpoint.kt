package com.bucket.chat

import com.bucket.data.providers.ApiType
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
    val apiType: String = ApiType.OpenAI.id,
)

data class RawRequest(
    val url: String,
    val body: JsonObject,
    val wireBody: JsonObject = body,
    val apiType: String = ApiType.OpenAI.id,
)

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
            for (name in listOf("Authorization", "x-api-key", "x-goog-api-key")) {
                val value = req.header(name) ?: continue
                val redacted = if (value.length > 12) value.take(12) + "..." else "..."
                logger(false, "[$id] >>> $name: $redacted")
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
        val apiType = ApiType.from(config.apiType)
        val expanded = if (attachmentStore != null && messages.any { it.attachments.isNotEmpty() }) {
            attachmentStore.expandMessages(messages)
        } else {
            null
        }
        val plain = buildJsonArray {
            messages.forEach { add(buildJsonObject { put("role", it.role); put("content", it.content) }) }
        }
        val displayMessages = expanded?.display ?: plain
        val wireMessages = expanded?.api ?: plain
        val model = config.model.ifEmpty { "gpt-4o" }
        val extra = parseExtra(config.extraBody)
        val url = when (apiType) {
            ApiType.OpenAI -> ProviderUrls.normalize(configured)
            ApiType.Anthropic, ApiType.Responses, ApiType.Ollama -> ProviderUrls.normalize(configured, apiType.id)
            ApiType.Gemini -> ProviderUrls.geminiUrl(configured, model, stream)
            ApiType.GeminiInteractions -> ProviderUrls.interactionsUrl(configured, stream)
        }
        fun build(msgs: JsonArray): JsonObject {
            val body = LinkedHashMap<String, JsonElement>()
            when (apiType) {
                ApiType.OpenAI -> {
                    body["model"] = JsonPrimitive(model)
                    body["messages"] = msgs
                    body["stream"] = JsonPrimitive(stream)
                    numberIn(config.temperature, 0.0..2.0)?.let { body["temperature"] = num(it) }
                    numberIn(config.topP, 0.0..1.0)?.let { body["top_p"] = num(it) }
                }
                ApiType.Anthropic -> {
                    val system = systemText(msgs)
                    body["model"] = JsonPrimitive(model)
                    body["max_tokens"] = JsonPrimitive(4096)
                    if (system.isNotEmpty()) body["system"] = JsonPrimitive(system)
                    body["messages"] = anthropicMessages(msgs)
                    body["stream"] = JsonPrimitive(stream)
                    numberIn(config.temperature, 0.0..1.0)?.let { body["temperature"] = num(it) }
                    numberIn(config.topP, 0.0..1.0)?.let { body["top_p"] = num(it) }
                }
                ApiType.Gemini -> {
                    val system = systemText(msgs)
                    if (system.isNotEmpty()) {
                        body["systemInstruction"] = buildJsonObject {
                            put("parts", buildJsonArray { add(buildJsonObject { put("text", system) }) })
                        }
                    }
                    body["contents"] = geminiContents(msgs)
                    geminiGenerationConfig(config, snakeCase = false)?.let { body["generationConfig"] = it }
                }
                ApiType.GeminiInteractions -> {
                    val system = systemText(msgs)
                    body["model"] = JsonPrimitive(model)
                    if (system.isNotEmpty()) body["system_instruction"] = JsonPrimitive(system)
                    body["input"] = interactionsInput(msgs)
                    geminiGenerationConfig(config, snakeCase = true)?.let { body["generation_config"] = it }
                    body["stream"] = JsonPrimitive(stream)
                }
                ApiType.Responses -> {
                    val system = systemText(msgs)
                    body["model"] = JsonPrimitive(model)
                    if (system.isNotEmpty()) body["instructions"] = JsonPrimitive(system)
                    body["input"] = responsesInput(msgs)
                    body["stream"] = JsonPrimitive(stream)
                    numberIn(config.temperature, 0.0..2.0)?.let { body["temperature"] = num(it) }
                    numberIn(config.topP, 0.0..1.0)?.let { body["top_p"] = num(it) }
                }
                ApiType.Ollama -> {
                    body["model"] = JsonPrimitive(model)
                    body["messages"] = ollamaMessages(msgs)
                    body["stream"] = JsonPrimitive(stream)
                    val options = LinkedHashMap<String, JsonElement>()
                    numberIn(config.temperature, 0.0..2.0)?.let { options["temperature"] = num(it) }
                    numberIn(config.topP, 0.0..1.0)?.let { options["top_p"] = num(it) }
                    if (options.isNotEmpty()) body["options"] = JsonObject(options)
                }
            }
            extra?.forEach { (k, v) -> body[k] = v }
            return JsonObject(body)
        }
        val displayObj = build(displayMessages)
        val wireObj = build(wireMessages)
        return RawRequest(url, displayObj, wireObj, apiType.id)
    }

    private fun parseExtra(raw: String): JsonObject? {
        val extra = raw.trim()
        if (extra.isEmpty()) return null
        val parsed = try {
            Json.parseToJsonElement(extra)
        } catch (_: Exception) {
            throw EndpointException("Extra body must be valid JSON")
        }
        if (parsed !is JsonObject) throw EndpointException("Extra body must be a valid JSON object")
        return parsed
    }

    private fun numberIn(raw: String, range: ClosedFloatingPointRange<Double>): Double? =
        if (raw == "") null else jsNumber(raw)?.takeIf { it in range }

    private fun stringOf(el: JsonElement?): String =
        (el as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    private fun contentText(el: JsonElement?): String = when (el) {
        is JsonPrimitive -> if (el.isString) el.content else ""
        is JsonArray -> el.joinToString("") { part ->
            val o = part as? JsonObject ?: return@joinToString ""
            when (stringOf(o["type"])) {
                "text" -> stringOf(o["text"])
                "image_url" -> stringOf((o["image_url"] as? JsonObject)?.get("url"))
                else -> ""
            }
        }
        else -> ""
    }

    private fun isSystemRole(role: String): Boolean = role == "system" || role == "developer"

    /** Only leading system messages are hoisted; mid-history ones are mapped by each adapter. */
    private fun systemText(msgs: JsonArray): String {
        val parts = mutableListOf<String>()
        for (el in msgs) {
            val o = el as? JsonObject ?: continue
            val role = stringOf(o["role"])
            if (role.isEmpty() || !isSystemRole(role)) break
            parts += contentText(o["content"])
        }
        return parts.joinToString("\n\n").trim()
    }

    private fun parseDataUrl(url: String): Pair<String, String>? {
        if (!url.startsWith("data:") || !url.contains(";base64,")) return null
        val mime = url.removePrefix("data:").substringBefore(";base64,")
        val data = url.substringAfter(";base64,")
        return mime.ifEmpty { "application/octet-stream" } to data
    }

    private fun mergeAnthropicContent(a: JsonElement, b: JsonElement): JsonElement {
        if (a is JsonPrimitive && b is JsonPrimitive) return JsonPrimitive("${a.content}\n\n${b.content}")
        fun blocks(x: JsonElement): JsonArray = when (x) {
            is JsonArray -> x
            is JsonPrimitive -> buildJsonArray {
                if (x.content.isNotEmpty()) add(buildJsonObject { put("type", "text"); put("text", x.content) })
            }
            else -> JsonArray(emptyList())
        }
        return JsonArray(blocks(a) + blocks(b))
    }

    private fun anthropicMessages(msgs: JsonArray): JsonArray = buildJsonArray {
        val out = mutableListOf<Pair<String, JsonElement>>()
        var seenNonSystem = false
        for (el in msgs) {
            val o = el as? JsonObject ?: continue
            val role = stringOf(o["role"])
            if (role.isEmpty()) continue
            val system = isSystemRole(role)
            if (system && !seenNonSystem) continue
            if (!system) seenNonSystem = true
            val mappedRole = if (system) "user" else role
            val content: JsonElement = when (val c = o["content"]) {
                is JsonPrimitive -> c
                is JsonArray -> buildJsonArray {
                    for (part in c.filterIsInstance<JsonObject>()) {
                        when (stringOf(part["type"])) {
                            "text" -> add(buildJsonObject { put("type", "text"); put("text", stringOf(part["text"])) })
                            "image_url" -> {
                                val url = stringOf((part["image_url"] as? JsonObject)?.get("url"))
                                val data = parseDataUrl(url)
                                if (data != null) {
                                    add(buildJsonObject {
                                        put("type", "image")
                                        put("source", buildJsonObject {
                                            put("type", "base64")
                                            put("media_type", data.first)
                                            put("data", data.second)
                                        })
                                    })
                                } else {
                                    add(buildJsonObject { put("type", "text"); put("text", url) })
                                }
                            }
                            else -> add(buildJsonObject { put("type", "text"); put("text", "[Attachment]") })
                        }
                    }
                }
                else -> JsonPrimitive("")
            }
            val last = out.lastIndex
            if (last >= 0 && out[last].first == mappedRole) {
                out[last] = mappedRole to mergeAnthropicContent(out[last].second, content)
            } else {
                out += mappedRole to content
            }
        }
        for ((role, content) in out) {
            add(buildJsonObject { put("role", role); put("content", content) })
        }
    }

    private fun geminiParts(content: JsonElement?, interactions: Boolean): JsonArray = buildJsonArray {
        fun addText(text: String) {
            if (text.isEmpty()) return
            if (interactions) add(buildJsonObject { put("type", "text"); put("text", text) })
            else add(buildJsonObject { put("text", text) })
        }
        fun addImage(mime: String, data: String) {
            if (interactions) add(buildJsonObject { put("type", "image"); put("data", data); put("mime_type", mime) })
            else add(buildJsonObject { put("inlineData", buildJsonObject { put("mimeType", mime); put("data", data) }) })
        }
        when (content) {
            is JsonPrimitive -> if (content.isString) addText(content.content)
            is JsonArray -> for (part in content.filterIsInstance<JsonObject>()) {
                when (stringOf(part["type"])) {
                    "text" -> addText(stringOf(part["text"]))
                    "image_url" -> {
                        val url = stringOf((part["image_url"] as? JsonObject)?.get("url"))
                        val data = parseDataUrl(url)
                        if (data != null) addImage(data.first, data.second) else addText(url)
                    }
                    else -> addText("[Attachment]")
                }
            }
            else -> Unit
        }
    }

    private fun geminiContents(msgs: JsonArray): JsonArray = buildJsonArray {
        val out = mutableListOf<Pair<String, JsonArray>>()
        var seenNonSystem = false
        for (el in msgs) {
            val o = el as? JsonObject ?: continue
            val role = stringOf(o["role"])
            if (role.isEmpty()) continue
            val system = isSystemRole(role)
            if (system && !seenNonSystem) continue
            if (!system) seenNonSystem = true
            val mapped = when {
                system -> "user"
                role == "assistant" -> "model"
                else -> "user"
            }
            val parts = geminiParts(o["content"], interactions = false)
            val last = out.lastIndex
            if (last >= 0 && out[last].first == mapped) out[last] = mapped to JsonArray(out[last].second + parts)
            else out += mapped to parts
        }
        for ((role, parts) in out) {
            add(buildJsonObject {
                put("role", role)
                put("parts", parts)
            })
        }
    }

    private fun interactionsInput(msgs: JsonArray): JsonArray = buildJsonArray {
        val out = mutableListOf<Pair<String, JsonArray>>()
        var seenNonSystem = false
        for (el in msgs) {
            val o = el as? JsonObject ?: continue
            val role = stringOf(o["role"])
            if (role.isEmpty()) continue
            val system = isSystemRole(role)
            if (system && !seenNonSystem) continue
            if (!system) seenNonSystem = true
            val type = if (!system && role == "assistant") "model_output" else "user_input"
            val parts = geminiParts(o["content"], interactions = true)
            val last = out.lastIndex
            if (last >= 0 && out[last].first == type) out[last] = type to JsonArray(out[last].second + parts)
            else out += type to parts
        }
        for ((type, parts) in out) {
            add(buildJsonObject {
                put("type", type)
                put("content", parts)
            })
        }
    }

    private fun geminiGenerationConfig(config: EndpointConfig, snakeCase: Boolean): JsonObject? {
        val gc = LinkedHashMap<String, JsonElement>()
        numberIn(config.temperature, 0.0..2.0)?.let { gc["temperature"] = num(it) }
        numberIn(config.topP, 0.0..1.0)?.let { gc[if (snakeCase) "top_p" else "topP"] = num(it) }
        return if (gc.isEmpty()) null else JsonObject(gc)
    }

    private fun responsesInput(msgs: JsonArray): JsonArray = buildJsonArray {
        var seenNonSystem = false
        for (el in msgs) {
            val o = el as? JsonObject ?: continue
            val role = stringOf(o["role"])
            if (role.isEmpty()) continue
            val system = isSystemRole(role)
            if (system && !seenNonSystem) continue
            if (!system) seenNonSystem = true
            add(buildJsonObject {
                put("role", role)
                when (val c = o["content"]) {
                    is JsonPrimitive -> put("content", c.content)
                    is JsonArray -> put("content", buildJsonArray {
                        for (part in c.filterIsInstance<JsonObject>()) {
                            when (stringOf(part["type"])) {
                                "text" -> add(buildJsonObject { put("type", "input_text"); put("text", stringOf(part["text"])) })
                                "image_url" -> {
                                    val url = stringOf((part["image_url"] as? JsonObject)?.get("url"))
                                    if (url.startsWith("data:")) {
                                        add(buildJsonObject { put("type", "input_image"); put("image_url", url) })
                                    } else {
                                        add(buildJsonObject { put("type", "input_text"); put("text", url) })
                                    }
                                }
                                else -> add(buildJsonObject { put("type", "input_text"); put("text", "[Attachment]") })
                            }
                        }
                    })
                    else -> put("content", "")
                }
            })
        }
    }

    private fun ollamaMessages(msgs: JsonArray): JsonArray = buildJsonArray {
        for (el in msgs) {
            val o = el as? JsonObject ?: continue
            val role = stringOf(o["role"])
            if (role.isEmpty()) continue
            val images = ArrayList<String>()
            val text = when (val c = o["content"]) {
                is JsonPrimitive -> c.content
                is JsonArray -> buildString {
                    for (part in c.filterIsInstance<JsonObject>()) {
                        when (stringOf(part["type"])) {
                            "text" -> append(stringOf(part["text"]))
                            "image_url" -> {
                                val url = stringOf((part["image_url"] as? JsonObject)?.get("url"))
                                val data = parseDataUrl(url)
                                if (data != null) images += data.second else append(url)
                            }
                            else -> append("[Attachment]")
                        }
                    }
                }
                else -> ""
            }
            add(buildJsonObject {
                put("role", role)
                put("content", text)
                if (images.isNotEmpty()) put("images", JsonArray(images.map { JsonPrimitive(it) }))
            })
        }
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
        val acc = StreamAccumulator(onToken, t0, request.apiType)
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
        return parseComplete(text, request.apiType)
    }

    fun parseComplete(text: String, apiType: String): String {
        val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return ""
        val (content, reasoning) = when (ApiType.from(apiType)) {
            ApiType.OpenAI -> parseOpenAiComplete(parsed)
            ApiType.Anthropic -> parseAnthropicComplete(parsed)
            ApiType.Gemini -> parseGeminiComplete(parsed)
            ApiType.GeminiInteractions -> parseInteractionsComplete(parsed)
            ApiType.Responses -> parseResponsesComplete(parsed)
            ApiType.Ollama -> parseOllamaComplete(parsed)
        }
        if (reasoning.isEmpty()) return content
        return buildString {
            append(THINK_OPEN).append(reasoning).append(THINK_CLOSE).append(content)
        }
    }

    private fun parseOpenAiComplete(parsed: JsonObject): Pair<String, String> {
        val message = ((parsed["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject
        val content = stringOf(message?.get("content"))
        val reasoning = listOf("reasoning_content", "reasoning").firstNotNullOfOrNull { key ->
            (message?.get(key) as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content
        }.orEmpty()
        return content to reasoning
    }

    private fun parseAnthropicComplete(parsed: JsonObject): Pair<String, String> {
        val blocks = (parsed["content"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val content = blocks.filter { stringOf(it["type"]) == "text" }.joinToString("") { stringOf(it["text"]) }
        val reasoning = blocks.filter { stringOf(it["type"]) == "thinking" }.joinToString("") { stringOf(it["thinking"]) }
        return content to reasoning
    }

    private fun parseGeminiComplete(parsed: JsonObject): Pair<String, String> {
        val parts = ((((parsed["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("content") as? JsonObject)?.get("parts") as? JsonArray)
            .orEmpty().filterIsInstance<JsonObject>()
        val content = StringBuilder()
        val reasoning = StringBuilder()
        for (part in parts) {
            val text = stringOf(part["text"])
            if (text.isEmpty()) continue
            if ((part["thought"] as? JsonPrimitive)?.content == "true") reasoning.append(text) else content.append(text)
        }
        return content.toString() to reasoning.toString()
    }

    private fun parseInteractionsComplete(parsed: JsonObject): Pair<String, String> {
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val steps = (parsed["steps"] as? JsonArray).orEmpty()
        if (steps.isNotEmpty()) {
            for (step in steps.filterIsInstance<JsonObject>()) {
                when (stringOf(step["type"])) {
                    "model_output" -> for (part in (step["content"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                        if (stringOf(part["type"]) == "text") content.append(stringOf(part["text"]))
                    }
                    "thought" -> reasoning.append(stringOf(step["summary"]))
                }
            }
        } else {
            for (item in (parsed["outputs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                when (stringOf(item["type"])) {
                    "text" -> content.append(stringOf(item["text"]))
                    "thought" -> reasoning.append(stringOf(item["summary"]))
                }
            }
        }
        return content.toString() to reasoning.toString()
    }

    private fun parseResponsesComplete(parsed: JsonObject): Pair<String, String> {
        val content = StringBuilder()
        val reasoning = StringBuilder()
        for (item in (parsed["output"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
            when (stringOf(item["type"])) {
                "message" -> for (part in (item["content"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                    if (stringOf(part["type"]) in setOf("output_text", "text")) content.append(stringOf(part["text"]))
                }
                "reasoning" -> {
                    for (part in (item["summary"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                        reasoning.append(stringOf(part["text"]))
                    }
                    for (part in (item["content"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                        reasoning.append(stringOf(part["text"]))
                    }
                }
            }
        }
        return content.toString() to reasoning.toString()
    }

    private fun parseOllamaComplete(parsed: JsonObject): Pair<String, String> {
        val message = parsed["message"] as? JsonObject
        return stringOf(message?.get("content")) to stringOf(message?.get("thinking"))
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
            .apply {
                val key = apiKey.trim()
                when (ApiType.from(request.apiType)) {
                    ApiType.Anthropic -> {
                        header("anthropic-version", "2023-06-01")
                        if (key.isNotBlank()) header("x-api-key", key)
                    }
                    ApiType.Gemini, ApiType.GeminiInteractions -> if (key.isNotBlank()) header("x-goog-api-key", key)
                    else -> if (key.isNotBlank()) header("Authorization", "Bearer $key")
                }
            }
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

class StreamAccumulator(
    private val onToken: (String) -> Unit,
    private val t0: Long = System.nanoTime(),
    private val apiType: String = ApiType.OpenAI.id,
) {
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

    /** True when the stream is finished (`[DONE]`, a terminal event, or `done`). */
    fun handleLine(line: String): Boolean {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return false
        val type = ApiType.from(apiType)
        if (type == ApiType.Ollama) return handleOllama(trimmed)
        if (!trimmed.startsWith("data:")) return false
        val data = trimmed.substring(5).trimStart()
        if (data == "[DONE]") return true
        val parsed = try {
            Json.parseToJsonElement(data) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return false
        return when (type) {
            ApiType.Anthropic -> handleAnthropic(parsed)
            ApiType.Gemini, ApiType.GeminiInteractions -> handleGemini(parsed, type == ApiType.GeminiInteractions)
            ApiType.Responses -> handleResponses(parsed)
            else -> handleOpenAi(parsed)
        }
    }

    private fun handleOpenAi(parsed: JsonObject): Boolean {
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

    private fun handleAnthropic(parsed: JsonObject): Boolean {
        parsed["error"]?.takeIf(::jsTruthy)?.let { throw EndpointException(streamError(it)) }
        when ((parsed["type"] as? JsonPrimitive)?.content) {
            "content_block_delta" -> {
                val delta = parsed["delta"] as? JsonObject ?: return false
                when ((delta["type"] as? JsonPrimitive)?.content) {
                    "text_delta" -> (delta["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }?.let(::pushContent)
                    "thinking_delta" -> (delta["thinking"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }?.let(::pushReasoning)
                }
            }
            "message_stop" -> return true
        }
        return false
    }

    private fun handleGemini(parsed: JsonObject, interactions: Boolean): Boolean {
        parsed["error"]?.takeIf(::jsTruthy)?.let { throw EndpointException(streamError(it)) }
        if (interactions) {
            val event = (parsed["event_type"] as? JsonPrimitive)?.content ?: (parsed["type"] as? JsonPrimitive)?.content
            val delta = parsed["delta"] as? JsonObject
            if (delta != null) {
                when ((delta["type"] as? JsonPrimitive)?.content) {
                    "text" -> (delta["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }?.let(::pushContent)
                    "thought", "thought_summary" -> {
                        val t = ((delta["text"] ?: delta["thought"]) as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (!t.isNullOrEmpty()) pushReasoning(t)
                    }
                }
            }
            return event == "interaction.completed" || event == "interaction.incomplete"
        }
        val parts = ((((parsed["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("content") as? JsonObject)?.get("parts") as? JsonArray)
            ?: return false
        for (part in parts.filterIsInstance<JsonObject>()) {
            val text = (part["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (text.isNullOrEmpty()) continue
            if ((part["thought"] as? JsonPrimitive)?.content == "true") pushReasoning(text) else pushContent(text)
        }
        return false
    }

    private fun handleResponses(parsed: JsonObject): Boolean {
        val type = (parsed["type"] as? JsonPrimitive)?.content
        when (type) {
            "response.output_text.delta" -> (parsed["delta"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }?.let(::pushContent)
            "response.reasoning_summary_text.delta", "response.reasoning_text.delta" ->
                (parsed["delta"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }?.let(::pushReasoning)
            "response.completed", "response.incomplete" -> return true
            "response.failed" -> {
                val err = (parsed["response"] as? JsonObject)?.get("error") ?: parsed["error"] ?: JsonPrimitive("response failed")
                throw EndpointException(streamError(err))
            }
            "error" -> throw EndpointException(streamError(parsed["error"] ?: parsed))
        }
        parsed["error"]?.takeIf(::jsTruthy)?.let { throw EndpointException(streamError(it)) }
        return false
    }

    private fun handleOllama(line: String): Boolean {
        val parsed = try {
            Json.parseToJsonElement(line) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return false
        parsed["error"]?.takeIf(::jsTruthy)?.let { throw EndpointException(streamError(it)) }
        val message = parsed["message"] as? JsonObject
        (message?.get("thinking") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }?.let(::pushReasoning)
        (message?.get("content") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }?.let(::pushContent)
        return (parsed["done"] as? JsonPrimitive)?.content == "true"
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
