package com.bucket.data.chat

import android.util.Log
import androidx.room.withTransaction
import com.bucket.chat.RetrievalInfo
import com.bucket.chat.parseRetrievalInfo
import com.bucket.chat.visibleReplyText
import com.bucket.data.crypto.FieldCrypto
import com.bucket.data.db.BucketDatabase
import com.bucket.data.db.CharacterEntity
import com.bucket.data.db.ChatMessageEntity
import com.bucket.data.db.ChatMessageRow
import com.bucket.data.db.ChatSessionEntity
import com.bucket.data.db.QuickCharacterEntity
import com.bucket.data.rag.LorebookEntry
import com.bucket.data.transfer.Attachment
import com.bucket.data.transfer.AttachmentStore
import com.bucket.data.worldinfo.csvIds
import com.bucket.prompt.PromptCharacter
import com.bucket.prompt.PromptMessage
import com.bucket.prompt.QuickChar
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class ChatCharacter(
    val id: String,
    val name: String,
    val description: String,
    val initialMessage: String,
    val personality: String,
    val scenario: String,
    val exampleMessages: String,
    val writingStyle: String,
    val icon: String,
    val personaId: String,
    val lorebookIds: List<String> = emptyList(),
    val worldBookIds: List<String> = emptyList(),
) {
    fun toPrompt() = PromptCharacter(
        id = id,
        name = name,
        description = description,
        personality = personality,
        scenario = scenario,
        exampleMessages = exampleMessages,
        writingStyle = writingStyle,
        personaId = personaId.ifEmpty { null },
    )
}

data class ChatMessage(
    val id: String,
    val role: String,
    val content: String,
    val timestamp: Long,
    val thinkingMs: Long? = null,
    val characterId: String = "",
    val speakerName: String = "",
    val variants: List<ReplyVariant> = emptyList(),
    val hasAttachments: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
    val decryptFailed: Boolean = false,
    val rag: RetrievalInfo? = null,
    val hasRequestInfo: Boolean = false,
) {
    fun toPrompt() = PromptMessage(id, role, content, characterId.ifEmpty { null }, speakerName.ifEmpty { null }, attachments)
}

/** Summary marker stored in an assistant message's content, as in 1.x. */
const val SUMMARY_PREFIX = "[Summary]"

val ChatMessage.isSummaryMessage: Boolean get() = role == "assistant" && content.startsWith(SUMMARY_PREFIX)

fun ChatMessage.summaryText(): String = content.removePrefix(SUMMARY_PREFIX).trimStart()

/**
 * What the prompt sees: every summary bubble plus the messages after the last one.
 * Messages a summary covers stay visible in the UI but are left out here; deleting
 * the bubble puts them back. Old-style summaries sit at the top, so nothing is covered.
 */
fun List<ChatMessage>.promptVisibleMessages(): List<ChatMessage> {
    val lastSummary = indexOfLast { it.isSummaryMessage }
    if (lastSummary < 0) return this
    return filterIndexed { i, m -> m.isSummaryMessage || i > lastSummary }
}

data class QuickCharacter(
    val id: String,
    val sessionId: String,
    val characterId: String,
    val name: String,
    val description: String,
    val personality: String,
    val starred: Boolean,
    val icon: String,
) {
    fun toPrompt() = QuickChar(id, name, description, personality)
}

data class ChatGroup(val id: String, val name: String, val description: String, val members: List<ChatCharacter>)

data class SessionSummary(
    val id: String,
    val name: String,
    val preview: String?,
    val messageCount: Int,
    val createdAt: Long,
    val updatedAt: Long,
)

class ChatRepository(private val db: BucketDatabase, private val crypto: FieldCrypto, private val filesDir: File) {
    private val dao = db.chatDao()
    val attachmentStore = AttachmentStore(filesDir, crypto)
    private val ragCache = object : LinkedHashMap<String, RetrievalInfo?>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RetrievalInfo?>?) = size > 2000
    }

    private fun d(s: String) = runCatching { crypto.decrypt(s) }.getOrElse { "" }

    private fun toChatCharacter(e: CharacterEntity): ChatCharacter = ChatCharacter(
        id = e.id,
        name = e.name,
        description = d(e.description),
        initialMessage = d(e.initialMessage),
        personality = d(e.personality),
        scenario = d(e.scenario),
        exampleMessages = d(e.exampleMessages),
        // The writingStyle custom field wins; the old column only fills in when the field is absent.
        writingStyle = writingStyleFromCustomFields(d(e.customFields)) ?: d(e.writingStyle),
        icon = e.icon,
        personaId = e.personaId,
        lorebookIds = e.lorebookId.split(',').filter { it.isNotEmpty() },
        worldBookIds = csvIds(e.worldBookIds),
    )

    suspend fun character(id: String): ChatCharacter? = dao.character(id)?.let(::toChatCharacter)

    fun observeCharacter(id: String): Flow<ChatCharacter?> =
        dao.observeCharacter(id).map { it?.let(::toChatCharacter) }.flowOn(Dispatchers.Default)

    /** Members missing from `characters` are skipped, like 1.x. */
    fun observeGroup(id: String): Flow<ChatGroup?> =
        combine(dao.observeGroup(id), dao.observeGroupMembers(id)) { g, members ->
            g?.let { ChatGroup(it.id, it.name, d(it.description), members.map(::toChatCharacter)) }
        }.flowOn(Dispatchers.Default)

    suspend fun latestGroupSessionId(groupId: String): String? = dao.latestGroupSessionId(groupId)

    suspend fun lastReplyCharacterId(sessionId: String): String? = dao.lastReplyCharacterId(sessionId)?.takeIf { it.isNotEmpty() }

    suspend fun setLastReplyCharacterId(sessionId: String, characterId: String) = dao.setLastReplyCharacterId(sessionId, characterId)

    suspend fun latestSessionId(characterId: String): String? = dao.latestSessionId(characterId)

    fun observeMessages(sessionId: String): Flow<List<ChatMessage>> =
        dao.observeMessages(sessionId).map { rows -> rows.map { decryptRow(it, includeRag = true) } }.flowOn(Dispatchers.Default)

    suspend fun messages(sessionId: String): List<ChatMessage> = withContext(Dispatchers.Default) {
        dao.messages(sessionId).map { decryptRow(it, includeRag = false) }
    }

    suspend fun message(id: String): ChatMessage? = withContext(Dispatchers.Default) {
        dao.message(id)?.let { decryptRow(it, includeRag = false) }
    }

    suspend fun requestInfo(id: String): String = withContext(Dispatchers.Default) {
        dao.requestInfo(id)?.takeIf { it.isNotEmpty() }?.let(::d).orEmpty()
    }

    private suspend fun resolveRag(id: String): RetrievalInfo? {
        synchronized(ragCache) {
            if (ragCache.containsKey(id)) return ragCache[id]
        }
        // Loaded one row at a time so large prompt snapshots aren't all pinned in heap at once.
        val raw = dao.requestInfo(id)?.takeIf { it.isNotEmpty() }?.let(::d).orEmpty()
        val rag = if (raw.isEmpty()) null else parseRetrievalInfo(raw)
        synchronized(ragCache) { ragCache[id] = rag }
        return rag
    }

    private suspend fun decryptRow(m: ChatMessageRow, includeRag: Boolean): ChatMessage {
        val (content, failed) = try {
            crypto.decrypt(m.content) to false
        } catch (e: Exception) {
            Log.w(TAG, "Could not decrypt message ${m.id}", e)
            "" to true
        }
        val decodedAttachments = if (m.attachments.isEmpty()) emptyList() else attachmentStore.decode(d(m.attachments))
        val rag = if (includeRag && m.has_request_info) resolveRag(m.id) else null
        return ChatMessage(
            id = m.id,
            role = m.role,
            content = content,
            timestamp = m.timestamp,
            thinkingMs = m.thinking_ms.takeIf { it != 0L },
            characterId = m.character_id,
            speakerName = m.speaker_name,
            variants = VariantCodec.decode(m.variants) { crypto.decrypt(it) },
            hasAttachments = decodedAttachments.isNotEmpty() || m.attachments.isNotEmpty(),
            attachments = decodedAttachments,
            decryptFailed = failed,
            rag = rag,
            hasRequestInfo = m.has_request_info,
        )
    }

    suspend fun lorebookEntries(lorebookIds: List<String>): List<LorebookEntry> {
        if (lorebookIds.isEmpty()) return emptyList()
        return dao.lorebookEntries(lorebookIds).mapNotNull { row ->
            val text = d(row.text).trim()
            if (text.isEmpty()) null else LorebookEntry(row.entry_index, text)
        }
    }

    /**
     * Inserts [summary] right after [afterMessageId] (the last message it covers; covered
     * messages are kept), optionally rewriting one merged bubble and deleting the other
     * bubbles it absorbed, all in one transaction. Summary rows carry no attachments.
     */
    suspend fun addSummary(
        sessionId: String,
        summary: ChatMessage,
        afterMessageId: String,
        mergeKeepId: String? = null,
        mergeContent: String? = null,
        deleteSummaryIds: List<String> = emptyList(),
    ) {
        val afterSeq = dao.seqOfMessage(afterMessageId)
        db.withTransaction {
            val seq = if (afterSeq != null) {
                dao.shiftSeqAfter(sessionId, afterSeq)
                afterSeq + 1
            } else {
                (dao.maxSeq(sessionId) ?: 0L) + 1
            }
            dao.insertMessageAt(summary.id, sessionId, summary.role, crypto.encrypt(summary.content), summary.timestamp, seq)
            if (mergeKeepId != null && mergeContent != null) {
                dao.updateMessageContent(mergeKeepId, crypto.encrypt(mergeContent))
            }
            for (id in deleteSummaryIds) dao.deleteMessage(id)
        }
        synchronized(ragCache) { deleteSummaryIds.forEach { ragCache.remove(it) } }
    }

    fun newGreeting(character: ChatCharacter, now: Long = System.currentTimeMillis()): ChatMessage? =
        character.initialMessage.takeIf { it.isNotEmpty() }?.let { ChatMessage(newId(), "assistant", it, now) }

    /** Group sessions have an empty character_id (1.x). */
    suspend fun createSession(
        characterId: String,
        messages: List<ChatMessage>,
        now: Long = System.currentTimeMillis(),
        groupChatId: String = "",
    ): String {
        val sessionId = newId()
        val rows = messages.map { m ->
            ChatMessageEntity(
                id = m.id,
                sessionId = sessionId,
                role = m.role,
                content = crypto.encrypt(m.content),
                timestamp = m.timestamp,
                variants = VariantCodec.encode(m.variants, crypto),
                thinkingMs = m.thinkingMs ?: 0,
                characterId = m.characterId,
                speakerName = m.speakerName,
                attachments = attachmentStore.encode(m.attachments).let { if (it.isEmpty()) "" else crypto.encrypt(it) },
            )
        }
        db.withTransaction {
            dao.insertSession(ChatSessionEntity(sessionId, characterId, now, now, groupChatId = groupChatId))
            for (r in rows) {
                dao.appendMessage(r.id, sessionId, r.role, r.content, r.timestamp, r.variants, "", r.thinkingMs, r.characterId, r.speakerName, r.attachments)
            }
        }
        return sessionId
    }

    suspend fun appendMessage(
        sessionId: String,
        role: String,
        content: String,
        timestamp: Long = System.currentTimeMillis(),
        requestInfo: String = "",
        thinkingMs: Long? = null,
        characterId: String = "",
        id: String = newId(),
        attachments: List<Attachment> = emptyList(),
    ): String {
        val enc = crypto.encrypt(content)
        val encReq = if (requestInfo.isNotEmpty()) crypto.encrypt(requestInfo) else ""
        val encAtt = attachmentStore.encode(attachments).let { if (it.isEmpty()) "" else crypto.encrypt(it) }
        db.withTransaction {
            dao.appendMessage(id, sessionId, role, enc, timestamp, "", encReq, thinkingMs ?: 0, characterId, "", encAtt)
            dao.touchSession(sessionId, timestamp)
        }
        return id
    }

    suspend fun deleteAttachment(sessionId: String, messageId: String, attachmentId: String) {
        val msg = message(messageId) ?: return
        val removed = msg.attachments.filter { it.id == attachmentId }
        val kept = msg.attachments.filter { it.id != attachmentId }
        val onlyPlaceholder = kept.isEmpty() && msg.content == attachmentStore.label(msg.attachments)
        db.withTransaction {
            if (onlyPlaceholder) {
                dao.deleteMessage(messageId)
            } else {
                val encAtt = attachmentStore.encode(kept).let { if (it.isEmpty()) "" else crypto.encrypt(it) }
                dao.setAttachments(messageId, encAtt)
            }
            dao.touchSession(sessionId, System.currentTimeMillis())
        }
        if (onlyPlaceholder) synchronized(ragCache) { ragCache.remove(messageId) }
        attachmentStore.delete(removed)
    }

    /** Writes the live reply and its variants; [requestInfo] null keeps the stored one. */
    suspend fun updateReply(sessionId: String, m: ChatMessage, requestInfo: String? = null, touchedAt: Long = System.currentTimeMillis()) {
        val enc = crypto.encrypt(m.content)
        val variants = VariantCodec.encode(m.variants, crypto)
        val encReq = requestInfo?.takeIf { it.isNotEmpty() }?.let { crypto.encrypt(it) }
        db.withTransaction {
            dao.updateReply(m.id, enc, m.timestamp, variants, encReq, m.thinkingMs ?: 0, m.characterId, m.speakerName)
            dao.touchSession(sessionId, touchedAt)
        }
        if (encReq != null) synchronized(ragCache) { ragCache.remove(m.id) }
    }

    suspend fun deleteMessage(sessionId: String, id: String) {
        val orphaned = dao.attachmentsOfMessage(id)
        db.withTransaction {
            dao.deleteMessage(id)
            dao.touchSession(sessionId, System.currentTimeMillis())
        }
        synchronized(ragCache) { ragCache.remove(id) }
        purgeAttachments(orphaned)
    }

    fun observeSessions(characterId: String): Flow<List<SessionSummary>> = summaries(dao.observeSessions(characterId))

    fun observeGroupSessions(groupId: String): Flow<List<SessionSummary>> = summaries(dao.observeGroupSessions(groupId))

    private fun summaries(rows: Flow<List<com.bucket.data.db.SessionSummaryRow>>): Flow<List<SessionSummary>> =
        rows.map { rows ->
            rows.map {
                SessionSummary(
                    id = it.id,
                    name = it.name,
                    preview = it.last_content?.takeIf { c -> c.isNotEmpty() }?.let { c ->
                        visibleReplyText(d(c), showThinking = false).take(120).takeIf { p -> p.isNotEmpty() }
                    },
                    messageCount = it.message_count,
                    createdAt = it.created_at,
                    updatedAt = it.updated_at,
                )
            }
        }.flowOn(Dispatchers.Default)

    suspend fun renameSession(id: String, name: String) = dao.renameSession(id, name.trim())

    /** 1.x deleteSession, but in one transaction. Memories extracted into character/global scope stay (milestone 8). */
    suspend fun deleteSession(id: String) {
        val orphaned = dao.attachmentsOfSession(id)
        db.withTransaction {
            dao.deleteUnstarredQuickCharacters(id)
            dao.deleteMemoriesForScope("session:$id")
            dao.deleteKv(listOf("memorySeq:$id", "memoryQueries:$id", "memoryBackfillAsked:$id", "worldInfoChat:$id", "macroVars:$id"))
            dao.deleteMessagesOfSession(id)
            dao.deleteSession(id)
        }
        purgeAttachments(orphaned)
    }

    fun observeQuickCharacters(characterId: String, sessionId: String?): Flow<List<QuickCharacter>> =
        dao.observeQuickCharacters(characterId, sessionId.orEmpty()).map { rows ->
            rows.map {
                QuickCharacter(
                    id = it.id,
                    sessionId = it.sessionId,
                    characterId = it.characterId,
                    name = it.name,
                    description = d(it.description),
                    personality = d(it.personality),
                    starred = it.starred == 1,
                    icon = it.icon,
                )
            }
        }.flowOn(Dispatchers.Default)

    suspend fun saveQuickCharacter(qc: QuickCharacter) = dao.upsertQuickCharacter(
        QuickCharacterEntity(
            id = qc.id,
            sessionId = qc.sessionId,
            characterId = qc.characterId,
            name = qc.name,
            description = crypto.encrypt(qc.description),
            personality = crypto.encrypt(qc.personality),
            starred = if (qc.starred) 1 else 0,
            icon = qc.icon,
        ),
    )

    /**
     * Deletes a quick character and stamps its name on the replies it spoke so they keep a speaker.
     * Unlike 1.x, a variant without characterId belongs to the main character and is never stamped.
     */
    suspend fun deleteQuickCharacter(qc: QuickCharacter) = db.withTransaction {
        dao.deleteQuickCharacter(qc.id)
        for (row in dao.messagesMentioningSpeaker(qc.id)) {
            val owns = row.character_id == qc.id
            var variants = row.variants
            val arr = if (variants.isEmpty()) null else runCatching { Json.parseToJsonElement(variants) as? JsonArray }.getOrNull()
            if (arr != null) {
                var changed = false
                val next = arr.map { el ->
                    val o = el as? JsonObject
                    if (o == null || (o["characterId"] as? JsonPrimitive)?.content != qc.id) {
                        el
                    } else {
                        changed = true
                        JsonObject(o + ("speakerName" to JsonPrimitive(qc.name)))
                    }
                }
                if (changed) variants = JsonArray(next).toString()
            }
            if (!owns && variants == row.variants) continue
            dao.stampSpeaker(row.id, if (owns) qc.name else row.speaker_name, variants)
        }
    }

    fun purgeAttachments(rows: List<String>) {
        for (raw in rows) {
            val ids = runCatching {
                (Json.parseToJsonElement(crypto.decrypt(raw)) as JsonArray).mapNotNull {
                    ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.content
                }
            }.getOrElse { emptyList() }
            for (id in ids) {
                if (id.isNotEmpty() && !id.contains('/')) File(filesDir, "attachments/$id").delete()
            }
        }
    }

    companion object {
        private const val TAG = "BucketChat"

        fun newId(): String = UUID.randomUUID().toString()

        /** null when the field is absent (not when it is empty). */
        private fun writingStyleFromCustomFields(json: String): String? {
            if (json.isBlank()) return null
            return runCatching {
                val arr = Json.parseToJsonElement(json) as? JsonArray
                arr?.firstNotNullOfOrNull { el ->
                    val o = el as? JsonObject ?: return@firstNotNullOfOrNull null
                    val id = (o["id"] as? JsonPrimitive)?.content
                    if (id == "writingStyle") (o["value"] as? JsonPrimitive)?.content else null
                }
            }.getOrNull()
        }
    }
}
