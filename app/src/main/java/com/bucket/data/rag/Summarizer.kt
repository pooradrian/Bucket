package com.bucket.data.rag

import com.bucket.chat.ChatTurn
import com.bucket.chat.Endpoint
import com.bucket.chat.EndpointConfig
import com.bucket.data.chat.ChatMessage
import com.bucket.data.chat.ChatRepository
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

private const val SUMMARY_PREFIX = "[Summary]"

private const val SUMMARY_PROMPT = """You are a conversation summarizer. Summarize the following roleplay conversation into a concise paragraph that captures:
- Key events and plot points
- Character interactions and relationships
- Important decisions or changes
- Current situation/state

Keep the summary under 200 words. Be factual and neutral. Do not add commentary."""

private fun isSummary(message: ChatMessage) = message.role == "assistant" && message.content.startsWith(SUMMARY_PREFIX)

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
        if (messages.sumOf { PromptEngine.estimateTokens(it.content).toLong() } <= summarization.tokenThreshold) return

        val oldSummaries = messages.filter(::isSummary).sortedBy { it.timestamp }
        val conversation = messages.filterNot(::isSummary)

        var splitIndex = -1
        var tokenCount = 0
        for (i in conversation.indices.reversed()) {
            val tokens = PromptEngine.estimateTokens(conversation[i].content)
            if (tokenCount + tokens > summarization.tokenThreshold) {
                splitIndex = i
                break
            }
            tokenCount += tokens
        }
        if (splitIndex <= 0) return

        onSummarizing()
        val toSummarize = conversation.take(splitIndex + 1)
        val remaining = conversation.drop(splitIndex + 1)
        val summaryText = summarizeMessages(toSummarize, summarization, config)
        if (summaryText.isEmpty()) return

        val lastOldTimestamp = oldSummaries.lastOrNull()?.timestamp ?: 0L
        var summaries = oldSummaries + ChatMessage(
            id = UUID.randomUUID().toString(),
            role = "assistant",
            content = "$SUMMARY_PREFIX $summaryText",
            timestamp = max(System.currentTimeMillis(), lastOldTimestamp + 1),
        )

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
            summaries = listOf(
                ChatMessage(
                    id = UUID.randomUUID().toString(),
                    role = "assistant",
                    content = "$SUMMARY_PREFIX $merged",
                    timestamp = toMerge.last().timestamp,
                ),
            ) + summaries.drop(mergeCount)
        }

        val finalSummaries = summaries.map { it.copy(id = UUID.randomUUID().toString()) }
        chats.replaceSummaryBlock(sessionId, finalSummaries, oldSummaries.map { it.id } + toSummarize.map { it.id })
    }

    private suspend fun summarizeMessages(
        messages: List<ChatMessage>,
        config: SummarizationConfig,
        promptConfig: PromptConfig,
    ): String {
        val digested = attachments?.digestMessages(messages)
        val bodyMessages = digested?.messages ?: messages
        val conversationText = bodyMessages.joinToString("\n\n") { message ->
            val content = message.content
            if (content.startsWith(SUMMARY_PREFIX)) {
                content.replace(Regex("^\\[Summary\\]\\s*"), "")
            } else {
                "${if (message.role == "user") "User" else "Assistant"}: $content"
            }
        }
        val endpointConfig = EndpointConfig(
            apiUrl = promptConfig.apiUrl,
            apiKey = promptConfig.apiKey,
            model = config.model,
            temperature = promptConfig.temperature,
            topP = promptConfig.topP,
            extraBody = promptConfig.extraBody,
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
