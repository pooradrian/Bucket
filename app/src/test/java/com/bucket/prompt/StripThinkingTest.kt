package com.bucket.prompt

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class StripThinkingTest {
    private val char = PromptCharacter(id = "c", name = "Lyra")
    private val history = listOf(
        PromptMessage("1", "user", "hi <think>keep</think>"),
        PromptMessage("2", "assistant", "<think>\nplan\n</think>\n\nHello."),
        PromptMessage("3", "assistant", "<THINK>only thinking, stopped"),
        PromptMessage("4", "assistant", "A <think>x</think>B"),
    )

    private fun assistantTurns(strip: Boolean?): List<String> {
        val config = PromptConfig.defaults()
        if (strip != null) config.values[PromptConfig.STRIP_THINKING] = JsonPrimitive(strip)
        return PromptEngine.buildPrompt(char, "next", history, config).drop(1).map { it.content }
    }

    @Test fun offByDefault() {
        assertEquals(
            listOf("hi <think>keep</think>", "[Lyra]: <think>\nplan\n</think>\n\nHello.", "[Lyra]: <THINK>only thinking, stopped", "[Lyra]: A <think>x</think>B", "next"),
            assistantTurns(null),
        )
        assertEquals(assistantTurns(null), assistantTurns(false))
    }

    @Test fun stripsAssistantThinkingOnly() {
        assertEquals(listOf("hi <think>keep</think>", "[Lyra]: Hello.", "[Lyra]: A B", "next"), assistantTurns(true))
    }

    @Test fun stripRunsBeforeTokenCutoff() {
        val long = PromptMessage("5", "assistant", "<think>${"x".repeat(400)}</think>ok")
        val config = PromptConfig.defaults().with("historyCutoffMode" to "tokens", "historyCutoffAmount" to "10")
        config.values[PromptConfig.STRIP_THINKING] = JsonPrimitive(true)
        assertEquals("[Lyra]: ok", PromptEngine.buildPrompt(char, "next", listOf(long), config)[1].content)
    }
}
