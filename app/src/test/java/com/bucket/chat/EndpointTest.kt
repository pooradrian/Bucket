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

    private fun accumulate(vararg lines: String): String = accumulate(apiType = "openai", lines.toList())

    private fun accumulate(apiType: String, lines: List<String>): String {
        val acc = StreamAccumulator({}, apiType = apiType)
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

    @Test fun otherApiTypesBuildTheirSchemas() {
        val anthropic = e.buildRequest(
            turns,
            EndpointConfig("https://api.anthropic.com", model = "claude", temperature = "0.5", topP = "0.9", apiType = "anthropic"),
        )
        assertEquals("https://api.anthropic.com/v1/messages", anthropic.url)
        assertEquals(
            """{"model":"claude","max_tokens":4096,"system":"sys","messages":[{"role":"user","content":"hi"}],"stream":true,"temperature":0.5,"top_p":0.9}""",
            anthropic.body.toString(),
        )

        val gemini = e.buildRequest(
            turns,
            EndpointConfig("https://generativelanguage.googleapis.com", model = "gemini-2.5-flash", temperature = "0.5", topP = "0.9", apiType = "gemini"),
        )
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse", gemini.url)
        assertEquals(
            """{"systemInstruction":{"parts":[{"text":"sys"}]},"contents":[{"role":"user","parts":[{"text":"hi"}]}],"generationConfig":{"temperature":0.5,"topP":0.9}}""",
            gemini.body.toString(),
        )
        val geminiComplete = e.buildRequest(turns, EndpointConfig("https://generativelanguage.googleapis.com/v1beta", model = "m", apiType = "gemini"), stream = false)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/m:generateContent", geminiComplete.url)

        val interactions = e.buildRequest(
            turns,
            EndpointConfig("https://generativelanguage.googleapis.com", model = "m", apiType = "gemini-interactions"),
        )
        assertEquals("https://generativelanguage.googleapis.com/v1/interactions?alt=sse", interactions.url)
        assertEquals(
            """{"model":"m","system_instruction":"sys","input":[{"type":"user_input","content":[{"type":"text","text":"hi"}]}],"stream":true}""",
            interactions.body.toString(),
        )

        val responses = e.buildRequest(
            turns,
            EndpointConfig("https://api.openai.com/v1", model = "gpt", apiType = "responses"),
        )
        assertEquals("https://api.openai.com/v1/responses", responses.url)
        assertEquals(
            """{"model":"gpt","instructions":"sys","input":[{"role":"user","content":"hi"}],"stream":true}""",
            responses.body.toString(),
        )

        val ollama = e.buildRequest(
            turns,
            EndpointConfig("http://h:11434", model = "llama3", temperature = "0.5", topP = "0.9", apiType = "ollama"),
        )
        assertEquals("http://h:11434/api/chat", ollama.url)
        assertEquals(
            """{"model":"llama3","messages":[{"role":"system","content":"sys"},{"role":"user","content":"hi"}],"stream":true,"options":{"temperature":0.5,"top_p":0.9}}""",
            ollama.body.toString(),
        )
    }

    @Test fun midHistorySystemTurnsAreMappedPerAdapter() {
        val withNote = listOf(
            ChatTurn("system", "sys"),
            ChatTurn("user", "hi"),
            ChatTurn("assistant", "ok"),
            ChatTurn("system", "note"),
            ChatTurn("user", "again"),
        )
        val openai = e.buildRequest(withNote, EndpointConfig("http://h", model = "m"))
        assertEquals(
            """[{"role":"system","content":"sys"},{"role":"user","content":"hi"},{"role":"assistant","content":"ok"},{"role":"system","content":"note"},{"role":"user","content":"again"}]""",
            openai.body["messages"].toString(),
        )
        val ollama = e.buildRequest(withNote, EndpointConfig("http://h", model = "m", apiType = "ollama"))
        assertEquals(
            """[{"role":"system","content":"sys"},{"role":"user","content":"hi"},{"role":"assistant","content":"ok"},{"role":"system","content":"note"},{"role":"user","content":"again"}]""",
            ollama.body["messages"].toString(),
        )
        val responses = e.buildRequest(withNote, EndpointConfig("https://api.openai.com/v1", model = "gpt", apiType = "responses"))
        assertEquals("sys", responses.body["instructions"].toString().trim('"'))
        assertEquals(
            """[{"role":"user","content":"hi"},{"role":"assistant","content":"ok"},{"role":"system","content":"note"},{"role":"user","content":"again"}]""",
            responses.body["input"].toString(),
        )
        val anthropic = e.buildRequest(withNote, EndpointConfig("https://api.anthropic.com", model = "claude", apiType = "anthropic"))
        assertEquals("sys", anthropic.body["system"].toString().trim('"'))
        assertEquals(
            """[{"role":"user","content":"hi"},{"role":"assistant","content":"ok"},{"role":"user","content":"note\n\nagain"}]""",
            anthropic.body["messages"].toString(),
        )
        val gemini = e.buildRequest(withNote, EndpointConfig("https://generativelanguage.googleapis.com", model = "m", apiType = "gemini"))
        assertEquals(
            """{"parts":[{"text":"sys"}]}""",
            gemini.body["systemInstruction"].toString(),
        )
        assertEquals(
            """[{"role":"user","parts":[{"text":"hi"}]},{"role":"model","parts":[{"text":"ok"}]},{"role":"user","parts":[{"text":"note"},{"text":"again"}]}]""",
            gemini.body["contents"].toString(),
        )
        val interactions = e.buildRequest(withNote, EndpointConfig("https://generativelanguage.googleapis.com", model = "m", apiType = "gemini-interactions"))
        assertEquals("sys", interactions.body["system_instruction"].toString().trim('"'))
        assertEquals(
            """[{"type":"user_input","content":[{"type":"text","text":"hi"}]},{"type":"model_output","content":[{"type":"text","text":"ok"}]},{"type":"user_input","content":[{"type":"text","text":"note"},{"type":"text","text":"again"}]}]""",
            interactions.body["input"].toString(),
        )
    }

    @Test fun otherApiTypesNormalizeUrls() {
        assertEquals("https://api.anthropic.com/v1/messages", ProviderUrls.normalize("https://api.anthropic.com", "anthropic"))
        assertEquals("https://api.anthropic.com/v1/messages", ProviderUrls.normalize("https://api.anthropic.com/v1/messages", "anthropic"))
        assertEquals("https://api.openai.com/v1/responses", ProviderUrls.normalize("https://api.openai.com/v1", "responses"))
        assertEquals("https://generativelanguage.googleapis.com/v1beta", ProviderUrls.normalize("https://generativelanguage.googleapis.com", "gemini"))
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta",
            ProviderUrls.normalize("https://generativelanguage.googleapis.com/v1beta/models/m:streamGenerateContent", "gemini"),
        )
        assertEquals("https://generativelanguage.googleapis.com/v1/interactions", ProviderUrls.normalize("https://generativelanguage.googleapis.com", "gemini-interactions"))
        assertEquals("https://generativelanguage.googleapis.com/v1beta/interactions", ProviderUrls.normalize("https://generativelanguage.googleapis.com/v1beta", "gemini-interactions"))
        assertEquals("http://h:11434/api/chat", ProviderUrls.normalize("http://h:11434", "ollama"))
        assertEquals("http://h:11434/api/chat", ProviderUrls.normalize("http://h:11434/api/chat", "ollama"))
    }

    @Test fun otherApiTypesStreamParsing() {
        assertEquals(
            "<think>hmm</think>Hi",
            accumulate(
                "anthropic",
                listOf(
                    """data: {"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"hmm"}}""",
                    """data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"Hi"}}""",
                    """data: {"type":"message_stop"}""",
                    """data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"ignored"}}""",
                ),
            ),
        )
        assertEquals(
            "<think>why </think>ok",
            accumulate(
                "gemini",
                listOf(
                    """data: {"candidates":[{"content":{"parts":[{"thought":true,"text":"why "}]}}]}""",
                    """data: {"candidates":[{"content":{"parts":[{"text":"ok"}]}}]}""",
                ),
            ),
        )
        assertEquals(
            "<think>hm</think>yo",
            accumulate(
                "gemini-interactions",
                listOf(
                    """data: {"event_type":"step.delta","delta":{"type":"thought_summary","text":"hm"}}""",
                    """data: {"event_type":"step.delta","delta":{"type":"text","text":"yo"}}""",
                    """data: {"event_type":"interaction.completed"}""",
                ),
            ),
        )
        assertEquals(
            "<think>r</think>a",
            accumulate(
                "responses",
                listOf(
                    """data: {"type":"response.reasoning_summary_text.delta","delta":"r"}""",
                    """data: {"type":"response.output_text.delta","delta":"a"}""",
                    """data: {"type":"response.completed"}""",
                    """data: {"type":"response.output_text.delta","delta":"ignored"}""",
                ),
            ),
        )
        assertEquals(
            "<think>t</think>c",
            accumulate(
                "ollama",
                listOf(
                    """{"message":{"thinking":"t"},"done":false}""",
                    """{"message":{"content":"c"},"done":false}""",
                    """{"message":{"content":""},"done":true}""",
                ),
            ),
        )
        val err = assertThrows(EndpointException::class.java) {
            StreamAccumulator({}, apiType = "responses").handleLine("""data: {"type":"response.failed","response":{"error":{"message":"nope"}}}""")
        }
        assertEquals("API error in stream: nope", err.message)
    }

    @Test fun otherApiTypesCompleteParsing() {
        assertEquals(
            "<think>why</think>hi",
            e.parseComplete("""{"content":[{"type":"thinking","thinking":"why"},{"type":"text","text":"hi"}]}""", "anthropic"),
        )
        assertEquals(
            "<think>r</think>ok",
            e.parseComplete("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"r"},{"text":"ok"}]}}]}""", "gemini"),
        )
        assertEquals(
            "<think>hm</think>yo",
            e.parseComplete(
                """{"steps":[{"type":"thought","summary":"hm"},{"type":"model_output","content":[{"type":"text","text":"yo"}]}]}""",
                "gemini-interactions",
            ),
        )
        assertEquals(
            "<think>r</think>a",
            e.parseComplete(
                """{"output":[{"type":"reasoning","summary":[{"type":"summary_text","text":"r"}]},{"type":"message","content":[{"type":"output_text","text":"a"}]}]}""",
                "responses",
            ),
        )
        assertEquals(
            "<think>t</think>c",
            e.parseComplete("""{"message":{"thinking":"t","content":"c"}}""", "ollama"),
        )
    }

    @Test fun otherApiTypesSendTheirHeaders() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(
                    "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}\n\n" +
                        "data: {\"type\":\"message_stop\"}\n\n",
                ).build(),
            )
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(
                    "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"ok\"}]}}]}\n\n",
                ).build(),
            )
            server.start()
            val anthropic = e.buildRequest(turns, EndpointConfig(server.url("/").toString(), model = "c", apiType = "anthropic"))
            assertEquals("ok", e.stream(anthropic, "k", "hi") {}.content)
            val aReq = server.takeRequest()
            assertEquals("/v1/messages", aReq.url.encodedPath)
            assertEquals("k", aReq.headers["x-api-key"])
            assertEquals("2023-06-01", aReq.headers["anthropic-version"])
            assertEquals(null, aReq.headers["Authorization"])

            val gemini = e.buildRequest(turns, EndpointConfig(server.url("/").toString(), model = "g", apiType = "gemini"))
            assertEquals("ok", e.stream(gemini, "k", "hi") {}.content)
            val gReq = server.takeRequest()
            assertEquals("/v1beta/models/g:streamGenerateContent?alt=sse", gReq.url.encodedPath + "?" + gReq.url.encodedQuery)
            assertEquals("k", gReq.headers["x-goog-api-key"])
            assertEquals(null, gReq.headers["Authorization"])
        }
    }

    @Test fun remainingApiTypesStreamEndToEnd() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(
                    "data: {\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"r\"}\n\n" +
                        "data: {\"type\":\"response.output_text.delta\",\"delta\":\"a\"}\n\n" +
                        "data: {\"type\":\"response.output_text.delta\",\"delta\":\"b\"}\n\n" +
                        "data: {\"type\":\"response.completed\"}\n\n",
                ).build(),
            )
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(
                    "data: {\"event_type\":\"step.delta\",\"delta\":{\"type\":\"thought_summary\",\"text\":\"t\"}}\n\n" +
                        "data: {\"event_type\":\"step.delta\",\"delta\":{\"type\":\"text\",\"text\":\"ok\"}}\n\n" +
                        "data: {\"event_type\":\"interaction.completed\"}\n\n",
                ).build(),
            )
            server.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "application/x-ndjson").body(
                    "{\"message\":{\"thinking\":\"h\"},\"done\":false}\n" +
                        "{\"message\":{\"content\":\"yo\"},\"done\":false}\n" +
                        "{\"message\":{\"content\":\"\"},\"done\":true}\n",
                ).build(),
            )
            server.start()
            val base = server.url("/").toString()

            val responses = e.buildRequest(turns, EndpointConfig(base, model = "m", apiType = "responses"))
            assertEquals("<think>r</think>ab", e.stream(responses, "k", "hi") {}.content)
            val rReq = server.takeRequest()
            assertEquals("/v1/responses", rReq.url.encodedPath)
            assertEquals("Bearer k", rReq.headers["Authorization"])

            val interactions = e.buildRequest(turns, EndpointConfig(base, model = "m", apiType = "gemini-interactions"))
            assertEquals("<think>t</think>ok", e.stream(interactions, "k", "hi") {}.content)
            val iReq = server.takeRequest()
            assertEquals("/v1/interactions", iReq.url.encodedPath)
            assertEquals("alt=sse", iReq.url.encodedQuery)
            assertEquals("k", iReq.headers["x-goog-api-key"])

            val ollama = e.buildRequest(turns, EndpointConfig(base, model = "m", apiType = "ollama"))
            assertEquals("<think>h</think>yo", e.stream(ollama, "k", "hi") {}.content)
            val oReq = server.takeRequest()
            assertEquals("/api/chat", oReq.url.encodedPath)
        }
    }

    @Test fun allApiTypesCompleteOverHttp() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("""{"content":[{"type":"thinking","thinking":"r"},{"type":"text","text":"a"}]}""").build())
            server.enqueue(MockResponse.Builder().body("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"r"},{"text":"a"}]}}]}""").build())
            server.enqueue(MockResponse.Builder().body("""{"steps":[{"type":"model_output","content":[{"type":"text","text":"a"}]}]}""").build())
            server.enqueue(MockResponse.Builder().body("""{"output":[{"type":"message","content":[{"type":"output_text","text":"a"}]}]}""").build())
            server.enqueue(MockResponse.Builder().body("""{"message":{"thinking":"r","content":"a"}}""").build())
            server.start()
            val base = server.url("/").toString()
            val expected = mapOf(
                "anthropic" to "<think>r</think>a",
                "gemini" to "<think>r</think>a",
                "gemini-interactions" to "a",
                "responses" to "a",
                "ollama" to "<think>r</think>a",
            )
            for ((type, want) in expected) {
                val req = e.buildRequest(turns, EndpointConfig(base, model = "m", apiType = type), stream = false)
                assertEquals(type, want, e.complete(req, "k", "hi"))
            }
            assertEquals("/v1/messages", server.takeRequest().url.encodedPath)
            assertEquals("/v1beta/models/m:generateContent", server.takeRequest().url.encodedPath)
            assertEquals("/v1/interactions", server.takeRequest().url.encodedPath)
            assertEquals("/v1/responses", server.takeRequest().url.encodedPath)
            assertEquals("/api/chat", server.takeRequest().url.encodedPath)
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
