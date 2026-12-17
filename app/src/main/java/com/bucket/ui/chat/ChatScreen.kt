package com.bucket.ui.chat

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.chat.GenerationRun
import com.bucket.data.chat.ChatMessage
import com.bucket.data.chat.isSummaryMessage
import com.bucket.data.db.KvEntity
import com.bucket.data.rag.MEMORY_MIN_MESSAGES_FOR_BACKFILL
import com.bucket.data.rag.getMemoryConfig
import com.bucket.data.rag.memoryScopeId
import com.bucket.prompt.RegexEngine
import com.bucket.prompt.RegexMode
import com.bucket.prompt.RegexPlacement
import com.bucket.ui.EndCursorTextField
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val DOUBLE_TAP_DELAY_MS = 300L

private sealed interface Row {
    val key: String

    data class Message(val m: ChatMessage, val live: GenerationRun?) : Row {
        override val key get() = m.id
    }

    data class Live(val run: GenerationRun) : Row {
        override val key get() = "__streaming__"
    }

    data object Typing : Row {
        override val key get() = "__typing__"
    }

    data class Error(val text: String) : Row {
        override val key get() = "__error__"
    }

}

@Composable
fun ChatScreen(
    controller: ChatController,
    run: GenerationRun?,
    error: String?,
    summarizing: Boolean = false,
    warnings: List<String> = emptyList(),
    keyboardVisible: Boolean,
    guard: (() -> Unit) -> Unit,
    onToast: (String) -> Unit,
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val s = Bucket.settings
    val density = LocalDensity.current
    val ch = controller.character
    val listState = rememberLazyListState()
    var following by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val attach = rememberAttachmentComposer(controller.container.chats.attachmentStore)
    LaunchedEffect(attach.error) {
        val err = attach.error ?: return@LaunchedEffect
        onToast(err)
        attach.dismissError()
    }
    var inputBarHeight by remember { mutableStateOf(64.dp) }
    val expandedThoughts = remember { mutableStateMapOf<String, Boolean>() }
    val bubbleOrigins = remember { mutableStateMapOf<String, BubbleOrigin>() }
    var viewportOrigin by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    val qcs = controller.quickCharacters
    val selectedQc = controller.selectedQc
    val sending = run != null || controller.isBusy()
    val messages = controller.displayed
    val displayScripts by controller.container.regexScripts.observe().collectAsStateWithLifecycle(emptyList())
    val depthById = remember(messages) {
        messages.withIndex().associate { (i, m) -> m.id to (messages.lastIndex - i) }
    }
    val summaryDetails = remember(messages) {
        val out = mutableMapOf<String, String>()
        var start = 0
        messages.forEachIndexed { idx, m ->
            if (m.isSummaryMessage) {
                val covered = messages.subList(start, idx).filterNot { it.isSummaryMessage }
                out[m.id] = if (covered.isEmpty()) {
                    dateTimeLabel(m.timestamp)
                } else {
                    val count = "${covered.size} message" + if (covered.size == 1) "" else "s"
                    val first = dateTimeLabel(covered.first().timestamp)
                    val last = dateTimeLabel(covered.last().timestamp)
                    if (covered.size == 1 || first == last) "$count · $first" else "$count · $first – $last"
                }
                start = idx + 1
            }
        }
        out
    }

    val rows: List<Row> = buildList {
        error?.let { add(Row.Error(it)) }
        val replaceId = run?.replaceMessageId
        if (run != null && replaceId == null) add(if (run.content.isEmpty()) Row.Typing else Row.Live(run))
        messages.asReversed().forEach { add(Row.Message(it, run?.takeIf { _ -> it.id == replaceId })) }
    }
    val lastAssistantId = messages.lastOrNull()?.takeIf { it.role == "assistant" && !it.isSummaryMessage }?.id

    val group = controller.isGroup
    val members = controller.members
    val selectedMember = controller.selectedMember
    val canRequest = controller.canRequest

    fun speakerOf(m: ChatMessage?, live: GenerationRun?): Speaker? {
        if (m?.role == "user") return null
        if (group) {
            if (m == null) return live?.let { Speaker(it.label, it.icon) }
            return m.characterId.takeIf { it.isNotEmpty() }?.let { id -> members.firstOrNull { it.id == id } }?.let { Speaker(it.name, it.icon) }
        }
        if (m != null && m.characterId.isNotEmpty() && m.speakerName.isNotEmpty()) return Speaker(m.speakerName, "")
        if (qcs.isEmpty()) return null
        if (m == null) return live?.let { Speaker(it.label, it.icon) }
        val qc = m.characterId.takeIf { it.isNotEmpty() }?.let { id -> qcs.firstOrNull { it.id == id } }
        if (qc != null) return Speaker(qc.name, qc.icon)
        return ch?.let { Speaker(it.name, it.icon) }
    }

    val lastUserMessageId = messages.lastOrNull { it.role == "user" }?.id
    LaunchedEffect(lastUserMessageId) {
        if (lastUserMessageId != null) {
            following = true
            listState.scrollToItem(0)
        }
    }
    val generating = run != null
    LaunchedEffect(generating) {
        if (generating) {
            following = true
            listState.scrollToItem(0)
        } else if (following) {
            listState.scrollToItem(0)
        }
    }
    LaunchedEffect(rows.size, run?.content) {
        if (following && !listState.isScrollInProgress) listState.scrollToItem(0)
    }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) {
                controller.selectedMessageId = null
                following = false
            }
        }
    }
    val showGoDown by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 120 } }

    var lastSendTap by remember { mutableLongStateOf(0L) }
    var sendJob by remember { mutableStateOf<Job?>(null) }
    fun onSendPress() {
        val now = System.currentTimeMillis()
        if (now - lastSendTap < DOUBLE_TAP_DELAY_MS) {
            lastSendTap = 0
            sendJob?.cancel()
            sendJob = null
            guard { controller.continueReply() }
            return
        }
        lastSendTap = now
        sendJob?.cancel()
        val text = controller.input
        sendJob = scope.launch {
            delay(DOUBLE_TAP_DELAY_MS)
            sendJob = null
            guard {
                val atts = attach.takePending()
                controller.send(text, atts) { controller.input = "" }
            }
        }
    }

    var lastSelectorTap by remember { mutableStateOf("" to 0L) }
    fun selectorPress(key: String, speakerId: String?) {
        val now = System.currentTimeMillis()
        if (group) speakerId?.let(controller::selectMember) else controller.selectQc(speakerId)
        if (lastSelectorTap.first == key && now - lastSelectorTap.second < DOUBLE_TAP_DELAY_MS) {
            lastSelectorTap = "" to 0L
            guard { controller.continueReply(explicit = true, speakerId = speakerId) }
            return
        }
        lastSelectorTap = key to now
    }

    var backfillRequest by remember { mutableStateOf<BackfillRequest?>(null) }
    var checkedBackfill by remember { mutableStateOf<String?>(null) }
    var errorDetailsJson by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(messages, controller.sessionId, controller.character?.id) {
        val sid = controller.sessionId ?: return@LaunchedEffect
        val character = controller.character ?: return@LaunchedEffect
        if (controller.isGroup || messages.size < MEMORY_MIN_MESSAGES_FOR_BACKFILL) return@LaunchedEffect
        if (checkedBackfill == sid) return@LaunchedEffect
        checkedBackfill = sid
        val container = controller.container
        val askedKey = "memoryBackfillAsked:$sid"
        if (container.db.kvDao().get(askedKey) != null) return@LaunchedEffect
        val settings = container.memories.loadSettings(character.id)
        if (!settings.enabled) return@LaunchedEffect
        val config = container.prompts.load()
        val scopeId = memoryScopeId(getMemoryConfig(settings, config).scope, character.id, sid)
        if (container.memories.memoryCount(scopeId) > 0) return@LaunchedEffect
        container.db.kvDao().put(KvEntity(askedKey, "1"))
        backfillRequest = BackfillRequest(sid, character.name, scopeId, settings, config, messages)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(c.bgPrimary)) {
            ChatHeader(controller, onHistory = { controller.historyOpen = true })

            BoxWithConstraints(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached && coords.size.height > 0) {
                            val p = coords.positionInRoot()
                            val next = p.y to coords.size.height.toFloat()
                            if (viewportOrigin != next) viewportOrigin = next
                        }
                    },
            ) {
                val bubbleMax = (maxWidth - 32.dp) * d.bubbleMaxWidthFraction
                if (rows.isEmpty() && controller.loaded) {
                    EmptyState(controller.title, group)
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        state = listState,
                        reverseLayout = true,
                        verticalArrangement = Arrangement.Top,
                        contentPadding = PaddingValues(16.dp),
                    ) {
                        items(rows, key = { it.key }) { row ->
                            when (row) {
                                is Row.Message -> {
                                    val m = row.m
                                    val live = row.live
                                    if (live != null && live.content.isEmpty()) {
                                        TypingBubble(live)
                                    } else {
                                        val effective = if (live != null) m.copy(content = live.content, thinkingMs = live.thinkingMs, rag = live.rag) else m
                                        val depth = if (live != null) 0 else depthById[m.id] ?: 0
                                        val shown = remember(m.id, effective.content, depth, displayScripts) {
                                            if (effective.role == "user") effective.content
                                            else RegexEngine.apply(effective.content, displayScripts, RegexPlacement.AiOutput, depth, RegexMode.Display)
                                        }
                                        MessageRow(
                                            m = effective,
                                            displayContent = shown,
                                            live = live,
                                            rag = live?.rag ?: m.rag,
                                            speaker = if (m.isSummaryMessage) null else speakerOf(m, null),
                                            summaryDetail = summaryDetails[m.id],
                                            isLastAssistant = m.id == lastAssistantId,
                                            sending = sending,
                                            controller = controller,
                                            expanded = expandedThoughts[m.id] == true,
                                            onToggle = { expandedThoughts[m.id] = expandedThoughts[m.id] != true },
                                            onCopy = {
                                                val textToCopy = if (m.role != "user") com.bucket.chat.visibleReplyText(m.content, s.showThinking) else m.content
                                                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("message", textToCopy))) }
                                                controller.selectedMessageId = null
                                            },
                                            onRegenerate = { guard(controller::regenerate) },
                                            onOpenAttachment = { idx -> controller.viewerTarget = m.id to idx },
                                            hidden = controller.carouselMessageId == m.id && controller.carouselReady,
                                            onMeasureBubble = { bubbleOrigins[m.id] = it },
                                            onOpenCarousel = {
                                                val vp = viewportOrigin
                                                controller.openCarousel(
                                                    m.id,
                                                    bubbleOrigins[m.id]?.copy(
                                                        viewportTop = vp?.first,
                                                        viewportHeight = vp?.second,
                                                    ),
                                                )
                                            },
                                            maxWidth = bubbleMax,
                                        )
                                    }
                                }
                                is Row.Live -> {
                                    val shown = remember(row.run.content, displayScripts) {
                                        RegexEngine.apply(row.run.content, displayScripts, RegexPlacement.AiOutput, 0, RegexMode.Display)
                                    }
                                    MessageRow(
                                        m = ChatMessage("__streaming__", "assistant", row.run.content, 0, row.run.thinkingMs, rag = row.run.rag),
                                        displayContent = shown,
                                        live = row.run,
                                        rag = row.run.rag,
                                        speaker = speakerOf(null, row.run),
                                        isLastAssistant = false,
                                        sending = true,
                                        controller = controller,
                                        expanded = expandedThoughts["__live__"] == true,
                                        onToggle = { expandedThoughts["__live__"] = expandedThoughts["__live__"] != true },
                                        onCopy = {},
                                        onRegenerate = {},
                                        maxWidth = bubbleMax,
                                    )
                                }
                                Row.Typing -> TypingBubble(run)
                                is Row.Error -> ErrorBubble(
                                    text = row.text,
                                    maxWidth = bubbleMax,
                                    onRetry = { guard(controller::retry) },
                                    onDetails = controller.lastErrorRequest?.let { json -> { errorDetailsJson = json } },
                                    onDismiss = controller::dismissError,
                                )
                            }
                        }
                    }
                }
                Column(
                    Modifier.align(Alignment.TopCenter).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (warnings.isNotEmpty()) {
                        WarningBubble(lines = warnings, maxWidth = bubbleMax, onDismiss = controller::dismissWarnings)
                    }
                    if (summarizing) SummarizingBubble()
                }
                if (showGoDown) {
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(16.dp)
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(c.bgSecondary)
                            .border(1.dp, c.borderPrimary, CircleShape)
                            .pressable { following = true; scope.launch { listState.animateScrollToItem(0) } },
                        contentAlignment = Alignment.Center,
                    ) { Text("↓", color = c.textPrimary, fontSize = 22.sp, modifier = Modifier.padding(bottom = 3.dp)) }
                }
            }

            if (group || (qcs.isNotEmpty() && ch != null)) {
                val rule = c.borderPrimary
                Row(
                    Modifier
                        .fillMaxWidth()
                        .drawBehind { drawLine(rule, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    if (group) {
                        members.forEach { m -> SelectorChip(m.name, m.icon, selectedMember?.id == m.id) { selectorPress(m.id, m.id) } }
                    } else if (ch != null) {
                        SelectorChip(ch.name, ch.icon, selectedQc == null) { selectorPress(ch.id, null) }
                        qcs.forEach { qc -> SelectorChip(qc.name, qc.icon, selectedQc?.id == qc.id) { selectorPress(qc.id, qc.id) } }
                    }
                }
            }

            PendingAttachmentsRow(
                items = attach.pending,
                busy = attach.busy,
                store = attach.store,
                onRemove = attach::removePending,
            )

            val inputRule = c.borderPrimary
            Row(
                Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { inputBarHeight = with(density) { it.size.height.toDp() } }
                    .drawBehind { drawLine(inputRule, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = if (keyboardVisible) d.bottomBarPad else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (attach.recording) {
                    RecordingBar(
                        elapsedMs = attach.elapsedMs,
                        onCancel = attach::cancelRecording,
                        onAttach = attach::finishRecording,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    val inputSpeaker = if (group) selectedMember?.let { it.name to it.icon } else selectedQc?.let { it.name to it.icon }
                    if (inputSpeaker != null) {
                        Box(Modifier.padding(end = 8.dp)) { SmallAvatar(inputSpeaker.first, inputSpeaker.second, 28.dp, 12.sp) }
                    }
                    Box(
                        Modifier
                            .padding(end = 8.dp)
                            .size(d.sendBtnSize)
                            .alpha(if (sending || attach.busy) 0.4f else 1f)
                            .clip(CircleShape)
                            .background(c.bgSecondary)
                            .border(1.dp, c.borderPrimary, CircleShape)
                            .pressable { if (!sending && !attach.busy) attach.menuOpen = !attach.menuOpen },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("+", color = c.textMuted, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 2.dp))
                    }
                    val shape = RoundedCornerShape(d.inputRadius)
                    val textStyle = TextStyle(color = c.textPrimary, fontSize = d.fontBody, lineHeight = d.bodyLineHeight)
                    Box(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp, max = if (s.textBoxMode == "scroll") 120.dp else 320.dp)
                            .background(c.bgSecondary, shape)
                            .border(1.dp, c.borderPrimary, shape)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (controller.input.isEmpty()) Text("Message...", style = textStyle.copy(color = c.textMuted))
                        EndCursorTextField(
                            value = controller.input,
                            onValueChange = { controller.input = it },
                            enabled = !sending && canRequest,
                            textStyle = textStyle,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                            cursorBrush = SolidColor(c.textPrimary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.size(8.dp))
                    if (run != null) {
                        Box(
                            Modifier.size(d.sendBtnSize).clip(CircleShape).background(c.danger).pressable(controller::stop),
                            contentAlignment = Alignment.Center,
                        ) { Box(Modifier.size(12.dp).clip(RoundedCornerShape(2.dp)).background(Color.White)) }
                    } else {
                        val blocked = sending || attach.busy || !canRequest
                        Box(
                            Modifier
                                .size(d.sendBtnSize)
                                .alpha(if (blocked) 0.4f else 1f)
                                .clip(CircleShape)
                                .background(c.accent)
                                .pressable { if (!blocked) onSendPress() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("›", color = c.bgPrimary, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 4.dp))
                        }
                    }
                }
            }
            backfillRequest?.let { request ->
                MemoryBackfillDialog(request, controller.container) { backfillRequest = null }
            }
            controller.viewerTarget?.let { (mid, idx) ->
                val msg = messages.firstOrNull { it.id == mid }
                if (msg != null && msg.attachments.isNotEmpty()) {
                    AttachmentViewer(
                        attachments = msg.attachments,
                        initialIndex = idx,
                        store = attach.store,
                        onDelete = { aid -> controller.deleteAttachment(mid, aid) },
                        onClose = { controller.viewerTarget = null },
                    )
                } else {
                    controller.viewerTarget = null
                }
            }
            errorDetailsJson?.let { raw ->
                RequestJsonDialog(raw) { errorDetailsJson = null }
            }
        }
        AttachMenuOverlay(
            visible = attach.menuOpen,
            bottomOffset = inputBarHeight + 8.dp,
            onClose = { attach.menuOpen = false },
            onImage = attach::openImagePicker,
            onCamera = attach::openCamera,
            onFile = attach::openFilePicker,
            onVoice = attach::startVoice,
        )
    }
}
