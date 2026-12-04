package com.bucket.ui.chat

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.chat.GenerationRun
import com.bucket.chat.formatThinkingDuration
import com.bucket.chat.splitThinking
import com.bucket.chat.visibleReplyText
import com.bucket.data.chat.ChatMessage
import com.bucket.data.chat.ReplyVariant
import com.bucket.data.chat.VariantDeck
import com.bucket.prompt.RegexEngine
import com.bucket.prompt.RegexMode
import com.bucket.prompt.RegexPlacement
import com.bucket.ui.EndCursorTextField
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

private val RIP_EASING = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)

private enum class ArmedDelete { One, All }

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CarouselOverlay(
    message: ChatMessage,
    liveRun: GenerationRun?,
    isLastAssistant: Boolean,
    sending: Boolean,
    controller: ChatController,
    depth: Int = 0,
    origin: BubbleOrigin? = null,
    onReady: () -> Unit = {},
    onRegenerate: () -> Unit,
    onOpenAttachment: ((Int) -> Unit)? = null,
    onClose: () -> Unit,
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val s = Bucket.settings
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val deck = remember(message) { VariantDeck.deck(message) }
    val livePos = remember(message) { VariantDeck.livePos(message) }
    val streamingThis = liveRun != null && liveRun.replaceMessageId == message.id
    val initialPage = remember(message.id) { livePos.coerceIn(0, (deck.size - 1).coerceAtLeast(0)) }

    val pager = rememberPagerState(initialPage = initialPage) { deck.size }
    LaunchedEffect(livePos, deck.size) {
        if (streamingThis || pager.currentPage >= deck.size) {
            pager.scrollToPage(livePos.coerceIn(0, (deck.size - 1).coerceAtLeast(0)))
        }
    }

    var editing by remember { mutableStateOf(false) }
    var editDraft by remember { mutableStateOf("") }
    var armed by remember { mutableStateOf<ArmedDelete?>(null) }
    var jsonOpen by remember { mutableStateOf(false) }
    val animMs = s.carouselAnimMs.toInt().coerceAtLeast(0)
    val enterAnim = remember { Animatable(if (animMs == 0) 1f else 0f) }
    var rootOrigin by remember { mutableStateOf<Offset?>(null) }
    var restOrigin by remember { mutableStateOf<BubbleOrigin?>(null) }
    var ripReady by remember { mutableStateOf(false) }
    val coordsReady = restOrigin != null && rootOrigin != null
    LaunchedEffect(coordsReady) {
        if (coordsReady && !ripReady) {
            ripReady = true
            onReady()
        }
    }
    LaunchedEffect(ripReady) {
        if (ripReady && animMs > 0 && enterAnim.value < 1f) {
            enterAnim.animateTo(1f, tween(animMs, easing = RIP_EASING))
        }
    }

    LaunchedEffect(armed, pager.currentPage) {
        if (armed != null) {
            delay(3000)
            armed = null
        }
    }

    val isUser = message.role == "user"
    val displayScripts by controller.container.regexScripts.observe().collectAsStateWithLifecycle(emptyList())
    fun displayed(text: String): String =
        if (isUser) text else RegexEngine.apply(text, displayScripts, RegexPlacement.AiOutput, depth, RegexMode.Display)
    val showCounter = !isUser && message.variants.isNotEmpty()
    val page = pager.currentPage.coerceIn(0, (deck.size - 1).coerceAtLeast(0))
    val currentEntry = deck.getOrNull(page)
    val canEdit = currentEntry != null && currentEntry.cipher == null && !streamingThis

    fun commitSelectionAndClose() {
        val target = pager.currentPage
        if (!streamingThis && target != livePos && target in deck.indices) {
            controller.selectVariant(message.id, target)
        }
        onClose()
    }

    BackHandler {
        if (editing) editing = false else commitSelectionAndClose()
    }

    val progress = enterAnim.value
    val peekSlidePx = with(density) { 40.dp.toPx() }
    val fallbackDx = with(density) { 32.dp.toPx() }
    val fallbackDy = with(density) { 64.dp.toPx() }
    var cardMaxW by remember { mutableStateOf(300.dp) }
    var cardMaxH by remember { mutableStateOf(400.dp) }
    Box(
        Modifier
            .fillMaxSize()
            .alpha(if (ripReady) 1f else 0f)
            .onGloballyPositioned { coords ->
                if (coords.isAttached) rootOrigin = coords.positionInRoot()
            }
            .background(c.bgPrimary.copy(alpha = 0.88f * progress)),
    ) {
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .imePadding()
                    .pressable { if (!editing) commitSelectionAndClose() },
            ) {
                    val computedMaxW = (maxWidth - 32.dp) * d.bubbleMaxWidthFraction
                    val hPad = ((maxWidth - computedMaxW) / 2).coerceAtLeast(16.dp)
                    val computedMaxH = if (editing) {
                        (maxHeight - 88.dp).coerceAtLeast(140.dp)
                    } else {
                        ((maxHeight - 64.dp) * 0.65f).coerceAtLeast(160.dp)
                    }
                    cardMaxW = computedMaxW
                    cardMaxH = computedMaxH

                    if (!editing) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .alpha(progress)
                                .padding(horizontal = 20.dp, vertical = 12.dp)
                                .align(Alignment.TopEnd),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Text(
                                "Close",
                                color = c.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.pressable(::commitSelectionAndClose).padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }

                    Column(
                        Modifier.fillMaxWidth().align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        HorizontalPager(
                            state = pager,
                            userScrollEnabled = !editing && !streamingThis,
                            contentPadding = PaddingValues(horizontal = hPad),
                            pageSpacing = 12.dp,
                            beyondViewportPageCount = 1,
                        ) { idx ->
                            val entry = deck[idx]
                            val isLiveSlot = idx == livePos
                            val isCenterEntry = idx == initialPage
                            val shownContent = if (isLiveSlot && streamingThis) liveRun.content else entry.content
                            val displayContent = remember(shownContent, displayScripts, depth) { displayed(shownContent) }
                            val shownThinking = if (isLiveSlot && streamingThis) liveRun.thinkingMs else entry.thinkingMs
                            val rag = if (isLiveSlot) (liveRun?.rag ?: message.rag) else null
                            val offset = abs((pager.currentPage - idx) + pager.currentPageOffsetFraction).coerceIn(0f, 1f)

                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        val scale = 1f - 0.06f * offset
                                        scaleX = scale
                                        scaleY = scale
                                        if (ripReady && progress < 1f) {
                                            if (isCenterEntry) {
                                                alpha = 0f
                                            } else {
                                                val sign = if (idx > initialPage) 1f else -1f
                                                translationX = sign * peekSlidePx * (1f - progress)
                                                alpha = progress * (1f - 0.35f * offset)
                                            }
                                        } else {
                                            alpha = 1f - 0.35f * offset
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                CarouselCard(
                                    message = message,
                                    entry = entry,
                                    content = displayContent,
                                    thinkingMs = shownThinking,
                                    rag = rag,
                                    isLiveStreaming = isLiveSlot && streamingThis,
                                    counter = if (showCounter) "${idx + 1}/${deck.size}" else null,
                                    isUser = isUser,
                                    editing = editing && idx == page,
                                    editDraft = editDraft,
                                    controller = controller,
                                    onOpenAttachment = onOpenAttachment,
                                    onEditDraft = { editDraft = it },
                                    modifier = Modifier
                                        .then(
                                            if (editing && idx == page) {
                                                Modifier.fillMaxWidth()
                                            } else {
                                                Modifier.width(IntrinsicSize.Max).widthIn(max = computedMaxW)
                                            },
                                        )
                                        .heightIn(max = computedMaxH)
                                        .then(
                                            if (isCenterEntry) {
                                                Modifier.onGloballyPositioned { coords ->
                                                    if (coords.isAttached) {
                                                        val tl = coords.positionInRoot()
                                                        val sz = coords.size
                                                        if (sz.width > 0 && sz.height > 0) {
                                                            restOrigin = BubbleOrigin(tl.x, tl.y, sz.width.toFloat(), sz.height.toFloat())
                                                        }
                                                    }
                                                }
                                            } else {
                                                Modifier
                                            },
                                        ),
                                )
                            }
                        }

                        Column(
                            Modifier.alpha(progress),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {

                        if (editing) {
                            Spacer(Modifier.size(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                CarouselBtn("Cancel") { editing = false }
                                CarouselBtn("Save") {
                                    controller.editEntry(message.id, page, editDraft)
                                    editing = false
                                }
                            }
                        } else {
                            Spacer(Modifier.size(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                CarouselArrow("‹", enabled = page > 0 && !streamingThis) {
                                    scope.launch { pager.animateScrollToPage(page - 1) }
                                }
                                CarouselBtn("Edit", enabled = canEdit) {
                                    val raw = currentEntry?.content.orEmpty()
                                    editDraft = if (!isUser) visibleReplyText(raw, s.showThinking) else raw
                                    editing = true
                                }
                                CarouselBtn("Fork", enabled = canEdit) {
                                    controller.forkEntry(message.id, page)
                                }
                                CarouselBtn("Fresh", enabled = canEdit) {
                                    controller.freshEntry(message.id, page)
                                    editDraft = ""
                                    editing = true
                                }
                                CarouselArrow("›", enabled = page < deck.lastIndex && !streamingThis) {
                                    scope.launch { pager.animateScrollToPage(page + 1) }
                                }
                            }
                            Spacer(Modifier.size(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (streamingThis) {
                                    CarouselBtn("Stop", danger = true, onClick = controller::stop)
                                } else if (isLastAssistant) {
                                    CarouselBtn("Regen", enabled = !sending) {
                                        if (page != livePos) controller.selectVariant(message.id, page)
                                        onRegenerate()
                                    }
                                }
                                CarouselBtn("Copy", enabled = currentEntry != null) {
                                    val raw = currentEntry?.content.orEmpty()
                                    val txt = if (!isUser) visibleReplyText(raw, s.showThinking) else raw
                                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("message", txt))) }
                                    commitSelectionAndClose()
                                }
                                CarouselBtn("JSON", enabled = message.hasRequestInfo && !streamingThis) {
                                    jsonOpen = true
                                }
                                CarouselBtn(
                                    label = when (armed) {
                                        ArmedDelete.All -> "Confirm all"
                                        ArmedDelete.One -> "Confirm"
                                        null -> "Delete"
                                    },
                                    danger = true,
                                    filled = armed != null,
                                    enabled = !streamingThis,
                                    onLongClick = { armed = ArmedDelete.All },
                                ) {
                                    when (armed) {
                                        ArmedDelete.All -> {
                                            armed = null
                                            controller.deleteWholeMessage(message)
                                        }
                                        ArmedDelete.One -> {
                                            armed = null
                                            controller.deleteEntry(message.id, page)
                                        }
                                        null -> armed = ArmedDelete.One
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val rest = restOrigin
            val root = rootOrigin
            val centerEntry = deck.getOrNull(initialPage)
            if (ripReady && progress < 1f && rest != null && root != null && centerEntry != null && !editing) {
                val startX = (origin?.centerX ?: (rest.centerX - fallbackDx)) - rest.width / 2f
                val startY = (origin?.centerY ?: (rest.centerY + fallbackDy)) - rest.height / 2f
                val curX = startX + (rest.left - startX) * progress
                val curY = startY + (rest.top - startY) * progress
                val isLiveSlot = initialPage == livePos
                CarouselCard(
                    message = message,
                    entry = centerEntry,
                    content = displayed(if (isLiveSlot && streamingThis) liveRun.content else centerEntry.content),
                    thinkingMs = if (isLiveSlot && streamingThis) liveRun.thinkingMs else centerEntry.thinkingMs,
                    rag = if (isLiveSlot) (liveRun?.rag ?: message.rag) else null,
                    isLiveStreaming = isLiveSlot && streamingThis,
                    counter = if (showCounter) "${initialPage + 1}/${deck.size}" else null,
                    isUser = isUser,
                    editing = false,
                    editDraft = "",
                    controller = controller,
                    onOpenAttachment = onOpenAttachment,
                    onEditDraft = {},
                    modifier = Modifier
                        .offset { IntOffset((curX - root.x).roundToInt(), (curY - root.y).roundToInt()) }
                        .width(IntrinsicSize.Max)
                        .widthIn(max = cardMaxW)
                        .heightIn(max = cardMaxH),
                )
            }
        }

    if (jsonOpen && message.hasRequestInfo) {
        var loadedJson by remember(message.id, message.timestamp) { mutableStateOf<String?>(null) }
        LaunchedEffect(message.id, message.timestamp) {
            val raw = controller.loadRequestInfo(message.id)
            if (raw.isEmpty()) jsonOpen = false else loadedJson = raw
        }
        loadedJson?.let { raw ->
            RequestJsonDialog(raw) { jsonOpen = false }
        }
    }
}

@Composable
private fun CarouselCard(
    message: ChatMessage,
    entry: ReplyVariant,
    content: String,
    thinkingMs: Long?,
    rag: com.bucket.chat.RetrievalInfo?,
    isLiveStreaming: Boolean,
    counter: String?,
    isUser: Boolean,
    editing: Boolean,
    editDraft: String,
    controller: ChatController,
    onOpenAttachment: ((Int) -> Unit)?,
    onEditDraft: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val s = Bucket.settings
    val store = controller.container.chats.attachmentStore
    val shape = bubbleShape(isUser)
    val bodyStyle = TextStyle(
        color = if (isUser) c.textPrimary else c.textSecondary,
        fontSize = d.fontBody,
        lineHeight = d.bodyLineHeight,
        lineBreak = LineBreak.Paragraph,
    )
    val thought = splitThinking(content)
    val showThought = thought.hasThinking && (s.showThinking || thought.answer.isEmpty())
    val hidePlaceholder = message.attachments.isNotEmpty() && content == store.label(message.attachments)
    var expanded by remember(entry.id) { mutableStateOf(false) }

    Column(
        modifier
            .clip(shape)
            .background(if (isUser) c.userBubbleBg else c.bgSecondary)
            .then(if (isUser) Modifier else Modifier.border(1.dp, c.borderPrimary, shape))
            .pressable {}
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (rag != null && s.showRag && !isUser && !editing) RagHeader(rag)
            if (!editing && message.decryptFailed.not() && entry.cipher == null && message.attachments.isNotEmpty()) {
                AttachmentList(message.attachments, store, bodyStyle.color, onOpenAttachment)
            }
            when {
                message.decryptFailed || entry.cipher != null -> {
                    Text("[could not decrypt this message]", style = bodyStyle.copy(color = c.danger))
                }
                editing -> {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    EndCursorTextField(
                        value = editDraft,
                        onValueChange = onEditDraft,
                        textStyle = bodyStyle,
                        cursorBrush = SolidColor(c.textPrimary),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).focusRequester(focus),
                    )
                }
                isLiveStreaming && content.isEmpty() -> {
                    Text("Generating…", color = c.textMuted, fontSize = 13.sp, fontStyle = FontStyle.Italic)
                }
                showThought -> {
                    val open = thought.open
                    val label = when {
                        open -> "thinking…"
                        thinkingMs != null -> "thought for ${formatThinkingDuration(thinkingMs)}"
                        else -> "thought"
                    }
                    Text(
                        (if (open || expanded) "▾ " else "▸ ") + label,
                        color = c.textMuted,
                        fontSize = 12.sp,
                        fontStyle = FontStyle.Italic,
                        modifier = Modifier.pressable { expanded = !expanded },
                    )
                    val showBody = (open || expanded) && thought.thinking.isNotEmpty() && s.showThinking
                    if (showBody) Text(formatted(thought.thinking, s.forceItalic), style = bodyStyle.copy(color = c.textMuted))
                    if (thought.answer.isNotEmpty()) {
                        if (showBody) Spacer(Modifier.size(bodyStyle.lineHeight.value.dp))
                        Text(formatted(thought.answer, s.forceItalic), style = bodyStyle)
                    }
                }
                !hidePlaceholder -> {
                    val displayText = if (!isUser && thought.hasThinking) thought.answer else content
                    Text(formatted(displayText, s.forceItalic), style = bodyStyle)
                }
            }
        }
        if (!editing) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(timeLabel(entry.timestamp), color = c.textMuted, fontSize = 11.sp)
                if (counter != null) Text(counter, color = c.textMuted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun CarouselArrow(dir: String, enabled: Boolean, onClick: () -> Unit) {
    val c = Bucket.colors
    Box(
        Modifier
            .size(38.dp)
            .alpha(if (enabled) 1f else 0.35f)
            .clip(CircleShape)
            .border(1.dp, c.accent, CircleShape)
            .pressable { if (enabled) onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(dir, color = c.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CarouselBtn(
    label: String,
    enabled: Boolean = true,
    danger: Boolean = false,
    filled: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = Bucket.colors
    val color = if (danger) c.danger else c.accent
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    Box(
        Modifier
            .heightIn(min = 40.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .then(if (filled) Modifier.background(color) else Modifier)
            .border(1.dp, color, shape)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { if (enabled) onClick() },
                onLongClick = if (enabled && onLongClick != null) onLongClick else null,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (filled) Color.White else color, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
internal fun RequestJsonDialog(raw: String, onClose: () -> Unit) {
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val formattedJson = remember(raw) {
        runCatching {
            val el = Json.parseToJsonElement(raw)
            prettyJson.encodeToString(JsonElement.serializer(), el).replace("\\n", "\n")
        }.getOrElse { raw }
    }
    val shape = RoundedCornerShape(Bucket.dimens.cardRadius)
    val rule = c.borderPrimary
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(Color(0x99000000)).pressable(onClose).padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .heightIn(max = 560.dp)
                    .clip(shape)
                    .background(c.bgSecondary)
                    .border(1.dp, c.borderPrimary, shape)
                    .pressable {},
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .drawBehind { drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Request JSON", color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Copy",
                            color = c.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.pressable {
                                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("request", formattedJson))) }
                            },
                        )
                        Text("×", color = c.textSecondary, fontSize = 20.sp, modifier = Modifier.pressable(onClose))
                    }
                }
                Text(
                    formattedJson,
                    color = c.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                )
            }
        }
    }
}
