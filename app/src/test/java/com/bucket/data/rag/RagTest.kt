package com.bucket.data.rag

import com.bucket.chat.parseRetrievalInfo
import com.bucket.data.chat.ChatMessage
import com.bucket.prompt.PromptConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RagTest {
    private fun memory(
        id: String,
        sourceSessionId: String,
        createdAt: Long,
        scopeId: String = "character:c1",
        pinned: Boolean = false,
    ) = StoredMemory(id, scopeId, "text", DoubleArray(0), "", sourceSessionId, createdAt, createdAt, 0, pinned)

    private fun settings(
        enabled: Boolean = true,
        scope: String = "character",
        model: String = "",
        maxResults: String = "5",
        minSimilarity: String = "0.3",
        maxQueries: String = "4",
        everyNMessages: String = "6",
        maxStored: String = "500",
        backfillChunk: String = "40",
    ) = MemorySettings(enabled, scope, model, maxResults, minSimilarity, maxQueries, everyNMessages, maxStored, backfillChunk)

    private val config = PromptConfig.defaults().with("model" to "gpt-4o")

    @Test fun parsesQueriesAndFactsWithBulletsNumberingAndInlineValues() {
        val output = parseMemoryOutput(
            listOf(
                "QUERIES: Sir Aldric",
                "- the sword",
                "1. the keep",
                "FACTS:",
                "- Sir Aldric carries the sword.",
                "- sir aldric carries the SWORD.",
                "2. The keep is north.",
                "NONE",
            ).joinToString("\n"),
            5,
            4,
        )
        assertEquals(listOf("Sir Aldric", "the sword", "the keep"), output.queries)
        assertEquals(listOf("Sir Aldric carries the sword.", "The keep is north."), output.facts)
    }

    @Test fun capsDedupesAndTruncatesValues() {
        val output = parseMemoryOutput(
            listOf("QUERIES:", "- " + "q".repeat(200), "- second", "- third", "FACTS:", "- " + "f".repeat(400), "- kept").joinToString("\n"),
            2,
            1,
        )
        assertEquals(2, output.queries.size)
        assertEquals(120, output.queries[0].length)
        assertTrue(output.queries[0].endsWith("…"))
        assertEquals(1, output.facts.size)
        assertEquals(300, output.facts[0].length)
    }

    @Test fun dropsTemplatePlaceholdersAndBulletedHeaders() {
        val placeholders = parseMemoryOutput("QUERIES:\n- query\nFACTS:\n- fact", 5, 4)
        assertEquals(emptyList<String>(), placeholders.queries)
        assertEquals(emptyList<String>(), placeholders.facts)

        val facts = parseMemoryOutput(
            listOf("FACTS:", "- fact", "- FACTS:", "- <fact>", "- Facts about the keep are grim.", "- Sir Aldric is dead.").joinToString("\n"),
            5,
            4,
        )
        assertEquals(listOf("Facts about the keep are grim.", "Sir Aldric is dead."), facts.facts)
    }

    @Test fun treatsABulletedHeaderWithInlineTextAsAHeader() {
        val output = parseMemoryOutput("- QUERIES: the sword\n- FACTS: The keep is north.", 5, 4)
        assertEquals(listOf("the sword"), output.queries)
        assertEquals(listOf("The keep is north."), output.facts)
    }

    @Test fun returnsNothingForEmptyOrUnlabelledResponses() {
        val empty = parseMemoryOutput("", 5, 4)
        assertEquals(emptyList<String>(), empty.queries)
        assertEquals(emptyList<String>(), empty.facts)

        val stray = parseMemoryOutput("- stray line", 5, 4)
        assertEquals(emptyList<String>(), stray.queries)
        assertEquals(emptyList<String>(), stray.facts)

        val zeroed = parseMemoryOutput("QUERIES:\n- none", 0, 0)
        assertEquals(emptyList<String>(), zeroed.queries)
        assertEquals(emptyList<String>(), zeroed.facts)
    }

    @Test fun groupsMemoriesByChatNewestFirst() {
        val groups = groupMemoriesByChat(
            listOf(
                memory("a", "s1", 1),
                memory("b", "s2", 2),
                memory("c", "s1", 3),
                memory("d", "", 4, scopeId = "session:s2"),
            ),
            listOf("s1" to 10L, "s2" to 20L),
        )
        assertEquals(listOf("s2", "s1"), groups.map { it.sessionId })
        assertEquals(listOf("d", "b"), groups[0].memories.map { it.id })
        assertEquals(listOf("c", "a"), groups[1].memories.map { it.id })
    }

    @Test fun keepsChatOnlyMemoriesAndUnknownSourcesLast() {
        val groups = groupMemoriesByChat(
            listOf(
                memory("manual", "", 1),
                memory("orphan", "deleted", 2),
                memory("live", "s1", 3),
                memory("chatOnly", "", 4, scopeId = "session:s1"),
            ),
            listOf("s1" to 5L),
        )
        assertEquals(listOf("s1", "", "deleted"), groups.map { it.sessionId })
        assertEquals(listOf("chatOnly", "live"), groups[0].memories.map { it.id })
        assertEquals(listOf("manual"), groups[1].memories.map { it.id })
        assertEquals(listOf("orphan"), groups[2].memories.map { it.id })
    }

    @Test fun pinsMemoriesFirstInsideAChat() {
        val groups = groupMemoriesByChat(
            listOf(
                memory("old", "s1", 1),
                memory("pinnedOld", "s1", 2, pinned = true),
                memory("new", "s1", 3),
            ),
            listOf("s1" to 5L),
        )
        assertEquals(listOf("pinnedOld", "new", "old"), groups[0].memories.map { it.id })
        assertTrue(groupMemoriesByChat(emptyList(), emptyList()).isEmpty())
    }

    @Test fun memoryConfigClampsNumericsAndFallsBack() {
        val parsed = getMemoryConfig(
            settings(
                model = "",
                maxResults = "100",
                minSimilarity = "-4",
                maxQueries = "0",
                everyNMessages = "abc",
                maxStored = "1",
                backfillChunk = "999",
            ),
            config,
        )
        assertEquals("gpt-4o", parsed.model)
        assertEquals(20, parsed.maxResults)
        assertEquals(-1.0, parsed.minSimilarity, 0.0)
        assertEquals(4, parsed.maxQueries)
        assertEquals(6, parsed.everyNMessages)
        assertEquals(10, parsed.maxStored)
        assertEquals(200, parsed.backfillChunk)
    }

    @Test fun memoryConfigHonoursOverrides() {
        val parsed = getMemoryConfig(settings(scope = "session", model = " memory-model ", minSimilarity = "0.75"), config)
        assertEquals(true, parsed.enabled)
        assertEquals("session", parsed.scope)
        assertEquals("memory-model", parsed.model)
        assertEquals(0.75, parsed.minSimilarity, 0.0)
        assertEquals("character:c1", memoryScopeId("character", "c1", "s1"))
        assertEquals("session:s1", memoryScopeId("session", "c1", "s1"))
    }

    @Test fun retrievalInfoNeedsNumericMillisAndStringResults() {
        val parsed = parseRetrievalInfo("""{"rag":{"ms":1234.6,"results":["a"," ","b"]}}""")
        assertEquals(1235L, parsed?.ms)
        assertEquals(listOf("a", "b"), parsed?.results)
        assertNull(parseRetrievalInfo(""))
        assertNull(parseRetrievalInfo("""{"rag":{"ms":"5","results":[]}}"""))
        assertNull(parseRetrievalInfo("""{"rag":{"ms":5}}"""))
        assertNull(parseRetrievalInfo("not json"))
    }

    @Test fun queryUsesLastThreeMessagesAndKeepsFourThousandChars() {
        assertEquals("b\nc\nd", buildQuery(listOf("a", "b", "c", "d")))
        assertEquals("abc\ndef", buildQuery(listOf("abc", "def")))
        val long = "x".repeat(5000)
        assertEquals(4000, buildQuery(listOf(long)).length)
    }

    @Test fun cosineSimilarityBasics() {
        assertEquals(1.0, cosineSimilarity(doubleArrayOf(1.0, 2.0), doubleArrayOf(1.0, 2.0)), 1e-9)
        assertEquals(0.0, cosineSimilarity(doubleArrayOf(1.0), doubleArrayOf(2.0, 3.0)), 0.0)
        assertEquals(0.0, cosineSimilarity(DoubleArray(0), DoubleArray(0)), 0.0)
        assertEquals(0.0, cosineSimilarity(doubleArrayOf(0.0), doubleArrayOf(0.0)), 0.0)
    }

    @Test fun rankMemoriesUsesBestQueryAndThreshold() {
        val a = memory("a", "s", 1).copy(vector = doubleArrayOf(1.0, 0.0))
        val b = memory("b", "s", 2).copy(vector = doubleArrayOf(0.0, 1.0))
        val ranked = rankMemories(listOf(doubleArrayOf(1.0, 0.1), doubleArrayOf(1.0, 0.0)), listOf(a, b), 0.9, 5)
        assertEquals(listOf("a"), ranked.map { it.first.id })
    }

    @Test fun pinnedMemoriesAlwaysJoinContext() {
        val pinned = memory("pinned", "s", 2, pinned = true)
        val a = memory("a", "s", 1).copy(vector = doubleArrayOf(1.0, 0.0), vectorKey = "k")
        val b = memory("b", "s", 3).copy(vector = doubleArrayOf(0.0, 1.0), vectorKey = "k")
        val otherKey = memory("other", "s", 4).copy(vector = doubleArrayOf(1.0, 0.0), vectorKey = "other")
        val selected = selectMemoryContext(listOf(otherKey, a, pinned, b), listOf(doubleArrayOf(1.0, 0.0)), "k", 0.5, 1)
        assertEquals(listOf("pinned", "a"), selected.map { it.id })
        assertEquals(listOf("pinned"), selectMemoryContext(listOf(a, pinned), emptyList(), "k", 0.5, 5).map { it.id })
        assertEquals(emptyList<String>(), selectMemoryContext(listOf(a), emptyList(), "k", 0.5, 5).map { it.id })
    }

    @Test fun injectionsHaveTheOneXShape() {
        assertEquals("", buildRagInjection(emptyList()))
        assertEquals("[Lorebook Context]\n1. first\n2. second", buildRagInjection(listOf("first", "second")))
        assertEquals("", buildMemoryInjection(emptyList()))
        assertEquals("[Long-term Memory]\n- one\n- two", buildMemoryInjection(listOf("one", "two")))
    }

    @Test fun embeddingKeyAndTargetFollowTheConfig() {
        assertEquals("""["api","gpt-4o"]""", embeddingKey(RagConfig(), config))
        assertEquals("""["api","emb"]""", embeddingKey(RagConfig(model = "emb"), config))
        assertEquals("""["local",""]""", embeddingKey(RagConfig(source = "local", localModel = " "), config))
        assertEquals(true to "model", embeddingTarget(RagConfig(source = "local", localModel = "model"), config))
        assertEquals(false to "gpt-4o", embeddingTarget(RagConfig(), config))
    }

    @Test fun memoryMessagesLabelSummariesAndSpeakers() {
        val text = formatMemoryMessages(
            listOf(
                ChatMessage("a", "user", "Hello", 0),
                ChatMessage("b", "assistant", "Hi", 0),
                ChatMessage("c", "assistant", "[Summary] They met.", 0),
            ),
            "Ada",
        )
        assertEquals("User: Hello\n\nAda: Hi\n\nStory so far: They met.", text)
        assertEquals(1200, formatMemoryMessages(listOf(ChatMessage("a", "user", "x".repeat(1300), 0)), "Ada").length - "User: ".length)
    }

    @Test fun backfillEstimateCountsCallsAndTokens() {
        val messages = listOf(
            ChatMessage("a", "user", "abcd", 0),
            ChatMessage("b", "assistant", "efgh", 0),
            ChatMessage("c", "assistant", "   ", 0),
        )
        val one = estimateMemoryBackfill(messages, 20)
        assertEquals(2, one.messages)
        assertEquals(1, one.calls)

        val two = estimateMemoryBackfill(messages, 1)
        assertEquals(1, two.calls)
        val many = estimateMemoryBackfill((1..12).map { ChatMessage("$it", "user", "x", 0) }, 5)
        assertEquals(3, many.calls)
        assertTrue(many.tokens > 0)
    }

    @Test fun summarizationConfigUsesStoredValuesAndModelFallback() {
        val off = getSummarizationConfig(config)
        assertEquals(false, off.enabled)
        assertEquals(4000, off.tokenThreshold)
        assertEquals(3, off.maxSummaries)
        assertEquals("gpt-4o", off.model)

        val custom = getSummarizationConfig(
            config.with(
                "summarizationEnabled" to "true",
                "summarizationTokenThreshold" to "1000",
                "summarizationMaxSummaries" to "2",
                "summarizationModel" to "small",
            ),
        )
        assertEquals(true, custom.enabled)
        assertEquals(1000, custom.tokenThreshold)
        assertEquals(2, custom.maxSummaries)
        assertEquals("small", custom.model)
    }
}
