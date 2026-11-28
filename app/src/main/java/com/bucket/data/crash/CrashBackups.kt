package com.bucket.data.crash

import com.bucket.data.transfer.TransferRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class CrashBackup(
    val name: String,
    val file: File,
    val size: Long,
    val time: Long,
)

class CrashBackups(private val filesDir: File) {
    val backupDir: File get() = File(filesDir, DIR_NAME)

    fun list(): List<CrashBackup> {
        val entries = backupDir.listFiles() ?: return emptyList()
        return entries
            .filter { it.isFile && it.name.endsWith(".buk") }
            .map { CrashBackup(it.name, it, it.length(), it.lastModified()) }
            .sortedWith(compareByDescending<CrashBackup> { it.time }.thenByDescending { it.name })
    }

    fun store(source: File, filename: String): File {
        backupDir.mkdirs()
        val dest = File(backupDir, filename)
        if (dest.exists()) dest.delete()
        if (!source.renameTo(dest)) {
            source.inputStream().use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            }
            source.delete()
        }
        return dest
    }

    fun delete(backup: CrashBackup) {
        runCatching { backup.file.delete() }
    }

    fun prune(keep: Int): Int {
        val stale = list().drop(keep.coerceAtLeast(0))
        stale.forEach { delete(it) }
        return stale.size
    }

    /**
     * Runs automatic crash backup if no backup newer than [report] already exists.
     * Returns the resulting backup count (so callers can warn at [WARN_COUNT]).
     */
    suspend fun autoBackupIfNeeded(
        transfer: TransferRepository,
        cacheDir: File,
        report: CrashReport,
        logger: EventLogger?,
    ): Int = withContext(Dispatchers.IO) {
        val crashedAt = CrashManager.parseIsoMs(report.timestamp)
        val latest = list().firstOrNull()
        val covered = latest != null && crashedAt != null && latest.time >= crashedAt
        if (!covered) {
            runCatching {
                val staging = File(cacheDir, "crash_staging").apply { deleteRecursively() }
                val out = CrashManager.buildCrashExport(transfer, staging, report, logger)
                store(out.file, out.suggestedName)
                staging.deleteRecursively()
            }
        }
        list().size
    }

    companion object {
        private const val DIR_NAME = "crash_backups"
        const val WARN_COUNT = 5

        fun totalSize(backups: List<CrashBackup>): Long = backups.sumOf { it.size }
    }
}
