package com.bucket.data.providers

import android.content.Context
import android.util.Log
import com.bucket.data.crypto.SecretStore
import com.bucket.data.db.KvDao
import com.bucket.data.db.KvEntity
import com.bucket.legacy.LegacyKeychain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

enum class ApiType(val id: String, val label: String) {
    OpenAI("openai", "OpenAI-compatible"),
    Responses("responses", "OpenAI Responses"),
    Anthropic("anthropic", "Anthropic"),
    Gemini("gemini", "Gemini"),
    GeminiInteractions("gemini-interactions", "Gemini Interactions"),
    Ollama("ollama", "Ollama");

    companion object {
        fun from(id: String?): ApiType = entries.firstOrNull { it.id == id?.trim()?.lowercase() } ?: OpenAI
        val options: List<Pair<String, String>> get() = entries.map { it.id to it.label }
    }
}

@Serializable
data class Provider(val id: String, val name: String, val url: String, val apiType: String = ApiType.OpenAI.id)

/** API keys missing from [SecretStore] are read once from the 1.x keychain and copied over. */
class ProviderRepository(private val context: Context, private val kv: KvDao, private val secrets: SecretStore) {
    private val json = Json { ignoreUnknownKeys = true }

    fun observeProviders(): Flow<List<Provider>> = kv.observe(PROVIDERS_KEY).map(::parse)
    fun observeActiveId(): Flow<String?> = kv.observe(ACTIVE_KEY)

    suspend fun providers(): List<Provider> = parse(kv.get(PROVIDERS_KEY))
    suspend fun activeId(): String? = kv.get(ACTIVE_KEY)

    private fun parse(raw: String?): List<Provider> =
        raw?.let { runCatching { json.decodeFromString<List<Provider>>(it) }.getOrNull() } ?: emptyList()

    private suspend fun save(list: List<Provider>) = kv.put(KvEntity(PROVIDERS_KEY, json.encodeToString(list)))

    suspend fun setActive(id: String) = kv.put(KvEntity(ACTIVE_KEY, id))

    suspend fun add(name: String, url: String, apiKey: String, apiType: String = ApiType.OpenAI.id): Provider {
        val type = ApiType.from(apiType).id
        val p = Provider(UUID.randomUUID().toString(), name.trim(), ProviderUrls.normalize(url, type), type)
        save(providers() + p)
        setKey(p.id, apiKey.trim())
        if (activeId().isNullOrEmpty()) setActive(p.id)
        return p
    }

    suspend fun update(p: Provider) = save(
        providers().map {
            if (it.id == p.id) p.copy(apiType = ApiType.from(p.apiType).id, url = ProviderUrls.normalize(p.url, p.apiType)) else it
        },
    )

    suspend fun delete(id: String) {
        val remaining = providers().filter { it.id != id }
        save(remaining)
        setKey(id, "")
        if (activeId() == id) setActive(remaining.firstOrNull()?.id ?: "")
    }

    suspend fun setKey(id: String, key: String) = withContext(Dispatchers.IO) { secrets.put(secretName(id), key) }

    suspend fun getKey(id: String): String = withContext(Dispatchers.IO) {
        secrets.get(secretName(id))?.let { return@withContext it }
        val legacy = try {
            LegacyKeychain(context).takeIf { it.hasStore() }?.readPassword(LegacyKeychain.PROVIDER_PREFIX + id)
        } catch (e: Exception) {
            Log.w("BucketProviders", "Could not read 1.x key for provider $id", e)
            null
        }
        if (legacy != null) secrets.put(secretName(id), legacy)
        legacy.orEmpty()
    }

    suspend fun resolve(configProviderId: String): ResolvedProvider? {
        val id = configProviderId.ifEmpty { activeId().orEmpty() }
        if (id.isEmpty()) return null
        val p = providers().firstOrNull { it.id == id } ?: return null
        return ResolvedProvider(p, getKey(p.id))
    }

    private fun secretName(id: String) = "provider-$id"

    companion object {
        const val PROVIDERS_KEY = "providers"
        const val ACTIVE_KEY = "activeProvider"

        fun maskKey(key: String): String = when {
            key.isEmpty() -> ""
            key.length <= 5 -> "•".repeat(key.length)
            else -> key.take(5) + "•".repeat(key.length - 5)
        }
    }
}

data class ResolvedProvider(val provider: Provider, val apiKey: String)

object ProviderUrls {
    const val CAT_API = "cat's api"
    private val ENDPOINT_SUFFIX = Regex("/(?:chat/completions|responses|messages|api/chat)$", RegexOption.IGNORE_CASE)
    private val VERSIONED = Regex("/v\\d+(?:alpha|beta)?$", RegexOption.IGNORE_CASE)

    fun isCatApi(url: String) = url.trim().lowercase() == CAT_API

    private fun base(raw: String): String = raw.trim().trimEnd('/').replace(ENDPOINT_SUFFIX, "").trimEnd('/')

    fun chatCompletions(raw: String): String {
        val url = raw.trim().trimEnd('/')
        if (Regex("/chat/completions$", RegexOption.IGNORE_CASE).containsMatchIn(url)) return url
        if (Regex("/v\\d+(?:alpha|beta)?(?:/openai)?$", RegexOption.IGNORE_CASE).containsMatchIn(url)) return "$url/chat/completions"
        return "$url/v1/chat/completions"
    }

    private fun versioned(raw: String, leaf: String): String {
        val url = raw.trim().trimEnd('/')
        if (Regex("/$leaf$", RegexOption.IGNORE_CASE).containsMatchIn(url)) return url
        return if (Regex("/v\\d+(?:alpha|beta)?(?:/openai)?$", RegexOption.IGNORE_CASE).containsMatchIn(url)) "$url/$leaf"
        else "$url/v1/$leaf"
    }

    private fun geminiBase(raw: String): String {
        val url = base(raw)
            .replace(Regex("/models/[^/]+:(?:stream)?generateContent$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("/openai$", RegexOption.IGNORE_CASE), "")
            .trimEnd('/')
        return if (VERSIONED.containsMatchIn(url)) url else "$url/v1beta"
    }

    private fun ollamaChat(raw: String): String {
        val url = base(raw).replace(Regex("/v\\d+$", RegexOption.IGNORE_CASE), "").trimEnd('/')
        if (Regex("/api$", RegexOption.IGNORE_CASE).containsMatchIn(url)) return "$url/chat"
        return "$url/api/chat"
    }

    fun normalize(raw: String, apiType: String = ApiType.OpenAI.id): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty() || isCatApi(trimmed)) return trimmed
        return when (ApiType.from(apiType)) {
            ApiType.OpenAI -> {
                val unmangled = trimmed.replace(Regex("/v1/chat/completions$", RegexOption.IGNORE_CASE), "")
                if (isCatApi(unmangled)) unmangled else chatCompletions(trimmed)
            }
            ApiType.Anthropic -> versioned(base(trimmed), "messages")
            ApiType.Responses -> versioned(base(trimmed), "responses")
            ApiType.Gemini -> geminiBase(trimmed)
            ApiType.GeminiInteractions -> {
                val url = base(trimmed)
                when {
                    Regex("/interactions$", RegexOption.IGNORE_CASE).containsMatchIn(url) -> url
                    VERSIONED.containsMatchIn(url) -> "$url/interactions"
                    else -> "$url/v1/interactions"
                }
            }
            ApiType.Ollama -> ollamaChat(trimmed)
        }
    }

    fun geminiUrl(raw: String, model: String, stream: Boolean): String {
        val baseUrl = normalize(raw, ApiType.Gemini.id)
        if (isCatApi(baseUrl)) return baseUrl
        val m = model.trim().removePrefix("models/")
        val method = if (stream) "streamGenerateContent" else "generateContent"
        val url = "$baseUrl/models/$m:$method"
        return if (stream) "$url?alt=sse" else url
    }

    fun interactionsUrl(raw: String, stream: Boolean): String {
        val url = normalize(raw, ApiType.GeminiInteractions.id)
        if (isCatApi(url)) return url
        return if (stream) "$url?alt=sse" else url
    }

    fun isValidInput(raw: String): Boolean {
        val t = raw.trim()
        return isCatApi(t) || t.lowercase().startsWith("http://") || t.lowercase().startsWith("https://")
    }

    fun isPlainHttp(raw: String) = raw.trim().lowercase().startsWith("http://")

    fun embeddingsUrl(chatUrl: String): String {
        val url = chatUrl.trim().trimEnd('/')
        val suffix = Regex("/chat/completions$", RegexOption.IGNORE_CASE)
        return if (suffix.containsMatchIn(url)) url.replace(suffix, "/embeddings") else "$url/embeddings"
    }
}
