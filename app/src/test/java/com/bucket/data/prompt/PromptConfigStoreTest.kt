package com.bucket.data.prompt

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PromptConfigStoreTest {
    @Test fun staleProviderIdFallsBackToActiveProvider() = runBlocking {
        val kv = mutableMapOf(
            PromptConfigStore.KEY to """{"providerId":"deleted-or-1x-id"}""",
            PromptConfigStore.MIGRATED_KEY to "1",
            PromptConfigStore.ACTIVE_PROVIDER_KEY to "prov-new",
            PromptConfigStore.PROVIDERS_KEY to """[{"id":"prov-new","name":"New","url":"https://api.example.com/v1/chat/completions"}]""",
        )
        val store = PromptConfigStore(
            object : PromptKv {
                override suspend fun get(key: String) = kv[key]
                override suspend fun set(key: String, value: String) { kv[key] = value }
            },
            providerKey = { if (it == "prov-new") "sk-new" else "" },
        )
        val loaded = store.load()
        assertEquals("prov-new", loaded.providerId)
        assertEquals("https://api.example.com/v1/chat/completions", loaded.apiUrl)
        assertEquals("sk-new", loaded.apiKey)
    }
}
