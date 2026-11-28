package com.bucket.data.crash

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CrashManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun parseMarkerHandlesJsonAndLegacyTimestamp() {
        val report = CrashManager.buildReport(
            kind = "crash",
            throwable = IllegalStateException("boom"),
            contextLabel = "Native (main)",
            appVersion = "2.0.0",
        )
        val dir = tmp.newFolder("files")
        CrashManager.reportRoadblock(dir, IllegalArgumentException("bad db"), "Migration", "2.0.0")
        val read = CrashManager.readPendingCrash(dir, "2.0.0")
        assertNotNull(read)
        assertEquals("roadblock", read?.kind)
        assertEquals("Migration", read?.context)
        assertTrue(read?.errorMessage == "bad db")

        val legacy = CrashManager.parseMarker("2026-11-27T10:00:00.000Z", "2.0.0")
        assertNotNull(legacy)
        assertEquals("crash", legacy?.kind)
        assertEquals("2026-11-27T10:00:00.000Z", legacy?.timestamp)

        CrashManager.clearPendingCrash(dir)
        assertNull(CrashManager.readPendingCrash(dir, "2.0.0"))
        assertTrue(CrashManager.formatCrashLog(report).contains("Bucket crash report"))
    }

    @Test
    fun crashBackupsSortAndPrune() {
        val root = tmp.newFolder("backups")
        val backups = CrashBackups(root)
        val dir = backups.backupDir.apply { mkdirs() }
        val f1 = File(dir, "CRASH-2026-11-25@10-00-00.buk").apply { writeBytes(ByteArray(10)); setLastModified(1000L) }
        val f2 = File(dir, "CRASH-2026-11-26@10-00-00.buk").apply { writeBytes(ByteArray(20)); setLastModified(2000L) }
        val f3 = File(dir, "CRASH-2026-11-27@10-00-00.buk").apply { writeBytes(ByteArray(30)); setLastModified(3000L) }

        val listed = backups.list()
        assertEquals(listOf(f3.name, f2.name, f1.name), listed.map { it.name })
        assertEquals(60L, CrashBackups.totalSize(listed))

        assertEquals(2, backups.prune(1))
        assertEquals(listOf(f3.name), backups.list().map { it.name })
    }

    @Test
    fun eventSummaryMatches1xFormats() {
        val summary = EventLogger.buildSummary(
            "message_streamed",
            mapOf(
                "charCount" to JsonPrimitive(42),
                "durationMs" to JsonPrimitive(150),
                "sessionMsgCount" to JsonPrimitive(4),
            ),
        )
        assertEquals("Streamed 42 chars in 150ms [session: 4 msgs]", summary)
    }
}
