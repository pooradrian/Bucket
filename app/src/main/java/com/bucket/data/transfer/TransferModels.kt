package com.bucket.data.transfer

import com.bucket.data.db.ChatMessageEntity
import com.bucket.data.db.ChatSessionEntity
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class ExportCharacter(val id: String, val name: String, val hasCustomFields: Boolean)
data class ExportGroup(val id: String, val name: String, val characterIds: List<String>)
data class ExportFolder(val id: String, val name: String, val characterIds: List<String>)
data class ExportCandidates(val characters: List<ExportCharacter>, val groups: List<ExportGroup>, val folders: List<ExportFolder>)

data class BukExportOptions(
    val characterIds: List<String>,
    val groupIds: List<String>,
    val folderIds: List<String>,
    val includeSettings: Boolean,
    val includeLorebooks: Boolean,
    val includeChats: Boolean,
    val extraFiles: Map<String, ByteArray> = emptyMap(),
)

data class ExportOutput(val file: File, val mime: String, val suggestedName: String)

data class BukSummary(
    val characters: Int,
    val lorebooks: Int,
    val sessions: Int,
    val groups: Int,
    val quickCharacters: Int,
    val folders: Int,
    val memories: Int,
    val regexScripts: Int,
    val settings: Boolean,
    val skippedCharacters: List<String>,
    val worldBooks: Int = 0,
)

data class CardSummary(val name: String, val format: TransferFormat)

data class LorebookSummary(val fileName: String, val entries: Int)

data class PerchanceSummary(val characters: Int, val sessions: Int, val skippedCharacters: List<String>)

internal data class LorebookImport(val id: String, val fileName: String, val entries: List<String>)

internal data class FullCharacter(
    val id: String,
    val name: String,
    val description: String,
    val initialMessage: String,
    val personality: String,
    val scenario: String,
    val exampleMessages: String,
    val icon: String,
    val lorebookIds: List<String>,
    val worldBookIds: List<String>,
    val customFields: List<JsonElement>,
    val personaId: String,
    val folderId: String,
) {
    fun card() = ImportedCharacter(
        id = id,
        name = name,
        description = description,
        personality = personality,
        scenario = scenario,
        initialMessage = initialMessage,
        exampleMessages = exampleMessages,
        customFields = customFields,
        lorebookIds = lorebookIds,
        worldBookIds = worldBookIds,
        personaId = personaId,
        icon = icon,
    )
}

internal class SessionImport(
    val id: String,
    val characterId: String,
    val groupChatId: String,
    val lastReplyCharacterId: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val messages: MutableList<MessageImport>,
    val quickCharacters: List<QuickImport>,
) {
    fun entity() = ChatSessionEntity(id, characterId, createdAt, updatedAt, groupChatId, lastReplyCharacterId, name)

    companion object {
        fun parse(json: JsonObject, origIds: Map<String, String>): SessionImport {
            fun remap(id: String) = origIds[id] ?: id
            val id = json.str("id") ?: newId()
            val messages = json.arr("messages").orEmpty().mapNotNull { el ->
                val m = el as? JsonObject ?: return@mapNotNull null
                val variants = m.arr("variants")?.let { arr ->
                    JsonArray(arr.map { v ->
                        val o = v as? JsonObject ?: return@map v
                        val cid = o.str("characterId")?.takeIf { it.isNotEmpty() } ?: return@map v
                        JsonObject(o + ("characterId" to JsonPrimitive(remap(cid))))
                    })
                }
                MessageImport(
                    id = m.str("id") ?: return@mapNotNull null,
                    role = m.str("role").orEmpty(),
                    content = m.str("content").orEmpty(),
                    timestamp = m.long("timestamp") ?: 0,
                    variants = variants,
                    requestInfo = m.str("requestInfo").orEmpty(),
                    thinkingMs = m.long("thinkingMs") ?: 0,
                    characterId = remap(m.str("characterId").orEmpty()),
                    speakerName = m.str("speakerName").orEmpty(),
                    attachments = m.arr("attachments"),
                )
            }.toMutableList()
            val qcs = json.arr("quickCharacters").orEmpty().mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                QuickImport.parse(o, id, remap(o.str("character_id").orEmpty()))
            }
            return SessionImport(
                id = id,
                characterId = remap(json.str("characterId").orEmpty()),
                groupChatId = json.str("groupChatId").orEmpty(),
                lastReplyCharacterId = json.str("lastReplyCharacterId")?.takeIf { it.isNotEmpty() }?.let(::remap).orEmpty(),
                name = json.str("name").orEmpty(),
                createdAt = json.long("createdAt") ?: 0,
                updatedAt = json.long("updatedAt") ?: 0,
                messages = messages,
                quickCharacters = qcs,
            )
        }
    }
}

internal class MessageImport(
    val id: String,
    val role: String,
    val content: String,
    val timestamp: Long,
    val variants: JsonArray?,
    val requestInfo: String,
    val thinkingMs: Long,
    val characterId: String,
    val speakerName: String,
    var attachments: JsonArray?,
) {
    fun entity(sessionId: String, seq: Long) = ChatMessageEntity(
        id = id,
        sessionId = sessionId,
        role = role,
        content = content,
        timestamp = timestamp,
        variants = variants?.toString().orEmpty(),
        requestInfo = requestInfo,
        thinkingMs = thinkingMs,
        seq = seq,
        characterId = characterId,
        speakerName = speakerName,
        attachments = attachments?.toString().orEmpty(),
    )
}

internal data class MemoryImport(val scope: String, val text: String, val sourceSessionId: String, val pinned: Boolean)

internal class QuickImport(
    val id: String,
    val sessionId: String,
    val characterId: String,
    val name: String,
    val description: String,
    val personality: String,
    val starred: Boolean,
    var icon: String,
) {
    companion object {
        fun parse(o: JsonObject, sessionId: String, characterId: String): QuickImport? {
            val id = o.str("id") ?: return null
            return QuickImport(
                id = id,
                sessionId = sessionId,
                characterId = characterId,
                name = o.str("name").orEmpty(),
                description = o.str("description").orEmpty(),
                personality = o.str("personality").orEmpty(),
                starred = o["starred"].jsTruthy(),
                icon = o.str("icon").orEmpty(),
            )
        }
    }
}

internal data class GroupImport(val id: String, val name: String, val description: String, val icon: String, val characterIds: List<String>)

internal data class FolderImport(val id: String, val name: String, val characterIds: List<String>)
