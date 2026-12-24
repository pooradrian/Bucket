package com.bucket.data.worldinfo

import android.util.Log
import androidx.room.withTransaction
import com.bucket.data.crypto.FieldCrypto
import com.bucket.data.db.BucketDatabase
import com.bucket.data.db.WorldBookEntity
import com.bucket.data.db.WorldEntryEntity
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

data class WorldBookSummary(val id: String, val name: String, val entryCount: Int)

class WorldInfoRepository(private val db: BucketDatabase, private val crypto: FieldCrypto) {
    private val dao = db.worldDao()

    private fun d(s: String) = runCatching { crypto.decrypt(s) }.getOrElse { "" }

    fun observeSummaries(): Flow<List<WorldBookSummary>> =
        dao.observeBooks().map { rows -> rows.map { WorldBookSummary(it.id, it.name, it.entry_count) } }

    suspend fun loadBook(id: String): WorldBook? {
        val book = dao.book(id) ?: return null
        return WorldBook(book.id, book.name, loadEntries(book.id))
    }

    suspend fun loadBooks(ids: List<String>): List<WorldBook> =
        ids.distinct().filter { it.isNotBlank() }.mapNotNull { loadBook(it) }

    private suspend fun loadEntries(bookId: String): List<WorldEntry> = withContext(Dispatchers.Default) {
        dao.entries(bookId).mapNotNull { row ->
            val raw = d(row.data)
            if (raw.isEmpty()) {
                Log.w(TAG, "Skipped world entry ${row.id}: decrypt failed")
                return@mapNotNull null
            }
            val entry = runCatching { WorldInfoJson.entryFromJson(Json.parseToJsonElement(raw)) }.getOrNull()
            if (entry == null) Log.w(TAG, "Skipped world entry ${row.id}: invalid JSON")
            entry
        }
    }

    suspend fun saveBook(book: WorldBook) {
        val name = book.name.trim().ifEmpty { "World Info" }
        val now = System.currentTimeMillis()
        val existing = dao.book(book.id)
        val rows = book.entries.mapIndexed { index, entry ->
            WorldEntryEntity(
                worldBookId = book.id,
                entryIndex = index,
                data = crypto.encrypt(WorldInfoJson.entryToJson(entry).toString()),
            )
        }
        db.withTransaction {
            dao.upsertBook(WorldBookEntity(book.id, name, existing?.createdAt ?: now, now))
            dao.deleteEntries(book.id)
            if (rows.isNotEmpty()) dao.insertEntries(rows)
        }
    }

    suspend fun deleteBook(id: String) = db.withTransaction {
        dao.deleteEntries(id)
        dao.deleteBook(id)
    }

    suspend fun importStJson(bytes: ByteArray, fileName: String): WorldBookSummary {
        val book = WorldInfoJson.parse(String(bytes, Charsets.UTF_8), fileName)
        val saved = book.copy(id = newId(), name = uniqueName(book.name))
        saveBook(saved)
        return WorldBookSummary(saved.id, saved.name, saved.entries.size)
    }

    suspend fun exportStJson(id: String): String {
        val book = loadBook(id) ?: throw IllegalArgumentException("World book not found")
        return WorldInfoJson.serialize(book)
    }

    private suspend fun uniqueName(base: String): String {
        val names = dao.allBooks().mapTo(HashSet()) { it.name }
        if (base !in names) return base
        var i = 2
        while ("$base ($i)" in names) i++
        return "$base ($i)"
    }

    companion object {
        private const val TAG = "BucketWorldInfo"

        fun newId(): String = UUID.randomUUID().toString()
    }
}
