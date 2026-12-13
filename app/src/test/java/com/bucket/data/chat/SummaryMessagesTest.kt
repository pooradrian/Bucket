package com.bucket.data.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SummaryMessagesTest {
    private fun msg(id: String, role: String = "user", content: String = id) = ChatMessage(id, role, content, 0)
    private fun summary(id: String, text: String = "did things") = ChatMessage(id, "assistant", "[Summary] $text", 0)

    @Test fun detectionNeedsAssistantRoleAndPrefix() {
        assertTrue(summary("s").isSummaryMessage)
        assertFalse(msg("u", content = "[Summary] hi").isSummaryMessage)
        assertFalse(msg("a", role = "assistant", content = "hi [Summary]").isSummaryMessage)
        assertFalse(msg("a", role = "assistant", content = "[summary] hi").isSummaryMessage)
    }

    @Test fun summaryTextStripsPrefix() {
        assertEquals("did things", summary("s").summaryText())
        assertEquals("did things", ChatMessage("s", "assistant", "[Summary]did things", 0).summaryText())
        assertEquals("", ChatMessage("s", "assistant", "[Summary]", 0).summaryText())
    }

    @Test fun noSummariesKeepsEverything() {
        val msgs = listOf(msg("1"), msg("2", "assistant"), msg("3"))
        assertEquals(msgs, msgs.promptVisibleMessages())
    }

    @Test fun oldStyleTopSummariesCoverNothing() {
        val msgs = listOf(summary("s1"), summary("s2"), msg("1"), msg("2", "assistant"), msg("3"))
        assertEquals(msgs, msgs.promptVisibleMessages())
    }

    @Test fun bubbleCoversMessagesBeforeIt() {
        val msgs = listOf(
            msg("1"), msg("2", "assistant"), msg("3"),
            summary("s1"),
            msg("4"), msg("5", "assistant"),
        )
        assertEquals(listOf("s1", "4", "5"), msgs.promptVisibleMessages().map { it.id })
    }

    @Test fun secondBubbleCoversEverythingBeforeIt() {
        val msgs = listOf(
            msg("1"), summary("s1"),
            msg("2"), summary("s2"),
            msg("3"),
        )
        assertEquals(listOf("s1", "s2", "3"), msgs.promptVisibleMessages().map { it.id })
    }

    @Test fun deletingLastBubbleUncoversItsMessages() {
        val msgs = listOf(
            msg("1"), summary("s1"),
            msg("2"), msg("3", "assistant"),
            summary("s2"),
            msg("4"),
        )
        val withoutS2 = msgs.filterNot { it.id == "s2" }
        assertEquals(listOf("s1", "2", "3", "4"), withoutS2.promptVisibleMessages().map { it.id })
    }

    @Test fun bubbleAtEndCoversAllBefore() {
        val msgs = listOf(msg("1"), msg("2", "assistant"), summary("s1"))
        assertEquals(listOf("s1"), msgs.promptVisibleMessages().map { it.id })
    }
}
