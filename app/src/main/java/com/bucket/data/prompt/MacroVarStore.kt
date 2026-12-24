package com.bucket.data.prompt

import com.bucket.data.db.KvDao
import com.bucket.data.db.KvEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class MacroVarStore(private val kv: KvDao) {
    private val mutex = Mutex()

    fun observe(sessionId: String): Flow<Map<String, String>> =
        kv.observe(key(sessionId)).map(::decode)

    suspend fun load(sessionId: String): Map<String, String> = decode(kv.get(key(sessionId)))

    suspend fun save(sessionId: String, vars: Map<String, String>) {
        kv.put(KvEntity(key(sessionId), encode(vars)))
    }

    suspend fun update(sessionId: String, transform: (Map<String, String>) -> Map<String, String>): Map<String, String> =
        mutex.withLock {
            val next = transform(load(sessionId))
            save(sessionId, next)
            next
        }

    suspend fun loadGlobal(): Map<String, String> = decode(kv.get(GLOBAL_KEY))

    suspend fun saveGlobal(vars: Map<String, String>) {
        kv.put(KvEntity(GLOBAL_KEY, encode(vars)))
    }

    suspend fun updateGlobal(transform: (Map<String, String>) -> Map<String, String>): Map<String, String> =
        mutex.withLock {
            val next = transform(loadGlobal())
            saveGlobal(next)
            next
        }

    companion object {
        const val PREFIX = "macroVars:"
        const val GLOBAL_KEY = "macroGlobalVars"

        fun key(sessionId: String): String = "$PREFIX$sessionId"

        fun decode(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyMap()
            val out = LinkedHashMap<String, String>()
            for ((k, v) in obj) {
                val p = v as? JsonPrimitive ?: continue
                if (k.isNotEmpty()) out[k] = p.content
            }
            return out
        }

        fun encode(vars: Map<String, String>): String = buildJsonObject {
            vars.toSortedMap().forEach { (k, v) -> put(k, v) }
        }.toString()
    }
}
