package com.bucket.data.transfer

import android.util.Log
import com.bucket.data.chat.VariantCodec
import com.bucket.data.crypto.FieldCrypto
import com.bucket.data.db.BucketDatabase
import com.bucket.data.db.ChatMessageEntity
import com.bucket.data.db.ChatSessionEntity
import com.bucket.data.db.QuickCharacterEntity
import com.bucket.data.prompt.RegexScriptStore
import com.bucket.data.worldinfo.WorldBook
import com.bucket.data.worldinfo.WorldInfoJson
import com.bucket.prompt.RegexScripts
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

@OptIn(ExperimentalEncodingApi::class)
internal class BukExporter(
    private val repo: TransferRepository,
    db: BucketDatabase,
    private val crypto: FieldCrypto,
    private val attachments: AttachmentStore,
) {
    private val dao = db.transferDao()
    private val kv = db.kvDao()

    suspend fun write(zip: BucketZip.Writer, options: BukExportOptions) {
        val chars = dao.characters().filter { it.id in options.characterIds }.map(repo::fullCharacter)
        if (options.includeSettings) writeConfig(zip)
        writeCharacters(zip, chars)
        writeFolders(zip, chars, options.folderIds)
        if (options.includeLorebooks) {
            writeLorebooks(zip)
            writeWorldInfo(zip)
        }
        if (options.groupIds.isNotEmpty()) writeGroups(zip, options.groupIds)
        if (options.includeChats) writeChats(zip, options)
        options.extraFiles.forEach { (name, bytes) -> zip.add(name, bytes) }
    }

    private suspend fun writeConfig(zip: BucketZip.Writer) {
        kv.get("settings")?.let { zip.addText("Bucket/settings.json", it) }
        kv.get("promptConfig")?.let { raw ->
            val prompt = parseJson(raw) as JsonObject
            val clean = JsonObject(prompt.filterKeys { it != "apiUrl" && it != "apiKey" })
            zip.addText("Bucket/prompt.json", pretty(clean))
        }
        RegexScripts.parseList(kv.get(RegexScriptStore.KEY)).takeIf { it.isNotEmpty() }?.let { scripts ->
            zip.addText("Bucket/regex.json", RegexScripts.serializeListPretty(scripts))
        }
    }

    private fun writeCharacters(zip: BucketZip.Writer, chars: List<FullCharacter>) {
        for (c in chars) {
            val json = CharacterCardSchema.serializeV2(c.card(), c.lorebookIds, c.customFields, c.personaId, c.worldBookIds)
            zip.addText("characters/${c.id}.json", pretty(json))
        }
        for (c in chars) {
            if (c.icon.isEmpty()) continue
            val bytes = repo.readIcon(c.icon) ?: continue
            zip.add("icons/${c.id}.${repo.iconExt(c.icon)}", bytes)
        }
    }

    private suspend fun writeFolders(zip: BucketZip.Writer, chars: List<FullCharacter>, folderIds: List<String>) {
        val exportedFolderIds = chars.mapNotNull { it.folderId.takeIf { id -> id.isNotEmpty() } }.toSet()
        if (exportedFolderIds.isEmpty()) return
        for (folder in dao.folders()) {
            if (folder.id !in exportedFolderIds || folder.id !in folderIds) continue
            val json = buildJsonObject {
                put("id", folder.id)
                put("name", folder.name)
                putJsonArray("characterIds") { chars.filter { it.folderId == folder.id }.forEach { add(JsonPrimitive(it.id)) } }
            }
            zip.addText("folders/${folder.id}.json", pretty(json))
        }
    }

    private suspend fun writeLorebooks(zip: BucketZip.Writer) {
        for (lorebook in dao.lorebooks()) {
            val json = buildJsonObject {
                put("id", lorebook.id)
                putJsonArray("entries") {
                    dao.lorebookEntries(lorebook.id).forEach { entry ->
                        add(buildJsonObject {
                            put("id", entry.entryIndex)
                            put("text", repo.d(entry.text))
                        })
                    }
                }
            }
            zip.addText("lorebooks/${TransferRepository.lorebookExportName(lorebook.fileName)}", pretty(json))
        }
    }

    private suspend fun writeWorldInfo(zip: BucketZip.Writer) {
        for (book in dao.worldBooks()) {
            val entries = dao.worldEntries(book.id).mapNotNull { row ->
                runCatching {
                    WorldInfoJson.entryFromJson(Json.parseToJsonElement(crypto.decrypt(row.data)))
                }.onFailure { Log.w(TransferRepository.TAG, "Skipped world entry ${row.id} while exporting", it) }.getOrNull()
            }
            val world = WorldInfoJson.bookToJson(WorldBook(book.id, book.name, entries))
            val json = buildJsonObject {
                put("id", book.id)
                put("name", book.name)
                put("world", world)
            }
            val safe = book.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "world" } + ".json"
            zip.addText("worldinfo/$safe", pretty(json))
        }
    }

    private suspend fun writeGroups(zip: BucketZip.Writer, groupIds: List<String>) {
        val members = dao.groupMembers().groupBy { it.groupChatId }
        for (group in dao.groups()) {
            if (group.id !in groupIds) continue
            val json = buildJsonObject {
                put("id", group.id)
                put("name", group.name)
                put("description", repo.d(group.description))
                put("icon", group.icon)
                putJsonArray("characterIds") { members[group.id].orEmpty().forEach { add(JsonPrimitive(it.characterId)) } }
            }
            zip.addText("groups/${group.id}.json", pretty(json))
        }
    }

    private suspend fun writeChats(zip: BucketZip.Writer, options: BukExportOptions) {
        val exportedSessionIds = mutableSetOf<String>()
        val bundled = mutableSetOf<String>()
        val exportedQcs = mutableSetOf<String>()
        val qcIcons = mutableListOf<Pair<String, String>>()
        val sessions = buildList {
            for (id in options.characterIds) addAll(dao.sessionsForCharacter(id))
            for (id in options.groupIds) addAll(dao.sessionsForGroup(id))
        }
        for (session in sessions) {
            val messages = dao.messages(session.id)
            val qcs = dao.quickCharactersForSession(session.id)
            zip.addText("chats/${session.id}.json", pretty(sessionJson(session, messages, qcs)))
            exportedSessionIds += session.id
            for (m in messages) {
                for (att in attachments.decode(repo.d(m.attachments))) {
                    if (att.id in bundled) continue
                    val base64 = attachments.loadBase64(att.id) ?: continue
                    val raw = runCatching { Base64.decode(base64) }.getOrNull() ?: continue
                    zip.add("attachments/${att.id}", raw)
                    bundled += att.id
                }
            }
            for (qc in qcs) {
                exportedQcs += qc.id
                if (qc.icon.isNotEmpty()) qcIcons += qc.id to qc.icon
            }
        }
        writeMemories(zip, options.characterIds, exportedSessionIds)
        writeDanglingQuickCharacters(zip, options.characterIds, exportedSessionIds, exportedQcs, qcIcons)
        for ((id, icon) in qcIcons) {
            val bytes = repo.readIcon(icon) ?: continue
            zip.add("qcicons/$id.${repo.iconExt(icon)}", bytes)
        }
    }

    private suspend fun writeMemories(zip: BucketZip.Writer, characterIds: List<String>, exportedSessionIds: Set<String>) {
        val memories = dao.memories().filter { memory ->
            when {
                memory.scopeId.startsWith("character:") -> memory.scopeId.removePrefix("character:") in characterIds
                memory.scopeId.startsWith("session:") -> memory.scopeId.removePrefix("session:") in exportedSessionIds
                else -> false
            }
        }
        if (memories.isEmpty()) return
        val json = buildJsonObject {
            put("version", 1)
            putJsonArray("memories") {
                memories.forEach { memory ->
                    add(buildJsonObject {
                        put("scope", memory.scopeId)
                        put("text", repo.d(memory.text))
                        put("sourceSessionId", memory.sourceSessionId)
                        put("pinned", memory.pinned != 0)
                    })
                }
            }
        }
        zip.addText("memories.json", pretty(json))
    }

    private suspend fun writeDanglingQuickCharacters(
        zip: BucketZip.Writer,
        characterIds: List<String>,
        exportedSessionIds: Set<String>,
        exportedQcs: MutableSet<String>,
        qcIcons: MutableList<Pair<String, String>>,
    ) {
        for (charId in characterIds) {
            val dangling = dao.quickCharacters(charId, "").filter {
                it.starred == 1 && it.sessionId !in exportedSessionIds && it.id !in exportedQcs
            }
            if (dangling.isEmpty()) continue
            for (qc in dangling) {
                exportedQcs += qc.id
                if (qc.icon.isNotEmpty()) qcIcons += qc.id to qc.icon
            }
            val json = buildJsonObject {
                put("characterId", charId)
                putJsonArray("quickCharacters") {
                    dangling.forEach { qc -> add(quickCharacterJson(qc, "")) }
                }
            }
            zip.addText("quickcharacters/$charId.json", pretty(json))
        }
    }

    private fun quickCharacterJson(qc: QuickCharacterEntity, sessionId: String) = buildJsonObject {
        put("id", qc.id)
        put("session_id", sessionId)
        put("character_id", qc.characterId)
        put("name", qc.name)
        put("description", repo.d(qc.description))
        put("personality", repo.d(qc.personality))
        put("starred", qc.starred)
        put("icon", "")
    }

    private fun sessionJson(session: ChatSessionEntity, messages: List<ChatMessageEntity>, qcs: List<QuickCharacterEntity>) = buildJsonObject {
        put("id", session.id)
        put("characterId", session.characterId)
        if (session.groupChatId.isNotEmpty()) put("groupChatId", session.groupChatId)
        if (session.lastReplyCharacterId.isNotEmpty()) put("lastReplyCharacterId", session.lastReplyCharacterId)
        if (session.name.isNotEmpty()) put("name", session.name)
        putJsonArray("messages") { messages.forEach { add(messageJson(it)) } }
        put("createdAt", session.createdAt)
        put("updatedAt", session.updatedAt)
        putJsonArray("quickCharacters") { qcs.forEach { add(quickCharacterJson(it, it.sessionId)) } }
    }

    private fun messageJson(m: ChatMessageEntity) = buildJsonObject {
        put("id", m.id)
        put("role", m.role)
        put("content", repo.d(m.content))
        put("timestamp", m.timestamp)
        if (m.variants.isNotEmpty()) {
            val variants = VariantCodec.decode(m.variants) { crypto.decrypt(it) }.filter { it.cipher == null }
            if (variants.isNotEmpty()) {
                putJsonArray("variants") {
                    variants.forEach { v ->
                        add(buildJsonObject {
                            put("id", v.id)
                            put("content", v.content)
                            put("timestamp", v.timestamp)
                            if (v.characterId.isNotEmpty()) put("characterId", v.characterId)
                            if (v.speakerName.isNotEmpty()) put("speakerName", v.speakerName)
                            v.thinkingMs?.let { put("thinkingMs", it) }
                            v.extra.forEach { (k, value) -> put(k, value) }
                        })
                    }
                }
            }
        }
        if (m.thinkingMs != 0L) put("thinkingMs", m.thinkingMs)
        if (m.characterId.isNotEmpty()) put("characterId", m.characterId)
        if (m.speakerName.isNotEmpty()) put("speakerName", m.speakerName)
        if (m.attachments.isNotEmpty()) {
            val atts = attachments.decode(repo.d(m.attachments))
            if (atts.isNotEmpty()) {
                putJsonArray("attachments") {
                    atts.forEach { a ->
                        add(buildJsonObject {
                            put("id", a.id)
                            put("kind", a.kind)
                            put("name", a.name)
                            put("mime", a.mime)
                            put("size", a.size)
                            a.durationMs?.let { put("durationMs", it) }
                        })
                    }
                }
            }
        }
    }
}
