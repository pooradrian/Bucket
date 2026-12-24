package com.bucket.data.rag

import com.bucket.chat.ChatTurn
import com.bucket.chat.Endpoint
import com.bucket.chat.EndpointConfig
import com.bucket.data.chat.ChatMessage
import com.bucket.data.crypto.FieldCrypto
import com.bucket.data.transfer.Attachment
import com.bucket.data.transfer.AttachmentStore
import com.bucket.data.db.BucketDatabase
import com.bucket.data.db.KvEntity
import com.bucket.data.db.MemoryEntity
import com.bucket.prompt.PromptConfig
import com.bucket.prompt.PromptEngine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class StoredMemory(
    val id: String,
    val scopeId: String,
    val text: String,
    val vector: DoubleArray,
    val vectorKey: String,
    val sourceSessionId: String,
    val createdAt: Long,
    val updatedAt: Long,
    val lastUsedAt: Long,
    val pinned: Boolean,
)

data class MemorySettings(
    val enabled: Boolean = false,
    val scope: String = "character",
    val model: String = "",
    val maxResults: String = "5",
    val minSimilarity: String = "0.3",
    val maxQueries: String = "4",
    val everyNMessages: String = "6",
    val maxStored: String = "500",
    val backfillChunk: String = "40",
)

data class MemoryOverride(
    val enabled: Boolean? = null,
    val scope: String? = null,
)

data class MemoryConfig(
    val enabled: Boolean,
    val scope: String,
    val model: String,
    val maxResults: Int,
    val minSimilarity: Double,
    val maxQueries: Int,
    val everyNMessages: Int,
    val maxStored: Int,
    val backfillChunk: Int,
)

data class MemoryPassOutput(val queries: List<String>, val facts: List<String>)

data class BackfillEstimate(val messages: Int, val calls: Int, val tokens: Int)

data class BackfillProgress(val done: Int, val total: Int, val facts: Int)

data class BackfillResult(val facts: Int, val calls: Int, val cancelled: Boolean)

data class MemoryChatGroup(val sessionId: String, val memories: List<StoredMemory>)

const val MEMORY_DEDUPE_SIMILARITY = 0.92
const val MEMORY_PASS_MAX_MESSAGES = 16
const val MEMORY_RECENT_MESSAGES = 6
const val MEMORY_REMEMBERED_LIMIT = 8
const val MEMORY_REEMBED_LIMIT = 64
const val MEMORY_BACKFILL_REEMBED_LIMIT = 128
const val MEMORY_MIN_MESSAGES_FOR_BACKFILL = 10
private const val MEMORY_MAX_QUERY_CHARS = 120
private const val MEMORY_MAX_FACT_CHARS = 300

private const val MEMORY_PASS_PROMPT = """You maintain the long-term memory of a roleplay chat. You receive the recent conversation, new messages that are not in long-term memory yet, and facts that are already remembered.

Write two lists:

QUERIES: 3 to 5 short phrases the assistant may need to recall for its next reply. Focus on names, places, objects, relationships, promises and unresolved events. Keywords only, one per line, no numbering, no explanations.

FACTS: 0 to 4 durable facts learned from NEW MESSAGES. Each fact must be self-contained, written in the third person, name every person involved, and stay under 200 characters. Do not repeat anything under REMEMBERED, do not quote dialogue, do not speculate. Leave the list empty when there is nothing new.

Reply in exactly this format and nothing else. Do not copy the placeholder lines; write real entries in their place:
QUERIES:
- query
FACTS:
- fact"""

private const val MEMORY_FACTS_PROMPT = """You extract long-term memory facts from a roleplay conversation segment.

Write 0 to 4 durable facts. Each fact must be self-contained, written in the third person, name every person involved, and stay under 200 characters. Do not repeat anything under REMEMBERED, do not quote dialogue, do not speculate. Facts worth keeping: identities, relationships, promises, possessions, injuries, locations, goals and unresolved events.

Reply in exactly this format and nothing else. Do not copy the placeholder line; write real facts in its place:
FACTS:
- fact"""

private const val MEMORY_SETTINGS_KEY = "memoryConfig"
private const val MEMORY_SETTINGS_PREFIX = "memoryConfig:"
private const val MEMORY_OVERRIDE_PREFIX = "memoryOverride:"

fun defaultMemorySettings() = MemorySettings()

fun getMemoryConfig(settings: MemorySettings, config: PromptConfig): MemoryConfig {
    fun num(raw: String, fallback: Int): Int {
        val parsed = PromptConfig.jsNumber(raw) ?: return fallback
        return if (parsed > 0) parsed.roundToInt() else fallback
    }
    val minRaw = PromptConfig.jsNumber(settings.minSimilarity)
    val minSimilarity = if (settings.minSimilarity.trim().isNotEmpty() && minRaw != null) {
        min(max(minRaw, -1.0), 1.0)
    } else {
        0.3
    }
    return MemoryConfig(
        enabled = settings.enabled,
        scope = if (settings.scope == "session") "session" else "character",
        model = settings.model.trim().ifEmpty { config.model },
        maxResults = num(settings.maxResults, 5).coerceIn(1, 20),
        minSimilarity = minSimilarity,
        maxQueries = num(settings.maxQueries, 4).coerceIn(1, 8),
        everyNMessages = num(settings.everyNMessages, 6).coerceIn(1, 100),
        maxStored = num(settings.maxStored, 500).coerceIn(10, 5000),
        backfillChunk = num(settings.backfillChunk, 40).coerceIn(5, 200),
    )
}

fun memoryScopeId(scope: String, characterId: String, sessionId: String): String =
    if (scope == "session") "session:$sessionId" else "character:$characterId"

fun memoryRagConfig(config: PromptConfig) = RagConfig(
    model = config.ragModel,
    maxEntriesToSend = config.ragMaxEntriesToSend,
    maxResults = config.ragMaxResults,
    source = config.ragSource,
    localModel = config.ragLocalModel,
)

private fun truncate(text: String, max: Int): String =
    if (text.length > max) text.take(max - 1) + "…" else text

private fun cleanLine(line: String): String = line
    .replace(Regex("^[-*•]\\s*"), "")
    .replace(Regex("^\\d+[.)]\\s*"), "")
    .replace(Regex("^[\"'“”](.*)[\"'“”]$"), "$1")
    .trim()

private val MEMORY_PLACEHOLDER =
    Regex("""^[<\[(]?\s*(?:quer(?:y|ies)|facts?)\s*\d*\s*[>\]\)]?[:.]?$""", RegexOption.IGNORE_CASE)

private fun isMemoryPlaceholder(value: String): Boolean =
    value.isEmpty() || value.uppercase() == "NONE" || MEMORY_PLACEHOLDER.matches(value)

fun parseMemoryOutput(raw: String, maxQueries: Int, maxFacts: Int): MemoryPassOutput {
    val queries = mutableListOf<String>()
    val facts = mutableListOf<String>()
    var section: String? = null

    for (rawLine in raw.split('\n')) {
        val line = cleanLine(rawLine)
        if (line.isEmpty()) continue
        val header = Regex("""^(queries|facts)(?:\s*:\s*|\s*$)(.*)$""", RegexOption.IGNORE_CASE).find(line)
        if (header != null) {
            section = if (header.groupValues[1].lowercase() == "queries") "queries" else "facts"
            val rest = cleanLine(header.groupValues[2])
            if (!isMemoryPlaceholder(rest)) {
                (if (section == "queries") queries else facts).add(rest)
            }
            continue
        }
        if (section == null || isMemoryPlaceholder(line)) continue
        if (section == "queries") queries += line else facts += line
    }

    fun finalize(values: List<String>, max: Int, cap: Int): List<String> {
        if (max <= 0) return emptyList()
        val seen = HashSet<String>()
        val out = mutableListOf<String>()
        for (value in values) {
            val text = truncate(value, cap)
            if (text.isEmpty() || !seen.add(text.lowercase())) continue
            out += text
            if (out.size >= max) break
        }
        return out
    }

    return MemoryPassOutput(
        queries = finalize(queries, maxQueries, MEMORY_MAX_QUERY_CHARS),
        facts = finalize(facts, maxFacts, MEMORY_MAX_FACT_CHARS),
    )
}

fun formatMemoryMessages(messages: List<ChatMessage>, characterName: String): String = messages.joinToString("\n\n") { message ->
    val content = message.content.trim()
    if (content.startsWith("[Summary]")) {
        "Story so far: " + truncate(content.replace(Regex("^\\[Summary\\]\\s*"), ""), 1600)
    } else {
        val body = truncate(content, 1200)
        if (message.role == "user") "User: $body" else "$characterName: $body"
    }
}

fun buildMemoryPassMessages(
    characterName: String,
    recent: List<ChatMessage>,
    pending: List<ChatMessage>,
    remembered: List<String>,
): List<ChatTurn> {
    val parts = mutableListOf(
        "RECENT CONVERSATION:\n" + formatMemoryMessages(recent, characterName),
        "NEW MESSAGES:\n" + (
            if (pending.isNotEmpty()) formatMemoryMessages(pending, characterName) else "(none — do not write facts)"
            ),
    )
    if (remembered.isNotEmpty()) parts += "REMEMBERED:\n" + remembered.joinToString("\n") { "- $it" }
    return listOf(ChatTurn("system", MEMORY_PASS_PROMPT), ChatTurn("user", parts.joinToString("\n\n")))
}

fun buildBackfillMessages(
    characterName: String,
    messages: List<ChatMessage>,
    remembered: List<String>,
): List<ChatTurn> {
    val parts = mutableListOf("CONVERSATION SEGMENT:\n" + formatMemoryMessages(messages, characterName))
    if (remembered.isNotEmpty()) parts += "REMEMBERED:\n" + remembered.joinToString("\n") { "- $it" }
    return listOf(ChatTurn("system", MEMORY_FACTS_PROMPT), ChatTurn("user", parts.joinToString("\n\n")))
}

fun rankMemories(
    queryVectors: List<DoubleArray>,
    memories: List<StoredMemory>,
    minSimilarity: Double,
    maxResults: Int,
): List<Pair<StoredMemory, Double>> = memories.mapNotNull { memory ->
    var best = -1.0
    for (vector in queryVectors) {
        if (memory.vector.size != vector.size) continue
        best = max(best, cosineSimilarity(vector, memory.vector))
    }
    if (best >= minSimilarity) memory to best else null
}.sortedByDescending { it.second }.take(maxResults)

fun buildMemoryInjection(texts: List<String>): String =
    if (texts.isEmpty()) "" else "[Long-term Memory]\n" + texts.joinToString("\n") { "- $it" }

fun selectMemoryContext(
    memories: List<StoredMemory>,
    queryVectors: List<DoubleArray>,
    vectorKey: String,
    minSimilarity: Double,
    maxResults: Int,
): List<StoredMemory> {
    val pinned = memories.filter { it.pinned }.sortedByDescending { it.createdAt }
    val candidates = memories.filter { !it.pinned && it.vector.isNotEmpty() && it.vectorKey == vectorKey }
    if (queryVectors.isEmpty() || candidates.isEmpty()) return pinned
    return pinned + rankMemories(queryVectors, candidates, minSimilarity, maxResults).map { it.first }
}

fun groupMemoriesByChat(memories: List<StoredMemory>, chats: List<Pair<String, Long>>): List<MemoryChatGroup> {
    val order = chats.toMap()
    val buckets = LinkedHashMap<String, MutableList<StoredMemory>>()
    for (memory in memories) {
        val sessionId = if (memory.scopeId.startsWith("session:")) {
            memory.scopeId.removePrefix("session:")
        } else {
            memory.sourceSessionId
        }
        buckets.getOrPut(sessionId) { mutableListOf() } += memory
    }
    return buckets.map { (sessionId, list) ->
        MemoryChatGroup(
            sessionId,
            list.sortedWith(compareByDescending<StoredMemory> { it.pinned }.thenByDescending { it.createdAt }),
        )
    }.sortedByDescending { order[it.sessionId] ?: -1L }
}

fun estimateMemoryBackfill(messages: List<ChatMessage>, chunkSize: Int): BackfillEstimate {
    val usable = messages.filter { it.content.isNotBlank() }
    val chunk = max(5, if (chunkSize > 0) chunkSize else 40)
    val calls = max(1, (usable.size + chunk - 1) / chunk)
    var tokens = 0
    for (message in usable) tokens += PromptEngine.estimateTokens(message.content)
    tokens += calls * PromptEngine.estimateTokens(MEMORY_FACTS_PROMPT)
    return BackfillEstimate(usable.size, calls, tokens)
}

private data class CachedQueries(val lastMessageId: String, val queries: List<String>)

data class MemoryContextInput(
    val scopeId: String,
    val sessionId: String,
    val priorLastMessageId: String?,
    val userText: String,
    val settings: MemorySettings,
    val config: PromptConfig,
    val continueMode: Boolean = false,
)

data class MemoryContextResult(val block: String, val results: List<String>)

data class MemoryPassInput(
    val sessionId: String,
    val characterName: String,
    val scopeId: String,
    val messages: List<ChatMessage>,
    val settings: MemorySettings,
    val config: PromptConfig,
)

data class BackfillInput(
    val sessionId: String,
    val characterName: String,
    val scopeId: String,
    val messages: List<ChatMessage>,
    val settings: MemorySettings,
    val config: PromptConfig,
    val chunkSize: Int,
    val onProgress: (BackfillProgress) -> Unit,
    val cancelled: () -> Boolean,
)

class MemoryRepository(
    private val db: BucketDatabase,
    private val crypto: FieldCrypto,
    private val embedder: Embedder,
    private val endpoint: Endpoint,
    private val attachments: AttachmentStore? = null,
) {
    private val dao = db.chatDao()
    private val kv = db.kvDao()
    private val passLocks = ConcurrentHashMap<String, Mutex>()

    suspend fun loadSettings(): MemorySettings {
        val saved = kv.get(MEMORY_SETTINGS_KEY)
        val raw = saved ?: kv.keys().firstOrNull { it.startsWith(MEMORY_SETTINGS_PREFIX) }?.let { legacyKey ->
            val legacy = kv.get(legacyKey) ?: return@let null
            kv.put(KvEntity(MEMORY_SETTINGS_KEY, legacy))
            legacy
        } ?: return MemorySettings()
        val parsed = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return MemorySettings()
        fun text(key: String, fallback: String) = (parsed[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fallback
        val d = MemorySettings()
        return MemorySettings(
            enabled = (parsed["enabled"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: d.enabled,
            scope = if ((parsed["scope"] as? JsonPrimitive)?.content == "session") "session" else "character",
            model = text("model", d.model),
            maxResults = text("maxResults", d.maxResults),
            minSimilarity = text("minSimilarity", d.minSimilarity),
            maxQueries = text("maxQueries", d.maxQueries),
            everyNMessages = text("everyNMessages", d.everyNMessages),
            maxStored = text("maxStored", d.maxStored),
            backfillChunk = text("backfillChunk", d.backfillChunk),
        )
    }

    suspend fun saveSettings(settings: MemorySettings) {
        val obj = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "enabled" to JsonPrimitive(settings.enabled),
            "scope" to JsonPrimitive(settings.scope),
            "model" to JsonPrimitive(settings.model),
            "maxResults" to JsonPrimitive(settings.maxResults),
            "minSimilarity" to JsonPrimitive(settings.minSimilarity),
            "maxQueries" to JsonPrimitive(settings.maxQueries),
            "everyNMessages" to JsonPrimitive(settings.everyNMessages),
            "maxStored" to JsonPrimitive(settings.maxStored),
            "backfillChunk" to JsonPrimitive(settings.backfillChunk),
        )
        kv.put(KvEntity(MEMORY_SETTINGS_KEY, JsonObject(obj).toString()))
    }

    suspend fun loadOverride(characterId: String): MemoryOverride {
        if (characterId.isEmpty()) return MemoryOverride()
        val raw = kv.get(MEMORY_OVERRIDE_PREFIX + characterId) ?: return MemoryOverride()
        val parsed = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return MemoryOverride()
        val enabled = (parsed["enabled"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
        val scope = (parsed["scope"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { it == "session" || it == "character" }
        return MemoryOverride(enabled = enabled, scope = scope)
    }

    suspend fun saveOverride(characterId: String, override: MemoryOverride) {
        if (characterId.isEmpty()) return
        val obj = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
        override.enabled?.let { obj["enabled"] = JsonPrimitive(it) }
        override.scope?.let { obj["scope"] = JsonPrimitive(it) }
        kv.put(KvEntity(MEMORY_OVERRIDE_PREFIX + characterId, JsonObject(obj).toString()))
    }

    suspend fun effectiveSettings(characterId: String): MemorySettings {
        val global = loadSettings()
        val override = loadOverride(characterId)
        return global.copy(
            enabled = override.enabled ?: global.enabled,
            scope = override.scope ?: global.scope,
        )
    }

    suspend fun memoryCount(scopeId: String): Int = dao.memoryCount(scopeId)

    suspend fun memoriesForScope(scopeId: String): List<StoredMemory> =
        dao.memoriesForScope(scopeId).mapNotNull(::decode)

    suspend fun allMemories(): List<StoredMemory> = dao.allMemories().mapNotNull(::decode)

    suspend fun delete(id: String) = dao.deleteMemory(id)

    suspend fun editText(id: String, text: String) =
        dao.updateMemoryText(id, crypto.encrypt(text), System.currentTimeMillis())

    suspend fun setPinned(id: String, pinned: Boolean) =
        dao.setMemoryPinned(id, if (pinned) 1 else 0, System.currentTimeMillis())

    suspend fun saveIndexed(scopeId: String, text: String, config: PromptConfig, sourceSessionId: String): Boolean =
        storeFacts(scopeId, listOf(text), config, sourceSessionId) > 0

    suspend fun buildContext(input: MemoryContextInput): MemoryContextResult {
        val empty = MemoryContextResult("", emptyList())
        val cfg = getMemoryConfig(input.settings, input.config)
        if (!cfg.enabled || dao.memoryCount(input.scopeId) == 0) return empty

        val memories = dao.memoriesForScope(input.scopeId).mapNotNull(::decode)
        val queries = mutableListOf<String>()
        val cached = readCachedQueries(input.sessionId)
        if (cached != null && cached.lastMessageId == input.priorLastMessageId) queries += cached.queries
        if (!input.continueMode) {
            val text = input.userText.trim()
            if (text.isNotEmpty()) queries += truncate(text, 300)
        }
        val seen = HashSet<String>()
        val unique = queries.filter { seen.add(it.lowercase()) }.take(cfg.maxQueries)

        val rag = memoryRagConfig(input.config)
        val key = embeddingKey(rag, input.config)
        val canRetrieve = unique.isNotEmpty() && memories.any { !it.pinned && it.vector.isNotEmpty() && it.vectorKey == key }
        val queryVectors = if (canRetrieve) embedder.embed(unique, rag, input.config) else emptyList()
        val selected = selectMemoryContext(memories, queryVectors, key, cfg.minSimilarity, cfg.maxResults)
        if (selected.isEmpty()) return empty
        dao.touchMemories(selected.map { it.id }, System.currentTimeMillis())
        val results = selected.map { it.text }
        return MemoryContextResult(buildMemoryInjection(results), results)
    }

    suspend fun queuePass(input: MemoryPassInput) {
        val lock = passLocks.getOrPut(input.sessionId) { Mutex() }
        lock.withLock { runPass(input) }
    }

    private suspend fun runPass(input: MemoryPassInput) {
        val cfg = getMemoryConfig(input.settings, input.config)
        if (!cfg.enabled) return
        val messages = input.messages.filter { it.content.isNotBlank() }
        if (messages.isEmpty()) return
        val last = messages.last()
        val watermarkKey = "memorySeq:${input.sessionId}"
        var watermark = kv.get(watermarkKey)
        if (watermark.isNullOrEmpty()) {
            watermark = if (messages.size > 1) messages[messages.size - 2].id else last.id
            kv.put(KvEntity(watermarkKey, watermark))
        }
        val index = messages.indexOfFirst { it.id == watermark }
        val pending: List<ChatMessage>
        val factsDue: Boolean
        if (index >= 0) {
            pending = messages.drop(index + 1)
            factsDue = pending.size >= cfg.everyNMessages
        } else {
            pending = messages.takeLast(cfg.everyNMessages)
            factsDue = true
        }
        if (!factsDue && dao.memoryCount(input.scopeId) == 0) return

        val recent = messages.takeLast(MEMORY_RECENT_MESSAGES)
        val factsChunk = if (factsDue) pending.takeLast(MEMORY_PASS_MAX_MESSAGES) else emptyList()
        val digestedRecent = attachments?.digestMessages(recent)
        val digestedFacts = if (factsChunk.isNotEmpty()) attachments?.digestMessages(factsChunk) else null
        val passMedia = (digestedRecent?.media.orEmpty() + digestedFacts?.media.orEmpty())
            .distinctBy { it.id }
            .takeLast(4)
        val remembered = dao.memoriesForScope(input.scopeId).mapNotNull(::decode)
            .sortedByDescending { it.updatedAt }.take(MEMORY_REMEMBERED_LIMIT).map { it.text }

        val raw = AttachmentStore.runWithMedia(passMedia) { media ->
            callMemoryModel(
                withTurnMedia(
                    buildMemoryPassMessages(
                        input.characterName,
                        digestedRecent?.messages ?: recent,
                        digestedFacts?.messages ?: factsChunk,
                        remembered,
                    ),
                    media,
                ),
                input.config,
                cfg,
                60_000L,
            )
        }
        val output = parseMemoryOutput(raw, cfg.maxQueries, 4)
        if (output.queries.isNotEmpty()) {
            val obj = JsonObject(
                linkedMapOf(
                    "lastMessageId" to JsonPrimitive(last.id),
                    "queries" to JsonArray(output.queries.map { JsonPrimitive(it) }),
                ),
            )
            kv.put(KvEntity("memoryQueries:${input.sessionId}", obj.toString()))
        }
        if (factsChunk.isNotEmpty()) {
            val stored = storeFacts(input.scopeId, output.facts, input.config, input.sessionId)
            if (stored > 0) dao.pruneMemories(input.scopeId, cfg.maxStored)
            kv.put(KvEntity(watermarkKey, last.id))
        }
        reembedMemories(input.scopeId, input.config, MEMORY_REEMBED_LIMIT)
    }

    suspend fun backfill(input: BackfillInput): BackfillResult {
        val cfg = getMemoryConfig(input.settings, input.config)
        val chunkSize = max(5, if (input.chunkSize > 0) input.chunkSize else cfg.backfillChunk)
        val usable = input.messages.filter { it.content.isNotBlank() }
        val chunks = usable.chunked(chunkSize)
        var facts = 0
        var calls = 0
        for ((index, chunk) in chunks.withIndex()) {
            if (input.cancelled()) return BackfillResult(facts, calls, true)
            val digested = attachments?.digestMessages(chunk)
            val remembered = dao.memoriesForScope(input.scopeId).mapNotNull(::decode)
                .sortedByDescending { it.updatedAt }.take(MEMORY_REMEMBERED_LIMIT).map { it.text }
            val raw = AttachmentStore.runWithMedia(digested?.media.orEmpty()) { media ->
                callMemoryModel(
                    withTurnMedia(buildBackfillMessages(input.characterName, digested?.messages ?: chunk, remembered), media),
                    input.config,
                    cfg,
                    120_000L,
                )
            }
            calls++
            val output = parseMemoryOutput(raw, 0, 4)
            facts += storeFacts(input.scopeId, output.facts, input.config, input.sessionId)
            kv.put(KvEntity("memorySeq:${input.sessionId}", chunk.last().id))
            input.onProgress(BackfillProgress(index + 1, chunks.size, facts))
        }
        dao.pruneMemories(input.scopeId, cfg.maxStored)
        reembedMemories(input.scopeId, input.config, MEMORY_BACKFILL_REEMBED_LIMIT)
        return BackfillResult(facts, calls, input.cancelled())
    }

    private suspend fun storeFacts(scopeId: String, facts: List<String>, config: PromptConfig, sourceSessionId: String): Int {
        if (facts.isEmpty()) return 0
        val existing = dao.memoriesForScope(scopeId).mapNotNull(::decode)
        val seen = existing.mapTo(HashSet()) { it.text.trim().lowercase() }
        val unique = facts.filter { seen.add(it.trim().lowercase()) }
        if (unique.isEmpty()) return 0

        val rag = memoryRagConfig(config)
        var vectors: List<DoubleArray>? = null
        var vectorKey = ""
        try {
            vectors = embedder.embed(unique, rag, config)
            vectorKey = embeddingKey(rag, config)
        } catch (_: Exception) {
        }

        var stored = 0
        for ((i, text) in unique.withIndex()) {
            val vector = vectors?.getOrNull(i) ?: DoubleArray(0)
            if (vector.isNotEmpty()) {
                val duplicate = existing.any {
                    it.vector.size == vector.size && it.vectorKey == vectorKey &&
                        cosineSimilarity(it.vector, vector) >= MEMORY_DEDUPE_SIMILARITY
                }
                if (duplicate) continue
            }
            val now = System.currentTimeMillis()
            dao.upsertMemory(
                MemoryEntity(
                    id = UUID.randomUUID().toString(),
                    scopeId = scopeId,
                    text = crypto.encrypt(text),
                    vector = if (vector.isNotEmpty()) crypto.encrypt(encodeVector(vector)) else "",
                    vectorKey = if (vector.isNotEmpty()) vectorKey else "",
                    sourceSessionId = sourceSessionId,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            stored++
        }
        return stored
    }

    private suspend fun reembedMemories(scopeId: String, config: PromptConfig, limit: Int) {
        val rag = memoryRagConfig(config)
        val vectorKey = embeddingKey(rag, config)
        val missing = dao.memoriesMissingVector(scopeId, vectorKey, limit).mapNotNull(::decode)
        if (missing.isEmpty()) return
        val vectors = try {
            embedder.embed(missing.map { it.text }, rag, config)
        } catch (_: Exception) {
            return
        }
        for ((i, memory) in missing.withIndex()) {
            val vector = vectors.getOrNull(i) ?: continue
            if (vector.isEmpty()) continue
            dao.updateMemoryVector(memory.id, crypto.encrypt(encodeVector(vector)), vectorKey, System.currentTimeMillis())
        }
    }

    private fun withTurnMedia(turns: List<ChatTurn>, media: List<Attachment>): List<ChatTurn> =
        if (media.isEmpty() || turns.isEmpty()) turns
        else turns.dropLast(1) + turns.last().copy(attachments = media)

    private suspend fun callMemoryModel(
        messages: List<ChatTurn>,
        config: PromptConfig,
        memoryConfig: MemoryConfig,
        timeoutMs: Long,
    ): String {
        val endpointConfig = EndpointConfig(
            apiUrl = config.apiUrl,
            apiKey = config.apiKey,
            model = memoryConfig.model,
            temperature = "0.2",
            topP = "",
            extraBody = config.extraBody,
            apiType = config.apiType,
        )
        val request = endpoint.buildRequest(messages, endpointConfig, stream = false)
        return endpoint.complete(request, config.apiKey, messages.lastOrNull { it.role == "user" }?.content.orEmpty(), timeoutMs)
    }

    private suspend fun readCachedQueries(sessionId: String): CachedQueries? {
        val raw = kv.get("memoryQueries:$sessionId") ?: return null
        val parsed = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val lastMessageId = (parsed["lastMessageId"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val queries = (parsed["queries"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf { q -> q.isNotBlank() } }
        return CachedQueries(lastMessageId, queries)
    }

    private fun decode(row: MemoryEntity): StoredMemory? = runCatching {
        StoredMemory(
            id = row.id,
            scopeId = row.scopeId,
            text = crypto.decrypt(row.text),
            vector = if (row.vector.isEmpty()) DoubleArray(0) else decodeVector(crypto.decrypt(row.vector)),
            vectorKey = row.vectorKey,
            sourceSessionId = row.sourceSessionId,
            createdAt = row.createdAt,
            updatedAt = row.updatedAt,
            lastUsedAt = row.lastUsedAt,
            pinned = row.pinned == 1,
        )
    }.getOrNull()

    private fun encodeVector(vector: DoubleArray): String =
        JsonArray(vector.map { JsonPrimitive(it) }).toString()

    private fun decodeVector(raw: String): DoubleArray {
        val arr = runCatching { Json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return DoubleArray(0)
        return DoubleArray(arr.size) { i -> (arr[i] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 0.0 }
    }
}
