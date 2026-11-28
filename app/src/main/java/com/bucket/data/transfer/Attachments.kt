package com.bucket.data.transfer

import com.bucket.chat.ChatTurn
import com.bucket.data.chat.ChatMessage
import com.bucket.data.crypto.FieldCrypto
import java.io.File
import java.security.SecureRandom
import java.util.Locale
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** `files/attachments/<id>` = hex GCM of the base64 payload, stored as text (1.x format). */
data class Attachment(
    val id: String,
    val kind: String,
    val name: String,
    val mime: String,
    val size: Long,
    val durationMs: Long? = null,
)

data class ExpandedMessages(val api: JsonArray, val display: JsonArray)

data class DigestedMessages(val messages: List<ChatMessage>, val media: List<Attachment>)

@OptIn(ExperimentalEncodingApi::class)
class AttachmentStore(filesDir: File, private val crypto: FieldCrypto) {
    private val dir = File(filesDir, "attachments")
    private val random = SecureRandom()
    private val kinds = setOf("image", "audio", "file")

    fun encode(list: List<Attachment>): String {
        if (list.isEmpty()) return ""
        return buildJsonArray {
            for (a in list) add(
                buildJsonObject {
                    put("id", a.id)
                    put("kind", a.kind)
                    put("name", a.name)
                    put("mime", a.mime)
                    put("size", a.size)
                    a.durationMs?.let { put("durationMs", it) }
                },
            )
        }.toString()
    }

    fun decode(raw: String): List<Attachment> {
        if (raw.isEmpty()) return emptyList()
        return runCatching { decode(parseJson(raw) as? JsonArray) }.getOrDefault(emptyList())
    }

    fun decode(array: JsonArray?): List<Attachment> = array.orEmpty().mapNotNull { el ->
        val o = el as? JsonObject ?: return@mapNotNull null
        Attachment(
            id = o.str("id")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null,
            kind = o.str("kind")?.takeIf { it in kinds } ?: return@mapNotNull null,
            name = o.str("name") ?: return@mapNotNull null,
            mime = o.str("mime").orEmpty(),
            size = o.long("size") ?: 0,
            durationMs = o.long("durationMs"),
        )
    }

    fun save(kind: String, name: String, mime: String, base64: String, durationMs: Long?): Attachment {
        val padding = when {
            base64.endsWith("==") -> 2
            base64.endsWith("=") -> 1
            else -> 0
        }
        val size = (base64.length.toLong() * 3 / 4 - padding).coerceAtLeast(0)
        require(size <= MAX_BYTES) {
            "$name is ${formatBytes(size)}; the limit is ${formatBytes(MAX_BYTES)}."
        }
        val id = ByteArray(12).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        dir.mkdirs()
        File(dir, id).writeText(crypto.encrypt(base64))
        return Attachment(id, kind, name, mime, size, durationMs)
    }

    fun loadBase64(id: String): String? = runCatching {
        crypto.decrypt(File(dir, id).readText())
    }.getOrNull()

    fun loadBytes(id: String): ByteArray? = loadBase64(id)?.let { runCatching { Base64.decode(it) }.getOrNull() }

    fun delete(list: List<Attachment>) {
        for (a in list) File(dir, a.id).delete()
    }

    fun label(list: List<Attachment>): String {
        val images = list.count { it.kind == "image" }
        val audio = list.count { it.kind == "audio" }
        val files = list.count { it.kind == "file" }
        val parts = buildList {
            if (images > 0) add("$images image${if (images > 1) "s" else ""}")
            if (audio > 0) add(if (audio > 1) "$audio voice notes" else "a voice note")
            if (files > 0) add("$files file${if (files > 1) "s" else ""}")
        }
        return "[Sent ${parts.joinToString(", ")}]"
    }

    fun buildContentParts(text: String, list: List<Attachment>, redact: Boolean): JsonArray {
        val parts = mutableListOf<JsonObject>()
        val notes = mutableListOf<String>()
        for (att in list) {
            val data = if (redact) "" else loadBase64(att.id)
            if (!redact && data == null) {
                notes += "[Attachment unavailable: ${att.name}]"
                continue
            }
            when {
                att.kind == "image" -> parts += buildJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") {
                        put(
                            "url",
                            if (redact) "[image ${att.name}, ${formatBytes(att.size)}]"
                            else "data:${att.mime.ifEmpty { "image/jpeg" }};base64,$data",
                        )
                    }
                }
                att.kind == "audio" -> parts += buildJsonObject {
                    put("type", "input_audio")
                    putJsonObject("input_audio") {
                        put("data", if (redact) "[audio ${att.name}, ${formatBytes(att.size)}]" else data.orEmpty())
                        put("format", audioFormat(att))
                    }
                }
                isTextLike(att) -> {
                    val bodyText = if (redact) {
                        "[File: ${att.name}, ${formatBytes(att.size)}]"
                    } else {
                        val decoded = runCatching { Base64.decode(data.orEmpty()).toString(Charsets.UTF_8) }.getOrDefault("")
                        val clipped = if (decoded.length > MAX_INLINE_TEXT_CHARS) {
                            decoded.take(MAX_INLINE_TEXT_CHARS) + "\n[truncated]"
                        } else {
                            decoded
                        }
                        "[File: ${att.name}]\n$clipped\n[End of file]"
                    }
                    parts += buildJsonObject {
                        put("type", "text")
                        put("text", bodyText)
                    }
                }
                else -> parts += buildJsonObject {
                    put("type", "file")
                    putJsonObject("file") {
                        put("filename", att.name)
                        put(
                            "file_data",
                            if (redact) "[file ${att.name}, ${formatBytes(att.size)}]"
                            else "data:${att.mime.ifEmpty { "application/octet-stream" }};base64,$data",
                        )
                    }
                }
            }
        }
        val textBlock = listOfNotNull(text.takeIf { it.isNotEmpty() }, *notes.toTypedArray()).joinToString("\n")
        return buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", textBlock) })
            parts.forEach(::add)
        }
    }

    fun expandMessages(turns: List<ChatTurn>): ExpandedMessages {
        val carrying = turns.mapIndexedNotNull { i, t -> if (t.attachments.isNotEmpty()) i else null }
        val live = carrying.takeLast(MAX_ATTACHED_MESSAGES).toSet()
        val api = buildJsonArray {
            turns.forEachIndexed { i, t ->
                if (t.attachments.isEmpty()) {
                    add(buildJsonObject { put("role", t.role); put("content", t.content) })
                } else if (i in live) {
                    add(buildJsonObject { put("role", t.role); put("content", buildContentParts(t.content, t.attachments, redact = false)) })
                } else {
                    val note = "${t.content}\n[Earlier attachments omitted: ${t.attachments.joinToString(", ") { it.name }}]"
                    add(buildJsonObject { put("role", t.role); put("content", note) })
                }
            }
        }
        val display = buildJsonArray {
            turns.forEachIndexed { i, t ->
                if (t.attachments.isEmpty()) {
                    add(buildJsonObject { put("role", t.role); put("content", t.content) })
                } else if (i in live) {
                    add(buildJsonObject { put("role", t.role); put("content", buildContentParts(t.content, t.attachments, redact = true)) })
                } else {
                    val note = "${t.content}\n[Earlier attachments omitted: ${t.attachments.joinToString(", ") { it.name }}]"
                    add(buildJsonObject { put("role", t.role); put("content", note) })
                }
            }
        }
        return ExpandedMessages(api, display)
    }

    fun digestMessages(messages: List<ChatMessage>): DigestedMessages {
        val media = mutableListOf<Attachment>()
        val out = messages.toMutableList()
        for (i in messages.indices.reversed()) {
            val msg = messages[i]
            if (msg.attachments.isEmpty()) continue
            val lines = mutableListOf<String>()
            for (att in msg.attachments) {
                if (isTextLike(att)) {
                    val text = loadBytes(att.id)?.toString(Charsets.UTF_8)
                    if (text == null) {
                        lines += "[Attached file ${att.name} - unavailable]"
                    } else {
                        val cut = if (text.length > DIGEST_FILE_CHARS) "${text.take(DIGEST_FILE_CHARS)}\n[truncated]" else text
                        lines += "[Attached file ${att.name}]\n$cut"
                    }
                    continue
                }
                val kindLabel = when (att.kind) {
                    "image" -> "image"
                    "audio" -> "voice note"
                    else -> "file"
                }
                val shown = media.size < DIGEST_MAX_MEDIA
                if (shown) media += att
                lines += "[Attached $kindLabel: ${att.name}${if (shown) "" else " (not shown)"}]"
            }
            val base = if (msg.content == label(msg.attachments)) "" else msg.content
            out[i] = msg.copy(
                content = listOfNotNull(base.takeIf { it.isNotEmpty() }, *lines.toTypedArray()).joinToString("\n"),
                attachments = emptyList(),
            )
        }
        return DigestedMessages(out, media.reversed())
    }

    companion object {
        const val MAX_BYTES = 15L * 1024 * 1024
        const val MAX_ATTACHED_MESSAGES = 4
        const val DIGEST_MAX_MEDIA = 4
        private const val DIGEST_FILE_CHARS = 3000
        private const val MAX_INLINE_TEXT_CHARS = 200_000

        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "markdown", "json", "jsonl", "csv", "tsv", "xml", "html", "htm",
            "yaml", "yml", "toml", "ini", "log", "js", "ts", "tsx", "jsx", "py", "java",
            "kt", "c", "h", "cpp", "hpp", "cs", "go", "rs", "rb", "php", "sh", "sql", "css", "srt",
        )

        private fun extOf(name: String): String = name.substringAfterLast('.', "").lowercase()

        fun kindForMime(mime: String, name: String = ""): String {
            val m = mime.lowercase()
            if (m.startsWith("image/")) return "image"
            if (m.startsWith("audio/")) return "audio"
            return when (extOf(name)) {
                "png", "jpg", "jpeg", "gif", "webp" -> "image"
                "wav", "mp3", "m4a", "ogg", "flac", "aac", "opus" -> "audio"
                else -> "file"
            }
        }

        fun isTextLike(att: Attachment): Boolean {
            val m = att.mime.lowercase()
            return m.startsWith("text/") || m == "application/json" || m == "application/xml" ||
                m.endsWith("+json") || m.endsWith("+xml") || extOf(att.name) in TEXT_EXTENSIONS
        }

        fun audioFormat(att: Attachment): String {
            val ext = extOf(att.name)
            if (ext.isNotEmpty()) return if (ext == "mpeg") "mp3" else ext
            val m = att.mime.lowercase()
            if ("mpeg" in m || "mp3" in m) return "mp3"
            if ("wav" in m) return "wav"
            return m.substringAfter('/', "wav").ifEmpty { "wav" }
        }

        fun formatBytes(n: Long): String = when {
            n < 1024 -> "$n B"
            n < 1024 * 1024 -> "${n / 1024} KB"
            else -> String.format(Locale.ROOT, "%.1f MB", n / 1024.0 / 1024.0)
        }

        fun formatDuration(ms: Long): String {
            val total = (ms / 1000.0).let { kotlin.math.round(it).toLong().coerceAtLeast(0L) }
            val m = total / 60
            val s = total % 60
            return "$m:${s.toString().padStart(2, '0')}"
        }

        suspend fun <T> runWithMedia(media: List<Attachment>, run: suspend (List<Attachment>) -> T): T {
            if (media.isEmpty()) return run(emptyList())
            return try {
                run(media)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                run(emptyList())
            }
        }
    }
}
