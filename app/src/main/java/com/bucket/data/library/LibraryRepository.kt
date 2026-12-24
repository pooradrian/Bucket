package com.bucket.data.library

import androidx.room.withTransaction
import com.bucket.data.chat.ChatRepository
import com.bucket.data.crypto.FieldCrypto
import com.bucket.data.db.BucketDatabase
import com.bucket.data.db.CharacterEntity
import com.bucket.data.db.FolderEntity
import com.bucket.data.db.GroupChatEntity
import com.bucket.data.db.GroupChatMemberEntity
import com.bucket.data.db.LorebookEntity
import com.bucket.data.db.LorebookEntryEntity
import com.bucket.data.worldinfo.csvIds
import com.bucket.data.worldinfo.idsCsv
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class EditableCharacter(
    val id: String,
    val name: String = "",
    val description: String = "",
    val initialMessage: String = "",
    val personality: String = "",
    val scenario: String = "",
    val exampleMessages: String = "",
    val writingStyle: String = "",
    val lorebookIds: List<String> = emptyList(),
    val worldBookIds: List<String> = emptyList(),
    val icon: String = "",
    val personaId: String = "",
    val folderId: String = "",
    /** custom_fields entries the editor has no field for; kept as-is on save. */
    val otherCustomFields: List<JsonElement> = emptyList(),
)

data class EditableGroup(
    val id: String,
    val name: String,
    val description: String,
    val memberIds: List<String>,
    val icon: String? = null,
)

data class LorebookSummary(val id: String, val fileName: String, val entryCount: Int)

class LibraryRepository(private val db: BucketDatabase, private val crypto: FieldCrypto, private val chats: ChatRepository) {
    private val dao = db.libraryDao()

    private fun d(s: String) = runCatching { crypto.decrypt(s) }.getOrElse { "" }

    /** 1.x loadCharacters: a legacy writing_style column only counts when custom_fields has no writingStyle entry. */
    suspend fun editable(id: String): EditableCharacter? {
        val e = db.chatDao().character(id) ?: return null
        val custom = parseCustomFields(d(e.customFields))
        val style = custom.firstOrNull { fieldId(it) == WRITING_STYLE }
        return EditableCharacter(
            id = e.id,
            name = e.name,
            description = d(e.description),
            initialMessage = d(e.initialMessage),
            personality = d(e.personality),
            scenario = d(e.scenario),
            exampleMessages = d(e.exampleMessages),
            writingStyle = if (style != null) fieldValue(style) else d(e.writingStyle),
            lorebookIds = e.lorebookId.split(',').filter { it.isNotEmpty() },
            worldBookIds = csvIds(e.worldBookIds),
            icon = e.icon,
            personaId = e.personaId,
            folderId = e.folderId,
            otherCustomFields = custom.filter { fieldId(it) != WRITING_STYLE },
        )
    }

    /** 1.x CharacterEditor.handleSave + saveCharacterToDB: trimmed fields, a true upsert (REPLACE would drop group memberships). */
    suspend fun saveCharacter(c: EditableCharacter) {
        val style = c.writingStyle.trim()
        val custom = buildList {
            if (style.isNotEmpty()) add(JsonObject(linkedMapOf("id" to JsonPrimitive(WRITING_STYLE), "value" to JsonPrimitive(style))))
            addAll(c.otherCustomFields)
        }
        dao.upsertCharacter(
            CharacterEntity(
                id = c.id,
                name = c.name.trim(),
                description = crypto.encrypt(c.description.trim()),
                initialMessage = crypto.encrypt(c.initialMessage.trim()),
                writingStyle = crypto.encrypt(style),
                personality = crypto.encrypt(c.personality.trim()),
                scenario = crypto.encrypt(c.scenario.trim()),
                exampleMessages = crypto.encrypt(c.exampleMessages.trim()),
                icon = c.icon,
                lorebookId = c.lorebookIds.joinToString(","),
                customFields = crypto.encrypt(JsonArray(custom).toString()),
                personaId = c.personaId,
                folderId = c.folderId,
                worldBookIds = idsCsv(c.worldBookIds),
            ),
        )
    }

    /** 1.x deleteCharacterFromDB: its solo chats go with it; group chats it was in stay. Returns the deleted session ids. */
    suspend fun deleteCharacter(id: String): List<String> {
        val sessions = dao.soloSessionIds(id)
        val orphaned = dao.attachmentsOfSessions(sessions)
        db.withTransaction {
            dao.deleteQuickCharactersOf(id, sessions)
            dao.deleteMemoriesForScopes(listOf("character:$id") + sessions.map { "session:$it" })
            dao.deleteKv(sessions.flatMap(::memoryKeys))
            dao.deleteMessagesOfSessions(sessions)
            dao.deleteSessions(sessions)
            dao.deleteMembershipsOf(id)
            dao.deleteCharacter(id)
        }
        chats.purgeAttachments(orphaned)
        return sessions
    }

    suspend fun moveCharacter(id: String, folderId: String) = dao.setCharacterFolder(id, folderId)

    suspend fun saveFolder(id: String, name: String) = dao.upsertFolder(FolderEntity(id, name))

    suspend fun deleteFolder(id: String) = db.withTransaction {
        dao.clearFolder(id)
        dao.deleteFolder(id)
    }

    suspend fun saveGroup(g: EditableGroup) = db.withTransaction {
        val icon = g.icon ?: dao.groupIcon(g.id).orEmpty()
        dao.upsertGroup(GroupChatEntity(g.id, g.name, crypto.encrypt(g.description), icon))
        dao.deleteMembersOfGroup(g.id)
        dao.insertMembers(g.memberIds.mapIndexed { i, cid -> GroupChatMemberEntity(g.id, cid, i) })
    }

    /** Returns the deleted session ids. */
    suspend fun deleteGroup(id: String): List<String> {
        val sessions = dao.groupSessionIds(id)
        val orphaned = dao.attachmentsOfSessions(sessions)
        db.withTransaction {
            dao.deleteQuickCharactersOfSessions(sessions)
            dao.deleteMemoriesForScopes(sessions.map { "session:$it" })
            dao.deleteKv(sessions.flatMap(::memoryKeys))
            dao.deleteMessagesOfSessions(sessions)
            dao.deleteSessions(sessions)
            dao.deleteMembersOfGroup(id)
            dao.deleteGroup(id)
        }
        chats.purgeAttachments(orphaned)
        return sessions
    }

    /** 1.x "Convert to Group": the session moves to the new group; its messages keep their speakers. */
    suspend fun convertSessionToGroup(sessionId: String, group: EditableGroup) = db.withTransaction {
        saveGroup(group)
        dao.migrateSessionToGroup(sessionId, group.id)
    }

    fun observeLorebooks(): Flow<List<LorebookSummary>> =
        dao.observeLorebooks().map { rows -> rows.map { LorebookSummary(it.id, it.file_name, it.entry_count) } }

    suspend fun lorebookEntries(id: String): List<String> =
        dao.lorebookEntries(id).map { d(it.text) }

    suspend fun saveLorebook(id: String, fileName: String, entries: List<String>) {
        val encrypted = entries.mapIndexed { i, text -> LorebookEntryEntity(lorebookId = id, entryIndex = i, text = crypto.encrypt(text)) }
        db.withTransaction {
            dao.upsertLorebook(LorebookEntity(id, fileName.trim()))
            dao.deleteLorebookEntries(id)
            if (encrypted.isNotEmpty()) dao.insertLorebookEntries(encrypted)
        }
    }

    suspend fun deleteLorebook(id: String) = db.withTransaction {
        dao.deleteLorebookEntries(id)
        dao.deleteLorebook(id)
    }

    private fun memoryKeys(sessionId: String) =
        listOf("memorySeq:$sessionId", "memoryQueries:$sessionId", "memoryBackfillAsked:$sessionId", "worldInfoChat:$sessionId", "macroVars:$sessionId")

    companion object {
        const val WRITING_STYLE = "writingStyle"

        /** 1.x parseCustomFields: anything but a JSON array reads as empty. */
        fun parseCustomFields(json: String): List<JsonElement> {
            if (json.isBlank()) return emptyList()
            return runCatching { (Json.parseToJsonElement(json) as? JsonArray)?.toList() }.getOrNull().orEmpty()
        }

        private fun fieldId(el: JsonElement) = ((el as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun fieldValue(el: JsonElement) = ((el as? JsonObject)?.get("value") as? JsonPrimitive)?.content.orEmpty()
    }
}
