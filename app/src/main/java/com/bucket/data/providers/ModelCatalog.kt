package com.bucket.data.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class CatalogModel(val id: String, val name: String = "", val contextLength: Int? = null)

object ModelCatalog {
    val CAT_MODELS = listOf(
        CatalogModel("cat-4o"),
        CatalogModel("cat-4o-mini"),
        CatalogModel("cat-reasoner"),
    )

    private const val PAGE_SIZE = 1000
    private const val TIMEOUT_S = 20L
    private val SUFFIX = Regex("/(?:chat/completions|responses|messages|interactions)$", RegexOption.IGNORE_CASE)
    private val OLLAMA_SUFFIX = Regex("/api/chat$", RegexOption.IGNORE_CASE)
    private val NON_TEXT_ID = Regex(
        "(embed|whisper|tts|dall-?e|moderation|image|imagen|audio|realtime|transcribe|speech|sora|veo|lyria|music)",
        RegexOption.IGNORE_CASE,
    )

    fun url(raw: String, apiType: String): String {
        val type = ApiType.from(apiType)
        val normalized = ProviderUrls.normalize(raw, type.id)
        if (ProviderUrls.isCatApi(normalized)) return normalized
        return when (type) {
            ApiType.Ollama -> normalized.replace(OLLAMA_SUFFIX, "/api/tags")
            ApiType.Gemini -> "$normalized/models"
            else -> normalized.replace(SUFFIX, "/models")
        }
    }

    suspend fun fetch(http: OkHttpClient, rawUrl: String, apiType: String, apiKey: String): List<CatalogModel> {
        val type = ApiType.from(apiType)
        if (ProviderUrls.isCatApi(rawUrl)) return CAT_MODELS
        val client = http.newBuilder().callTimeout(TIMEOUT_S, TimeUnit.SECONDS).build()
        val url = url(rawUrl, type.id)
        return withContext(Dispatchers.IO) {
            when (type) {
                ApiType.Anthropic -> {
                    val models = ArrayList<CatalogModel>()
                    var after: String? = null
                    do {
                        val query = buildString {
                            append(if ('?' in url) '&' else '?').append("limit=").append(PAGE_SIZE)
                            if (after != null) append("&after_id=").append(URLEncoder.encode(after, "UTF-8"))
                        }
                        val (page, next) = parseAnthropic(get(client, url + query, apiKey, type))
                        models += page
                        after = next
                    } while (after != null)
                    models
                }
                ApiType.Gemini, ApiType.GeminiInteractions -> {
                    val models = ArrayList<CatalogModel>()
                    var token: String? = null
                    do {
                        val query = buildString {
                            append(if ('?' in url) '&' else '?').append("pageSize=").append(PAGE_SIZE)
                            if (token != null) append("&pageToken=").append(URLEncoder.encode(token, "UTF-8"))
                        }
                        val (page, next) = parseGemini(get(client, url + query, apiKey, type))
                        models += page
                        token = next
                    } while (token != null)
                    models
                }
                else -> parse(get(client, url, apiKey, type), type.id)
            }
        }
    }

    fun parse(text: String, apiType: String): List<CatalogModel> = when (ApiType.from(apiType)) {
        ApiType.Anthropic -> parseAnthropic(text).first
        ApiType.Gemini, ApiType.GeminiInteractions -> parseGemini(text).first
        ApiType.Ollama -> parseOllama(text)
        else -> parseOpenAi(text)
    }

    private fun parseOpenAi(text: String): List<CatalogModel> =
        (jsonObject(text)?.get("data") as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = stringOf(o["id"])
            if (id.isEmpty()) return@mapNotNull null
            val outputs = ((o["architecture"] as? JsonObject)?.get("output_modalities") as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (!isTextModel(id, outputs)) return@mapNotNull null
            CatalogModel(id, stringOf(o["name"]).takeIf { it != id }.orEmpty(), intOf(o["context_length"]))
        }

    private fun parseAnthropic(text: String): Pair<List<CatalogModel>, String?> {
        val o = jsonObject(text)
        val models = (o?.get("data") as? JsonArray).orEmpty().mapNotNull { el ->
            val m = el as? JsonObject ?: return@mapNotNull null
            val id = stringOf(m["id"])
            if (id.isEmpty() || !isTextModel(id)) return@mapNotNull null
            CatalogModel(id, stringOf(m["display_name"]).takeIf { it != id }.orEmpty())
        }
        val more = (o?.get("has_more") as? JsonPrimitive)?.contentOrNull == "true"
        return models to (if (more) stringOf(o["last_id"]).takeIf { it.isNotEmpty() } else null)
    }

    private fun parseGemini(text: String): Pair<List<CatalogModel>, String?> {
        val o = jsonObject(text)
        val models = (o?.get("models") as? JsonArray).orEmpty().mapNotNull { el ->
            val m = el as? JsonObject ?: return@mapNotNull null
            val methods = (m["supportedGenerationMethods"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (methods.isNotEmpty() && "generateContent" !in methods) return@mapNotNull null
            val id = stringOf(m["name"]).removePrefix("models/")
            if (id.isEmpty() || !isTextModel(id)) return@mapNotNull null
            CatalogModel(id, stringOf(m["displayName"]).takeIf { it != id }.orEmpty(), intOf(m["inputTokenLimit"]))
        }
        return models to stringOf(o?.get("nextPageToken")).takeIf { it.isNotEmpty() }
    }

    private fun parseOllama(text: String): List<CatalogModel> =
        (jsonObject(text)?.get("models") as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = stringOf(o["name"]).ifEmpty { stringOf(o["model"]) }
            if (id.isEmpty() || !isTextModel(id)) return@mapNotNull null
            CatalogModel(id)
        }

    private fun isTextModel(id: String, outputModalities: List<String> = emptyList()): Boolean {
        if (outputModalities.isNotEmpty() && outputModalities.any { it != "text" }) return false
        return !NON_TEXT_ID.containsMatchIn(id)
    }

    private fun get(client: OkHttpClient, url: String, apiKey: String, type: ApiType): String {
        val key = apiKey.trim()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .apply {
                when (type) {
                    ApiType.Anthropic -> {
                        header("anthropic-version", "2023-06-01")
                        if (key.isNotEmpty()) header("x-api-key", key)
                    }
                    ApiType.Gemini, ApiType.GeminiInteractions -> if (key.isNotEmpty()) header("x-goog-api-key", key)
                    ApiType.Ollama -> Unit
                    else -> if (key.isNotEmpty()) header("Authorization", "Bearer $key")
                }
            }
            .build()
        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw IllegalStateException("Network error: ${e.message ?: e.javaClass.simpleName}")
        }
        return response.use {
            val body = it.body.string()
            if (!it.isSuccessful) throw IllegalStateException("API error ${it.code}: $body")
            body
        }
    }

    private fun jsonObject(text: String): JsonObject? =
        runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    private fun stringOf(el: JsonElement?): String =
        (el as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    private fun intOf(el: JsonElement?): Int? =
        (el as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf { it > 0 }?.toInt()
}
