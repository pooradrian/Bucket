package com.bucket.data.providers

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    private val http = OkHttpClient()

    @Test fun modelsUrlMatchesApiType() {
        assertEquals("https://api.openai.com/v1/models", ModelCatalog.url("https://api.openai.com/v1/chat/completions", "openai"))
        assertEquals("https://openrouter.ai/api/v1/models", ModelCatalog.url("https://openrouter.ai/api/v1/chat/completions", "openai"))
        assertEquals("https://api.openai.com/v1/models", ModelCatalog.url("https://api.openai.com/v1/responses", "responses"))
        assertEquals("https://api.anthropic.com/v1/models", ModelCatalog.url("https://api.anthropic.com/v1/messages", "anthropic"))
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models", ModelCatalog.url("https://generativelanguage.googleapis.com/v1beta", "gemini"))
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models",
            ModelCatalog.url("https://generativelanguage.googleapis.com/v1beta/interactions", "gemini-interactions"),
        )
        assertEquals("http://192.168.1.10:11434/api/tags", ModelCatalog.url("http://192.168.1.10:11434/api/chat", "ollama"))
        assertEquals("cat's api", ModelCatalog.url("cat's api", "openai"))
    }

    @Test fun parsesOpenAiAndOpenRouterMetadata() {
        val models = ModelCatalog.parse(
            """{"data":[{"id":"gpt-4o"},{"id":"openai/o3","name":"o3","context_length":200000},{"name":"no id"},{"id":"gpt-4o-mini"}]}""",
            "openai",
        )
        assertEquals(
            listOf(
                CatalogModel("gpt-4o"),
                CatalogModel("openai/o3", "o3", 200000),
                CatalogModel("gpt-4o-mini"),
            ),
            models,
        )
    }

    @Test fun parsesGeminiFiltersNonChatModelsAndStripsPrefix() {
        val models = ModelCatalog.parse(
            """{"models":[
                {"name":"models/gemini-2.0-flash","displayName":"Gemini 2.0 Flash","inputTokenLimit":1048576,"supportedGenerationMethods":["generateContent","countTokens"]},
                {"name":"models/text-embedding-004","supportedGenerationMethods":["embedContent"]},
                {"name":"models/gemini-2.5-flash-preview-tts","supportedGenerationMethods":["generateContent"]},
                {"name":"models/gemini-2.5-flash-image","supportedGenerationMethods":["generateContent"]},
                {"name":"models/gemini-2.5-pro","supportedGenerationMethods":["generateContent"]}
            ]}""",
            "gemini",
        )
        assertEquals(
            listOf(
                CatalogModel("gemini-2.0-flash", "Gemini 2.0 Flash", 1048576),
                CatalogModel("gemini-2.5-pro"),
            ),
            models,
        )
    }

    @Test fun keepsOnlyTextModels() {
        val models = ModelCatalog.parse(
            """{"data":[
                {"id":"openai/gpt-5","architecture":{"output_modalities":["text"]}},
                {"id":"google/lyria-4","architecture":{"output_modalities":["text","audio"]}},
                {"id":"google/gemini-3-pro-image","architecture":{"output_modalities":["text","image"]}},
                {"id":"mistralai/mistral-large"},
                {"id":"text-embedding-3-small"},
                {"id":"tts-1"},
                {"id":"whisper-1"},
                {"id":"dall-e-3"},
                {"id":"gpt-image-1"},
                {"id":"omni-moderation-latest"},
                {"id":"gpt-4o-audio-preview"},
                {"id":"gpt-4o-realtime-preview"},
                {"id":"sora-2"},
                {"id":"google/imagen-4"},
                {"id":"gpt-4o"},
                {"id":"qwen/qwen2.5-vl-72b-instruct"}
            ]}""",
            "openai",
        )
        assertEquals(
            listOf(
                CatalogModel("openai/gpt-5"),
                CatalogModel("mistralai/mistral-large"),
                CatalogModel("gpt-4o"),
                CatalogModel("qwen/qwen2.5-vl-72b-instruct"),
            ),
            models,
        )
        assertEquals(
            listOf(CatalogModel("llama3:8b"), CatalogModel("gemma3:1b")),
            ModelCatalog.parse("""{"models":[{"name":"llama3:8b"},{"name":"nomic-embed-text"},{"name":"gemma3:1b"}]}""", "ollama"),
        )
    }

    @Test fun parsesAnthropicAndOllama() {
        assertEquals(
            listOf(CatalogModel("claude-sonnet-4-5", "Claude Sonnet 4.5")),
            ModelCatalog.parse("""{"data":[{"id":"claude-sonnet-4-5","display_name":"Claude Sonnet 4.5"}],"has_more":false}""", "anthropic"),
        )
        assertEquals(
            listOf(CatalogModel("llama3:8b")),
            ModelCatalog.parse("""{"models":[{"name":"llama3:8b"}]}""", "ollama"),
        )
    }

    @Test fun catApiReturnsLocalModels() {
        assertEquals(ModelCatalog.CAT_MODELS, runBlocking { ModelCatalog.fetch(http, "cat's api", "openai", "") })
    }

    @Test fun fetchSendsAuthHeadersPerApiType() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("""{"data":[{"id":"m"}]}""").build())
            server.start()
            val models = ModelCatalog.fetch(http, server.url("/").toString(), "openai", "sk-1")
            assertEquals(listOf(CatalogModel("m")), models)
            val openai = server.takeRequest()
            assertEquals("/v1/models", openai.url.encodedPath)
            assertEquals("Bearer sk-1", openai.headers["Authorization"])
        }
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("""{"data":[{"id":"claude"}]}""").build())
            server.start()
            val models = ModelCatalog.fetch(http, server.url("/v1/messages").toString(), "anthropic", "ak")
            assertEquals(listOf(CatalogModel("claude")), models)
            val anthropic = server.takeRequest()
            assertEquals("/v1/models", anthropic.url.encodedPath)
            assertEquals("ak", anthropic.headers["x-api-key"])
            assertEquals("2023-06-01", anthropic.headers["anthropic-version"])
            assertEquals(null, anthropic.headers["Authorization"])
        }
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("""{"models":[{"name":"models/gemini-pro","supportedGenerationMethods":["generateContent"]}]}""").build())
            server.start()
            val models = ModelCatalog.fetch(http, server.url("/v1beta").toString(), "gemini", "gk")
            assertEquals(listOf(CatalogModel("gemini-pro")), models)
            val gemini = server.takeRequest()
            assertEquals("/v1beta/models", gemini.url.encodedPath)
            assertEquals("gk", gemini.headers["x-goog-api-key"])
        }
    }

    @Test fun fetchPaginatesAnthropicAndGemini() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("""{"data":[{"id":"a1"}],"has_more":true,"last_id":"a1"}""").build())
            server.enqueue(MockResponse.Builder().body("""{"data":[{"id":"a2"}],"has_more":false}""").build())
            server.start()
            val models = ModelCatalog.fetch(http, server.url("/v1/messages").toString(), "anthropic", "k")
            assertEquals(listOf(CatalogModel("a1"), CatalogModel("a2")), models)
            val first = server.takeRequest()
            assertEquals("1000", first.url.queryParameter("limit"))
            assertEquals(null, first.url.queryParameter("after_id"))
            val second = server.takeRequest()
            assertEquals("a1", second.url.queryParameter("after_id"))
        }
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("""{"models":[{"name":"models/g1","supportedGenerationMethods":["generateContent"]}],"nextPageToken":"tok"}""").build())
            server.enqueue(MockResponse.Builder().body("""{"models":[{"name":"models/g2","supportedGenerationMethods":["generateContent"]}]}""").build())
            server.start()
            val models = ModelCatalog.fetch(http, server.url("/v1beta").toString(), "gemini", "k")
            assertEquals(listOf(CatalogModel("g1"), CatalogModel("g2")), models)
            assertEquals(null, server.takeRequest().url.queryParameter("pageToken"))
            assertEquals("tok", server.takeRequest().url.queryParameter("pageToken"))
        }
    }

    @Test fun fetchSurfacesHttpAndNetworkErrors() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(401).body("""{"error":"bad key"}""").build())
            server.start()
            val ex = assertThrows(IllegalStateException::class.java) {
                runBlocking { ModelCatalog.fetch(http, server.url("/").toString(), "openai", "k") }
            }
            assertEquals("""API error 401: {"error":"bad key"}""", ex.message)
        }
        val ex = assertThrows(IllegalStateException::class.java) {
            runBlocking { ModelCatalog.fetch(http, "http://127.0.0.1:1/v1/chat/completions", "openai", "k") }
        }
        assertTrue(ex.message!!.startsWith("Network error:"))
    }
}
