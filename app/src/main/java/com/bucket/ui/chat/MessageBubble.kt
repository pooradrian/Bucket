package com.bucket.ui.chat

import android.text.format.DateFormat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.bucket.chat.GenerationRun
import com.bucket.chat.RetrievalInfo
import com.bucket.chat.formatRagDuration
import com.bucket.chat.formatThinkingDuration
import com.bucket.chat.splitThinking
import com.bucket.chat.visibleReplyText
import com.bucket.data.chat.ChatMessage
import com.bucket.data.chat.VariantDeck
import com.bucket.data.chat.isSummaryMessage
import com.bucket.data.chat.summaryText
import com.bucket.ui.EndCursorTextField
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

data class BubbleOrigin(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val viewportTop: Float? = null,
    val viewportHeight: Float? = null,
) {
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f
}

@Composable
internal fun bubbleShape(isUser: Boolean): RoundedCornerShape {
    val r = Bucket.dimens.bubbleRadius
    return if (isUser) RoundedCornerShape(r, r, 4.dp, r) else RoundedCornerShape(r, r, r, 4.dp)
}

/** 1.x `toLocaleTimeString([], {hour: '2-digit', minute: '2-digit'})`: the locale's own hour cycle. */
fun timeLabel(ts: Long, locale: Locale = Locale.getDefault()): String =
    SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "jjmm"), locale).format(Date(ts))

fun dateTimeLabel(ts: Long, locale: Locale = Locale.getDefault()): String =
    SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "MMMdjjmm"), locale).format(Date(ts))

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageRow(
    m: ChatMessage,
    displayContent: String = m.content,
    live: GenerationRun?,
    rag: RetrievalInfo?,
    speaker: Speaker?,
    isLastAssistant: Boolean,
    sending: Boolean,
    controller: ChatController,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
    onRegenerate: () -> Unit,
    onOpenAttachment: ((Int) -> Unit)? = null,
    hidden: Boolean = false,
    summaryDetail: String? = null,
    onMeasureBubble: (BubbleOrigin) -> Unit = {},
    onOpenCarousel: () -> Unit = { controller.carouselMessageId = m.id },
    maxWidth: Dp,
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val s = Bucket.settings
    val isUser = m.role == "user"
    val isLive = live != null
    val isSummary = m.isSummaryMessage
    val carouselMode = s.messageEditMode != "inline"
    val selected = !isLive && !carouselMode && controller.selectedMessageId == m.id
    val editing = !isLive && controller.editingMessageId == m.id
    var summaryExpanded by remember(m.id) { mutableStateOf(false) }
    val shape = bubbleShape(isUser)
    val thought = splitThinking(displayContent)
    val showThought = thought.hasThinking && (s.showThinking || thought.answer.isEmpty())
    // RN Android Text breaks lines with the high-quality strategy.
    val bodyStyle = TextStyle(
        color = if (isUser) c.textPrimary else c.textSecondary,
        fontSize = d.fontBody,
        lineHeight = d.bodyLineHeight,
        lineBreak = LineBreak.Paragraph,
    )
    var confirmingDelete by remember(m.id) { mutableStateOf(false) }
    LaunchedEffect(confirmingDelete, selected) {
        if (!selected) confirmingDelete = false
        if (confirmingDelete) {
            delay(3000)
            confirmingDelete = false
        }
    }
    val toggleSelect = {
        if (!isLive && !editing) {
            if (carouselMode) {
                onOpenCarousel()
            } else {
                controller.selectedMessageId = if (selected) null else m.id
            }
        }
    }

    Box(
        Modifier.fillMaxWidth().padding(bottom = 8.dp),
        contentAlignment = when {
            isSummary -> Alignment.Center
            isUser -> Alignment.CenterEnd
            else -> Alignment.CenterStart
        },
    ) {
        Column(Modifier.widthIn(max = maxWidth), horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
            if (speaker != null) {
                val mode = s.showGroupCharNames
                val showAvatar = mode != "name" && s.showCharacterIcons
                Row(Modifier.padding(start = 2.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (showAvatar) {
                        if (speaker.icon.isNotEmpty()) {
                            AsyncImage(speaker.icon, null, Modifier.size(16.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                        } else {
                            Box(Modifier.size(16.dp).clip(CircleShape).background(c.bgSecondary), contentAlignment = Alignment.Center) {
                                Text(speaker.name.take(1), color = bodyStyle.color, fontSize = 10.sp)
                            }
                        }
                    }
                    if (mode != "avatar") {
                        Text(
                            speaker.name,
                            color = c.textMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = if (showAvatar) 6.dp else 0.dp),
                        )
                    }
                }
            }
            Column(
                Modifier
                    .width(IntrinsicSize.Max)
                    .alpha(if (hidden) 0f else 1f)
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached) {
                            val tl = coords.positionInRoot()
                            val sz = coords.size
                            if (sz.width > 0 && sz.height > 0) {
                                onMeasureBubble(BubbleOrigin(tl.x, tl.y, sz.width.toFloat(), sz.height.toFloat()))
                            }
                        }
                    }
                    .clip(shape)
                    .background(if (isUser) c.userBubbleBg else c.bgSecondary)
                    .then(if (isUser) Modifier else Modifier.border(1.dp, if (isSummary) c.accent else c.borderPrimary, shape))
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { if (isSummary && !carouselMode) summaryExpanded = !summaryExpanded else toggleSelect() },
                        onLongClick = {
                            if (isSummary && !carouselMode) {
                                if (!isLive && !editing) {
                                    controller.selectedMessageId = if (selected) null else m.id
                                }
                            } else {
                                toggleSelect()
                            }
                        },
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                if (rag != null && s.showRag && !isUser && !editing) RagHeader(rag)
                when {
                    m.decryptFailed -> Text("[could not decrypt this message]", style = bodyStyle.copy(color = c.danger))
                    editing -> {
                        val focus = remember { FocusRequester() }
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        EndCursorTextField(
                            value = controller.editingText,
                            onValueChange = { controller.editingText = it },
                            textStyle = bodyStyle,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                            cursorBrush = SolidColor(c.textPrimary),
                            modifier = Modifier.heightIn(min = 44.dp).focusRequester(focus),
                        )
                        ActionRow(isUser) {
                            ActionButton("Save", onClick = controller::saveEdit)
                            ActionButton("Cancel", onClick = controller::cancelEdit)
                        }
                    }
                    isSummary -> {
                        val open = summaryExpanded || selected
                        Text(
                            (if (open) "▾ " else "▸ ") + "Summary" + (summaryDetail?.let { " · $it" } ?: ""),
                            color = c.textMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        if (open) {
                            Text(
                                formatted(m.summaryText(), s.forceItalic),
                                style = bodyStyle.copy(color = c.textMuted),
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        if (selected) {
                            ActionRow(isUser) {
                                ActionButton("Edit") { controller.startEdit(m) }
                                ActionButton(
                                    if (confirmingDelete) "Confirm" else "Delete",
                                    danger = true,
                                    confirm = confirmingDelete,
                                ) {
                                    if (confirmingDelete) {
                                        confirmingDelete = false
                                        controller.delete(m)
                                    } else {
                                        confirmingDelete = true
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        val store = controller.container.chats.attachmentStore
                        if (m.attachments.isNotEmpty()) {
                            AttachmentList(m.attachments, store, bodyStyle.color, onOpenAttachment)
                        }
                        val hidePlaceholder = m.attachments.isNotEmpty() && m.content == store.label(m.attachments)
                        if (showThought) {
                            val open = thought.open
                            val label = when {
                                open -> "thinking… ${formatThinkingDuration(liveElapsed(isLive, live?.startedAt ?: 0))}"
                                m.thinkingMs != null -> "thought for ${formatThinkingDuration(m.thinkingMs)}"
                                else -> "thought"
                            }
                            Text(
                                (if (open || expanded) "▾ " else "▸ ") + label,
                                color = c.textMuted,
                                fontSize = 12.sp,
                                fontStyle = FontStyle.Italic,
                                modifier = Modifier.combinedClickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = onToggle,
                                    onLongClick = toggleSelect,
                                ),
                            )
                            val showBody = (open || expanded) && thought.thinking.isNotEmpty() && s.showThinking
                            if (showBody) Text(formatted(thought.thinking, s.forceItalic), style = bodyStyle.copy(color = c.textMuted))
                            if (thought.answer.isNotEmpty()) {
                                if (showBody) Spacer(Modifier.size(bodyStyle.lineHeight.value.dp))
                                Text(formatted(thought.answer, s.forceItalic), style = bodyStyle)
                            }
                        } else if (!hidePlaceholder) {
                            val displayText = if (!isUser && thought.hasThinking) thought.answer else displayContent
                            Text(formatted(displayText, s.forceItalic), style = bodyStyle)
                        }
                        if (!isLive) {
                            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(timeLabel(m.timestamp), color = c.textMuted, fontSize = 11.sp)
                                if (!isUser && m.variants.isNotEmpty()) {
                                    Spacer(Modifier.weight(1f))
                                    Text(
                                        "${VariantDeck.livePos(m) + 1}/${VariantDeck.size(m)}",
                                        color = c.textMuted,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(start = 8.dp),
                                    )
                                }
                            }
                        }
                        if (selected) {
                            val pos = VariantDeck.livePos(m)
                            val count = VariantDeck.size(m)
                            ActionRow(isUser) {
                                if (m.variants.isNotEmpty()) {
                                    ActionButton("‹", enabled = pos > 0) { controller.switchVariant(m.id, -1) }
                                    ActionButton("›", enabled = pos < count - 1) { controller.switchVariant(m.id, 1) }
                                }
                                ActionButton("Edit") { controller.startEdit(m, stripThinking = !s.showThinking && !isUser) }
                                ActionButton("Copy", onClick = onCopy)
                                ActionButton(
                                    if (confirmingDelete) "Confirm" else "Delete",
                                    danger = true,
                                    confirm = confirmingDelete,
                                ) {
                                    if (confirmingDelete) {
                                        confirmingDelete = false
                                        controller.delete(m)
                                    } else {
                                        confirmingDelete = true
                                    }
                                }
                                ActionButton("Fork") { controller.fork(m.id) }
                                ActionButton("Fresh") { controller.fresh(m.id) }
                                if (isLastAssistant) ActionButton("Regen", enabled = !sending, onClick = onRegenerate)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionRow(isUser: Boolean, content: @Composable () -> Unit) {
    FlowRow(
        Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, if (isUser) Alignment.End else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun ActionButton(label: String, enabled: Boolean = true, danger: Boolean = false, confirm: Boolean = false, onClick: () -> Unit) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    Box(
        Modifier
            .heightIn(min = 40.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .then(if (confirm) Modifier.background(c.danger) else Modifier)
            .border(1.dp, if (confirm) c.danger else c.accent, shape)
            .pressable { if (enabled) onClick() }
            .padding(vertical = 8.dp, horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = when {
                confirm -> Color.White
                danger -> c.danger
                else -> c.accent
            },
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun liveElapsed(live: Boolean, startedAt: Long): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(live) {
        while (live) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    return if (live) (now - startedAt).coerceAtLeast(0) else 0
}

fun formatted(text: String, forceItalic: Boolean): AnnotatedString = buildAnnotatedString {
    val regex = Regex("""\*([^*]+)\*""")
    var last = 0
    val italic = if (forceItalic) {
        SpanStyle(textGeometricTransform = TextGeometricTransform(skewX = -0.18f))
    } else {
        SpanStyle(fontStyle = FontStyle.Italic)
    }
    for (m in regex.findAll(text)) {
        if (m.range.first > last) append(text.substring(last, m.range.first))
        pushStyle(italic)
        append(m.groupValues[1])
        pop()
        last = m.range.last + 1
    }
    if (last < text.length) append(text.substring(last))
}

@Composable
internal fun RagHeader(rag: RetrievalInfo) {
    val c = Bucket.colors
    val d = Bucket.dimens
    var expanded by remember { mutableStateOf(false) }
    Text(
        (if (expanded) "▾ " else "▸ ") + "RAG took ${formatRagDuration(rag.ms)}",
        color = c.textMuted,
        fontSize = 12.sp,
        fontStyle = FontStyle.Italic,
        modifier = Modifier.pressable { expanded = !expanded },
    )
    if (expanded) {
        if (rag.results.isEmpty()) {
            Text("No entries matched.", color = c.textMuted, fontSize = d.fontBody, lineHeight = d.bodyLineHeight)
        } else {
            rag.results.forEach { result ->
                Text("• $result", color = c.textMuted, fontSize = d.fontBody, lineHeight = d.bodyLineHeight)
            }
        }
    }
}

@Composable
internal fun TypingBubble(run: GenerationRun?) {
    val c = Bucket.colors
    val shape = bubbleShape(false)
    val t = rememberInfiniteTransition(label = "typing")
    val rag = run?.rag?.takeIf { Bucket.settings.showRag }
    val label = if (run?.phase == "rag" && rag == null) "rag…" else null
    Box(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            Modifier
                .clip(shape)
                .background(c.bgSecondary)
                .border(1.dp, c.borderPrimary, shape)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column {
                if (rag != null) RagHeader(rag)
                if (label != null) {
                    Text(label, color = c.textMuted, fontSize = 12.sp, fontStyle = FontStyle.Italic)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        repeat(3) { i ->
                            val a by t.animateFloat(
                                0.3f, 1f,
                                infiniteRepeatable(tween(400, delayMillis = i * 150), RepeatMode.Reverse),
                                label = "dot$i",
                            )
                            Box(Modifier.size(7.dp).alpha(a).clip(CircleShape).background(c.textMuted))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SummarizingBubble() {
    val c = Bucket.colors
    val shape = bubbleShape(false)
    Box(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Box(
            Modifier
                .clip(shape)
                .background(c.bgSecondary)
                .border(1.dp, c.borderPrimary, shape)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text("summarizing…", color = c.textMuted, fontSize = 12.sp, fontStyle = FontStyle.Italic)
        }
    }
}

@Composable
internal fun WarningBubble(lines: List<String>, maxWidth: Dp, onDismiss: () -> Unit) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val shape = bubbleShape(false)
    val warn = Color(0xFFD97706)
    Box(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(
            Modifier
                .widthIn(max = maxWidth)
                .clip(shape)
                .background(c.bgSecondary)
                .background(Color(0x1FD97706))
                .border(1.dp, warn, shape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            lines.forEachIndexed { idx, line ->
                Text(
                    line,
                    color = c.textPrimary,
                    fontSize = d.fontBody,
                    lineHeight = d.bodyLineHeight,
                    modifier = if (idx > 0) Modifier.padding(top = 4.dp) else Modifier,
                )
            }
            Row(Modifier.padding(top = 6.dp)) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(d.inputRadius))
                        .border(1.dp, warn, RoundedCornerShape(d.inputRadius))
                        .pressable(onDismiss)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) { Text("Dismiss", color = warn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
internal fun ErrorBubble(text: String, maxWidth: Dp, onRetry: () -> Unit, onDetails: (() -> Unit)? = null, onDismiss: () -> Unit, centered: Boolean = false) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val shape = bubbleShape(false)
    Box(
        Modifier.fillMaxWidth().padding(bottom = 8.dp),
        contentAlignment = if (centered) Alignment.TopCenter else Alignment.TopStart,
    ) {
        Column(
            Modifier
                .widthIn(max = maxWidth)
                .clip(shape)
                .background(c.bgSecondary)
                .background(Color(0x1FCC3333))
                .border(1.dp, c.danger, shape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(text, color = c.danger, fontSize = d.fontBody, lineHeight = d.bodyLineHeight)
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val buttons = buildList {
                    add("Retry" to onRetry)
                    if (onDetails != null) add("Details" to onDetails)
                    add("Dismiss" to onDismiss)
                }
                buttons.forEach { (label, action) ->
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(d.inputRadius))
                            .border(1.dp, c.danger, RoundedCornerShape(d.inputRadius))
                            .pressable(action)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) { Text(label, color = c.danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false) }
                }
            }
        }
    }
}
