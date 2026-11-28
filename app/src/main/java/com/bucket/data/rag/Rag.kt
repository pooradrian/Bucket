package com.bucket.data.rag

import com.bucket.chat.Endpoint
import com.bucket.chat.EndpointException
import com.bucket.prompt.PromptConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.sqrt

data class LorebookEntry(val id: Int, val text: String)

data class RagConfig(
    val model: String = "",
    val maxEntriesToSend: String = "50",
    val maxResults: String = "5",
    val source: String = "api",
    val localModel: String = "",
)

data class ScoredEntry(val entry: LorebookEntry, val score: Double)

const val MIN_SIMILARITY = 0.25
private const val QUERY_MESSAGE_COUNT = 3
private const val QUERY_MAX_CHARS = 4000
private const val EMBEDDING_CACHE_LIMIT = 512

class Embedder(
    private val endpoint: Endpoint,
    private val localEmbeddings: LocalEmbeddings? = null,
) {
    private val cache = object : LinkedHashMap<String, DoubleArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DoubleArray>?) = size > EMBEDDING_CACHE_LIMIT
    }

    suspend fun embed(texts: List<String>, rag: RagConfig, config: PromptConfig): List<DoubleArray> {
        val (local, model) = embeddingTarget(rag, config)
        fun key(text: String) = "${if (local) "local" else "api"}\u0000$model\u0000$text"
        val cached = arrayOfNulls<DoubleArray>(texts.size)
        val missing = mutableListOf<Int>()
        synchronized(cache) {
            texts.forEachIndexed { i, text ->
                cached[i] = cache[key(text)]
                if (cached[i] == null) missing += i
            }
        }
        if (missing.isNotEmpty()) {
            val inputs = missing.map { texts[it] }
            val fetched = if (local) {
                val engine = localEmbeddings ?: throw EndpointException("On-device embeddings aren't available yet.")
                try {
                    engine.embed(inputs, model)
                } catch (e: Exception) {
                    throw EndpointException(e.message ?: "On-device embeddings failed")
                }
            } else {
                endpoint.embeddings(inputs, model, config.apiUrl, config.apiKey)
            }
            if (fetched.size != inputs.size) {
                throw EndpointException("Embeddings returned ${fetched.size} vectors for ${inputs.size} inputs")
            }
            synchronized(cache) {
                missing.forEachIndexed { j, index ->
                    cache[key(texts[index])] = fetched[j]
                    cached[index] = fetched[j]
                }
            }
        }
        return cached.map { it!! }
    }
}

fun embeddingTarget(rag: RagConfig, config: PromptConfig): Pair<Boolean, String> {
    val local = rag.source == "local"
    val model = if (local) rag.localModel.trim() else rag.model.trim().ifEmpty { config.model }
    return local to model
}

fun embeddingKey(rag: RagConfig, config: PromptConfig): String {
    val (local, model) = embeddingTarget(rag, config)
    return JsonArray(listOf(JsonPrimitive(if (local) "local" else "api"), JsonPrimitive(model))).toString()
}

fun cosineSimilarity(a: DoubleArray, b: DoubleArray): Double {
    if (a.isEmpty() || a.size != b.size) return 0.0
    var dot = 0.0
    var normA = 0.0
    var normB = 0.0
    for (i in a.indices) {
        dot += a[i] * b[i]
        normA += a[i] * a[i]
        normB += b[i] * b[i]
    }
    val denom = sqrt(normA) * sqrt(normB)
    return if (denom == 0.0) 0.0 else dot / denom
}

/** JS `Number(raw) || fallback`. */
internal fun jsNumberOr(raw: String, fallback: Int): Double {
    val n = PromptConfig.jsNumber(raw)
    return if (n == null || n == 0.0) fallback.toDouble() else n
}

fun buildQuery(recentContents: List<String>): String {
    val joined = recentContents.takeLast(QUERY_MESSAGE_COUNT).joinToString("\n")
    return if (joined.length > QUERY_MAX_CHARS) joined.takeLast(QUERY_MAX_CHARS) else joined
}

suspend fun rankLorebookEntries(
    query: String,
    entries: List<LorebookEntry>,
    rag: RagConfig,
    config: PromptConfig,
    embedder: Embedder,
): List<ScoredEntry> {
    val capRaw = jsNumberOr(rag.maxEntriesToSend, 50)
    val cap = when {
        capRaw < 0 -> (entries.size + capRaw.toInt()).coerceAtLeast(0)
        else -> capRaw.toInt().coerceAtMost(entries.size)
    }
    val capped = entries.take(cap)
    if (query.isBlank() || capped.isEmpty()) return emptyList()
    val vectors = embedder.embed(listOf(query) + capped.map { it.text }, rag, config)
    return capped.mapIndexed { i, entry -> ScoredEntry(entry, cosineSimilarity(vectors[0], vectors[i + 1])) }
        .sortedByDescending { it.score }
}

suspend fun retrieveRelevantLorebook(
    recentContents: List<String>,
    entries: List<LorebookEntry>,
    rag: RagConfig,
    config: PromptConfig,
    embedder: Embedder,
): List<String> {
    val maxToReturn = jsNumberOr(rag.maxResults, 5).toInt().coerceAtLeast(0)
    return rankLorebookEntries(buildQuery(recentContents), entries, rag, config, embedder)
        .filter { it.score >= MIN_SIMILARITY }
        .take(maxToReturn)
        .map { it.entry.text }
}

fun buildRagInjection(entries: List<String>): String {
    if (entries.isEmpty()) return ""
    return "[Lorebook Context]\n" + entries.mapIndexed { i, text -> "${i + 1}. $text" }.joinToString("\n")
}
