package com.bucket.chat

import com.bucket.data.providers.ProviderUrls
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class EndpointTest {
    private val e = Endpoint()
    private val turns = listOf(ChatTurn("system", "sys"), ChatTurn("user", "hi"))

    @Test fun bodyMatchesRnShapeAndNumberFormatting() {
        val r = e.buildRequest(turns, EndpointConfig("http://h:1/v1", model = "m", temperature = "1", topP = "0.9"))
        assertEquals("http://h:1/v1/chat/completions", r.url)
        assertEquals(
            """{"model":"m","messages":[{"role":"system","content":"sys"},{"role":"user","content":"hi"}],"stream":true,"temperature":1,"top_p":0.9}""",
            r.body.toString(),
        )
    }

    @Test fun defaultsAndOutOfRangeParamsAreDropped() {
        val r = e.buildRequest(turns, EndpointConfig("http://h", temperature = "3", topP = ""))
        assertEquals("""{"model":"gpt-4o","messages":[{"role":"system","content":"sys"},{"role":"user","content":"hi"}],"stream":true}""", r.body.toString())
        // JS Number(' ') === 0, which is a valid temperature.
        assertTrue(e.buildRequest(turns, EndpointConfig("http://h", temperature = " ")).body.toString().contains("\"temperature\":0"))
    }

    @Test fun extraBodyMergesLikeObjectAssign() {
        val r = e.buildRequest(turns, EndpointConfig("http://h", model = "m", extraBody = """{"model":"x","max_tokens":5}"""))
        assertEquals(listOf("model", "messages", "stream", "max_tokens"), r.body.keys.toList())
        assertEquals("\"x\"", r.body["model"].toString())
        assertEquals("Extra body must be valid JSON", assertThrows(EndpointException::class.java) {
            e.buildRequest(turns, EndpointConfig("http://h", extraBody = "{nope"))
        }.message)
        assertEquals("Extra body must be a valid JSON object", assertThrows(EndpointException::class.java) {
            e.buildRequest(turns, EndpointConfig("http://h", extraBody = "[1]"))
        }.message)
        assertEquals("No API URL configured. Set apiUrl in Prompt Settings.", assertThrows(EndpointException::class.java) {
            e.buildRequest(turns, EndpointConfig(" "))
        }.message)
    }

    @Test fun serializedRequestDropsStream() {
        val r = e.buildRequest(turns, EndpointConfig("http://h", model = "m"))
        assertEquals(
            """{"url":"http://h/v1/chat/completions","body":{"model":"m","messages":[{"role":"system","content":"sys"},{"role":"user","content":"hi"}]}}""",
            Endpoint.serializeRequest(r),
        )
    }

    private fun accumulate(vararg lines: String): String {
        val acc = StreamAccumulator({})
        for (l in lines) if (acc.handleLine(l)) break
        acc.finish()
        return acc.content.toString()
    }

    @Test fun reasoningIsWrappedInThinkTags() {
        assertEquals(
            "<think>hmm ok</think>Hello",
            accumulate(
                """data: {"choices":[{"delta":{"reasoning_content":"hmm "}}]}""",
                """data:{"choices":[{"delta":{"reasoning":"ok"}}]}""",
                """data: {"choices":[{"delta":{"content":"Hello"}}]}""",
                "data: [DONE]",
                """data: {"choices":[{"delta":{"content":"ignored after DONE"}}]}""",
            ),
        )
        // An empty reasoning_content string wins over `reasoning` (RN's typeof check).
        assertEquals("x", accumulate("""data: {"choices":[{"delta":{"reasoning_content":"","reasoning":"r","content":"x"}}]}"""))
    }

    @Test fun inStreamErrorsUseRnMessages() {
        val acc = StreamAccumulator({})
        acc.handleLine("""data: {"choices":[{"delta":{"content":"partial"}}]}""")
        val ex = assertThrows(EndpointException::class.java) {
            acc.handleLine("""data: {"error":{"message":"overloaded","code":529}}""")
        }
        assertEquals("API error 529 in stream: overloaded (the reply was cut off)", ex.message)
        assertEquals("API error in stream: boom", assertThrows(EndpointException::class.java) {
            StreamAccumulator({}).handleLine("""data: {"error":"boom"}""")
        }.message)
        // Falsy error values are ignored, like JS `if (parsed?.error)`.
        assertEquals("ok", accumulate("""data: {"error":null,"choices":[{"delta":{"content":"ok"}}]}"""))
    }

    @Test fun urlNormalization() {
        assertEquals("https://api.x.com/v1/chat/completions", ProviderUrls.normalize("https://api.x.com/v1/"))
        assertEquals("http://h:8/v1/chat/completions", ProviderUrls.normalize("http://h:8"))
        assertEquals("https://h/V1/chat/completions", ProviderUrls.normalize("https://h/V1/chat/completions"))
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            ProviderUrls.normalize("https://generativelanguage.googleapis.com/v1beta/openai"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            ProviderUrls.normalize("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"),
        )
        assertEquals("https://open.bigmodel.cn/api/paas/v4/chat/completions", ProviderUrls.normalize("https://open.bigmodel.cn/api/paas/v4"))
        assertEquals("https://example.com/custom/chat/completions", ProviderUrls.normalize("https://example.com/custom/chat/completions"))
        assertTrue(ProviderUrls.isValidInput("https://api.x.com"))
        assertTrue(ProviderUrls.isValidInput("http://localhost:8000"))
        assertTrue(ProviderUrls.isValidInput("cat's api"))
        assertTrue(!ProviderUrls.isValidInput("localhost:8000"))
        assertEquals("cat's api", ProviderUrls.normalize(" cat's api "))
        assertEquals("cat's api", ProviderUrls.normalize("cat's api/v1/chat/completions"))
    }

    @Test fun invalidUrlRaisesEndpointException() {
        val req = e.buildRequest(turns, EndpointConfig("localhost:8000"))
        val ex = assertThrows(EndpointException::class.java) {
            runBlocking { e.stream(req, "", "hi") {} }
        }
        assertTrue(ex.message!!.startsWith("Invalid API URL:"))
    }

    @Test fun catApiWordsAndThinkCommand() {
        assertEquals(3, Endpoint.catWords("hello").size)
        assertEquals(5, Endpoint.catWords("give me 5").size)
        val w = Endpoint.catWords("think 2 4", Random(1))
        assertEquals("<think>", w.first())
        assertEquals(1 + 2 + 1 + 4, w.size)
        assertEquals("</think>", w[3])
        assertEquals(2 to 3, Endpoint.parseThinkCommand("THINK 2"))
        assertEquals(3 to 3, Endpoint.parseThinkCommand("think"))
        assertEquals(null, Endpoint.parseThinkCommand("thinking"))
    }

    @Test fun catApiOptions() = runBlocking {
        val delayed = Endpoint.catReply("delay 100", Random(1))
        assertEquals(3, delayed.words.size)
        assertEquals(100L, delayed.delayMs)
        val two = Endpoint.catReply("give me 2 delay 500", Random(1))
        assertEquals(2, two.words.size)
        assertEquals(500L, two.delayMs)
        val withThinking = Endpoint.catReply("think delay 50", Random(1))
        assertEquals("<think>", withThinking.words.first())
        assertEquals("</think>", withThinking.words[4])
        assertEquals(50L, withThinking.delayMs)
        val error = Endpoint.catReply("error")
        assertTrue(error.words.isEmpty())
        assertTrue(error.error != null)
        val empty = Endpoint.catReply("empty", Random(1))
        assertTrue(empty.words.isEmpty())
        assertTrue(empty.error == null)
        val req = e.buildRequest(turns, EndpointConfig("cat's api"))
        assertEquals("", e.stream(req, "", "empty") {}.content)
        val ex = assertThrows(EndpointException::class.java) { runBlocking { e.stream(req, "", "error") {} } }
        assertTrue(ex.message!!.startsWith("cat's api error:"))
        val exComplete = assertThrows(EndpointException::class.java) { runBlocking { e.complete(req, "", "error") } }
        assertTrue(exComplete.message!!.startsWith("cat's api error:"))
    }

    @Test fun streamsOverHttpAndReportsHttpErrors() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"a\"}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{\"content\":\"b\"}}]}", // no trailing newline, no [DONE]
                ).build(),
            )
            server.enqueue(MockResponse.Builder().code(401).body("""{"error":"bad key"}""").build())
            server.start()
            val req = e.buildRequest(turns, EndpointConfig(server.url("/").toString(), model = "m"))
            val tokens = mutableListOf<String>()
            val res = e.stream(req, "k", "hi") { tokens += it }
            assertEquals("ab", res.content)
            assertEquals(listOf("a", "b"), tokens)
            val recorded = server.takeRequest()
            assertEquals("Bearer k", recorded.headers["Authorization"])
            assertEquals("/v1/chat/completions", recorded.url.encodedPath)
            val err = assertThrows(EndpointException::class.java) { runBlocking { e.stream(req, "", "hi") {} } }
            assertEquals("""API error 401: {"error":"bad key"}""", err.message)
        }
    }

    @Test fun reasoningOnlyStreamClosesThinkTagOnCompletion() = runBlocking {
        assertEquals("<think>only thought</think>", accumulate("""data: {"choices":[{"delta":{"reasoning_content":"only thought"}}]}"""))
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(
                    "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"hmm\"}}]}\n\n" +
                        "data: [DONE]\n\n",
                ).build(),
            )
            server.start()
            val req = e.buildRequest(turns, EndpointConfig(server.url("/").toString(), model = "m"))
            val tokens = mutableListOf<String>()
            val res = e.stream(req, "k", "hi") { tokens += it }
            assertEquals("<think>hmm</think>", res.content)
            assertEquals(listOf("<think>", "hmm", "</think>"), tokens)
        }
    }

    @Test fun thinkingSplitAndDuration() {
        assertEquals(SplitThinking(true, "a", "b", false), splitThinking("<THINK> a </think> b"))
        assertEquals(SplitThinking(true, "a", "", true), splitThinking("<think>a"))
        assertEquals(false, splitThinking("plain").hasThinking)
        assertEquals("4.2s", formatThinkingDuration(4210))
        assertEquals("3s", formatThinkingDuration(3000))
        assertEquals("12s", formatThinkingDuration(11600))
    }

    @Test fun embeddingsUrlReplacesChatCompletions() {
        assertEquals("http://h/v1/embeddings", ProviderUrls.embeddingsUrl("http://h/v1/chat/completions"))
        assertEquals("https://h/v1/embeddings", ProviderUrls.embeddingsUrl("https://h/v1/Chat/Completions"))
        assertEquals("http://h/v1/embeddings", ProviderUrls.embeddingsUrl("http://h/v1"))
    }

    @Test fun embeddingsBatchAt32SortByIndexAndTrimTheKey() = runBlocking {
        MockWebServer().use { server ->
            val firstBatch = (31 downTo 0).joinToString(",", prefix = """{"data":[""", postfix = "]}") { i ->
                """{"index":$i,"embedding":[$i]}"""
            }
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "application/json").body(firstBatch).build(),
            )
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "application/json").body(
                    """{"data":[{"index":0,"embedding":[5]}]}""",
                ).build(),
            )
            server.start()
            val inputs = (1..33).map { "t$it" }
            val vectors = e.embeddings(inputs, "emb", server.url("/").toString(), " k ")
            assertEquals(33, vectors.size)
            assertEquals(listOf(0.0), vectors[0].toList())
            assertEquals(listOf(1.0), vectors[1].toList())
            assertEquals(listOf(5.0), vectors[32].toList())
            val first = server.takeRequest()
            assertEquals("/embeddings", first.url.encodedPath)
            assertEquals("Bearer k", first.headers["Authorization"])
            assertEquals(32, Regex("\"t\\d+\"").findAll(first.body!!.utf8()).count())
            assertEquals(1, Regex("\"t\\d+\"").findAll(server.takeRequest().body!!.utf8()).count())
        }
    }

    @Test fun embeddingsReportApiErrorsAndCountMismatches() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(400).body("nope").build())
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body("""{"data":[{"index":0,"embedding":[1]}]}""").build())
            server.start()
            val url = server.url("/").toString()
            assertEquals("Embeddings API error 400: nope", assertThrows(EndpointException::class.java) {
                runBlocking { e.embeddings(listOf("a"), "m", url, "") }
            }.message)
            assertEquals("Embeddings API returned 1 vectors for 2 inputs", assertThrows(EndpointException::class.java) {
                runBlocking { e.embeddings(listOf("a", "b"), "m", url, "") }
            }.message)
        }
    }

    @Test fun completeParsesContentAndWrapsReasoning() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "application/json").body(
                    """{"choices":[{"message":{"reasoning_content":"why","content":"hi"}}]}""",
                ).build(),
            )
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "application/json").body(
                    """{"choices":[{"message":{"content":"plain"}}]}""",
                ).build(),
            )
            server.enqueue(MockResponse.Builder().code(500).body("boom").build())
            server.start()
            val req = e.buildRequest(turns, EndpointConfig(server.url("/").toString(), model = "m"), stream = false)
            assertEquals("<think>why</think>hi", e.complete(req, "k", "hi"))
            assertTrue(server.takeRequest().body!!.utf8().contains("\"stream\":false"))
            assertEquals("plain", e.complete(req, "k", "hi"))
            assertEquals("API error 500: boom", assertThrows(EndpointException::class.java) {
                runBlocking { e.complete(req, "k", "hi") }
            }.message)
        }
    }

    @Test fun parseRetrievalInfoExtractsRagAndSkipsAbsent() {
        val req = e.buildRequest(turns, EndpointConfig("http://h", model = "m"))
        assertEquals(null, parseRetrievalInfo(Endpoint.serializeRequest(req)))
        assertEquals(
            RetrievalInfo(42L, listOf("entry 1")),
            parseRetrievalInfo(Endpoint.serializeRequest(req, RetrievalInfo(42L, listOf("entry 1", " ")))),
        )
        assertEquals(null, parseRetrievalInfo("""{"url":"http://h","body":{"messages":[{"role":"user","content":"\"rag\""}]}}"""))
    }
}
