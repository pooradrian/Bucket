package com.bucket.data.rag

import com.bucket.chat.ChatTurn
import com.bucket.chat.Endpoint
import com.bucket.chat.EndpointConfig
import com.bucket.data.chat.ChatMessage
import com.bucket.data.chat.ChatRepository
import com.bucket.data.chat.SUMMARY_PREFIX
import com.bucket.data.chat.isSummaryMessage
import com.bucket.data.chat.promptVisibleMessages
import com.bucket.data.chat.summaryText
import com.bucket.data.transfer.AttachmentStore
import com.bucket.prompt.PromptConfig
import com.bucket.prompt.PromptEngine
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

data class SummarizationConfig(
    val enabled: Boolean,
    val tokenThreshold: Int,
    val maxSummaries: Int,
    val model: String,
)

fun getSummarizationConfig(config: PromptConfig): SummarizationConfig {
    fun numberOr(raw: String, fallback: Int): Int {
        val n = PromptConfig.jsNumber(raw) ?: return fallback
        return if (n == 0.0) fallback else n.roundToInt()
    }
    return SummarizationConfig(
        enabled = config.summarizationEnabled,
        tokenThreshold = numberOr(config.summarizationTokenThreshold, 4000),
        maxSummaries = numberOr(config.summarizationMaxSummaries, 3),
        model = config.summarizationModel.ifEmpty { config.model },
    )
}

private const val SUMMARY_PROMPT = """You are a conversation summarizer. Summarize the following roleplay conversation into a concise paragraph that captures:
- Key events and plot points
- Character interactions and relationships
- Important decisions or changes
- Current situation/state

Keep the summary under 200 words. Be factual and neutral. Do not add commentary."""

class Summarizer(
    private val chats: ChatRepository,
    private val endpoint: Endpoint,
    private val attachments: AttachmentStore? = null,
) {
    suspend fun checkAndSummarize(sessionId: String, config: PromptConfig, onSummarizing: () -> Unit = {}) {
        val summarization = getSummarizationConfig(config)
        if (!summarization.enabled) return
        val messages = chats.messages(sessionId)
        if (messages.size < 4) return
        val visible = messages.promptVisibleMessages()
        if (visible.sumOf { PromptEngine.estimateTokens(it.content).toLong() } <= summarization.tokenThreshold) return

        val oldSummaries = messages.filter { it.isSummaryMessage }
        val uncovered = visible.filterNot { it.isSummaryMessage }

        var splitIndex = -1
        var tokenCount = 0
        for (i in uncovered.indices.reversed()) {
            val tokens = PromptEngine.estimateTokens(uncovered[i].content)
            if (tokenCount + tokens > summarization.tokenThreshold) {
                splitIndex = i
                break
            }
            tokenCount += tokens
        }
        if (splitIndex <= 0) return

        onSummarizing()
        val toSummarize = uncovered.take(splitIndex + 1)
        val summaryText = summarizeMessages(toSummarize, summarization, config)
        if (summaryText.isEmpty()) return

        var insert = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = "assistant",
            content = "$SUMMARY_PREFIX $summaryText",
            timestamp = max(System.currentTimeMillis(), (toSummarize.lastOrNull()?.timestamp ?: 0L) + 1),
        )

        var summaries = oldSummaries + insert
        var mergeKeepId: String? = null
        var mergeContent: String? = null
        var mergeDeleteIds = emptyList<String>()
        val maxSummaries = max(1, summarization.maxSummaries)
        while (summaries.size > maxSummaries) {
            val mergeCount = summaries.size - maxSummaries + 1
            val toMerge = summaries.take(mergeCount)
            val merged = try {
                summarizeMessages(toMerge, summarization, config)
            } catch (_: Exception) {
                break
            }
            if (merged.isEmpty()) break
            val kept = toMerge.last()
            val mergedContent = "$SUMMARY_PREFIX $merged"
            if (kept.id == insert.id) {
                insert = insert.copy(content = mergedContent)
            } else {
                mergeKeepId = kept.id
                mergeContent = mergedContent
            }
            mergeDeleteIds = toMerge.dropLast(1).map { it.id }
            summaries = listOf(kept.copy(content = mergedContent)) + summaries.drop(mergeCount)
        }

        chats.addSummary(
            sessionId = sessionId,
            summary = insert,
            afterMessageId = toSummarize.last().id,
            mergeKeepId = mergeKeepId,
            mergeContent = mergeContent,
            deleteSummaryIds = mergeDeleteIds,
        )
    }

    private suspend fun summarizeMessages(
        messages: List<ChatMessage>,
        config: SummarizationConfig,
        promptConfig: PromptConfig,
    ): String {
        val digested = attachments?.digestMessages(messages)
        val bodyMessages = digested?.messages ?: messages
        val conversationText = bodyMessages.joinToString("\n\n") { message ->
            if (message.isSummaryMessage) {
                message.summaryText()
            } else {
                "${if (message.role == "user") "User" else "Assistant"}: ${message.content}"
            }
        }
        val endpointConfig = EndpointConfig(
            apiUrl = promptConfig.apiUrl,
            apiKey = promptConfig.apiKey,
            model = config.model,
            temperature = promptConfig.temperature,
            topP = promptConfig.topP,
            extraBody = promptConfig.extraBody,
            apiType = promptConfig.apiType,
        )
        return AttachmentStore.runWithMedia(digested?.media.orEmpty()) { media ->
            val turns = listOf(
                ChatTurn("system", SUMMARY_PROMPT),
                ChatTurn("user", conversationText, media),
            )
            val request = endpoint.buildRequest(turns, endpointConfig, stream = false)
            endpoint.complete(request, promptConfig.apiKey, conversationText).trim()
        }
    }
}
