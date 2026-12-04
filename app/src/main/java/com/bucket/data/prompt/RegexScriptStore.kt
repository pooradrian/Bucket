package com.bucket.data.prompt

import com.bucket.data.db.KvDao
import com.bucket.data.db.KvEntity
import com.bucket.prompt.RegexScript
import com.bucket.prompt.RegexScripts
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RegexScriptStore(private val kv: KvDao) {
    fun observe(): Flow<List<RegexScript>> = kv.observe(KEY).map(RegexScripts::parseList)

    suspend fun load(): List<RegexScript> = RegexScripts.parseList(kv.get(KEY))

    suspend fun save(scripts: List<RegexScript>) = kv.put(KvEntity(KEY, RegexScripts.serializeList(scripts)))

    companion object {
        const val KEY = "regexScripts"
    }
}
