package com.bucket.data.crash

import com.bucket.data.db.KvDao
import com.bucket.data.db.KvEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class ActivityEvent(
    val id: String,
    val type: String,
    val timestamp: Long,
    val stats: Map<String, JsonPrimitive>,
    val summary: String,
)

class EventLogger(
    private val filesDir: File,
    private val kv: KvDao,
    private val scope: CoroutineScope,
) {
    private val lock = Any()
    private val memoryEvents = ArrayDeque<ActivityEvent>(MAX_MEMORY_EVENTS + 4)
    private val pendingPersist = mutableListOf<ActivityEvent>()
    private var persistJob: Job? = null
    private var writeCount = 0
    private var initialTruncDone = false

    @Volatile
    var enabled: Boolean = false
        private set

    fun setEnabled(on: Boolean) {
        enabled = on
    }

    fun log(type: String, stats: Map<String, Any?> = emptyMap()) {
        if (!enabled) return
        val primitives = LinkedHashMap<String, JsonPrimitive>()
        for ((k, v) in stats) {
            if (v == null) continue
            primitives[k] = when (v) {
                is Boolean -> JsonPrimitive(v)
                is Number -> JsonPrimitive(v)
                is JsonPrimitive -> v
                else -> JsonPrimitive(v.toString())
            }
        }
        val event = ActivityEvent(
            id = System.currentTimeMillis().toString(36) + UUID.randomUUID().toString().take(6),
            type = type,
            timestamp = System.currentTimeMillis(),
            stats = primitives,
            summary = buildSummary(type, primitives),
        )
        val flushNow: Boolean
        synchronized(lock) {
            if (memoryEvents.size >= MAX_MEMORY_EVENTS) memoryEvents.removeFirst()
            memoryEvents.addLast(event)
            pendingPersist.add(event)
            flushNow = pendingPersist.size >= PERSIST_BATCH_SIZE
        }
        if (flushNow) {
            scope.launch { flush() }
        } else {
            schedulePersist()
        }
        if (isErrorType(type)) {
            appendToLogFile(event)
        }
    }

    private fun schedulePersist() {
        synchronized(lock) {
            if (persistJob?.isActive == true) return
            persistJob = scope.launch {
                delay(2000)
                flush()
            }
        }
    }

    suspend fun flush() {
        val batch: List<ActivityEvent>
        synchronized(lock) {
            persistJob?.cancel()
            persistJob = null
            if (pendingPersist.isEmpty()) return
            batch = pendingPersist.toList()
            pendingPersist.clear()
        }
        runCatching {
            val stored = kv.get(EVENTS_KEY)
            val existing = if (stored != null) {
                (runCatching { json.parseToJsonElement(stored) as? JsonObject }.getOrNull()?.get("events") as? JsonArray).orEmpty()
            } else {
                emptyList()
            }
            val merged = (existing + batch.map { it.toJson() }).takeLast(MAX_MEMORY_EVENTS)
            kv.put(KvEntity(EVENTS_KEY, JsonObject(mapOf("events" to JsonArray(merged))).toString()))
        }
        for (e in batch) {
            if (!isErrorType(e.type)) appendToLogFile(e)
        }
    }

    fun recent(limit: Int = MAX_MEMORY_EVENTS): List<ActivityEvent> = synchronized(lock) {
        memoryEvents.takeLast(limit).reversed()
    }

    suspend fun loadPersisted(): List<ActivityEvent> {
        val stored = kv.get(EVENTS_KEY) ?: return emptyList()
        return runCatching {
            val arr = (json.parseToJsonElement(stored) as? JsonObject)?.get("events") as? JsonArray ?: return emptyList()
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val type = (o["type"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.content ?: ""
                val ts = (o["timestamp"] as? JsonPrimitive)?.longOrNull ?: 0L
                val statsObj = o["stats"] as? JsonObject
                val stats = LinkedHashMap<String, JsonPrimitive>()
                statsObj?.forEach { (k, v) -> if (v is JsonPrimitive) stats[k] = v }
                ActivityEvent(id, type, ts, stats, buildSummary(type, stats))
            }
        }.getOrDefault(emptyList())
    }

    fun readLogFile(): String = runCatching {
        val file = File(filesDir, LOG_FILE_NAME)
        if (file.isFile) file.readText(Charsets.UTF_8) else ""
    }.getOrDefault("")

    suspend fun clear() {
        synchronized(lock) {
            memoryEvents.clear()
            pendingPersist.clear()
            persistJob?.cancel()
            persistJob = null
        }
        kv.put(KvEntity(EVENTS_KEY, """{"events":[]}"""))
    }

    private fun appendToLogFile(event: ActivityEvent) {
        val file = File(filesDir, LOG_FILE_NAME)
        if (!initialTruncDone) {
            initialTruncDone = true
            truncateLogFileIfNeeded(file)
        }
        runCatching {
            val line = event.toJson().toString() + "\n"
            FileOutputStream(file, true).use { it.write(line.toByteArray(Charsets.UTF_8)) }
        }
        writeCount++
        if (writeCount % TRUNC_CHECK_INTERVAL == 0) {
            truncateLogFileIfNeeded(file)
        }
    }

    private fun truncateLogFileIfNeeded(file: File) {
        runCatching {
            if (!file.isFile || file.length() <= MAX_LOG_FILE_SIZE) return
            val content = file.readText(Charsets.UTF_8)
            val keepChars = MAX_LOG_FILE_SIZE / 3
            val truncated = if (content.length > keepChars) content.takeLast(keepChars) else content
            val nl = truncated.indexOf('\n')
            val clean = if (nl >= 0) truncated.substring(nl + 1) else truncated
            file.writeText(clean, Charsets.UTF_8)
        }
    }

    private fun ActivityEvent.toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("type", type)
        put("timestamp", timestamp)
        put("stats", JsonObject(stats))
        put("summary", summary)
    }

    companion object {
        const val EVENTS_KEY = "activity_log"
        private const val LOG_FILE_NAME = "event_log.txt"
        private const val MAX_MEMORY_EVENTS = 50
        private const val PERSIST_BATCH_SIZE = 20
        private const val MAX_LOG_FILE_SIZE = 512 * 1024
        private const val TRUNC_CHECK_INTERVAL = 100
        private val json = Json { ignoreUnknownKeys = true }

        private fun isErrorType(type: String) =
            type == "runtime_error" || type == "runtime_warn" || type == "fatal_error"

        fun buildSummary(type: String, stats: Map<String, JsonPrimitive>): String {
            fun str(k: String) = stats[k]?.content ?: ""
            fun int(k: String) = stats[k]?.content?.toDoubleOrNull()?.toInt() ?: 0
            fun bool(k: String) = stats[k]?.content == "true"

            return when (type) {
                "character_saved" -> {
                    val fields = buildList {
                        if (int("nameLen") != 0) add("name(${int("nameLen")}c)")
                        if (int("descLen") != 0) add("desc(${int("descLen")}c)")
                        if (bool("hasPersonality")) add("personality")
                        if (bool("hasInitialMsg")) add("greeting")
                        if (bool("hasWritingStyle")) add("style")
                        if (bool("hasScenario")) add("scenario")
                        if (bool("hasExamples")) add("examples")
                        if (int("lorebookCount") != 0) add("${int("lorebookCount")} lorebooks")
                        if (int("iconSize") != 0) add("icon(${int("iconSize")} chars)")
                    }
                    "${if (bool("isNew")) "Created" else "Saved"} character [${fields.joinToString(", ")}]"
                }
                "character_deleted" -> "Deleted character [name(${int("nameLen")}c)]"
                "message_sent" -> buildString {
                    append("Sent message [${int("charCount")} chars, session has ${int("sessionMsgCount")} msgs")
                    if (bool("isGroupChat")) append(", group")
                    if (bool("isQC")) append(", QC persona")
                    append("]")
                }
                "message_streamed" -> {
                    val dur = stats["durationMs"]?.content?.toLongOrNull()?.let { "${it}ms" } ?: "?ms"
                    "Streamed ${int("charCount")} chars in $dur [session: ${int("sessionMsgCount")} msgs]"
                }
                "message_edited" -> "Edited message [${int("oldCharCount")}→${int("newCharCount")} chars]"
                "message_deleted" -> "Deleted message [${int("charCount")} chars]"
                "message_regenerated" -> "Regenerated last response [session: ${int("sessionMsgCount")} msgs]"
                "qc_created" -> buildString {
                    append("Created quick character [name(${int("nameLen")}c)")
                    if (int("descLen") != 0) append(", desc(${int("descLen")}c)")
                    if (bool("hasPersonality")) append(", personality")
                    append("]")
                }
                "qc_starred" -> "Starred quick character \"${int("nameLen")}c name\" → saved to character"
                "qc_unstarred" -> "Unstarred quick character [name(${int("nameLen")}c)]"
                "qc_deleted" -> "Deleted quick character [name(${int("nameLen")}c)]"
                "group_saved" -> {
                    val fields = buildList {
                        if (int("nameLen") != 0) add("name(${int("nameLen")}c)")
                        if (int("memberCount") != 0) add("${int("memberCount")} members")
                        if (int("descLen") != 0) add("desc(${int("descLen")}c)")
                    }
                    "${if (bool("isNew")) "Created" else "Saved"} group chat [${fields.joinToString(", ")}]"
                }
                "group_deleted" -> "Deleted group chat [name(${int("nameLen")}c), ${int("memberCount")} members]"
                "folder_saved" -> "${if (bool("isNew")) "Created" else "Renamed"} folder [name(${int("nameLen")}c)]"
                "folder_deleted" -> "Deleted folder [name(${int("nameLen")}c)]"
                "chat_converted_to_group" -> "Converted chat to group [${int("memberCount")} members]"
                "lorebook_imported" -> "Imported lorebook [${int("entryCount")} entries, name(${int("fileNameLen")}c)]"
                "lorebook_removed" -> "Removed lorebook [${int("entryCount")} entries, name(${int("fileNameLen")}c)]"
                "session_switched" -> "Switched session [${int("msgCount")} msgs]"
                "session_deleted" -> "Deleted session [${int("msgCount")} msgs]"
                "session_created" -> "Created new session${if (int("msgCount") != 0) " [${int("msgCount")} init msgs]" else ""}"
                "settings_changed" -> "Changed ${int("changedKeys")} settings"
                "theme_imported" -> "Imported theme${str("themeName").takeIf { it.isNotEmpty() }?.let { " \"$it\"" }.orEmpty()}"
                "theme_shared" -> "Shared theme via URL"
                "api_request" -> {
                    val pathLen = int("urlPathLen")
                    val path = if (pathLen > 0) "/${"x".repeat(minOf(pathLen, 20))}" else ""
                    "API ${str("method")} [${str("urlHost")}$path] → ${str("statusCode").ifEmpty { "???" }} (${str("durationMs")}ms)"
                }
                "prompt_config_saved" -> "Saved prompt config [${int("changedKeys")} fields]"
                "provider_added" -> "Added provider \"${str("providerName")}\" [url(${int("urlLen")}c)]"
                "provider_removed" -> "Removed provider \"${str("providerName")}\""
                "provider_switched" -> "Switched to provider \"${str("providerName")}\""
                "character_imported" -> "Imported character from ${str("source").ifEmpty { "file" }} [name(${int("nameLen")}c), desc(${int("descLen")}c)]"
                "runtime_warn" -> {
                    val wName = str("errorName").ifEmpty { "Warning" }
                    val msg = str("errorMsg").ifEmpty { str("fullMsg") }.take(120)
                    if (msg.isEmpty()) wName else "$wName: $msg"
                }
                "runtime_error" -> {
                    val eName = str("errorName").ifEmpty { "Error" }
                    val msg = str("errorMsg").ifEmpty { str("fullMsg") }.take(200)
                    val stack = if (str("errorStack").isNotEmpty()) " (+stack)" else ""
                    if (msg.isEmpty()) "$eName$stack" else "$eName: $msg$stack"
                }
                "fatal_error" -> {
                    val fName = str("errorName").ifEmpty { "Error" }
                    val msg = str("errorMsg").take(200)
                    val stack = if (str("errorStack").isNotEmpty()) " (+stack)" else ""
                    "FATAL $fName${if (msg.isNotEmpty()) ": $msg" else ""}$stack"
                }
                else -> "$type [${stats.entries.joinToString(", ") { "${it.key}=${it.value.content}" }}]"
            }
        }
    }
}
