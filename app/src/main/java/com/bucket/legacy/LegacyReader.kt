package com.bucket.legacy

import android.content.Context
import com.bucket.data.crypto.FieldCipher
import android.database.sqlite.SQLiteDatabase
import java.io.File

data class ReportLine(val label: String, val detail: String, val ok: Boolean? = null)

class LegacyReader(private val context: Context) {
    private val dbFile: File get() = File(context.filesDir, "bucket")

    fun report(): List<ReportLine> {
        val lines = mutableListOf<ReportLine>()
        lines += ReportLine("Package", context.packageName)

        val keychain = LegacyKeychain(context)
        if (!keychain.prefsFile.exists()) {
            lines += ReportLine("Keychain store", "missing: ${keychain.prefsFile.path}", false)
            if (context.packageName != "com.bucket") {
                lines += ReportLine(
                    "Note",
                    "Side-by-side build: legacy data and Keystore keys belong to com.bucket and " +
                        "are only visible to an in-place update.",
                )
            }
            return lines
        }
        val entries = keychain.entries()
        lines += ReportLine("Keychain store", "${entries.size} entries: ${entries.keys.joinToString()}", true)

        val service = LegacyKeychain.DB_SERVICE
        lines += ReportLine("Cipher", keychain.cipherName(service) ?: "none")
        lines += ReportLine("Keystore alias '$service'", "", keychain.hasKeystoreAlias(service))

        val key = try {
            val hex = keychain.readPassword(service) ?: error("no DB key stored")
            FieldCipher.parseDbKey(hex).also {
                lines += ReportLine("DB key unwrap", "32 bytes", true)
            }
        } catch (e: Exception) {
            lines += ReportLine("DB key unwrap", e.toString(), false)
            null
        }

        if (!dbFile.exists()) {
            lines += ReportLine("Database", "missing: ${dbFile.path}", false)
            return lines
        }
        try {
            SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val version = db.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
                lines += ReportLine("Database", "user_version $version", version == 19)
                for (table in listOf("characters", "chat_sessions", "chat_messages", "lorebooks", "memories")) {
                    val n = runCatching {
                        db.rawQuery("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); it.getLong(0) }
                    }.getOrNull()
                    lines += ReportLine("  $table", n?.toString() ?: "missing")
                }
                if (key != null) sampleDecrypt(db, key, lines)
            }
        } catch (e: Exception) {
            lines += ReportLine("Database open", e.toString(), false)
        }
        return lines
    }

    private fun sampleDecrypt(db: SQLiteDatabase, key: ByteArray, lines: MutableList<ReportLine>) {
        var okCount = 0
        var failCount = 0
        fun tryDecrypt(label: String, stored: String) {
            try {
                val plain = FieldCipher.decryptField(key, stored)
                okCount++
                lines += ReportLine(label, plain.take(80).replace('\n', ' '), true)
            } catch (e: Exception) {
                failCount++
                lines += ReportLine(label, e.toString(), false)
            }
        }
        db.rawQuery("SELECT name, description FROM characters LIMIT 5", null).use { c ->
            while (c.moveToNext()) tryDecrypt("char ${c.getString(0)}", c.getString(1) ?: "")
        }
        db.rawQuery(
            "SELECT role, content FROM chat_messages ORDER BY timestamp DESC LIMIT 5",
            null,
        ).use { c ->
            while (c.moveToNext()) tryDecrypt("msg ${c.getString(0)}", c.getString(1) ?: "")
        }
        lines += ReportLine("Decrypt samples", "$okCount ok, $failCount failed", failCount == 0 && okCount > 0)
    }
}
