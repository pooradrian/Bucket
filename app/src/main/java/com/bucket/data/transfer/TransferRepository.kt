package com.bucket.data.transfer

import androidx.room.withTransaction
import com.bucket.data.crypto.FieldCrypto
import com.bucket.data.db.BucketDatabase
import com.bucket.data.db.CharacterEntity
import com.bucket.data.db.ChatMessageEntity
import com.bucket.data.db.ChatSessionEntity
import com.bucket.data.db.LorebookEntity
import com.bucket.data.db.LorebookEntryEntity
import com.bucket.data.db.WorldBookEntity
import com.bucket.data.db.WorldEntryEntity
import com.bucket.data.worldinfo.WorldBook
import com.bucket.data.worldinfo.WorldInfoJson
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient

/**
 * 1.x archives hold decrypted values and are re-encrypted on import; ids are preserved so speaker references,
 * group memberships and memories keep pointing at the right rows after a re-import.
 */
@OptIn(ExperimentalEncodingApi::class)
class TransferRepository(
    private val db: BucketDatabase,
    private val crypto: FieldCrypto,
    private val filesDir: File,
) {
    private val dao = db.transferDao()
    private val attachments = AttachmentStore(filesDir, crypto)
    private val http = OkHttpClient()

    internal fun d(value: String): String = runCatching { crypto.decrypt(value) }.getOrElse { "" }
    internal fun e(value: String): String = crypto.encrypt(value)
    private fun iconDir(): File = File(filesDir, "icons").apply { mkdirs() }

    suspend fun exportCandidates(): ExportCandidates = withContext(Dispatchers.IO) {
        val chars = dao.characters()
        val members = dao.groupMembers().groupBy { it.groupChatId }
        ExportCandidates(
            characters = chars.map {
                ExportCharacter(it.id, it.name, parseCustomFields(d(it.customFields)).isNotEmpty())
            },
            groups = dao.groups().map { g -> ExportGroup(g.id, g.name, members[g.id].orEmpty().map { it.characterId }) },
            folders = dao.folders().map { f -> ExportFolder(f.id, f.name, chars.filter { it.folderId == f.id }.map { it.id }) },
        )
    }

    suspend fun detect(bytes: ByteArray, fileName: String): TransferFormat = CharacterImport.detect(bytes, fileName)

    suspend fun importCard(bytes: ByteArray, fileName: String): CardSummary = withContext(Dispatchers.IO) {
        val format = CharacterImport.detect(bytes, fileName)
        require(format == TransferFormat.CCV1 || format == TransferFormat.CCV2) { "Not a character card" }
        val card = CharacterImport.read(bytes, format)
        val character = card.character.characterBook?.let { book ->
            val base = book.name.trim().ifEmpty { card.character.name.ifBlank { "World Info" } }
            val names = dao.worldBooks().mapTo(HashSet()) { it.name }
            var unique = base
            var i = 2
            while (unique in names) unique = "$base (${i++})"
            val bookId = newId()
            saveWorldBook(book.copy(id = bookId, name = unique))
            card.character.copy(worldBookIds = (card.character.worldBookIds + bookId).distinct())
        } ?: card.character
        val icon = card.png?.let { saveIcon("${character.id}.png", it) }.orEmpty()
        saveCharacter(character, icon)
        CardSummary(character.name, format)
    }

    suspend fun importLorebook(bytes: ByteArray, fileName: String): LorebookSummary = withContext(Dispatchers.IO) {
        val entries = parseLorebook(String(bytes, Charsets.UTF_8))
        require(entries.isNotEmpty()) { "No entries found in this file (one fact per line)." }
        val display = lorebookDisplayName(fileName.substringAfterLast('/'))
        saveLorebook(newId(), display, entries)
        LorebookSummary(display, entries.size)
    }

    suspend fun importPerchance(bytes: ByteArray, downloadIcons: Boolean, downloadLorebooks: Boolean): PerchanceSummary =
        withContext(Dispatchers.IO) { PerchanceImporter(this@TransferRepository, db, http).import(bytes, downloadIcons, downloadLorebooks) }

    suspend fun importBuk(bytes: ByteArray): BukSummary =
        withContext(Dispatchers.IO) { BukImporter(this@TransferRepository, db, attachments).import(bytes) }

    suspend fun exportBuk(options: BukExportOptions, dir: File): ExportOutput = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val name = "${SimpleDateFormat("yyyy-MM-dd'@'HH-mm-ss", Locale.ROOT).format(Date())}.buk"
        val file = File(dir, name)
        BucketZip.Writer(file).use { zip -> BukExporter(this@TransferRepository, db, crypto, attachments).write(zip, options) }
        ExportOutput(file, "application/octet-stream", name)
    }

    suspend fun exportCCv1(characterIds: List<String>, dir: File): ExportOutput = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val chars = dao.characters().filter { it.id in characterIds }.map(::fullCharacter)
        val entries = chars.map { c ->
            val json = pretty(CharacterCardSchema.serializeV1(c.card()))
            "${c.name.ifEmpty { "character" }}.json" to json.toByteArray(Charsets.UTF_8)
        }
        writeCardOutputs(entries, dir, singleFallbackName = "characters.json")
    }

    suspend fun exportCCv2(characterIds: List<String>, dir: File): ExportOutput = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val chars = dao.characters().filter { it.id in characterIds }.map(::fullCharacter)
        val entries = chars.map { c ->
            val card = c.card()
            val json = pretty(CharacterCardSchema.serializeV2(card))
            val base = c.name.ifEmpty { "character" }
            val png = readIcon(c.icon)?.let { bytes ->
                runCatching { PngMeta.writeCharaMetadata(bytes, json, pretty(CharacterCardSchema.serializeV3(card))) }.getOrNull()
            }
            if (png != null) "$base.png" to png else "$base.json" to json.toByteArray(Charsets.UTF_8)
        }
        writeCardOutputs(entries, dir, singleFallbackName = null)
    }

    private fun writeCardOutputs(entries: List<Pair<String, ByteArray>>, dir: File, singleFallbackName: String?): ExportOutput {
        if (entries.size == 1) {
            val (entryName, bytes) = entries[0]
            val file = File(dir, entryName)
            file.writeBytes(bytes)
            val mime = if (entryName.endsWith(".png")) "image/png" else "application/json"
            return ExportOutput(file, mime, singleFallbackName ?: entryName)
        }
        val file = File(dir, "characters.zip")
        BucketZip.Writer(file).use { zip -> entries.forEach { (n, bytes) -> zip.add(n, bytes) } }
        return ExportOutput(file, "application/zip", "characters.zip")
    }

    internal fun fullCharacter(entity: CharacterEntity) = FullCharacter(
        id = entity.id,
        name = entity.name,
        description = d(entity.description),
        initialMessage = d(entity.initialMessage),
        personality = d(entity.personality),
        scenario = d(entity.scenario),
        exampleMessages = d(entity.exampleMessages),
        icon = entity.icon,
        lorebookIds = entity.lorebookId.split(',').filter { it.isNotEmpty() },
        worldBookIds = com.bucket.data.worldinfo.csvIds(entity.worldBookIds),
        customFields = parseCustomFields(d(entity.customFields)),
        personaId = entity.personaId,
        folderId = entity.folderId,
    )

    internal suspend fun insertSession(session: ChatSessionEntity, messages: List<ChatMessageEntity>) {
        db.withTransaction {
            dao.insertSession(session)
            for (m in messages) {
                dao.insertMessage(
                    m.copy(
                        content = e(m.content),
                        variants = encryptVariants(m.variants),
                        requestInfo = if (m.requestInfo.isNotEmpty()) e(m.requestInfo) else "",
                        attachments = if (m.attachments.isNotEmpty()) e(m.attachments) else "",
                    ),
                )
            }
        }
    }

    private fun encryptVariants(raw: String): String {
        if (raw.isEmpty()) return ""
        val arr = runCatching { parseJson(raw) as? JsonArray }.getOrNull() ?: return ""
        return JsonArray(arr.map { el ->
            val o = el as? JsonObject ?: return@map el
            val content = o.str("content") ?: return@map el
            JsonObject(o + ("content" to JsonPrimitive(e(content))))
        }).toString()
    }

    internal suspend fun saveCharacter(card: ImportedCharacter, icon: String, folderId: String = "") {
        dao.upsertCharacter(
            CharacterEntity(
                id = card.id,
                name = card.name,
                description = e(card.description),
                initialMessage = e(card.initialMessage),
                writingStyle = e(card.writingStyle()),
                personality = e(card.personality),
                scenario = e(card.scenario),
                exampleMessages = e(card.exampleMessages),
                icon = icon,
                lorebookId = card.lorebookIds.joinToString(","),
                customFields = e(JsonArray(card.customFields).toString()),
                personaId = card.personaId,
                folderId = folderId,
                worldBookIds = com.bucket.data.worldinfo.idsCsv(card.worldBookIds),
            ),
        )
    }

    internal suspend fun saveLorebook(id: String, fileName: String, entries: List<String>) = db.withTransaction {
        dao.upsertLorebook(LorebookEntity(id, fileName))
        dao.deleteLorebookEntries(id)
        dao.insertLorebookEntries(entries.mapIndexed { i, text -> LorebookEntryEntity(lorebookId = id, entryIndex = i, text = e(text)) })
    }

    internal suspend fun saveWorldBook(book: WorldBook) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            dao.upsertWorldBook(WorldBookEntity(book.id, book.name.trim().ifEmpty { "World Info" }, now, now))
            dao.deleteWorldEntries(book.id)
            if (book.entries.isNotEmpty()) {
                dao.insertWorldEntries(
                    book.entries.mapIndexed { i, entry ->
                        WorldEntryEntity(worldBookId = book.id, entryIndex = i, data = e(WorldInfoJson.entryToJson(entry).toString()))
                    },
                )
            }
        }
    }

    internal fun saveIcon(fileName: String, bytes: ByteArray): String? = runCatching {
        val file = File(iconDir(), fileName)
        file.writeBytes(bytes)
        "file://" + file.absolutePath
    }.getOrNull()

    internal fun readIcon(uri: String): ByteArray? = runCatching {
        when {
            uri.startsWith("data:") -> Base64.decode(uri.substringAfter(',').filterNot { it.isWhitespace() })
            uri.startsWith("file://") -> File(uri.removePrefix("file://")).readBytes()
            else -> File(uri).readBytes()
        }
    }.getOrNull()

    internal fun iconExt(uri: String): String {
        val clean = uri.substringBefore('?').substringBefore('#')
        val ext = Regex("\\.([A-Za-z0-9]{1,5})$").find(clean)?.groupValues?.get(1)
        return ext?.lowercase() ?: "png"
    }

    companion object {
        internal const val TAG = "BucketTransfer"

        /** `.buk` embedding-runtime packages carry `Bucket/runtime.json`; they are not backups. */
        fun isRuntimePackage(bytes: ByteArray): Boolean = runCatching {
            val manifest = BucketZip.read(bytes)["Bucket/runtime.json"] ?: return@runCatching false
            (parseJson(manifest.toString(Charsets.UTF_8)) as? JsonObject)?.str("type") == "embedding-runtime"
        }.getOrDefault(false)

        fun parseCustomFields(json: String): List<JsonElement> {
            if (json.isBlank()) return emptyList()
            return runCatching { (parseJson(json) as? JsonArray)?.toList() }.getOrNull().orEmpty()
        }

        fun parseLorebook(raw: String): List<String> = raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }

        fun lorebookDisplayName(fileName: String): String {
            val stripped = if (fileName.lowercase().endsWith(".txt")) fileName.dropLast(4) else fileName
            return stripped.trim().ifEmpty { fileName }
        }

        fun lorebookExportName(fileName: String): String =
            if (fileName.lowercase().endsWith(".txt")) fileName else "$fileName.txt"

        /** `{...current, ...imported}`; defaults are applied by the parsers, and keys 2.x doesn't know survive. */
        fun mergeSettings(current: JsonObject, imported: JsonObject): JsonObject = JsonObject(LinkedHashMap(current).apply { putAll(imported) })

        /** Same merge minus apiUrl/apiKey: a backup never carries provider credentials. */
        fun mergePrompt(current: JsonObject, imported: JsonObject): JsonObject = JsonObject(
            LinkedHashMap(current).apply {
                putAll(imported)
                remove("apiUrl")
                remove("apiKey")
            },
        )
    }
}
