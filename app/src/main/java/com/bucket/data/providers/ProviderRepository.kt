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

@Serializable
data class Provider(val id: String, val name: String, val url: String)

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

    suspend fun add(name: String, url: String, apiKey: String): Provider {
        val p = Provider(UUID.randomUUID().toString(), name.trim(), ProviderUrls.normalize(url))
        save(providers() + p)
        setKey(p.id, apiKey.trim())
        if (activeId().isNullOrEmpty()) setActive(p.id)
        return p
    }

    suspend fun update(p: Provider) = save(providers().map { if (it.id == p.id) p.copy(url = ProviderUrls.normalize(p.url)) else it })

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

    fun isCatApi(url: String) = url.trim().lowercase() == CAT_API

    fun chatCompletions(raw: String): String {
        val url = raw.trim().trimEnd('/')
        if (Regex("/chat/completions$", RegexOption.IGNORE_CASE).containsMatchIn(url)) return url
        if (Regex("/v\\d+(?:alpha|beta)?(?:/openai)?$", RegexOption.IGNORE_CASE).containsMatchIn(url)) return "$url/chat/completions"
        return "$url/v1/chat/completions"
    }

    fun isValidInput(raw: String): Boolean {
        val t = raw.trim()
        return isCatApi(t) || t.lowercase().startsWith("http://") || t.lowercase().startsWith("https://")
    }

    fun normalize(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty() || isCatApi(trimmed)) return trimmed
        val unmangled = trimmed.replace(Regex("/v1/chat/completions$", RegexOption.IGNORE_CASE), "")
        if (isCatApi(unmangled)) return unmangled
        return chatCompletions(trimmed)
    }

    fun isPlainHttp(raw: String) = raw.trim().lowercase().startsWith("http://")

    fun embeddingsUrl(chatUrl: String): String {
        val url = chatUrl.trim().trimEnd('/')
        val suffix = Regex("/chat/completions$", RegexOption.IGNORE_CASE)
        return if (suffix.containsMatchIn(url)) url.replace(suffix, "/embeddings") else "$url/embeddings"
    }
}
