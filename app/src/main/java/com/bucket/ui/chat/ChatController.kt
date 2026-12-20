package com.bucket.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.bucket.AppContainer
import com.bucket.chat.GenerationRequest
import com.bucket.chat.RetryRecord
import com.bucket.data.chat.ChatCharacter
import com.bucket.data.chat.ChatGroup
import com.bucket.data.chat.ChatMessage
import com.bucket.data.chat.ChatRepository.Companion.newId
import com.bucket.data.chat.QuickCharacter
import com.bucket.data.chat.SUMMARY_PREFIX
import com.bucket.data.chat.SessionSummary
import com.bucket.data.chat.VariantDeck
import com.bucket.data.chat.isSummaryMessage
import com.bucket.data.chat.promptVisibleMessages
import com.bucket.data.chat.summaryText
import com.bucket.data.transfer.Attachment
import com.bucket.prompt.PromptEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class QcDraft(val name: String, val description: String, val personality: String, val icon: String)

sealed interface ChatTarget {
    data class Character(val id: String) : ChatTarget

    /** [sessionId]: open this session instead of the latest one (after "Convert to Group"). */
    data class Group(val id: String, val sessionId: String? = null) : ChatTarget
}

@OptIn(ExperimentalCoroutinesApi::class)
class ChatController(val container: AppContainer, val target: ChatTarget) {
    val isGroup = target is ChatTarget.Group
    private val characterId = (target as? ChatTarget.Character)?.id.orEmpty()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val chats = container.chats
    private val engine = container.generation
    private val writes = Mutex()

    var input by mutableStateOf("")

    /** Solo chats only. */
    var character by mutableStateOf<ChatCharacter?>(null)
        private set
    var group by mutableStateOf<ChatGroup?>(null)
        private set
    val members: List<ChatCharacter> get() = group?.members.orEmpty()
    private var selectedMemberId by mutableStateOf<String?>(null)
    val selectedMember: ChatCharacter? get() = selectedMemberId?.let { id -> members.firstOrNull { it.id == id } }
    val title: String get() = if (isGroup) group?.name.orEmpty() else character?.name.orEmpty()
    var sessionId by mutableStateOf<String?>(null)
        private set
    private var messages by mutableStateOf<List<ChatMessage>>(emptyList())
    private var pendingSaved by mutableStateOf<Pair<String, ChatMessage>?>(null)

    /** The greeting of a session that isn't saved yet; a session row is only written once it has content. */
    private var draftGreeting by mutableStateOf<ChatMessage?>(null)
    var loaded by mutableStateOf(false)
        private set
    var quickCharacters by mutableStateOf<List<QuickCharacter>>(emptyList())
        private set
    var sessions by mutableStateOf<List<SessionSummary>>(emptyList())
        private set
    var cutoff by mutableStateOf<Pair<String, Double>?>(null)
        private set
    private var stripThinking = false

    private var selectedQcId by mutableStateOf<String?>(null)
    val selectedQc: QuickCharacter? get() = selectedQcId?.let { id -> quickCharacters.firstOrNull { it.id == id } }

    var selectedMessageId by mutableStateOf<String?>(null)
    var carouselMessageId by mutableStateOf<String?>(null)
    var carouselOrigin by mutableStateOf<BubbleOrigin?>(null)
    var carouselReady by mutableStateOf(false)
    var viewerTarget by mutableStateOf<Pair<String, Int>?>(null)
    var editingMessageId by mutableStateOf<String?>(null)
        private set
    var editingText by mutableStateOf("")
    var historyOpen by mutableStateOf(false)

    fun openCarousel(id: String, origin: BubbleOrigin?) {
        carouselReady = false
        carouselOrigin = origin
        carouselMessageId = id
    }

    fun closeCarousel() {
        carouselReady = false
        carouselOrigin = null
        carouselMessageId = null
    }

    val lastErrorRequest: String? get() = sessionId?.let { engine.lastErrorRequests[it] }

    private var sendingLocal = false

    init {
        scope.launch {
            when (target) {
                is ChatTarget.Character -> {
                    val ch = chats.observeCharacter(target.id).first()
                    character = ch
                    val latest = chats.latestSessionId(target.id)
                    sessionId = latest
                    if (latest == null && ch != null) draftGreeting = chats.newGreeting(ch)
                }
                is ChatTarget.Group -> {
                    group = chats.observeGroup(target.id).first()
                    sessionId = target.sessionId ?: chats.latestGroupSessionId(target.id)
                }
            }
            loaded = true
            val config = container.prompts.load()
            stripThinking = config.stripThinkingFromHistory
            cutoff = config.historyCutoffMode to PromptEngine.cutoffAmount(config)
        }
        scope.launch {
            when (target) {
                is ChatTarget.Character -> chats.observeCharacter(target.id).collect { if (it != null) character = it }
                is ChatTarget.Group -> chats.observeGroup(target.id).collect { if (it != null) group = it }
            }
        }
        scope.launch {
            snapshotFlow { sessionId }
                .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else chats.observeMessages(id) }
                .collect { list ->
                    messages = list
                    val pending = pendingSaved
                    if (pending != null && pending.first == sessionId && list.any { it.id == pending.second.id && it.content == pending.second.content }) {
                        pendingSaved = null
                    }
                }
        }
        scope.launch {
            engine.saved.collect { (sid, msg) ->
                if (sid == sessionId) {
                    val caughtUp = messages.any { it.id == msg.id && it.content == msg.content }
                    pendingSaved = if (caughtUp) null else sid to msg
                }
            }
        }
        if (!isGroup) {
            scope.launch {
                snapshotFlow { sessionId }
                    .flatMapLatest { id -> chats.observeQuickCharacters(characterId, id) }
                    .collect { quickCharacters = it }
            }
        }
        scope.launch {
            var last: String? = null
            snapshotFlow { sessionId }.collect { id ->
                if (id != last) {
                    selectedQcId = null
                    selectedMessageId = null
                    carouselMessageId = null
                    editingMessageId = null
                    // 1.x: an existing group session brings back who replied last; otherwise the pick stays.
                    if (isGroup && id != null) chats.lastReplyCharacterId(id)?.let { selectedMemberId = it }
                }
                last = id
            }
        }
        scope.launch {
            val flow = when (target) {
                is ChatTarget.Character -> chats.observeSessions(target.id)
                is ChatTarget.Group -> chats.observeGroupSessions(target.id)
            }
            flow.collect { sessions = it }
        }
    }

    val displayed: List<ChatMessage>
        get() {
            val list = if (sessionId == null) listOfNotNull(draftGreeting) else messages
            val saved = pendingSaved?.takeIf { it.first == sessionId }?.second ?: return list
            val idx = list.indexOfFirst { it.id == saved.id }
            return if (idx < 0) {
                list + saved
            } else {
                val base = list[idx]
                if (base.content == saved.content) list
                else list.toMutableList().also {
                    it[idx] = base.copy(
                        content = saved.content,
                        timestamp = saved.timestamp,
                        thinkingMs = saved.thinkingMs,
                        characterId = saved.characterId,
                        speakerName = saved.speakerName,
                        variants = saved.variants,
                        rag = saved.rag,
                    )
                }
            }
        }

    val contextUsage: Double
        get() = cutoff?.let { (mode, amount) -> PromptEngine.historyUsageRatio(PromptEngine.prepareHistory(displayed.promptVisibleMessages().map { it.toPrompt() }, stripThinking), mode, amount) } ?: 0.0

    fun isBusy(): Boolean = sendingLocal || sessionId?.let(engine::isRunning) == true

    fun selectQc(id: String?) {
        selectedQcId = id
    }

    fun selectMember(id: String) {
        selectedMemberId = id
    }

    /** Group chats need a picked member to reply (1.x disables the input until then). */
    val canRequest: Boolean get() = if (isGroup) selectedMember != null else character != null

    private suspend fun newSession(messages: List<ChatMessage>): String {
        val id = when (target) {
            is ChatTarget.Character -> chats.createSession(target.id, messages)
            is ChatTarget.Group -> chats.createSession("", messages, groupChatId = target.id)
        }
        draftGreeting = null
        sessionId = id
        return id
    }

    private suspend fun ensureSession(): String = sessionId ?: newSession(listOfNotNull(draftGreeting))

    /** [speaker]: in a group the replying member (defaults to the selection); ignored in solo chats. */
    private fun startRun(
        sid: String,
        history: List<ChatMessage>,
        userText: String,
        qc: QuickCharacter?,
        continueMode: Boolean = false,
        replace: ChatMessage? = null,
        speaker: ChatCharacter? = null,
        setLastReply: Boolean = false,
        summarize: Boolean = false,
    ): Boolean {
        val ch = (if (isGroup) speaker ?: selectedMember else character) ?: return false
        return engine.start(
            GenerationRequest(
                sessionId = sid,
                character = ch,
                history = history,
                userText = userText,
                qc = qc,
                quickCharacters = quickCharacters,
                continueMode = continueMode,
                replaceMessageId = replace?.id,
                existingVariants = replace?.let { VariantDeck.archiveLive(it, newId()) }.orEmpty(),
                members = if (isGroup) members else null,
                setLastReplyCharacter = setLastReply,
                summarize = summarize,
            ),
        )
    }

    private fun launchRequest(block: suspend () -> Unit) {
        if (isBusy() || !canRequest) return
        sendingLocal = true
        scope.launch {
            try {
                block()
            } finally {
                sendingLocal = false
            }
        }
    }

    fun send(text: String, attachments: List<Attachment> = emptyList(), onCommitted: () -> Unit) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachments.isEmpty()) return
        val content = trimmed.ifEmpty { chats.attachmentStore.label(attachments) }
        launchRequest {
            val user = ChatMessage(newId(), "user", content, System.currentTimeMillis(), attachments = attachments)
            val existing = sessionId
            val sid = if (existing == null) {
                newSession(listOfNotNull(draftGreeting) + user)
            } else {
                chats.appendMessage(existing, "user", content, user.timestamp, id = user.id, attachments = attachments)
                existing
            }
            onCommitted()
            engine.lastRequests[sid] = RetryRecord.Send
            startRun(sid, chats.messages(sid), content, selectedQc, setLastReply = true, summarize = true)
        }
    }

    /**
     * With [explicit], [speakerId] picks the speaker: a quick character (null = the main character), or in a group
     * the member. Otherwise the selection decides.
     */
    fun continueReply(explicit: Boolean = false, speakerId: String? = null) {
        if (displayed.isEmpty()) return
        if (isGroup) {
            val member = if (explicit) members.firstOrNull { it.id == speakerId } else selectedMember
            if (member == null) return
            launchRequest {
                val sid = ensureSession()
                engine.lastRequests[sid] = RetryRecord.Continue(member.id)
                startRun(sid, chats.messages(sid), "", null, continueMode = true, speaker = member, setLastReply = true)
            }
            return
        }
        val qc = if (explicit) speakerId?.let { id -> quickCharacters.firstOrNull { it.id == id } } else selectedQc
        launchRequest {
            val sid = ensureSession()
            engine.lastRequests[sid] = RetryRecord.Continue(qc?.id)
            startRun(sid, chats.messages(sid), "", qc, continueMode = true, setLastReply = true)
        }
    }

    /**
     * After a Continue the reply follows another assistant message, so it is regenerated as a continuation
     * (1.x re-sent the last user turn there instead).
     */
    fun regenerate() {
        val sid = sessionId ?: return
        launchRequest {
            val all = chats.messages(sid)
            val last = all.lastOrNull()?.takeIf { it.role == "assistant" && !it.isSummaryMessage && !it.decryptFailed } ?: return@launchRequest
            val base = all.dropLast(1)
            val continueMode = base.lastOrNull()?.role == "assistant"
            val userText = if (continueMode) "" else base.lastOrNull { it.role == "user" }?.content ?: return@launchRequest
            selectedMessageId = null
            engine.lastRequests[sid] = RetryRecord.Regenerate
            startRun(sid, base, userText, selectedQc, continueMode, replace = last)
        }
    }

    /**
     * Repeats the failed request. Without a record (app restarted) the chat's shape decides: a user turn last is
     * resent; an assistant reply last is regenerated, which keeps the current reply as a variant.
     */
    fun retry() {
        val sid = sessionId ?: return
        val record = engine.lastRequests[sid]
        if (record is RetryRecord.Continue) {
            continueReply(explicit = true, speakerId = record.speakerId)
            return
        }
        val last = messages.lastOrNull() ?: return
        if (last.role == "assistant") {
            regenerate()
            return
        }
        launchRequest {
            engine.lastRequests[sid] = RetryRecord.Send
            startRun(sid, chats.messages(sid), last.content, selectedQc, setLastReply = true, summarize = true)
        }
    }

    fun stop() {
        sessionId?.let(engine::stop)
    }

    fun dismissError() {
        sessionId?.let {
            engine.clearError(it)
            engine.lastErrorRequests.remove(it)
        }
    }

    fun dismissWarnings() {
        sessionId?.let(engine::dismissWarnings)
    }

    private fun mutate(msgId: String, after: () -> Unit = {}, onDone: (Boolean) -> Unit = {}, transform: (ChatMessage) -> ChatMessage?) {
        val sid = sessionId
        if (sid == null) {
            val g = draftGreeting?.takeIf { it.id == msgId }
            val next = g?.let(transform)
            if (g == null || next == null) {
                onDone(false)
                return
            }
            draftGreeting = next
            after()
            onDone(true)
            return
        }
        if (engine.runs.value[sid]?.replaceMessageId == msgId) {
            onDone(false)
            return
        }
        scope.launch {
            writes.withLock {
                val m = chats.message(msgId)
                val next = m?.let(transform)
                if (m == null || next == null) {
                    onDone(false)
                    return@withLock
                }
                chats.updateReply(sid, next)
                after()
                onDone(true)
            }
        }
    }

    suspend fun loadRequestInfo(msgId: String): String = chats.requestInfo(msgId)

    fun switchVariant(msgId: String, direction: Int) = mutate(msgId) { VariantDeck.step(it, direction, newId()) }

    fun selectVariant(msgId: String, deckIndex: Int) = mutate(msgId) { VariantDeck.switchTo(it, deckIndex, newId()) }

    fun fork(msgId: String) = mutate(msgId) { VariantDeck.fork(it, System.currentTimeMillis(), newId(), newId()) }

    fun forkEntry(msgId: String, deckIndex: Int, onDone: (Boolean) -> Unit = {}) = mutate(msgId, onDone = onDone) { m ->
        VariantDeck.forkAt(m, deckIndex, System.currentTimeMillis(), newId(), newId())
    }

    fun fresh(msgId: String) = mutate(msgId, after = {
        selectedMessageId = null
        editingMessageId = msgId
        editingText = ""
    }) { VariantDeck.fresh(it, System.currentTimeMillis(), newId()) }

    fun freshEntry(msgId: String, onDone: (Boolean) -> Unit = {}) = mutate(msgId, onDone = onDone) { m ->
        VariantDeck.fresh(m, System.currentTimeMillis(), newId())?.let { fresh ->
            if (m.isSummaryMessage) fresh.copy(content = "$SUMMARY_PREFIX ") else fresh
        }
    }

    fun editEntry(msgId: String, deckIndex: Int, text: String, onDone: (Boolean) -> Unit = {}) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            onDone(false)
            return
        }
        mutate(msgId, onDone = onDone) { m ->
            val content = if (m.isSummaryMessage) "$SUMMARY_PREFIX $trimmed" else trimmed
            VariantDeck.editAt(m, deckIndex, content, System.currentTimeMillis())
        }
    }

    fun deleteEntry(msgId: String, deckIndex: Int, onDone: (Boolean) -> Unit = {}) {
        val m = displayed.firstOrNull { it.id == msgId }
        if (m == null) {
            onDone(false)
            return
        }
        if (m.variants.isEmpty()) {
            deleteWholeMessage(m)
            onDone(true)
            return
        }
        mutate(msgId, onDone = onDone) { VariantDeck.deleteAt(it, deckIndex) }
    }

    fun deleteWholeMessage(m: ChatMessage) {
        selectedMessageId = null
        carouselMessageId = null
        val sid = sessionId
        if (sid == null) {
            if (draftGreeting?.id == m.id) draftGreeting = null
            return
        }
        scope.launch { writes.withLock { chats.deleteMessage(sid, m.id) } }
    }

    fun deleteAttachment(messageId: String, attachmentId: String) {
        val sid = sessionId ?: return
        scope.launch { writes.withLock { chats.deleteAttachment(sid, messageId, attachmentId) } }
    }

    /** Deletes the shown reply; with variants left, the neighbouring one takes its place. */
    fun delete(m: ChatMessage) {
        selectedMessageId = null
        if (m.variants.isNotEmpty()) {
            mutate(m.id) { VariantDeck.deleteLive(it) }
            return
        }
        deleteWholeMessage(m)
    }

    fun startEdit(m: ChatMessage, stripThinking: Boolean = false) {
        selectedMessageId = null
        editingMessageId = m.id
        editingText = when {
            m.isSummaryMessage -> m.summaryText()
            stripThinking -> com.bucket.chat.visibleReplyText(m.content, showThinking = false)
            else -> m.content
        }
    }

    fun saveEdit() {
        val id = editingMessageId ?: return
        val text = editingText.trim()
        if (text.isEmpty()) return
        mutate(id) { m ->
            val content = if (m.isSummaryMessage) "$SUMMARY_PREFIX $text" else text
            VariantDeck.editLive(m, content, System.currentTimeMillis())
        }
        editingMessageId = null
        editingText = ""
    }

    fun cancelEdit() {
        editingMessageId = null
        editingText = ""
    }

    fun newChat() {
        historyOpen = false
        sessionId = null
        draftGreeting = character?.takeIf { !isGroup }?.let { chats.newGreeting(it) }
    }

    fun switchSession(id: String) {
        historyOpen = false
        sessionId = id
    }

    fun deleteSession(id: String) {
        engine.stop(id)
        engine.clearError(id)
        val remaining = sessions.filter { it.id != id }
        scope.launch {
            chats.deleteSession(id)
            if (id == sessionId) {
                val next = remaining.firstOrNull()?.id
                sessionId = next
                if (next == null) draftGreeting = character?.takeIf { !isGroup }?.let { chats.newGreeting(it) }
            }
        }
    }

    fun renameSession(id: String, name: String) {
        scope.launch { chats.renameSession(id, name) }
    }

    fun createQc(d: QcDraft) {
        scope.launch {
            val sid = ensureSession()
            chats.saveQuickCharacter(QuickCharacter(newId(), sid, "", d.name, d.description, d.personality, false, d.icon))
        }
    }

    fun updateQc(id: String, d: QcDraft) {
        val qc = quickCharacters.firstOrNull { it.id == id } ?: return
        scope.launch {
            val sid = if (qc.starred) qc.sessionId else qc.sessionId.ifEmpty { sessionId ?: ensureSession() }
            chats.saveQuickCharacter(
                qc.copy(
                    sessionId = sid,
                    characterId = if (qc.starred) characterId else "",
                    name = d.name,
                    description = d.description,
                    personality = d.personality,
                    icon = d.icon,
                ),
            )
        }
    }

    /** Starred quick characters follow the character into every chat; unstarring pins them to this one. */
    fun toggleQcStar(id: String) {
        val qc = quickCharacters.firstOrNull { it.id == id } ?: return
        val sid = sessionId
        scope.launch {
            when {
                !qc.starred -> chats.saveQuickCharacter(qc.copy(characterId = characterId, starred = true))
                sid != null -> chats.saveQuickCharacter(qc.copy(sessionId = sid, characterId = "", starred = false))
                else -> chats.deleteQuickCharacter(qc)
            }
        }
    }

    fun deleteQc(id: String) {
        val qc = quickCharacters.firstOrNull { it.id == id } ?: return
        if (selectedQcId == id) selectedQcId = null
        scope.launch { chats.deleteQuickCharacter(qc) }
    }

    fun close() = scope.cancel()
}
