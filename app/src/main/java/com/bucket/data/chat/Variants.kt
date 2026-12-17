package com.bucket.data.chat

import com.bucket.data.crypto.FieldCrypto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class ReplyVariant(
    val id: String,
    val content: String,
    val timestamp: Long,
    val characterId: String = "",
    val speakerName: String = "",
    val thinkingMs: Long? = null,
    val extra: Map<String, JsonElement> = emptyMap(),
    /** Ciphertext kept verbatim when it couldn't be decrypted, so a rewrite never destroys it. */
    val cipher: String? = null,
)

/**
 * `chat_messages.variants`: plaintext JSON array, only each `content` is field-encrypted.
 * 1.x key order: id, content, timestamp, characterId?, speakerName?, thinkingMs?; absent = omitted.
 */
object VariantCodec {
    private val KNOWN = setOf("id", "content", "timestamp", "characterId", "speakerName", "thinkingMs")

    fun decode(raw: String, decrypt: (String) -> String): List<ReplyVariant> {
        if (raw.isEmpty()) return emptyList()
        val arr = runCatching { Json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun n(k: String) = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.toLong()
            val enc = s("content").orEmpty()
            val plain = if (enc.isEmpty()) "" else runCatching { decrypt(enc) }.getOrNull()
            ReplyVariant(
                id = s("id") ?: return@mapNotNull null,
                content = plain.orEmpty(),
                timestamp = n("timestamp") ?: 0,
                characterId = s("characterId").orEmpty(),
                speakerName = s("speakerName").orEmpty(),
                thinkingMs = n("thinkingMs")?.takeIf { it != 0L },
                extra = o.filterKeys { it !in KNOWN },
                cipher = if (plain == null) enc else null,
            )
        }
    }

    fun encode(variants: List<ReplyVariant>, encrypt: (String) -> String): String {
        if (variants.isEmpty()) return ""
        return JsonArray(
            variants.map { v ->
                JsonObject(
                    buildMap {
                        put("id", JsonPrimitive(v.id))
                        put("content", JsonPrimitive(v.cipher ?: encrypt(v.content)))
                        put("timestamp", JsonPrimitive(v.timestamp))
                        if (v.characterId.isNotEmpty()) put("characterId", JsonPrimitive(v.characterId))
                        if (v.speakerName.isNotEmpty()) put("speakerName", JsonPrimitive(v.speakerName))
                        v.thinkingMs?.let { put("thinkingMs", JsonPrimitive(it)) }
                        putAll(v.extra)
                    },
                )
            },
        ).toString()
    }

    fun encode(variants: List<ReplyVariant>, crypto: FieldCrypto) = encode(variants) { crypto.encrypt(it) }
}

/**
 * The one variant order: live reply + variants sorted by timestamp (stable, live last on ties), the order the
 * 1.x Studio carousel uses. The live reply's position is derived from the data, never stored.
 * Every per-reply field follows the promoted entry: a variant without characterId is the main character's.
 */
object VariantDeck {
    const val LIVE_KEY = "\u0000live"

    fun liveEntry(m: ChatMessage, id: String) =
        ReplyVariant(id, m.content, m.timestamp, m.characterId, m.speakerName, m.thinkingMs)

    fun deck(m: ChatMessage): List<ReplyVariant> = (m.variants + liveEntry(m, LIVE_KEY)).sortedBy { it.timestamp }

    fun livePos(m: ChatMessage): Int = deck(m).indexOfFirst { it.id == LIVE_KEY }

    fun size(m: ChatMessage) = m.variants.size + 1

    private fun promote(m: ChatMessage, e: ReplyVariant, variants: List<ReplyVariant>) = m.copy(
        content = e.content,
        timestamp = e.timestamp,
        characterId = e.characterId,
        speakerName = e.speakerName,
        thinkingMs = e.thinkingMs,
        variants = variants,
    )

    private fun usable(m: ChatMessage) = !m.decryptFailed

    fun switchTo(m: ChatMessage, deckIndex: Int, newId: String): ChatMessage? {
        if (!usable(m)) return null
        val d = deck(m)
        val chosen = d.getOrNull(deckIndex) ?: return null
        if (chosen.id == LIVE_KEY || chosen.cipher != null) return null
        val vi = m.variants.indexOfFirst { it.id == chosen.id }
        val next = m.variants.toMutableList().also { it[vi] = liveEntry(m, newId) }
        return promote(m, chosen, next)
    }

    fun step(m: ChatMessage, direction: Int, newId: String) = switchTo(m, livePos(m) + direction, newId)

    /** Null when the live reply is the only entry (delete the message instead). */
    fun deleteLive(m: ChatMessage): ChatMessage? {
        if (m.variants.isEmpty()) return null
        val d = deck(m)
        val pos = d.indexOfFirst { it.id == LIVE_KEY }
        val remaining = d.filter { it.id != LIVE_KEY }
        val promoted = remaining[minOf(pos, remaining.size - 1)]
        if (promoted.cipher != null) return null
        return promote(m, promoted, m.variants.filter { it.id != promoted.id })
    }

    /** Null when deleting the sole remaining entry (caller deletes the message). */
    fun deleteAt(m: ChatMessage, deckIndex: Int): ChatMessage? {
        val chosen = deck(m).getOrNull(deckIndex) ?: return null
        if (chosen.id == LIVE_KEY) return deleteLive(m)
        return m.copy(variants = m.variants.filter { it.id != chosen.id })
    }

    fun editAt(m: ChatMessage, deckIndex: Int, text: String, now: Long): ChatMessage {
        val chosen = deck(m).getOrNull(deckIndex) ?: return m
        if (chosen.id == LIVE_KEY) return editLive(m, text, now)
        return m.copy(
            variants = m.variants.map { v ->
                if (v.id == chosen.id) v.copy(content = text, timestamp = now, thinkingMs = null) else v
            },
        )
    }

    fun forkAt(m: ChatMessage, deckIndex: Int, now: Long, archivedId: String, forkId: String): ChatMessage? {
        if (!usable(m)) return null
        val src = deck(m).getOrNull(deckIndex) ?: return null
        if (src.cipher != null) return null
        val copy = if (src.id == LIVE_KEY) liveEntry(m, forkId).copy(timestamp = now) else src.copy(id = forkId, timestamp = now)
        return promote(m, copy, m.variants + liveEntry(m, archivedId))
    }

    fun fork(m: ChatMessage, now: Long, archivedId: String, forkId: String): ChatMessage? =
        forkAt(m, livePos(m), now, archivedId, forkId)

    fun fresh(m: ChatMessage, now: Long, archivedId: String): ChatMessage? {
        if (!usable(m)) return null
        return m.copy(content = "", timestamp = now, thinkingMs = null, variants = m.variants + liveEntry(m, archivedId))
    }

    fun editLive(m: ChatMessage, text: String, now: Long) = m.copy(content = text, timestamp = now, thinkingMs = null)

    fun archiveLive(m: ChatMessage, archivedId: String): List<ReplyVariant> = m.variants + liveEntry(m, archivedId)
}
