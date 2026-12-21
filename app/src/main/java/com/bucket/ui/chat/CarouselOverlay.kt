package com.bucket.ui.chat

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.FloatDecayAnimationSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.generateDecayAnimationSpec
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.chat.GenerationRun
import com.bucket.chat.RetrievalInfo
import com.bucket.chat.formatThinkingDuration
import com.bucket.chat.splitThinking
import com.bucket.chat.visibleReplyText
import com.bucket.data.chat.ChatMessage
import com.bucket.data.chat.ReplyVariant
import com.bucket.data.chat.SUMMARY_PREFIX
import com.bucket.data.chat.VariantDeck
import com.bucket.data.chat.isSummaryMessage
import com.bucket.data.chat.summaryText
import com.bucket.prompt.RegexEngine
import com.bucket.prompt.RegexMode
import com.bucket.prompt.RegexPlacement
import com.bucket.ui.EndCursorTextField
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

private val RIP_EASING = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
private val SNAP_EASING = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

private enum class ArmedDelete { One, All }

private class ClampIntrinsicWidth(private val maxPx: Int) : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int =
        measurable.minIntrinsicWidth(height.coerceAtMost(8190)).coerceAtMost(maxPx)

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int =
        measurable.maxIntrinsicWidth(height.coerceAtMost(8190)).coerceAtMost(maxPx)
}

@Stable
private class CarouselAxis(initial: Float) {
    private val anim = Animatable(initial)
    private val dragState = mutableFloatStateOf(Float.NaN)

    private val dragging: Boolean get() = !dragState.floatValue.isNaN()

    val value: Float get() = if (dragging) dragState.floatValue else anim.value

    fun setDrag(v: Float) {
        dragState.floatValue = v
    }

    private suspend fun flushDrag() {
        if (dragging) {
            anim.snapTo(dragState.floatValue)
            dragState.floatValue = Float.NaN
        }
    }

    suspend fun snapTo(v: Float) {
        flushDrag()
        anim.snapTo(v)
    }

    suspend fun animateTo(v: Float, spec: AnimationSpec<Float>) {
        flushDrag()
        anim.animateTo(v, spec)
    }

    suspend fun animateDecay(v: Float, spec: DecayAnimationSpec<Float>) {
        flushDrag()
        anim.animateDecay(v, spec)
    }
}

private class ClampedDecaySpec(
    private val minValue: Float,
    private val maxValue: Float,
) : FloatDecayAnimationSpec {
    private val lambda = (1f - 0.994f) * 100f

    override val absVelocityThreshold: Float get() = 1f

    override fun getValueFromNanos(playTimeNanos: Long, initialValue: Float, initialVelocity: Float): Float {
        val t = playTimeNanos / 1_000_000_000f
        val raw = initialValue + initialVelocity / lambda * (1f - exp(-lambda * t))
        return raw.coerceIn(minValue, maxValue)
    }

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: Float, initialVelocity: Float): Float {
        val t = playTimeNanos / 1_000_000_000f
        return initialVelocity * exp(-lambda * t)
    }

    override fun getDurationNanos(initialValue: Float, initialVelocity: Float): Long {
        val speed = abs(initialVelocity)
        if (speed <= absVelocityThreshold) return 0L
        var seconds = ln(speed / absVelocityThreshold) / lambda
        if (maxValue > minValue) {
            val bound = if (initialVelocity > 0f) maxValue else minValue
            val distance = abs(bound - initialValue)
            if (distance > 0f) {
                val ratio = distance * lambda / speed
                if (ratio < 1f) {
                    val boundSeconds = -ln(1f - ratio) / lambda
                    if (boundSeconds < seconds) seconds = boundSeconds
                }
            } else {
                seconds = 0f
            }
        }
        if (seconds <= 0f) return 0L
        return (seconds * 1_000_000_000f).toLong()
    }

    override fun getTargetValue(initialValue: Float, initialVelocity: Float): Float {
        val d = getDurationNanos(initialValue, initialVelocity)
        return getValueFromNanos(d, initialValue, initialVelocity).coerceIn(minValue, maxValue)
    }
}

private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun interpolate3(x: Float, y0: Float, y1: Float, y2: Float): Float = when {
    x <= 0f -> y0
    x >= 2f -> y2
    x <= 1f -> lerp(y0, y1, x)
    else -> lerp(y1, y2, x - 1f)
}

private fun cardOpacity(x: Float): Float = when {
    x >= 2.5f -> 0f
    x <= 2f -> interpolate3(x, 1f, 0.6f, 0.3f)
    else -> lerp(0.3f, 0f, (x - 2f) / 0.5f)
}

private fun computeInitialPull(origin: BubbleOrigin?): Float {
    if (origin == null) return 0f
    val vpY = origin.viewportTop ?: return 0f
    val vpHeight = origin.viewportHeight ?: return 0f
    val by = origin.top
    val bh = origin.height
    if (bh <= vpHeight) return 0f
    val visTop = max(by, vpY)
    val visBot = min(by + bh, vpY + vpHeight)
    if (visBot <= visTop) return 0f
    val p = ((visTop + visBot) / 2f - by) / bh
    return (0.5f - p) * bh
}

@Composable
internal fun CarouselOverlay(
    message: ChatMessage,
    liveRun: GenerationRun?,
    isLastAssistant: Boolean,
    sending: Boolean,
    controller: ChatController,
    error: String? = null,
    depth: Int = 0,
    origin: BubbleOrigin? = null,
    onReady: () -> Unit = {},
    onRetry: () -> Unit,
    onRegenerate: () -> Unit,
    onOpenAttachment: ((Int) -> Unit)? = null,
    onClose: () -> Unit,
) {
    key(message.id) {
        CarouselOverlayBody(
            message = message,
            liveRun = liveRun,
            isLastAssistant = isLastAssistant,
            sending = sending,
            controller = controller,
            error = error,
            depth = depth,
            origin = origin,
            onReady = onReady,
            onRetry = onRetry,
            onRegenerate = onRegenerate,
            onOpenAttachment = onOpenAttachment,
            onClose = onClose,
        )
    }
}

@Composable
private fun CarouselOverlayBody(
    message: ChatMessage,
    liveRun: GenerationRun?,
    isLastAssistant: Boolean,
    sending: Boolean,
    controller: ChatController,
    error: String?,
    depth: Int,
    origin: BubbleOrigin?,
    onReady: () -> Unit,
    onRetry: () -> Unit,
    onRegenerate: () -> Unit,
    onOpenAttachment: ((Int) -> Unit)?,
    onClose: () -> Unit,
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val s = Bucket.settings
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val clipboard = LocalClipboard.current
    val screenW = with(density) { configuration.screenWidthDp.dp.toPx() }
    val screenH = with(density) { configuration.screenHeightDp.dp.toPx() }
    val standardMaxW = with(density) { (configuration.screenWidthDp.dp - 32.dp).toPx() } * d.bubbleMaxWidthFraction
    val peek = (screenW * 0.12f).roundToInt().toFloat()
    val kbLiftDown = with(density) { 40.dp.toPx() }
    val actionStackH = with(density) { 114.dp.toPx() }
    val gap16 = with(density) { 16.dp.toPx() }
    val slop6 = with(density) { 6.dp.toPx() }
    val slop10 = with(density) { 10.dp.toPx() }
    val animMs = s.carouselAnimMs.toInt().coerceAtLeast(0)
    val isUser = message.role == "user"
    val isSummary = message.isSummaryMessage
    val streamingThis = liveRun != null && liveRun.replaceMessageId == message.id
    val showCounter = !isUser && message.variants.isNotEmpty()
    val displayScripts by controller.container.regexScripts.observe().collectAsStateWithLifecycle(emptyList())

    val items = remember(message) { VariantDeck.deck(message) }
    val count = items.size
    val liveIndex = items.indexOfFirst { it.id == VariantDeck.LIVE_KEY }
    val initialLive = liveIndex.coerceIn(0, (count - 1).coerceAtLeast(0))

    val pos = remember { CarouselAxis(initialLive.toFloat()) }
    val enter = remember { Animatable(0f) }
    val pull = remember { CarouselAxis(0f) }
    val kb = remember { Animatable(0f) }

    var targetCenter by remember { mutableStateOf<Offset?>(null) }
    var overlayH by remember { mutableStateOf(screenH) }
    var centered by remember { mutableStateOf(initialLive) }
    var centeredKey by remember { mutableStateOf(items.getOrNull(initialLive)?.id) }
    var focusKey by remember { mutableStateOf<String?>(null) }
    var pendingFreshEdit by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var editDraft by remember { mutableStateOf("") }
    var armed by remember { mutableStateOf<ArmedDelete?>(null) }
    var jsonOpen by remember { mutableStateOf(false) }
    var errorDetailsJson by remember { mutableStateOf<String?>(null) }
    var belowActions by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    val cardHeights = remember { mutableStateMapOf<String, Int>() }

    val initialPull = remember(origin) { computeInitialPull(origin) }
    val cIndex = centered.coerceIn(0, (count - 1).coerceAtLeast(0))
    val centeredKeyForHeight = items.getOrNull(cIndex)?.id
    val cardH = centeredKeyForHeight?.let { cardHeights[it] } ?: 0
    val vh = overlayH
    val maxPull = if (cardH > vh) cardH / 2f else 0f
    val overflows = vh / 2f - cardH / 2f < actionStackH
    val originWidth = origin?.width?.takeIf { it > 0f } ?: standardMaxW
    val cardSpan = screenW / 2f + originWidth / 2f - peek
    val currentEntry = items.getOrNull(cIndex)
    val canEdit = currentEntry != null && currentEntry.cipher == null && !streamingThis
    val ready = targetCenter != null
    val canPrev = cIndex > 0
    val canNext = cIndex < count - 1
    val deleteLabel = when (armed) {
        ArmedDelete.All -> "Confirm all"
        ArmedDelete.One -> "Confirm"
        null -> "Delete"
    }

    fun onCardHeight(key: String, h: Int) {
        if (cardHeights[key] != h) cardHeights[key] = h
    }

    fun applyInitialPull(h: Int) {
        val max = if (overlayH > 0f && h > overlayH) (h - overlayH) / 2f else 0f
        val target = initialPull.coerceIn(-max, max)
        scope.launch {
            if (animMs <= 0) pull.snapTo(target)
            else pull.animateTo(target, tween(animMs, easing = RIP_EASING))
        }
    }

    fun displayed(raw: String): String =
        if (isUser) raw else RegexEngine.apply(raw, displayScripts, RegexPlacement.AiOutput, depth, RegexMode.Display)

    fun commitAndClose() {
        focusManager.clearFocus()
        val slot = pos.value.roundToInt().coerceIn(0, (count - 1).coerceAtLeast(0))
        if (slot != liveIndex) controller.selectVariant(message.id, slot)
        onClose()
    }

    fun snapToAction(target: Int) {
        val clamped = target.coerceIn(0, (count - 1).coerceAtLeast(0))
        scope.launch { pos.animateTo(clamped.toFloat(), tween(260, easing = SNAP_EASING)) }
        scope.launch { pull.animateTo(0f, tween(200)) }
        centered = clamped
        centeredKey = items.getOrNull(clamped)?.id
    }

    fun startEdit() {
        val item = items.getOrNull(cIndex) ?: return
        editDraft = if (isSummary) item.content.removePrefix(SUMMARY_PREFIX).trimStart() else item.content
        editing = true
    }

    fun saveEdit() {
        val item = items.getOrNull(cIndex)
        if (item == null) {
            editing = false
            return
        }
        val text = editDraft.trim()
        if (text.isEmpty()) {
            focusManager.clearFocus()
            editing = false
            return
        }
        controller.editEntry(message.id, cIndex, text) {
            focusManager.clearFocus()
            editing = false
        }
    }

    fun cancelEdit() {
        focusManager.clearFocus()
        editing = false
    }

    fun forkAction() {
        if (!canEdit) return
        focusKey = VariantDeck.LIVE_KEY
        controller.forkEntry(message.id, cIndex) { ok ->
            if (!ok && focusKey == VariantDeck.LIVE_KEY) focusKey = null
        }
    }

    fun freshAction() {
        if (!canEdit) return
        focusKey = VariantDeck.LIVE_KEY
        pendingFreshEdit = true
        controller.freshEntry(message.id) { ok ->
            if (!ok) {
                pendingFreshEdit = false
                if (focusKey == VariantDeck.LIVE_KEY) focusKey = null
            }
        }
    }

    fun copyLive() {
        scope.launch {
            val text = if (isSummary) message.summaryText() else message.content
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("message", text)))
        }
    }

    fun handleDeleteAll() {
        if (armed != ArmedDelete.All) {
            armed = ArmedDelete.All
            return
        }
        armed = null
        controller.deleteWholeMessage(message)
        onClose()
    }

    fun handleDelete() {
        if (armed != ArmedDelete.One) {
            armed = ArmedDelete.One
            return
        }
        armed = null
        val item = items.getOrNull(cIndex) ?: return
        if (items.size <= 1) {
            controller.deleteWholeMessage(message)
            onClose()
            return
        }
        val remaining = items.filter { it.id != item.id }
        val replacementIdx = min(cIndex, remaining.lastIndex)
        val replacementKey = remaining.getOrNull(replacementIdx)?.id
        if (replacementKey != null) focusKey = replacementKey
        controller.deleteEntry(message.id, cIndex) { ok ->
            if (!ok && focusKey == replacementKey) focusKey = null
        }
    }

    fun deleteAction() {
        if (armed == ArmedDelete.All) handleDeleteAll() else handleDelete()
    }

    val currentEditing by rememberUpdatedState(editing)
    val currentSpan by rememberUpdatedState(cardSpan)
    val currentMaxPull by rememberUpdatedState(maxPull)
    val currentSnapTo by rememberUpdatedState<(Int) -> Unit> { target -> snapToAction(target) }

    val imePx = WindowInsets.ime.getBottom(density)
    LaunchedEffect(imePx) {
        kb.animateTo(imePx.toFloat(), tween(250))
    }

    LaunchedEffect(ready) {
        if (ready) {
            onReady()
            if (animMs <= 0) enter.snapTo(1f)
            else enter.animateTo(1f, tween(animMs, easing = RIP_EASING))
        }
    }

    LaunchedEffect(items) {
        var desiredKey = focusKey
        if (desiredKey != null && items.none { it.id == desiredKey }) desiredKey = null
        if (desiredKey == null && centeredKey != null && items.any { it.id == centeredKey }) {
            desiredKey = centeredKey
        }
        if (desiredKey == null) {
            desiredKey = items.firstOrNull { it.id == VariantDeck.LIVE_KEY }?.id ?: items.firstOrNull()?.id
        }
        if (desiredKey != null) {
            if (desiredKey != centeredKey) pull.snapTo(0f)
            val idx = items.indexOfFirst { it.id == desiredKey }
            if (idx >= 0) {
                pos.snapTo(idx.toFloat())
                centered = idx
                centeredKey = desiredKey
            }
        }
        if (focusKey != null) focusKey = null
        if (pendingFreshEdit) {
            pendingFreshEdit = false
            editDraft = ""
            editing = true
        }
    }

    LaunchedEffect(armed) {
        if (armed != null) {
            delay(3000)
            armed = null
        }
    }

    LaunchedEffect(cIndex, message.id) {
        armed = null
    }

    LaunchedEffect(overflows, vh, cardH, kbLiftDown, actionStackH) {
        snapshotFlow {
            val kbHalf = maxOf(0f, kb.value - kbLiftDown * 2f) / 2f
            val bottom = vh / 2f + cardH / 2f + pull.value - kbHalf
            enter.value >= 1f &&
                !dragging &&
                overflows &&
                vh - bottom >= actionStackH
        }.distinctUntilChanged().collect { belowActions = it }
    }

    BackHandler {
        focusManager.clearFocus()
        editing = false
        controller.selectedMessageId = null
        onClose()
    }

    val sideFadeAlpha: () -> Float = {
        val kbHalf = maxOf(0f, kb.value - kbLiftDown * 2f) / 2f
        val open = vh - (vh / 2f + cardH / 2f + pull.value - kbHalf) >= actionStackH
        if (open && enter.value >= 1f) 0f else enter.value
    }

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(c.bgPrimary.copy(alpha = 0.85f * enter.value)) }
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    val sz = coords.size
                    if (sz.width > 0 && sz.height > 0) {
                        val p = coords.positionInRoot()
                        val next = Offset(p.x + sz.width / 2f, p.y + sz.height / 2f)
                        if (targetCenter != next) targetCenter = next
                        val h = sz.height.toFloat()
                        if (overlayH != h) overlayH = h
                    }
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val pointerId = down.id
                    val start = down.position
                    val editingNow = currentEditing
                    var axis = 0
                    var anchor = pos.value.roundToInt().toFloat()
                    var pullAnchor = pull.value
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var upChange: PointerInputChange? = null
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                upChange = change
                                tracker.addPosition(change.uptimeMillis, change.position)
                                break
                            }
                            val dx = change.position.x - start.x
                            val dy = change.position.y - start.y
                            tracker.addPosition(change.uptimeMillis, change.position)
                            if (editingNow && axis == 0) {
                                if (abs(dy) > slop10 && abs(dy) > abs(dx)) {
                                    axis = 2
                                    dragging = true
                                    anchor = pos.value.roundToInt().toFloat()
                                    pullAnchor = pull.value
                                } else {
                                    continue
                                }
                            }
                            if (!editingNow && axis == 0 && (abs(dx) > slop6 || abs(dy) > slop6)) {
                                axis = if (abs(dx) >= abs(dy)) 1 else 2
                                dragging = true
                            }
                            when (axis) {
                                1 -> {
                                    pos.setDrag(anchor - dx / currentSpan)
                                    change.consume()
                                }
                                2 -> {
                                    val max = currentMaxPull
                                    pull.setDrag((pullAnchor + dy).coerceIn(-max, max))
                                    change.consume()
                                }
                            }
                        }
                        val up = upChange ?: return@awaitEachGesture
                        val dx = up.position.x - start.x
                        val velocity = tracker.calculateVelocity()
                        if (axis == 2) {
                            val max = currentMaxPull
                            val spec = ClampedDecaySpec(-max, max).generateDecayAnimationSpec<Float>()
                            up.consume()
                            scope.launch { pull.animateDecay(velocity.y, spec) }
                        } else if (axis == 1) {
                            val delta = (dx / currentSpan).roundToInt()
                            val target = anchor.roundToInt() - delta
                            up.consume()
                            currentSnapTo(target)
                        }
                    } finally {
                        dragging = false
                    }
                }
            },
    ) {
        Box(
            Modifier
                .matchParentSize()
                .then(if (!editing) Modifier.pressable { commitAndClose() } else Modifier),
        )

        if (ready) {
            val visualCenter by remember { derivedStateOf { pos.value.roundToInt() } }
            val lo = maxOf(0, cIndex - 2)
            val hi = minOf(count, cIndex + 3)
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val kbLift = maxOf(0f, kb.value - kbLiftDown * 2f)
                        translationY = -kbLift / 2f
                    },
            ) {
                for (i in lo until hi) {
                    val item = items[i]
                    val isLive = item.id == VariantDeck.LIVE_KEY
                    val liveStreaming = isLive && streamingThis
                    val itemShownContent = remember(item.content, displayScripts, depth, isUser, isSummary) {
                        if (isSummary) item.content.removePrefix(SUMMARY_PREFIX).trimStart() else displayed(item.content)
                    }
                    val liveRaw = if (liveStreaming) liveRun.content else ""
                    val liveShown = remember(liveRaw, displayScripts, depth, isUser) {
                        displayed(liveRaw)
                    }
                    val liveStreamText = if (liveStreaming) liveShown else null
                    key(item.id) {
                        CarouselCardLayer(
                            message = message,
                            item = item,
                            itemContent = itemShownContent,
                            itemRag = if (isLive) message.rag else null,
                            liveStreamText = liveStreamText,
                            liveRag = if (isLive) liveRun?.rag else null,
                            livePhase = if (isLive) liveRun?.phase else null,
                            index = i,
                            maxW = standardMaxW,
                            screenW = screenW,
                            peek = peek,
                            gap16 = gap16,
                            pos = pos,
                            enter = enter,
                            pull = pull,
                            origin = origin,
                            targetCenter = targetCenter,
                            vh = vh,
                            onHeight = { key, h -> onCardHeight(key, h) },
                            onInitialPull = { h -> applyInitialPull(h) },
                            zIndex = -abs(i - visualCenter).toFloat(),
                            counter = if (showCounter) "${i + 1}/$count" else null,
                            isUser = isUser,
                            isSummary = isSummary,
                            editing = editing && i == cIndex,
                            editDraft = editDraft,
                            onEditDraft = { editDraft = it },
                            controller = controller,
                            onOpenAttachment = onOpenAttachment,
                            actions = if (i == cIndex && cardH > 0 && !overflows && !editing) {
                                {
                                    CarouselActions(
                                        active = true,
                                        canPrev = canPrev,
                                        canNext = canNext,
                                        canEdit = canEdit,
                                        streamingThis = streamingThis,
                                        canRegenerate = isLastAssistant,
                                        sending = sending,
                                        jsonEnabled = message.hasRequestInfo && !streamingThis,
                                        deleteLabel = deleteLabel,
                                        armedFilled = armed != null,
                                        onPrev = { snapToAction(cIndex - 1) },
                                        onNext = { snapToAction(cIndex + 1) },
                                        onEdit = { startEdit() },
                                        onFork = { forkAction() },
                                        onFresh = { freshAction() },
                                        onStop = { controller.stop() },
                                        onRegenerate = onRegenerate,
                                        onCopy = { copyLive() },
                                        onJson = { jsonOpen = true },
                                        onDelete = { deleteAction() },
                                        onDeleteLong = { handleDeleteAll() },
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }

        Box(
            Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(top = 40.dp, start = 20.dp, end = 20.dp)
                .graphicsLayer { alpha = enter.value },
            contentAlignment = Alignment.TopEnd,
        ) {
            Text(
                "Close",
                color = c.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .pressable { commitAndClose() }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }

        if (error != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(top = 80.dp, start = 24.dp, end = 24.dp)
                    .graphicsLayer { alpha = enter.value },
            ) {
                ErrorBubble(
                    text = error,
                    maxWidth = with(density) { standardMaxW.toDp() },
                    onRetry = onRetry,
                    onDetails = controller.lastErrorRequest?.let { json -> { errorDetailsJson = json } },
                    onDismiss = controller::dismissError,
                    centered = true,
                )
            }
        }

        if (overflows && !editing) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 4.dp)
                    .graphicsLayer { alpha = sideFadeAlpha() },
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CarouselArrow("‹", enabled = canPrev, active = !belowActions) { snapToAction(cIndex - 1) }
                    CarouselBtn("Edit", enabled = canEdit, active = !belowActions) { startEdit() }
                    CarouselBtn("Fork", enabled = canEdit, active = !belowActions) { forkAction() }
                    CarouselBtn("Fresh", enabled = canEdit, active = !belowActions) { freshAction() }
                }
            }
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 4.dp)
                    .graphicsLayer { alpha = sideFadeAlpha() },
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CarouselArrow("›", enabled = canNext, active = !belowActions) { snapToAction(cIndex + 1) }
                    if (streamingThis) {
                        CarouselBtn("Stop", danger = true, active = !belowActions) { controller.stop() }
                    } else if (isLastAssistant) {
                        CarouselBtn("Regen", enabled = !sending, active = !belowActions) { onRegenerate() }
                    }
                    CarouselBtn("Copy", active = !belowActions) { copyLive() }
                    CarouselBtn("JSON", enabled = message.hasRequestInfo && !streamingThis, active = !belowActions) {
                        jsonOpen = true
                    }
                    CarouselBtn(
                        label = deleteLabel,
                        enabled = !streamingThis,
                        active = !belowActions,
                        danger = true,
                        filled = armed != null,
                        onLongClick = { handleDeleteAll() },
                    ) {
                        deleteAction()
                    }
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .offset {
                        IntOffset(
                            0,
                            (vh / 2f + cardH / 2f + pull.value + 12.dp.toPx()).roundToInt(),
                        )
                    }
                    .graphicsLayer {
                        val open = enter.value >= 1f &&
                            vh - (vh / 2f + cardH / 2f + pull.value) >= actionStackH
                        alpha = if (open) enter.value else 0f
                    },
                contentAlignment = Alignment.TopCenter,
            ) {
                CarouselActions(
                    active = belowActions,
                    canPrev = canPrev,
                    canNext = canNext,
                    canEdit = canEdit,
                    streamingThis = streamingThis,
                    canRegenerate = isLastAssistant,
                    sending = sending,
                    jsonEnabled = message.hasRequestInfo && !streamingThis,
                    deleteLabel = deleteLabel,
                    armedFilled = armed != null,
                    onPrev = { snapToAction(cIndex - 1) },
                    onNext = { snapToAction(cIndex + 1) },
                    onEdit = { startEdit() },
                    onFork = { forkAction() },
                    onFresh = { freshAction() },
                    onStop = { controller.stop() },
                    onRegenerate = onRegenerate,
                    onCopy = { copyLive() },
                    onJson = { jsonOpen = true },
                    onDelete = { deleteAction() },
                    onDeleteLong = { handleDeleteAll() },
                )
            }
        }

        if (editing) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .offset {
                        val kbHalf = maxOf(0f, kb.value - kbLiftDown * 2f) / 2f
                        IntOffset(
                            0,
                            (vh / 2f + cardH / 2f + pull.value - kbHalf + 12.dp.toPx()).roundToInt(),
                        )
                    }
                    .graphicsLayer {
                        val kbHalf = maxOf(0f, kb.value - kbLiftDown * 2f) / 2f
                        val open = vh - (vh / 2f + cardH / 2f + pull.value - kbHalf) >= actionStackH
                        alpha = if (open) enter.value else 0f
                    },
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CarouselBtn("Save", active = belowActions || !overflows) { saveEdit() }
                    CarouselBtn("Cancel", danger = true, active = belowActions || !overflows) { cancelEdit() }
                }
            }
            if (overflows) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 4.dp)
                        .graphicsLayer { alpha = sideFadeAlpha() },
                ) {
                    CarouselBtn("Save", active = !belowActions) { saveEdit() }
                }
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 4.dp)
                        .graphicsLayer { alpha = sideFadeAlpha() },
                ) {
                    CarouselBtn("Cancel", danger = true, active = !belowActions) { cancelEdit() }
                }
            }
        }
    }

    errorDetailsJson?.let { raw ->
        RequestJsonDialog(raw) { errorDetailsJson = null }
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
private fun CarouselActions(
    active: Boolean,
    canPrev: Boolean,
    canNext: Boolean,
    canEdit: Boolean,
    streamingThis: Boolean,
    canRegenerate: Boolean,
    sending: Boolean,
    jsonEnabled: Boolean,
    deleteLabel: String,
    armedFilled: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onEdit: () -> Unit,
    onFork: () -> Unit,
    onFresh: () -> Unit,
    onStop: () -> Unit,
    onRegenerate: () -> Unit,
    onCopy: () -> Unit,
    onJson: () -> Unit,
    onDelete: () -> Unit,
    onDeleteLong: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CarouselArrow("‹", enabled = canPrev, active = active, onClick = onPrev)
            CarouselBtn("Edit", enabled = canEdit, active = active, onClick = onEdit)
            CarouselBtn("Fork", enabled = canEdit, active = active, onClick = onFork)
            CarouselBtn("Fresh", enabled = canEdit, active = active, onClick = onFresh)
            CarouselArrow("›", enabled = canNext, active = active, onClick = onNext)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (streamingThis) {
                CarouselBtn("Stop", active = active, danger = true, onClick = onStop)
            } else if (canRegenerate) {
                CarouselBtn("Regen", enabled = !sending, active = active, onClick = onRegenerate)
            }
            CarouselBtn("Copy", active = active, onClick = onCopy)
            CarouselBtn("JSON", enabled = jsonEnabled, active = active, onClick = onJson)
            CarouselBtn(
                label = deleteLabel,
                enabled = !streamingThis,
                active = active,
                danger = true,
                filled = armedFilled,
                onLongClick = onDeleteLong,
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun CarouselCardLayer(
    message: ChatMessage,
    item: ReplyVariant,
    itemContent: String,
    itemRag: RetrievalInfo?,
    liveStreamText: String?,
    liveRag: RetrievalInfo?,
    livePhase: String?,
    index: Int,
    maxW: Float,
    screenW: Float,
    peek: Float,
    gap16: Float,
    pos: CarouselAxis,
    enter: Animatable<Float, AnimationVector1D>,
    pull: CarouselAxis,
    origin: BubbleOrigin?,
    targetCenter: Offset?,
    vh: Float,
    onHeight: (String, Int) -> Unit,
    onInitialPull: (Int) -> Unit,
    zIndex: Float,
    counter: String?,
    isUser: Boolean,
    isSummary: Boolean,
    editing: Boolean,
    editDraft: String,
    onEditDraft: (String) -> Unit,
    controller: ChatController,
    onOpenAttachment: ((Int) -> Unit)?,
    actions: (@Composable () -> Unit)?,
) {
    val density = LocalDensity.current
    val gap12 = with(density) { 12.dp.toPx() }
    val maxWDp = with(density) { maxW.toDp() }
    var cardW by remember { mutableStateOf(0) }
    var cardH by remember { mutableStateOf(0) }
    var synced by remember { mutableStateOf(false) }

    Box(
        Modifier
            .fillMaxSize()
            .zIndex(zIndex)
            .graphicsLayer {
                val rel = index - pos.value
                val absRel = abs(rel)
                val sign = if (rel >= 0f) 1f else -1f
                val w = if (cardW > 0) cardW.toFloat() else maxW
                val span = screenW / 2f + w / 2f - peek
                var restX = 0f
                if (rel != 0f) {
                    restX = rel * span
                    if (absRel > 1f) restX = sign * (span + (absRel - 1f) * (w + gap16))
                }
                val scale = interpolate3(absRel, 1f, 0.86f, 0.74f)
                val opacity = cardOpacity(absRel)
                val es = 1f - enter.value
                var enterDx = 0f
                var enterTy = 0f
                var enterScale = 1f
                if (rel == 0f) {
                    if (origin != null && origin.width > 0f && targetCenter != null) {
                        enterDx = (origin.centerX - targetCenter.x) * es
                        enterTy = (origin.centerY - targetCenter.y) * es
                    } else {
                        enterDx = -screenW * 0.08f * es
                        enterTy = screenW * 0.18f * es
                        enterScale = 1f - 0.06f * es
                    }
                } else {
                    enterDx = sign * (peek + gap16) * es
                }
                translationX = restX + enterDx
                translationY = enterTy + pull.value
                scaleX = scale * enterScale
                scaleY = scale * enterScale
                alpha = opacity
            },
        contentAlignment = Alignment.Center,
    ) {
        Layout(
            content = {
                CarouselCard(
                    message = message,
                    item = item,
                    content = itemContent,
                    itemRag = itemRag,
                    liveStreamText = liveStreamText,
                    liveRag = liveRag,
                    livePhase = livePhase,
                    counter = counter,
                    isUser = isUser,
                    isSummary = isSummary,
                    editing = editing,
                    editDraft = editDraft,
                    controller = controller,
                    onOpenAttachment = onOpenAttachment,
                    onEditDraft = onEditDraft,
                    scrim = {
                        val rel = index - pos.value
                        interpolate3(abs(rel), 0f, 0.45f, 0.7f)
                    },
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) {
                                val w = coords.size.width
                                val h = coords.size.height
                                if (w > 0 && w != cardW) cardW = w
                                if (h > 0) {
                                    if (h != cardH) cardH = h
                                    if (!synced) {
                                        synced = true
                                        onInitialPull(h)
                                    }
                                    onHeight(item.id, h)
                                }
                            }
                        }
                        .then(
                            if (editing) Modifier.width(maxWDp)
                            else Modifier.width(IntrinsicSize.Max).widthIn(max = maxWDp).then(ClampIntrinsicWidth(maxW.roundToInt())),
                        ),
                )
            },
        ) { measurables, constraints ->
            val placeable = measurables.first().measure(
                constraints.copy(
                    minWidth = 0,
                    minHeight = 0,
                    maxHeight = Constraints.Infinity,
                ),
            )
            val h = placeable.height.coerceAtMost(constraints.maxHeight)
            layout(placeable.width, h) {
                placeable.place(0, (h - placeable.height) / 2)
            }
        }

        if (actions != null && cardH > 0) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .offset { IntOffset(0, (vh / 2f + cardH / 2f + gap12).roundToInt()) },
                contentAlignment = Alignment.TopCenter,
            ) {
                actions()
            }
        }
    }
}

@Composable
private fun CarouselCard(
    message: ChatMessage,
    item: ReplyVariant,
    content: String,
    itemRag: RetrievalInfo?,
    liveStreamText: String?,
    liveRag: RetrievalInfo?,
    livePhase: String?,
    counter: String?,
    isUser: Boolean,
    isSummary: Boolean,
    editing: Boolean,
    editDraft: String,
    controller: ChatController,
    onOpenAttachment: ((Int) -> Unit)?,
    onEditDraft: (String) -> Unit,
    scrim: () -> Float,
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
    val showTyping = liveStreamText != null && liveStreamText.isEmpty()
    val displayContent = liveStreamText ?: content
    val cardRag = if (item.id == VariantDeck.LIVE_KEY && s.showRag) {
        if (liveStreamText != null) liveRag else itemRag
    } else {
        null
    }
    val thought = splitThinking(displayContent)
    val thoughtDuration = if (liveStreamText != null) null else item.thinkingMs
    val showThoughtBlock = thought.hasThinking && (s.showThinking || thought.answer.isEmpty())
    val hidePlaceholder = message.attachments.isNotEmpty() && displayContent == store.label(message.attachments)
    var expanded by remember { mutableStateOf(false) }
    var thinkElapsed by remember { mutableStateOf(0L) }

    val thinking = liveStreamText != null && thought.open && !editing
    LaunchedEffect(thinking) {
        if (!thinking) {
            thinkElapsed = 0L
            return@LaunchedEffect
        }
        val start = System.currentTimeMillis()
        thinkElapsed = 0L
        while (true) {
            delay(500)
            thinkElapsed = System.currentTimeMillis() - start
        }
    }

    Box(
        modifier
            .clip(shape)
            .background(if (isUser) c.userBubbleBg else c.bgSecondary)
            .then(if (isUser) Modifier else Modifier.border(1.dp, if (isSummary) c.accent else c.borderPrimary, shape)),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            if (editing) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                EndCursorTextField(
                    value = editDraft,
                    onValueChange = onEditDraft,
                    textStyle = bodyStyle,
                    cursorBrush = SolidColor(c.textPrimary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp)
                        .focusRequester(focus),
                )
            } else {
                if (cardRag != null) RagHeader(cardRag)
                if (!message.decryptFailed && item.cipher == null && message.attachments.isNotEmpty()) {
                    AttachmentList(message.attachments, store, bodyStyle.color, onOpenAttachment)
                }
                when {
                    message.decryptFailed || item.cipher != null -> {
                        Text("[could not decrypt this message]", style = bodyStyle.copy(color = c.danger))
                    }
                    isSummary -> {
                        Text("Summary", color = c.textMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        if (displayContent.isNotBlank()) {
                            Text(
                                formatted(displayContent, s.forceItalic),
                                style = bodyStyle.copy(color = c.textMuted),
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    showTyping -> {
                        if (livePhase == "rag" && cardRag == null) {
                            Text("rag…", color = c.textMuted, fontSize = 12.sp, fontStyle = FontStyle.Italic)
                        } else {
                            TypingDots(bodyStyle.color)
                        }
                    }
                    showThoughtBlock -> {
                        val showBody = (thought.open || expanded) && thought.thinking.isNotEmpty() && s.showThinking
                        val label = when {
                            thought.open -> "thinking… ${formatThinkingDuration(thinkElapsed)}"
                            thoughtDuration != null -> "thought for ${formatThinkingDuration(thoughtDuration)}"
                            else -> "thought"
                        }
                        Text(
                            (if (thought.open || expanded) "▾ " else "▸ ") + label,
                            color = c.textMuted,
                            fontSize = 12.sp,
                            fontStyle = FontStyle.Italic,
                            modifier = Modifier.pressable { expanded = !expanded },
                        )
                        if (showBody) {
                            Text(
                                formatted(thought.thinking, s.forceItalic),
                                style = bodyStyle.copy(color = c.textMuted),
                            )
                        }
                        if (thought.answer.isNotEmpty()) {
                            val answer = if (showBody) "\n\n${thought.answer}" else thought.answer
                            Text(formatted(answer, s.forceItalic), style = bodyStyle)
                        }
                    }
                    !hidePlaceholder -> {
                        Text(
                            formatted(visibleReplyText(displayContent, s.showThinking), s.forceItalic),
                            style = bodyStyle,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(timeLabel(item.timestamp), color = c.textMuted, fontSize = 11.sp)
                    if (counter != null) {
                        Text(
                            counter,
                            color = c.textMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        }
        Box(
            Modifier
                .matchParentSize()
                .drawBehind { drawRect(c.bgPrimary.copy(alpha = 0.85f * scrim())) },
        )
    }
}

@Composable
private fun TypingDots(color: Color) {
    val transition = rememberInfiniteTransition(label = "carouselTyping")
    Row(
        Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { i ->
            val alpha by transition.animateFloat(
                initialValue = 0.3f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(400),
                    repeatMode = RepeatMode.Reverse,
                    initialStartOffset = StartOffset(i * 200),
                ),
                label = "dot$i",
            )
            Box(
                Modifier
                    .size(7.dp)
                    .alpha(alpha)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

@Composable
private fun CarouselArrow(
    dir: String,
    enabled: Boolean,
    active: Boolean = true,
    onClick: () -> Unit,
) {
    val c = Bucket.colors
    Box(
        Modifier
            .padding(horizontal = 4.dp)
            .size(38.dp)
            .alpha(if (enabled) 1f else 0.35f)
            .clip(CircleShape)
            .border(1.dp, c.accent, CircleShape)
            .then(if (enabled && active) Modifier.pressable(onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(dir, color = c.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CarouselBtn(
    label: String,
    enabled: Boolean = true,
    active: Boolean = true,
    danger: Boolean = false,
    filled: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = Bucket.colors
    val color = if (danger) c.danger else c.accent
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .heightIn(min = 40.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .then(if (filled) Modifier.background(color) else Modifier)
            .border(1.dp, color, shape)
            .then(
                if (enabled && active) {
                    Modifier.combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { if (enabled) onClick() },
                        onLongClick = if (onLongClick != null) onLongClick else null,
                    )
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (filled) Color.White else color,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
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
