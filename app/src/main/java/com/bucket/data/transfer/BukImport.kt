package com.bucket.data.transfer

import android.util.Log
import androidx.room.withTransaction
import com.bucket.data.db.BucketDatabase
import com.bucket.data.db.FolderEntity
import com.bucket.data.db.GroupChatEntity
import com.bucket.data.db.GroupChatMemberEntity
import com.bucket.data.db.KvEntity
import com.bucket.data.db.MemoryEntity
import com.bucket.data.db.QuickCharacterEntity
import com.bucket.data.prompt.RegexScriptStore
import com.bucket.data.worldinfo.WorldBook
import com.bucket.data.worldinfo.WorldInfoJson
import com.bucket.prompt.RegexScripts
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@OptIn(ExperimentalEncodingApi::class)
internal class BukImporter(
    private val repo: TransferRepository,
    private val db: BucketDatabase,
    private val attachments: AttachmentStore,
) {
    private val dao = db.transferDao()
    private val kv = db.kvDao()

    suspend fun import(bytes: ByteArray): BukSummary {
        val zip = BucketZip.read(bytes)
        val skipped = mutableListOf<String>()

        val origLorebookIds = HashMap<String, String>()
        val lorebooks = parseLorebooks(zip, origLorebookIds)
        for (lorebook in lorebooks) repo.saveLorebook(lorebook.id, lorebook.fileName, lorebook.entries)

        val origWorldIds = HashMap<String, String>()
        val worldBooks = parseWorldBooks(zip, origWorldIds)
        for (book in worldBooks) repo.saveWorldBook(book)

        val origIds = HashMap<String, String>()
        val characters = parseCharacters(zip, lorebooks, origLorebookIds, origWorldIds, origIds, skipped)
        applyCharacterIcons(zip, characters, origIds)

        val sessions = parseSessions(zip, origIds)
        val memories = parseMemories(zip)
        val quickCharacters = parseQuickCharacters(zip, sessions, origIds)
        val groups = parseGroups(zip)
        val folders = parseFolders(zip)

        var savedCharacters = 0
        for (card in characters) {
            runCatching { repo.saveCharacter(card, card.icon) }
                .onSuccess { savedCharacters++ }
                .onFailure { Log.w(TransferRepository.TAG, "Failed to save character ${card.name}", it) }
        }

        val validChars = dao.characterIds().toHashSet()
        val existingGroups = dao.groupIds().toHashSet()
        val importedGroups = persistGroups(groups, origIds, validChars, existingGroups)
        val importedFolders = persistFolders(folders, origIds, validChars)

        val existingSessions = dao.sessionIds().toHashSet()
        val importedSessions = persistSessions(zip, sessions, validChars, existingGroups + importedGroups, existingSessions)
        val importedMemories = persistMemories(memories, origIds, validChars, existingSessions, importedSessions)
        val importedQcs = persistQuickCharacters(zip, quickCharacters, validChars, existingSessions + importedSessions)
        val (importedSettings, importedRegex) = importConfig(zip)

        return BukSummary(
            characters = savedCharacters,
            lorebooks = lorebooks.size,
            sessions = importedSessions.size,
            groups = importedGroups.size,
            quickCharacters = importedQcs,
            folders = importedFolders.size,
            memories = importedMemories,
            regexScripts = importedRegex,
            settings = importedSettings,
            skippedCharacters = skipped,
            worldBooks = worldBooks.size,
        )
    }

    private fun parseLorebooks(zip: Map<String, ByteArray>, origIds: MutableMap<String, String>): List<LorebookImport> {
        val out = mutableListOf<LorebookImport>()
        for ((name, data) in zip) {
            if (!name.startsWith("lorebooks/") || name.endsWith("/")) continue
            val text = data.toString(Charsets.UTF_8)
            val parsed = runCatching { parseJson(text) as? JsonObject }.getOrNull()
            val entries: List<String>
            var origId: String? = null
            if (parsed != null) {
                entries = parsed.arr("entries").orEmpty().mapNotNull { (it as? JsonObject)?.str("text") }
                origId = parsed.str("id")?.takeIf { it.isNotEmpty() }
            } else {
                entries = TransferRepository.parseLorebook(text)
            }
            if (entries.isEmpty()) continue
            val id = newId()
            out += LorebookImport(id, TransferRepository.lorebookDisplayName(name.substringAfterLast('/')), entries)
            origId?.let { origIds[it] = id }
        }
        return out
    }

    private suspend fun parseWorldBooks(
        zip: Map<String, ByteArray>,
        origIds: MutableMap<String, String>,
    ): List<WorldBook> {
        val existingNames = dao.worldBooks().mapTo(HashSet()) { it.name }
        val out = mutableListOf<WorldBook>()
        for ((name, data) in zip) {
            if (!name.startsWith("worldinfo/") || name.endsWith("/")) continue
            runCatching {
                val root = parseJson(data.toString(Charsets.UTF_8)) as? JsonObject ?: return@runCatching
                val worldEl = root["world"] as? JsonObject ?: root
                val rawName = (root.str("name") ?: worldEl.str("name") ?: BucketZip.baseNameWithoutExtension(name))
                    .trim().ifEmpty { "World Info" }
                val parsed = WorldInfoJson.parse(worldEl.toString(), rawName, allowEmpty = true)
                var unique = rawName
                var i = 2
                while (unique in existingNames) {
                    unique = "$rawName ($i)"
                    i++
                }
                existingNames += unique
                val id = newId()
                root.str("id")?.takeIf { it.isNotEmpty() }?.let { origIds[it] = id }
                out += parsed.copy(id = id, name = unique)
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import world book $name", it) }
        }
        return out
    }

    private suspend fun parseCharacters(
        zip: Map<String, ByteArray>,
        lorebooks: List<LorebookImport>,
        origLorebookIds: Map<String, String>,
        origWorldIds: Map<String, String>,
        origIds: MutableMap<String, String>,
        skipped: MutableList<String>,
    ): MutableList<ImportedCharacter> {
        val existingNames = HashMap<String, String>()
        for (c in dao.characters()) existingNames[c.name] = c.id
        val characters = mutableListOf<ImportedCharacter>()
        for ((name, data) in zip) {
            if (!name.startsWith("characters/") || name.endsWith("/")) continue
            runCatching {
                val json = parseJson(data.toString(Charsets.UTF_8)) as JsonObject
                val origId = BucketZip.baseNameWithoutExtension(name)
                val card = if (json.str("spec")?.startsWith("chara_card_v") == true) {
                    CharacterCardSchema.parseV2(json)
                } else {
                    CharacterCardSchema.parseV1(json)
                }
                val existing = existingNames[card.name]
                if (existing != null) {
                    origIds[origId] = existing
                    skipped += card.name
                    return@runCatching
                }
                origIds[origId] = card.id
                existingNames[card.name] = card.id
                val lorebookIds = if (card.lorebookIds.isEmpty()) {
                    lorebooks.firstOrNull { it.fileName.replace(".txt", "") == card.name }?.let { listOf(it.id) } ?: emptyList()
                } else {
                    card.lorebookIds.map { origLorebookIds[it] ?: it }
                }
                val worldBookIds = card.worldBookIds.map { origWorldIds[it] ?: it }
                characters += card.copy(lorebookIds = lorebookIds, worldBookIds = worldBookIds)
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import character $name", it) }
        }
        return characters
    }

    private fun applyCharacterIcons(
        zip: Map<String, ByteArray>,
        characters: MutableList<ImportedCharacter>,
        origIds: Map<String, String>,
    ) {
        for ((name, data) in zip) {
            if (!name.startsWith("icons/") || name.endsWith("/")) continue
            val origId = BucketZip.baseNameWithoutExtension(name)
            val targetId = origIds[origId] ?: origId
            val index = characters.indexOfFirst { it.id == targetId || it.id == origId }
            if (index < 0) continue
            val icon = repo.saveIcon("${characters[index].id}.${BucketZip.extension(name)}", data) ?: continue
            characters[index] = characters[index].copy(icon = icon)
        }
    }

    private fun parseSessions(zip: Map<String, ByteArray>, origIds: Map<String, String>): List<SessionImport> {
        val out = mutableListOf<SessionImport>()
        for ((name, data) in zip) {
            if (!name.startsWith("chats/") || name.endsWith("/")) continue
            runCatching {
                out += SessionImport.parse(parseJson(data.toString(Charsets.UTF_8)) as JsonObject, origIds)
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import chat $name", it) }
        }
        return out
    }

    private fun parseMemories(zip: Map<String, ByteArray>): List<MemoryImport> {
        val out = mutableListOf<MemoryImport>()
        zip["memories.json"]?.let { data ->
            runCatching {
                val entries = (parseJson(data.toString(Charsets.UTF_8)) as? JsonObject)?.arr("memories").orEmpty()
                for (el in entries) {
                    val o = el as? JsonObject ?: continue
                    val text = o.str("text")?.trim().orEmpty()
                    val scope = o.str("scope") ?: continue
                    if (text.isEmpty()) continue
                    out += MemoryImport(scope, text, o.str("sourceSessionId").orEmpty(), o["pinned"].jsTruthy())
                }
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import memories", it) }
        }
        return out
    }

    private fun parseQuickCharacters(
        zip: Map<String, ByteArray>,
        sessions: List<SessionImport>,
        origIds: Map<String, String>,
    ): List<QuickImport> {
        val out = mutableListOf<QuickImport>()
        for ((name, data) in zip) {
            if (!name.startsWith("quickcharacters/") || name.endsWith("/")) continue
            runCatching {
                val json = parseJson(data.toString(Charsets.UTF_8)) as JsonObject
                val original = json.str("characterId").orEmpty()
                val mapped = origIds[original] ?: original
                for (el in json.arr("quickCharacters").orEmpty()) {
                    (el as? JsonObject)?.let { QuickImport.parse(it, "", mapped)?.let(out::add) }
                }
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import quick characters $name", it) }
        }
        for (session in sessions) out += session.quickCharacters
        return out
    }

    private fun parseGroups(zip: Map<String, ByteArray>): List<GroupImport> {
        val out = mutableListOf<GroupImport>()
        for ((name, data) in zip) {
            if (!name.startsWith("groups/") || name.endsWith("/")) continue
            runCatching {
                val json = parseJson(data.toString(Charsets.UTF_8)) as JsonObject
                val id = json.str("id")?.takeIf { it.isNotEmpty() } ?: return@runCatching
                out += GroupImport(id, json.str("name").orEmpty(), json.str("description").orEmpty(), json.str("icon").orEmpty(), stringArray(json["characterIds"]))
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import group $name", it) }
        }
        return out
    }

    private fun parseFolders(zip: Map<String, ByteArray>): List<FolderImport> {
        val out = mutableListOf<FolderImport>()
        for ((name, data) in zip) {
            if (!name.startsWith("folders/") || name.endsWith("/")) continue
            runCatching {
                val json = parseJson(data.toString(Charsets.UTF_8)) as JsonObject
                val folderName = json.str("name")?.takeIf { it.isNotEmpty() } ?: return@runCatching
                out += FolderImport(json.str("id")?.takeIf { it.isNotEmpty() } ?: newId(), folderName, stringArray(json["characterIds"]))
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import folder $name", it) }
        }
        return out
    }

    private suspend fun persistGroups(
        groups: List<GroupImport>,
        origIds: Map<String, String>,
        validChars: Set<String>,
        existingGroups: Set<String>,
    ): List<String> {
        val imported = mutableListOf<String>()
        for (group in groups) {
            if (group.id in existingGroups) continue
            val memberIds = group.characterIds.map { origIds[it] ?: it }.filter { it in validChars }.distinct()
            if (memberIds.isEmpty()) {
                Log.w(TransferRepository.TAG, "Skipped group ${group.name}: no valid members")
                continue
            }
            runCatching {
                db.withTransaction {
                    dao.upsertGroup(GroupChatEntity(group.id, group.name, repo.e(group.description), group.icon))
                    dao.deleteGroupMembers(group.id)
                    dao.insertGroupMembers(memberIds.mapIndexed { i, cid -> GroupChatMemberEntity(group.id, cid, i) })
                }
                imported += group.id
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import group ${group.name}", it) }
        }
        return imported
    }

    private suspend fun persistFolders(
        folders: List<FolderImport>,
        origIds: Map<String, String>,
        validChars: Set<String>,
    ): List<FolderEntity> {
        if (folders.isEmpty()) return emptyList()
        val imported = mutableListOf<FolderEntity>()
        val existing = dao.folders()
        val folderIds = existing.mapTo(HashSet()) { it.id }
        val folderIdByName = existing.associate { it.name to it.id }.toMutableMap()
        for (folder in folders) {
            val targetId = folder.id.takeIf { it in folderIds } ?: folderIdByName[folder.name] ?: folder.id
            if (targetId !in folderIds) {
                dao.upsertFolder(FolderEntity(targetId, folder.name))
                folderIds += targetId
                folderIdByName[folder.name] = targetId
            }
            if (imported.none { it.id == targetId }) imported += FolderEntity(targetId, folder.name)
            for (charId in folder.characterIds) {
                val mapped = origIds[charId] ?: charId
                if (mapped in validChars) dao.setCharacterFolder(mapped, targetId)
            }
        }
        return imported
    }

    private suspend fun persistSessions(
        zip: Map<String, ByteArray>,
        sessions: List<SessionImport>,
        validChars: Set<String>,
        validGroups: Set<String>,
        existingSessions: Set<String>,
    ): List<String> {
        val imported = mutableListOf<String>()
        for (session in sessions) {
            if (session.id in existingSessions) continue
            val hasOwner = if (session.groupChatId.isNotEmpty()) session.groupChatId in validGroups
            else session.characterId.isNotEmpty() && session.characterId in validChars
            if (!hasOwner) {
                Log.w(TransferRepository.TAG, "Skipped chat ${session.id}: its owner is missing")
                continue
            }
            val saved = mutableListOf<Attachment>()
            try {
                restoreAttachments(zip, session, saved)
                repo.insertSession(session.entity(), session.messages.mapIndexed { i, m -> m.entity(session.id, (i + 1).toLong()) })
                imported += session.id
            } catch (ex: Exception) {
                Log.w(TransferRepository.TAG, "Failed to create session ${session.id}", ex)
                attachments.delete(saved)
            }
        }
        return imported
    }

    private suspend fun persistMemories(
        memories: List<MemoryImport>,
        origIds: Map<String, String>,
        validChars: Set<String>,
        existingSessions: Set<String>,
        importedSessions: List<String>,
    ): Int {
        var count = 0
        for (memory in memories) {
            var scopeId = memory.scope
            if (scopeId.startsWith("character:")) {
                val mapped = origIds[scopeId.removePrefix("character:")] ?: continue
                if (mapped !in validChars) continue
                scopeId = "character:$mapped"
            } else if (scopeId.startsWith("session:")) {
                val sessionId = scopeId.removePrefix("session:")
                if (sessionId !in existingSessions && sessionId !in importedSessions) continue
            } else {
                continue
            }
            runCatching {
                val existing = dao.memoriesForScope(scopeId)
                val key = memory.text.lowercase()
                if (existing.any { repo.d(it.text).trim().lowercase() == key }) return@runCatching
                val now = System.currentTimeMillis()
                dao.insertMemory(
                    MemoryEntity(
                        id = newId(),
                        scopeId = scopeId,
                        text = repo.e(memory.text),
                        sourceSessionId = memory.sourceSessionId,
                        createdAt = now,
                        updatedAt = now,
                        pinned = if (memory.pinned) 1 else 0,
                    ),
                )
                count++
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import memory", it) }
        }
        return count
    }

    private suspend fun persistQuickCharacters(
        zip: Map<String, ByteArray>,
        quickCharacters: List<QuickImport>,
        validChars: Set<String>,
        reachableSessions: Set<String>,
    ): Int {
        val reachable = quickCharacters.filter {
            (it.sessionId.isNotEmpty() && it.sessionId in reachableSessions) ||
                (it.starred && it.characterId.isNotEmpty() && it.characterId in validChars)
        }
        val existing = dao.quickCharacterIds().toSet()
        for ((name, data) in zip) {
            if (!name.startsWith("qcicons/") || name.endsWith("/")) continue
            val qcId = BucketZip.baseNameWithoutExtension(name)
            if (qcId in existing) continue
            val qc = reachable.firstOrNull { it.id == qcId } ?: continue
            qc.icon = repo.saveIcon("qc-$qcId.${BucketZip.extension(name)}", data) ?: continue
        }
        var imported = 0
        for (qc in reachable) {
            if (qc.id in existing) continue
            runCatching {
                dao.upsertQuickCharacter(
                    QuickCharacterEntity(
                        id = qc.id,
                        sessionId = qc.sessionId,
                        characterId = qc.characterId,
                        name = qc.name,
                        description = repo.e(qc.description),
                        personality = repo.e(qc.personality),
                        starred = if (qc.starred) 1 else 0,
                        icon = qc.icon,
                    ),
                )
                imported++
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to create quick character", it) }
        }
        return imported
    }

    private suspend fun importConfig(zip: Map<String, ByteArray>): Pair<Boolean, Int> {
        var importedSettings = false
        var importedRegex = 0
        zip["Bucket/settings.json"]?.let { data ->
            runCatching {
                val imported = parseJson(data.toString(Charsets.UTF_8)) as JsonObject
                val current = kv.get("settings")?.let { runCatching { parseJson(it) as? JsonObject }.getOrNull() } ?: JsonObject(emptyMap())
                kv.put(KvEntity("settings", TransferRepository.mergeSettings(current, imported).toString()))
                importedSettings = true
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import settings", it) }
        }
        zip["Bucket/prompt.json"]?.let { data ->
            runCatching {
                val imported = parseJson(data.toString(Charsets.UTF_8)) as JsonObject
                val current = kv.get("promptConfig")?.let { runCatching { parseJson(it) as? JsonObject }.getOrNull() } ?: JsonObject(emptyMap())
                kv.put(KvEntity("promptConfig", TransferRepository.mergePrompt(current, imported).toString()))
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import prompt config", it) }
        }
        zip["Bucket/regex.json"]?.let { data ->
            runCatching {
                val incoming = RegexScripts.parseList(data.toString(Charsets.UTF_8))
                if (incoming.isNotEmpty()) {
                    val current = RegexScripts.parseList(kv.get(RegexScriptStore.KEY))
                    val merged = RegexScripts.merge(current, incoming)
                    kv.put(KvEntity(RegexScriptStore.KEY, RegexScripts.serializeList(merged)))
                    importedRegex = merged.size - current.size
                }
            }.onFailure { Log.w(TransferRepository.TAG, "Failed to import regex scripts", it) }
        }
        return importedSettings to importedRegex
    }

    private suspend fun restoreAttachments(zip: Map<String, ByteArray>, session: SessionImport, saved: MutableList<Attachment>) {
        val keptMessages = mutableListOf<MessageImport>()
        for (msg in session.messages) {
            val original = msg.attachments
            if (original == null || original.isEmpty()) {
                keptMessages += msg
                continue
            }
            val metadata = attachments.decode(original)
            val kept = mutableListOf<Attachment>()
            for (att in metadata) {
                val file = zip["attachments/${att.id}"] ?: continue
                val copy = runCatching { attachments.save(att.kind, att.name, att.mime, Base64.encode(file), att.durationMs) }.getOrElse {
                    Log.w(TransferRepository.TAG, "Skipped attachment ${att.name}", it)
                    continue
                }
                saved += copy
                kept += copy
            }
            if (kept.isEmpty() && msg.content == attachments.label(metadata)) continue
            msg.attachments = if (kept.isEmpty()) null else JsonArray(kept.map { a ->
                buildJsonObject {
                    put("id", a.id)
                    put("kind", a.kind)
                    put("name", a.name)
                    put("mime", a.mime)
                    put("size", a.size)
                    a.durationMs?.let { put("durationMs", it) }
                }
            })
            keptMessages += msg
        }
        session.messages.clear()
        session.messages += keptMessages
    }
}
