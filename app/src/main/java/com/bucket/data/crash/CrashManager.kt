package com.bucket.data.crash

import android.content.Context
import android.os.Build
import com.bucket.data.transfer.BukExportOptions
import com.bucket.data.transfer.ExportOutput
import com.bucket.data.transfer.TransferRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class CrashLogEvent(val type: String, val timestamp: Long, val summary: String)

data class CrashReport(
    val timestamp: String,
    val kind: String,
    val context: String,
    val errorName: String,
    val errorMessage: String,
    val errorStack: String,
    val appVersion: String,
    val platform: String,
    val events: List<CrashLogEvent> = emptyList(),
)

object CrashManager {
    private const val DIR = "crash_recovery"
    private const val MARKER_FILE = "crash_marker.txt"
    private const val NATIVE_MARKER_FILE = "native_crash_marker.txt"
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var installed = false

    fun install(context: Context, eventLogger: () -> EventLogger?) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val logger = runCatching { eventLogger() }.getOrNull()
                val report = buildReport(
                    kind = "crash",
                    throwable = throwable,
                    contextLabel = "Native (${thread.name})",
                    appVersion = appVersion(appContext),
                    events = logger?.recent(30).orEmpty(),
                )
                writeMarker(appContext.filesDir, NATIVE_MARKER_FILE, report)
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun appVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    }.getOrDefault("")

    fun buildReport(
        kind: String,
        throwable: Throwable,
        contextLabel: String = "",
        appVersion: String = "",
        events: List<ActivityEvent> = emptyList(),
    ): CrashReport = CrashReport(
        timestamp = isoNow(),
        kind = kind,
        context = contextLabel,
        errorName = throwable.javaClass.name,
        errorMessage = throwable.message ?: "",
        errorStack = throwable.stackTraceToString(),
        appVersion = appVersion,
        platform = "android ${Build.VERSION.SDK_INT}",
        events = events.map { CrashLogEvent(it.type, it.timestamp, it.summary) }.reversed(),
    )

    fun reportRoadblock(
        filesDir: File,
        throwable: Throwable,
        contextLabel: String = "Startup",
        appVersion: String = "",
        events: List<ActivityEvent> = emptyList(),
    ): CrashReport {
        val report = buildReport("roadblock", throwable, contextLabel, appVersion, events)
        writeMarker(filesDir, MARKER_FILE, report)
        return report
    }

    fun readPendingCrash(filesDir: File, appVersion: String = ""): CrashReport? {
        val dir = File(filesDir, DIR)
        for (name in listOf(MARKER_FILE, NATIVE_MARKER_FILE)) {
            val file = File(dir, name)
            if (!file.isFile) continue
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            parseMarker(raw, appVersion)?.let { return it }
        }
        return null
    }

    fun clearPendingCrash(filesDir: File) {
        val dir = File(filesDir, DIR)
        File(dir, MARKER_FILE).delete()
        File(dir, NATIVE_MARKER_FILE).delete()
    }

    fun formatCrashLog(report: CrashReport, eventLog: String = ""): String {
        val header = listOf(
            "Bucket crash report",
            "Time: ${report.timestamp}",
            "App: v${report.appVersion} (${report.platform})",
            "Kind: ${report.kind}${if (report.context.isNotEmpty()) " - ${report.context}" else ""}",
            "Error: ${report.errorName}: ${report.errorMessage}",
        ).joinToString("\n")
        val parts = mutableListOf(header)
        if (report.errorStack.isNotBlank()) {
            parts += "Stack:\n${report.errorStack.trim()}"
        }
        if (report.events.isNotEmpty()) {
            parts += "Recent activity:\n" + report.events.joinToString("\n") { e ->
                "${isoAt(e.timestamp)} ${e.type}: ${e.summary}"
            }
        }
        val tail = eventLog.lineSequence().filter { it.isNotEmpty() }.toList().takeLast(200).joinToString("\n")
        if (tail.isNotEmpty()) {
            parts += "Event log tail:\n$tail"
        }
        return parts.joinToString("\n\n")
    }

    fun getCrashLogText(report: CrashReport, logger: EventLogger?): String {
        val log = if (logger?.enabled == true) logger.readLogFile() else ""
        return formatCrashLog(report, log)
    }

    fun crashBackupFilename(now: Date = Date()): String =
        SimpleDateFormat("'CRASH-'yyyy-MM-dd'@'HH-mm-ss'.buk'", Locale.ROOT).format(now)

    suspend fun buildCrashExport(
        transfer: TransferRepository,
        dir: File,
        report: CrashReport?,
        logger: EventLogger?,
    ): ExportOutput {
        val candidates = transfer.exportCandidates()
        val extra = if (report != null) {
            mapOf("Bucket/crash_log.txt" to getCrashLogText(report, logger).toByteArray(Charsets.UTF_8))
        } else {
            emptyMap()
        }
        val out = transfer.exportBuk(
            BukExportOptions(
                characterIds = candidates.characters.map { it.id },
                groupIds = candidates.groups.map { it.id },
                folderIds = candidates.folders.map { it.id },
                includeSettings = true,
                includeLorebooks = true,
                includeChats = true,
                extraFiles = extra,
            ),
            dir,
        )
        val renamed = File(out.file.parentFile, crashBackupFilename())
        if (renamed.exists()) renamed.delete()
        val finalFile = if (out.file.renameTo(renamed)) renamed else out.file
        return ExportOutput(finalFile, out.mime, finalFile.name)
    }

    internal fun parseMarker(raw: String, appVersion: String = ""): CrashReport? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val parsed = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        if (parsed != null) {
            fun str(k: String) = (parsed[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val ts = str("timestamp")
            val name = str("errorName")
            val msg = str("errorMessage")
            if (ts != null && name != null && msg != null) {
                val events = (parsed["events"] as? JsonArray).orEmpty().mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val type = (o["type"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                    val eTs = (o["timestamp"] as? JsonPrimitive)?.longOrNull ?: 0L
                    val summary = (o["summary"] as? JsonPrimitive)?.content ?: ""
                    CrashLogEvent(type, eTs, summary)
                }
                return CrashReport(
                    timestamp = ts,
                    kind = str("kind") ?: "crash",
                    context = str("context") ?: "",
                    errorName = name,
                    errorMessage = msg,
                    errorStack = str("errorStack") ?: "",
                    appVersion = str("appVersion") ?: appVersion,
                    platform = str("platform") ?: "android ${Build.VERSION.SDK_INT}",
                    events = events,
                )
            }
        }
        val ts = parseIsoMs(text)?.let { text } ?: isoNow()
        return CrashReport(
            timestamp = ts,
            kind = "crash",
            context = "Previous session",
            errorName = "Crash",
            errorMessage = "Bucket closed unexpectedly during the previous session.",
            errorStack = "",
            appVersion = appVersion,
            platform = "android ${Build.VERSION.SDK_INT}",
        )
    }

    internal fun parseIsoMs(raw: String): Long? {
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        )
        for (pattern in formats) {
            val sdf = SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            runCatching { sdf.parse(raw)?.time }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun writeMarker(filesDir: File, fileName: String, report: CrashReport) {
        val dir = File(filesDir, DIR).apply { mkdirs() }
        val payload = buildJsonObject {
            put("timestamp", report.timestamp)
            put("kind", report.kind)
            put("context", report.context)
            put("errorName", report.errorName)
            put("errorMessage", report.errorMessage)
            put("errorStack", report.errorStack)
            put("appVersion", report.appVersion)
            put("platform", report.platform)
            put("events", buildJsonArray {
                for (e in report.events) {
                    add(buildJsonObject {
                        put("type", e.type)
                        put("timestamp", e.timestamp)
                        put("summary", e.summary)
                    })
                }
            })
        }.toString()
        FileOutputStream(File(dir, fileName)).use { it.write(payload.toByteArray(Charsets.UTF_8)) }
    }

    private fun isoNow(): String = isoAt(System.currentTimeMillis())

    private fun isoAt(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(ms))
}
