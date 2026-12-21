package com.bucket.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bucket.AppContainer
import com.bucket.data.chat.ChatMessage
import com.bucket.data.rag.BackfillInput
import com.bucket.data.rag.BackfillProgress
import com.bucket.data.rag.MEMORY_MIN_MESSAGES_FOR_BACKFILL
import com.bucket.data.rag.MemorySettings
import com.bucket.data.rag.estimateMemoryBackfill
import com.bucket.prompt.PromptConfig
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

data class BackfillRequest(
    val sessionId: String,
    val characterName: String,
    val scopeId: String,
    val settings: MemorySettings,
    val config: PromptConfig,
    val messages: List<ChatMessage>,
)

private val CHUNK_OPTIONS = listOf("20", "40", "80", "160")

@Composable
fun MemoryBackfillDialog(request: BackfillRequest, container: AppContainer, onClose: () -> Unit) {
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    val initialChunk = PromptConfig.jsNumber(request.settings.backfillChunk)?.takeIf { it > 0 }?.toInt()?.toString() ?: "40"
    var chunk by remember { mutableStateOf(initialChunk) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<BackfillProgress?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    var cancelled by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val chunkSize = PromptConfig.jsNumber(chunk)?.toInt() ?: 40
    val estimate = remember(request.messages, chunk) { estimateMemoryBackfill(request.messages, chunkSize) }
    val shape = RoundedCornerShape(Bucket.dimens.cardRadius)

    fun start() {
        val memory = container.memories
        running = true
        result = null
        error = ""
        cancelled = false
        progress = null
        job = scope.launch {
            try {
                val outcome = memory.backfill(
                    BackfillInput(
                        sessionId = request.sessionId,
                        characterName = request.characterName,
                        scopeId = request.scopeId,
                        messages = request.messages,
                        settings = request.settings,
                        config = request.config,
                        chunkSize = chunkSize,
                        onProgress = { progress = it },
                        cancelled = { cancelled },
                    ),
                )
                result = if (outcome.cancelled) {
                    "Cancelled. Memories saved so far were kept."
                } else {
                    "Saved ${outcome.facts} memories from ${outcome.calls} calls."
                }
            } catch (_: CancellationException) {
                result = "Cancelled. Memories saved so far were kept."
            } catch (e: Exception) {
                error = e.message ?: "Backfill failed."
            } finally {
                running = false
            }
        }
    }

    Dialog(onDismissRequest = { if (!running) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0x99000000)).pressable { }.padding(24.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 360.dp)
                    .heightIn(max = 600.dp)
                    .clip(shape)
                    .background(c.bgPrimary)
                    .border(1.dp, c.borderPrimary, shape)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            ) {
                Text("Build long-term memory?", color = c.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "This chat has no long-term memories yet. The conversation has ${estimate.messages} messages, which can be processed now so the character remembers events from before memory was enabled.",
                    color = c.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    "~${"%,d".format(estimate.tokens)} input tokens · ${estimate.calls} model ${if (estimate.calls == 1) "call" else "calls"}",
                    color = c.textSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text("Messages per call", color = c.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CHUNK_OPTIONS.forEach { option ->
                        val active = option == chunk
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(Bucket.dimens.inputRadius))
                                .background(if (active) c.accent else Color.Transparent)
                                .border(1.dp, if (active) c.accent else c.borderPrimary, RoundedCornerShape(Bucket.dimens.inputRadius))
                                .pressable { if (!running) chunk = option }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(option, color = if (active) c.bgPrimary else c.textSecondary, fontSize = 13.sp)
                        }
                    }
                }
                Text(
                    "$MEMORY_MIN_MESSAGES_FOR_BACKFILL+ messages are processed in separate calls; cancelling keeps what was already saved.",
                    color = c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (running) {
                    Text(
                        progress?.let { "Chunk ${it.done}/${it.total} · ${it.facts} memories saved" } ?: "Starting…",
                        color = c.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
                result?.let { Text(it, color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp)) }
                if (error.isNotEmpty()) {
                    Text(error, color = c.danger, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                }
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        running -> DialogButton("Cancel") {
                            cancelled = true
                            job?.cancel()
                        }
                        result != null -> DialogButton("Close", accent = true, onClick = onClose)
                        else -> {
                            DialogButton("Start", accent = true) { start() }
                            DialogButton("Not now", onClick = onClose)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogButton(text: String, accent: Boolean = false, onClick: () -> Unit) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    Box(
        Modifier
            .clip(shape)
            .background(if (accent) c.accent else Color.Transparent)
            .border(1.dp, if (accent) c.accent else c.borderPrimary, shape)
            .pressable(onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(text, color = if (accent) c.bgPrimary else c.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}
