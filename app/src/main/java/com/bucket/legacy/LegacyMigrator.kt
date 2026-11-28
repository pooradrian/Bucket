package com.bucket.legacy

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import com.bucket.data.crypto.DbKeyStore
import com.bucket.data.crypto.FieldCipher
import com.bucket.data.db.BucketDatabase
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File

sealed interface MigrationOutcome {
    data object Fresh : MigrationOutcome
    data object AlreadyDone : MigrationOutcome
    data class Migrated(val report: MigrationReport) : MigrationOutcome
    data class Failed(val message: String) : MigrationOutcome
}

data class MigrationReport(
    val legacyVersion: Int,
    val copied: Map<String, Int>,
    val skippedOrphans: Map<String, Int>,
    val iconsRescued: Int,
    val iconsCleared: Int,
    val droppedPlaintextLorebooks: Boolean,
    val millis: Long,
)

/**
 * One Room transaction with a marker row: a crash mid-copy leaves nothing and the next launch retries.
 * 1.x files stay in place; the only write to them deletes the plaintext `kv_store['lorebooks']` leak.
 */
class LegacyMigrator(
    private val context: Context,
    private val db: BucketDatabase,
    private val keyStore: DbKeyStore,
) {
    private val legacyDb = File(context.filesDir, "bucket")
    private val iconsDir = File(context.filesDir, "icons")

    fun run(): MigrationOutcome {
        val room = db.openHelper.writableDatabase
        if (hasMarker(room)) return MigrationOutcome.AlreadyDone

        if (!legacyDb.exists()) {
            if (!keyStore.exists()) keyStore.createNew()
            writeMarker(room, buildJsonObject { put("fresh", true) }.toString())
            return MigrationOutcome.Fresh
        }

        val key = try {
            val hex = LegacyKeychain(context).readPassword(LegacyKeychain.DB_SERVICE)
                ?: return MigrationOutcome.Failed("The 1.x database exists but its key is missing from the keychain.")
            FieldCipher.parseDbKey(hex)
        } catch (e: Exception) {
            Log.e(TAG, "Legacy key unwrap failed", e)
            return MigrationOutcome.Failed("Could not unlock the 1.x encryption key: ${e.message}")
        }

        val started = System.currentTimeMillis()
        val legacy = try {
            SQLiteDatabase.openDatabase(legacyDb.path, null, SQLiteDatabase.OPEN_READONLY)
        } catch (e: Exception) {
            return MigrationOutcome.Failed("Could not open the 1.x database: ${e.message}")
        }
        val report = legacy.use { src ->
            val version = src.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
            if (version != SUPPORTED_VERSION) {
                return MigrationOutcome.Failed("1.x database is schema v$version; this build reads v$SUPPORTED_VERSION. Update Bucket 1.x first.")
            }
            // Verify the key before touching anything: a wrong key would silently strand all data.
            sampleCiphertext(src)?.let { sample ->
                try {
                    FieldCipher.decryptField(key, sample)
                } catch (e: Exception) {
                    return MigrationOutcome.Failed("The 1.x key does not decrypt the 1.x data (${e.javaClass.simpleName}).")
                }
            }
            keyStore.store(key)
            copyAll(src, room, version, started)
        }
        val final = dropLegacyPlaintextLorebooks(report)
        Log.i(TAG, "Migrated: $final")
        return MigrationOutcome.Migrated(final)
    }

    private fun copyAll(src: SQLiteDatabase, room: SupportSQLiteDatabase, version: Int, started: Long): MigrationReport {
        val copied = LinkedHashMap<String, Int>()
        val skipped = LinkedHashMap<String, Int>()
        var rescued = 0
        var cleared = 0
        room.beginTransaction()
        try {
            for (t in TABLES) {
                room.execSQL("DELETE FROM ${t.name}")
                val total = src.rawQuery("SELECT COUNT(*) FROM ${t.name}", null).use { it.moveToFirst(); it.getInt(0) }
                var n = 0
                src.rawQuery(t.select, null).use { c ->
                    while (c.moveToNext()) {
                        val values = ContentValues(c.columnCount)
                        for (i in 0 until c.columnCount) putColumn(values, c, i, t)
                        if (t.name == "kv_store" && values.getAsString("key") in DROPPED_KV_KEYS) continue
                        if (t.iconColumn) {
                            val fixed = rescueIcon(values.getAsString("icon"), values.getAsString(t.idColumn))
                            if (fixed != null) {
                                if (fixed.isEmpty()) cleared++ else rescued++
                                values.put("icon", fixed)
                            }
                        }
                        room.insert(t.name, SQLiteDatabase.CONFLICT_ABORT, values)
                        n++
                    }
                }
                copied[t.name] = n
                val orphans = total - n - (if (t.name == "kv_store") countDroppedKv(src) else 0)
                if (orphans > 0) skipped[t.name] = orphans
            }
            val report = MigrationReport(version, copied, skipped, rescued, cleared, false, System.currentTimeMillis() - started)
            writeMarker(room, reportJson(report))
            room.setTransactionSuccessful()
            return report
        } finally {
            room.endTransaction()
        }
    }

    private fun putColumn(values: ContentValues, c: Cursor, i: Int, t: TableSpec) {
        val name = c.getColumnName(i)
        when (c.getType(i)) {
            Cursor.FIELD_TYPE_NULL -> when (name) {
                in t.notNullInts -> values.put(name, 0L)
                in t.nullableColumns -> values.putNull(name)
                else -> values.put(name, "") // RN TEXT DEFAULT '' columns
            }
            Cursor.FIELD_TYPE_INTEGER -> values.put(name, c.getLong(i))
            Cursor.FIELD_TYPE_FLOAT -> values.put(name, c.getDouble(i))
            Cursor.FIELD_TYPE_BLOB -> values.put(name, c.getBlob(i))
            else -> values.put(name, c.getString(i))
        }
    }

    /**
     * 1.x saved picker avatars in `cache/`, which the OS may purge.
     * Returns null to keep the icon, "" to clear it, or the URI of the copy in files/icons/.
     */
    private fun rescueIcon(icon: String?, ownerId: String?): String? {
        if (icon.isNullOrEmpty()) return null
        val path = icon.removePrefix("file://")
        val cacheRoot = context.cacheDir.canonicalPath
        val file = File(path)
        val inCache = runCatching { file.canonicalPath.startsWith(cacheRoot + File.separator) }.getOrDefault(false)
        if (!inCache) return null
        if (!file.isFile) return ""
        iconsDir.mkdirs()
        val target = File(iconsDir, "migrated_${ownerId ?: "x"}_${file.name}")
        return try {
            file.copyTo(target, overwrite = true)
            "file://${target.path}"
        } catch (e: Exception) {
            Log.w(TAG, "Could not rescue icon $path", e)
            ""
        }
    }

    private fun dropLegacyPlaintextLorebooks(report: MigrationReport): MigrationReport {
        return try {
            SQLiteDatabase.openDatabase(legacyDb.path, null, SQLiteDatabase.OPEN_READWRITE).use {
                it.delete("kv_store", "key = ?", arrayOf("lorebooks"))
            }
            report.copy(droppedPlaintextLorebooks = true)
        } catch (e: Exception) {
            Log.w(TAG, "Could not delete legacy plaintext lorebooks", e)
            report
        }
    }

    private fun countDroppedKv(src: SQLiteDatabase): Int =
        src.rawQuery(
            "SELECT COUNT(*) FROM kv_store WHERE key IN (${DROPPED_KV_KEYS.joinToString { "'$it'" }})",
            null,
        ).use { it.moveToFirst(); it.getInt(0) }

    private fun sampleCiphertext(src: SQLiteDatabase): String? {
        for (q in listOf(
            "SELECT content FROM chat_messages WHERE content != '' LIMIT 1",
            "SELECT description FROM characters WHERE description != '' LIMIT 1",
            "SELECT text FROM lorebook_entries WHERE text != '' LIMIT 1",
        )) {
            src.rawQuery(q, null).use { if (it.moveToFirst()) return it.getString(0) }
        }
        return null
    }

    private fun hasMarker(room: SupportSQLiteDatabase): Boolean =
        room.query("SELECT 1 FROM kv_store WHERE `key` = ?", arrayOf(MARKER_KEY)).use { it.moveToFirst() }

    private fun writeMarker(room: SupportSQLiteDatabase, json: String) {
        room.insert(
            "kv_store",
            SQLiteDatabase.CONFLICT_REPLACE,
            ContentValues().apply { put("key", MARKER_KEY); put("value", json) },
        )
    }

    private fun reportJson(r: MigrationReport) = buildJsonObject {
        put("from", "rn-v${r.legacyVersion}")
        put("at", System.currentTimeMillis())
        putJsonObject("copied") { r.copied.forEach { (k, v) -> put(k, v) } }
        putJsonObject("skippedOrphans") { r.skippedOrphans.forEach { (k, v) -> put(k, v) } }
        put("iconsRescued", r.iconsRescued)
        put("iconsCleared", r.iconsCleared)
    }.toString()

    private class TableSpec(
        val name: String,
        val select: String,
        val iconColumn: Boolean = false,
        val idColumn: String = "id",
        val notNullInts: Set<String> = emptySet(),
        val nullableColumns: Set<String> = emptySet(),
    )

    companion object {
        private const val TAG = "BucketMigrator"
        const val SUPPORTED_VERSION = 19
        const val MARKER_KEY = "__next.migration"
        private val DROPPED_KV_KEYS = setOf("lorebooks")

        // Parents before children; FK orphans (unreachable in 1.x too) are filtered out.
        private val TABLES = listOf(
            TableSpec(
                "characters",
                "SELECT id, name, description, initial_message, writing_style, personality, scenario, example_messages, " +
                    "icon, lorebook_id, custom_fields, persona_id, folder_id FROM characters ORDER BY rowid",
                iconColumn = true,
            ),
            TableSpec("folders", "SELECT id, name FROM folders ORDER BY rowid"),
            TableSpec("group_chats", "SELECT id, name, description, icon FROM group_chats ORDER BY rowid", iconColumn = true),
            TableSpec(
                "group_chat_members",
                "SELECT group_chat_id, character_id, position FROM group_chat_members " +
                    "WHERE group_chat_id IN (SELECT id FROM group_chats) AND character_id IN (SELECT id FROM characters) " +
                    "ORDER BY rowid",
                notNullInts = setOf("position"),
            ),
            TableSpec(
                "chat_sessions",
                "SELECT id, character_id, created_at, updated_at, group_chat_id, last_reply_character_id, name " +
                    "FROM chat_sessions ORDER BY rowid",
                notNullInts = setOf("created_at", "updated_at"),
            ),
            TableSpec(
                "chat_messages",
                "SELECT id, session_id, role, content, timestamp, variants, request_info, thinking_ms, seq, character_id, " +
                    "speaker_name, attachments FROM chat_messages WHERE session_id IN (SELECT id FROM chat_sessions) ORDER BY rowid",
                notNullInts = setOf("timestamp", "thinking_ms", "seq"),
            ),
            TableSpec(
                "quick_characters",
                "SELECT id, session_id, character_id, name, description, personality, starred, icon FROM quick_characters ORDER BY rowid",
                iconColumn = true,
                notNullInts = setOf("starred"),
            ),
            TableSpec("lorebooks", "SELECT id, file_name FROM lorebooks ORDER BY rowid"),
            TableSpec(
                "lorebook_entries",
                "SELECT id, lorebook_id, entry_index, text FROM lorebook_entries " +
                    "WHERE lorebook_id IN (SELECT id FROM lorebooks) ORDER BY rowid",
                notNullInts = setOf("entry_index"),
            ),
            TableSpec(
                "memories",
                "SELECT id, scope_id, text, vector, vector_key, source_session_id, created_at, updated_at, last_used_at, pinned " +
                    "FROM memories ORDER BY rowid",
                notNullInts = setOf("created_at", "updated_at", "last_used_at", "pinned"),
            ),
            TableSpec("kv_store", "SELECT key, value FROM kv_store ORDER BY rowid"),
        )
    }
}
