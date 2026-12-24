package com.bucket.data.worldinfo

import com.bucket.data.db.KvDao
import com.bucket.data.db.KvEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

class WorldInfoChatStateStore(private val kv: KvDao) {
    private val mutex = Mutex()

    fun observe(sessionId: String): Flow<WorldInfoChatState> =
        kv.observe(key(sessionId)).map(::decode)

    suspend fun load(sessionId: String): WorldInfoChatState = decode(kv.get(key(sessionId)))

    suspend fun save(sessionId: String, state: WorldInfoChatState) {
        kv.put(KvEntity(key(sessionId), encode(state)))
    }

    suspend fun update(sessionId: String, transform: (WorldInfoChatState) -> WorldInfoChatState): WorldInfoChatState = mutex.withLock {
        val next = transform(load(sessionId))
        save(sessionId, next)
        next
    }

    companion object {
        const val PREFIX = "worldInfoChat:"

        fun key(sessionId: String): String = "$PREFIX$sessionId"

        fun decode(raw: String?): WorldInfoChatState {
            if (raw.isNullOrBlank()) return WorldInfoChatState()
            val o = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return WorldInfoChatState()
            val turn = (o["turn"] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val lastFired = LinkedHashMap<String, Int>()
            (o["lastFired"] as? JsonObject)?.forEach { (k, v) ->
                val n = (v as? JsonPrimitive)?.content?.trim()?.toIntOrNull()
                if (k.isNotEmpty() && n != null && n >= 0) lastFired[k] = n
            }
            return WorldInfoChatState(
                turn = turn,
                lastFired = lastFired,
                disabledBooks = stringSet(o["disabledBooks"]),
                disabledEntries = stringSet(o["disabledEntries"]),
            )
        }

        fun encode(state: WorldInfoChatState): String = buildJsonObject {
            put("turn", state.turn)
            putJsonObject("lastFired") { state.lastFired.toSortedMap().forEach { (k, v) -> put(k, v) } }
            putJsonArray("disabledBooks") { state.disabledBooks.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("disabledEntries") { state.disabledEntries.forEach { add(JsonPrimitive(it)) } }
        }.toString()

        private fun stringSet(el: kotlinx.serialization.json.JsonElement?): Set<String> =
            (el as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf { s -> s.isNotEmpty() } }
                .toCollection(LinkedHashSet())
    }
}
