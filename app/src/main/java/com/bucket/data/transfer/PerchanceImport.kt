package com.bucket.data.transfer

import com.bucket.data.db.BucketDatabase
import com.bucket.data.db.ChatMessageEntity
import com.bucket.data.db.ChatSessionEntity
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request

internal class PerchanceImporter(
    private val repo: TransferRepository,
    db: BucketDatabase,
    private val http: OkHttpClient,
) {
    private val dao = db.transferDao()

    suspend fun import(bytes: ByteArray, downloadIcons: Boolean, downloadLorebooks: Boolean): PerchanceSummary {
        val text = String(if (CharacterImport.isGzip(bytes)) CharacterImport.gunzip(bytes) else bytes, Charsets.UTF_8)
        val json = parseJson(text) as JsonObject
        val tables = json.obj("data")?.arr("data").orEmpty()
        fun rows(name: String): List<JsonElement> =
            tables.firstOrNull { (it as? JsonObject)?.str("tableName") == name }
                ?.let { (it as JsonObject).arr("rows") }
                .orEmpty()

        val existingNames = dao.characters().mapTo(HashSet()) { it.name }
        val idMap = HashMap<Long, String>()
        var characters = 0
        var sessions = 0
        val skipped = mutableListOf<String>()

        for (el in rows("characters")) {
            val p = el as? JsonObject ?: continue
            val name = p.str("name").orEmpty()
            if (name in existingNames) {
                skipped += name
                continue
            }
            val card = perchanceCharacter(p)
            idMap[p.long("id") ?: continue] = card.id
            var icon = ""
            if (downloadIcons) {
                val url = p.obj("avatar")?.str("url").orEmpty()
                if (url.isNotEmpty()) download(url)?.let { icon = repo.saveIcon("${card.id}.${extFromUrl(url)}", it) ?: "" }
            }
            val lorebookIds = mutableListOf<String>()
            if (downloadLorebooks) {
                for (url in stringArray(p["loreBookUrls"])) {
                    val raw = download(url)?.toString(Charsets.UTF_8) ?: continue
                    val entries = TransferRepository.parseLorebook(raw)
                    if (entries.isEmpty()) continue
                    val id = newId()
                    repo.saveLorebook(id, url.substringBefore('?').substringAfterLast('/').ifEmpty { "lorebook_${card.id}.txt" }, entries)
                    lorebookIds += id
                }
            }
            repo.saveCharacter(card.copy(lorebookIds = lorebookIds), icon)
            characters++
            existingNames += name
        }

        for (el in rows("threads")) {
            val thread = el as? JsonObject ?: continue
            val characterId = idMap[thread.long("characterId") ?: continue] ?: continue
            val threadId = thread.long("id") ?: continue
            val messages = rows("messages")
                .mapNotNull { it as? JsonObject }
                .filter { it.long("threadId") == threadId }
                .sortedBy { it.long("order") ?: 0 }
            if (messages.isEmpty()) continue
            val session = ChatSessionEntity(
                id = newId(),
                characterId = characterId,
                createdAt = thread.long("creationTime") ?: 0,
                updatedAt = thread.long("lastMessageTime") ?: 0,
            )
            repo.insertSession(
                session,
                messages.mapIndexed { i, m ->
                    val fromUser = m.long("characterId") == -1L
                    ChatMessageEntity(
                        id = newId(),
                        sessionId = session.id,
                        role = if (fromUser) "user" else "assistant",
                        content = m.str("message").orEmpty(),
                        timestamp = m.long("creationTime") ?: 0,
                        seq = (i + 1).toLong(),
                        characterId = if (fromUser) "" else characterId,
                    )
                },
            )
            sessions++
        }
        return PerchanceSummary(characters, sessions, skipped)
    }

    private fun perchanceCharacter(p: JsonObject): ImportedCharacter {
        val initial = p.arr("initialMessages").orEmpty()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { it.str("author") == "ai" }
            ?.str("content").orEmpty()
        val writing = p.str("generalWritingInstructions").orEmpty()
        return ImportedCharacter(
            id = newId(),
            name = p.str("name").orEmpty(),
            description = p.str("roleInstruction").orEmpty(),
            initialMessage = initial,
            customFields = if (writing.isNotEmpty()) {
                listOf(buildJsonObject { put("id", "writingStyle"); put("value", writing) })
            } else {
                emptyList()
            },
        )
    }

    private fun extFromUrl(url: String): String {
        val ext = url.substringBefore('?').substringBefore('#').substringAfterLast('/', "").substringAfterLast('.', "")
        return ext.takeIf { it.isNotEmpty() && it.length <= 5 && it.all(Char::isLetterOrDigit) }?.lowercase() ?: "png"
    }

    private fun download(url: String): ByteArray? = runCatching {
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body.bytes()
        }
    }.getOrNull()
}
