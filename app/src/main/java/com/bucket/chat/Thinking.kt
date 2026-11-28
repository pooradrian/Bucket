package com.bucket.chat

data class SplitThinking(val hasThinking: Boolean, val thinking: String, val answer: String, val open: Boolean)

private val NO_THINKING = SplitThinking(false, "", "", false)
private val OPEN = Regex("<think>", RegexOption.IGNORE_CASE)
private val CLOSE = Regex("</think>", RegexOption.IGNORE_CASE)

fun splitThinking(content: String): SplitThinking {
    var cursor = 0
    var hasThinking = false
    var isOpen = false
    val thinkingParts = mutableListOf<String>()
    val answerParts = mutableListOf<String>()

    while (cursor < content.length) {
        val open = OPEN.find(content, cursor)
        if (open == null) {
            answerParts += content.substring(cursor)
            break
        }
        hasThinking = true
        if (open.range.first > cursor) {
            answerParts += content.substring(cursor, open.range.first)
        }
        val openEnd = open.range.last + 1
        val close = CLOSE.find(content, openEnd)
        if (close == null) {
            thinkingParts += content.substring(openEnd).trim()
            isOpen = true
            break
        }
        thinkingParts += content.substring(openEnd, close.range.first).trim()
        cursor = close.range.last + 1
    }

    if (!hasThinking) return NO_THINKING
    return SplitThinking(
        hasThinking = true,
        thinking = thinkingParts.filter { it.isNotEmpty() }.joinToString("\n\n"),
        answer = answerParts.joinToString("").trim(),
        open = isOpen,
    )
}

fun visibleReplyText(content: String, showThinking: Boolean): String {
    if (showThinking) return content
    val thought = splitThinking(content)
    return if (thought.hasThinking) thought.answer else content
}

fun formatThinkingDuration(ms: Long): String {
    val s = ms / 1000.0
    return if (s < 10) {
        val r = Math.round(s * 10) / 10.0
        if (r == Math.floor(r)) "${r.toLong()}s" else "${r}s"
    } else {
        "${Math.round(s)}s"
    }
}
