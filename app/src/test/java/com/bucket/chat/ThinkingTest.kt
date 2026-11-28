package com.bucket.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThinkingTest {
    @Test fun splitsSingleAndOpenThinking() {
        val closed = splitThinking("<think>\nplan\n</think>\n\nHello")
        assertTrue(closed.hasThinking)
        assertFalse(closed.open)
        assertEquals("plan", closed.thinking)
        assertEquals("Hello", closed.answer)

        val open = splitThinking("<think>still thinking")
        assertTrue(open.hasThinking)
        assertTrue(open.open)
        assertEquals("still thinking", open.thinking)
        assertEquals("", open.answer)
    }

    @Test fun stripsMultipleThinkingBlocksFromAnswer() {
        val multi = splitThinking("<think>a</think>Hello <think>b</think>world")
        assertTrue(multi.hasThinking)
        assertFalse(multi.open)
        assertEquals("a\n\nb", multi.thinking)
        assertEquals("Hello world", multi.answer)
    }

    @Test fun visibleReplyTextRespectsShowThinking() {
        val raw = "<think>secret</think>\n\nAnswer"
        assertEquals(raw, visibleReplyText(raw, showThinking = true))
        assertEquals("Answer", visibleReplyText(raw, showThinking = false))
        assertEquals("", visibleReplyText("<think>only", showThinking = false))
        assertEquals("Plain", visibleReplyText("Plain", showThinking = false))
    }

    @Test fun streamAccumulatorReopensThinkAfterContent() {
        val acc = StreamAccumulator({})
        acc.handleLine("""data: {"choices":[{"delta":{"reasoning":"first"}}]}""")
        acc.handleLine("""data: {"choices":[{"delta":{"content":"Hi"}}]}""")
        acc.handleLine("""data: {"choices":[{"delta":{"reasoning":"second"}}]}""")
        acc.handleLine("""data: {"choices":[{"delta":{"content":"!"}}]}""")
        val out = acc.content.toString()
        assertEquals("<think>first</think>Hi<think>second</think>!", out)
        val split = splitThinking(out)
        assertEquals("first\n\nsecond", split.thinking)
        assertEquals("Hi!", split.answer)
    }
}
