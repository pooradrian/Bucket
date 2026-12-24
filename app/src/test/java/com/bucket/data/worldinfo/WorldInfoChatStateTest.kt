package com.bucket.data.worldinfo

import com.bucket.data.db.KvDao
import com.bucket.data.db.KvEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorldInfoChatStateTest {
    @Test fun missingOrInvalidJsonFallsBackToDefaults() {
        assertEquals(WorldInfoChatState(), WorldInfoChatStateStore.decode(null))
        assertEquals(WorldInfoChatState(), WorldInfoChatStateStore.decode(""))
        assertEquals(WorldInfoChatState(), WorldInfoChatStateStore.decode("not json"))
        assertEquals(WorldInfoChatState(), WorldInfoChatStateStore.decode("[]"))
        assertEquals(WorldInfoChatState(), WorldInfoChatStateStore.decode("""{"turn":"-3","lastFired":{"a":"x"},"disabledBooks":"bad"}"""))
    }

    @Test fun roundTripPreservesEverything() {
        val state = WorldInfoChatState(
            turn = 12,
            lastFired = linkedMapOf("b:1" to 9, "a:2" to 11),
            disabledBooks = linkedSetOf("book-1", "book-2"),
            disabledEntries = linkedSetOf("book-1:3"),
        )
        val encoded = WorldInfoChatStateStore.encode(state)
        assertEquals(state, WorldInfoChatStateStore.decode(encoded))
        assertEquals("""{"turn":12,"lastFired":{"a:2":11,"b:1":9},"disabledBooks":["book-1","book-2"],"disabledEntries":["book-1:3"]}""", encoded)
    }

    @Test fun partialJsonKeepsKnownFields() {
        val state = WorldInfoChatStateStore.decode("""{"turn":4,"lastFired":{"b:1":2,"bad":null},"extra":true}""")
        assertEquals(4, state.turn)
        assertEquals(mapOf("b:1" to 2), state.lastFired)
        assertEquals(emptySet<String>(), state.disabledBooks)
        assertEquals(emptySet<String>(), state.disabledEntries)
    }

    @Test fun storeLoadSaveAndToggles() = runBlocking {
        val fake = FakeKv()
        val store = WorldInfoChatStateStore(fake)
        assertEquals(WorldInfoChatState(), store.load("s1"))
        assertEquals("worldInfoChat:s1", WorldInfoChatStateStore.key("s1"))
        assertNull(fake.map["worldInfoChat:s1"])

        store.save("s1", WorldInfoChatState(turn = 2, disabledBooks = setOf("w1")))
        assertEquals(WorldInfoChatState(turn = 2, disabledBooks = setOf("w1")), store.load("s1"))

        val updated = store.update("s1") { it.copy(disabledEntries = it.disabledEntries + "w1:7", disabledBooks = it.disabledBooks - "w1") }
        assertEquals(WorldInfoChatState(turn = 2, disabledEntries = setOf("w1:7")), updated)
        assertEquals(updated, store.load("s1"))
        assertEquals(WorldInfoChatState(), store.load("s2"))
    }

    private class FakeKv : KvDao {
        val map = LinkedHashMap<String, String>()
        private val flows = HashMap<String, MutableStateFlow<String?>>()

        private fun flow(key: String) = flows.getOrPut(key) { MutableStateFlow(map[key]) }

        override suspend fun get(key: String): String? = map[key]

        override fun observe(key: String): Flow<String?> = flow(key).map { it }

        override suspend fun keys(): List<String> = map.keys.toList()

        override suspend fun put(entry: KvEntity) {
            map[entry.key] = entry.value
            flow(entry.key).value = entry.value
        }
    }
}
