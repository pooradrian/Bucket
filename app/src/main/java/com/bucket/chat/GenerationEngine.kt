package com.bucket.chat

import android.util.Log
import com.bucket.data.chat.ChatCharacter
import com.bucket.data.chat.ChatMessage
import com.bucket.data.chat.ChatRepository
import com.bucket.data.chat.QuickCharacter
import com.bucket.data.chat.ReplyVariant
import com.bucket.data.chat.promptVisibleMessages
import com.bucket.data.prompt.MacroVarStore
import com.bucket.data.prompt.PromptConfigStore
import com.bucket.data.prompt.RegexScriptStore
import com.bucket.data.providers.ProviderRepository
import com.bucket.data.rag.Embedder
import com.bucket.data.rag.MemoryContextInput
import com.bucket.data.rag.MemoryPassInput
import com.bucket.data.rag.MemoryRepository
import com.bucket.data.rag.Summarizer
import com.bucket.data.rag.buildRagInjection
import com.bucket.data.rag.getMemoryConfig
import com.bucket.data.rag.getSummarizationConfig
import com.bucket.data.rag.memoryRagConfig
import com.bucket.data.rag.memoryScopeId
import com.bucket.data.rag.retrieveRelevantLorebook
import com.bucket.data.worldinfo.WorldInfoChatState
import com.bucket.data.worldinfo.WorldInfoChatStateStore
import com.bucket.data.worldinfo.WorldInfoRepository
import com.bucket.prompt.Displacement
import com.bucket.prompt.DisplacementRule
import com.bucket.prompt.MacroContext
import com.bucket.prompt.PromptEngine
import com.bucket.prompt.RegexEngine
import com.bucket.prompt.RegexMode
import com.bucket.prompt.RegexPlacement
import com.bucket.prompt.RegexScript
import com.bucket.prompt.WorldInfoPrompt
import com.bucket.prompt.WorldInfoScanner
import com.bucket.prompt.WorldScanInput
import com.bucket.prompt.WorldScanResult
import com.bucket.prompt.WorldInjections
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class GenerationRun(
    val sessionId: String,
    val messageId: String,
    val characterId: String,
    val label: String,
    val icon: String,
    val startedAt: Long,
    val content: String = "",
    val thinkingMs: Long? = null,
    val replaceMessageId: String? = null,
    val phase: String = "generating",
    val rag: RetrievalInfo? = null,
)

data class GenerationRequest(
    val sessionId: String,
    /** In a group chat, the member who replies. */
    val character: ChatCharacter,
    /** The conversation handed to the model; the latest user turn is trimmed off like 1.x. */
    val history: List<ChatMessage>,
    val userText: String,
    val qc: QuickCharacter? = null,
    val quickCharacters: List<QuickCharacter> = emptyList(),
    val continueMode: Boolean = false,
    val replaceMessageId: String? = null,
    /** For a regenerate: the message's variants with its current reply already archived. */
    val existingVariants: List<ReplyVariant> = emptyList(),
    /** Non-null for a group chat. */
    val members: List<ChatCharacter>? = null,
    val setLastReplyCharacter: Boolean = false,
    /** 1.x sends `summarize: true` on send/retry only, never on continue or regenerate. */
    val summarize: Boolean = false,
)

/** What the latest request per session was, so "Retry" can repeat it. */
sealed interface RetryRecord {
    data object Send : RetryRecord
    data object Regenerate : RetryRecord
    /** [speakerId]: the quick character, or in a group the member; null = the main character. */
    data class Continue(val speakerId: String?) : RetryRecord
}

class GenerationEngine(
    private val scope: CoroutineScope,
    private val chats: ChatRepository,
    private val providers: ProviderRepository,
    private val prompts: PromptConfigStore,
    private val regexScripts: RegexScriptStore,
    private val endpoint: Endpoint,
    private val embedder: Embedder,
    private val memories: MemoryRepository,
    private val summarizer: Summarizer,
    private val worldInfo: WorldInfoRepository,
    private val worldChat: WorldInfoChatStateStore,
    private val macroVars: MacroVarStore,
    private val onReplySaved: () -> Unit = {},
    private val onLog: (String, Map<String, Any?>) -> Unit = { _, _ -> },
) {
    private val _runs = MutableStateFlow<Map<String, GenerationRun>>(emptyMap())
    val runs: StateFlow<Map<String, GenerationRun>> = _runs
    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors: StateFlow<Map<String, String>> = _errors
    private val _warnings = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val warnings: StateFlow<Map<String, List<String>>> = _warnings
    private val _saved = MutableSharedFlow<Pair<String, ChatMessage>>(extraBufferCapacity = 8)
    val saved: SharedFlow<Pair<String, ChatMessage>> = _saved
    private val _summarizing = MutableStateFlow<Set<String>>(emptySet())
    val summarizing: StateFlow<Set<String>> = _summarizing
    private val _background = MutableStateFlow(0)
    val background: StateFlow<Int> = _background
    private val summarizingCounts = HashMap<String, Int>()
    private val jobs = HashMap<String, Job>()
    val lastRequests = ConcurrentHashMap<String, RetryRecord>()
    val lastErrorRequests = ConcurrentHashMap<String, String>()

    fun isRunning(sessionId: String) = synchronized(jobs) { jobs.containsKey(sessionId) }

    fun start(req: GenerationRequest): Boolean {
        synchronized(jobs) {
            if (jobs.containsKey(req.sessionId)) return false
            val messageId = req.replaceMessageId ?: ChatRepository.newId()
            val run = GenerationRun(
                sessionId = req.sessionId,
                messageId = messageId,
                characterId = req.character.id,
                label = req.qc?.takeIf { req.members == null }?.name ?: req.character.name,
                icon = req.qc?.takeIf { req.members == null }?.icon ?: req.character.icon,
                startedAt = System.currentTimeMillis(),
                replaceMessageId = req.replaceMessageId,
            )
            _runs.update { it + (req.sessionId to run) }
            _errors.update { it - req.sessionId }
            _warnings.update { it - req.sessionId }
            lastErrorRequests.remove(req.sessionId)
            jobs[req.sessionId] = scope.launch { run(req, messageId) }
            return true
        }
    }

    fun stop(sessionId: String) = synchronized(jobs) { jobs[sessionId]?.cancel() }

    fun stopAll() = synchronized(jobs) { jobs.values.forEach { it.cancel() } }

    fun clearError(sessionId: String) {
        _errors.update { it - sessionId }
        _warnings.update { it - sessionId }
        lastErrorRequests.remove(sessionId)
    }

    fun dismissWarnings(sessionId: String) {
        _warnings.update { it - sessionId }
    }

    private fun addWarning(sessionId: String, message: String) {
        _warnings.update { map ->
            val current = map[sessionId].orEmpty()
            if (message in current) map else map + (sessionId to (current + message))
        }
    }

    private fun setSummarizing(sessionId: String, active: Boolean) {
        synchronized(summarizingCounts) {
            val next = ((summarizingCounts[sessionId] ?: 0) + if (active) 1 else -1).coerceAtLeast(0)
            if (next == 0) summarizingCounts.remove(sessionId) else summarizingCounts[sessionId] = next
            _summarizing.value = summarizingCounts.keys.toSet()
        }
    }

    private fun launchBackground(block: suspend () -> Unit) {
        _background.update { it + 1 }
        scope.launch {
            try {
                block()
            } finally {
                _background.update { (it - 1).coerceAtLeast(0) }
            }
        }
    }

    private suspend fun run(req: GenerationRequest, messageId: String) {
        val sessionId = req.sessionId
        val raw = StringBuilder()
        var thinkingMs: Long? = null
        val thinkStart = System.currentTimeMillis()
        var lastFlush = 0L
        var request: RawRequest? = null
        var rules: List<DisplacementRule> = emptyList()
        var seed = 0L
        var scripts: List<RegexScript> = emptyList()
        var ragInfo: RetrievalInfo? = null
        val members = req.members
        val qcs = if (members != null) emptyList() else req.quickCharacters
        val qcReq = if (members != null) null else req.qc
        val speakerNames = listOf(members?.firstOrNull()?.name ?: req.character.name, qcReq?.name, members?.let { req.character.name }) +
            qcs.map { it.name } + members.orEmpty().map { it.name }
        val replyCharId = when {
            members != null -> req.character.id
            qcReq != null -> qcReq.id
            qcs.isNotEmpty() -> req.character.id
            else -> ""
        }

        fun displayed() = PromptEngine.stripSpeakerNamePrefixes(
            Displacement.apply(
                RegexEngine.apply(raw.toString(), scripts, RegexPlacement.AiOutput, mode = RegexMode.Source),
                rules,
                seed,
            ),
            speakerNames,
        )

        fun flush() {
            val shown = displayed()
            if (thinkingMs == null) {
                val split = splitThinking(shown)
                if (split.hasThinking && !split.open) thinkingMs = System.currentTimeMillis() - thinkStart
            }
            _runs.update { m -> m[sessionId]?.let { m + (sessionId to it.copy(content = shown, thinkingMs = thinkingMs)) } ?: m }
        }

        suspend fun save(content: String, requestInfo: String, thinking: Long?): String {
            val now = System.currentTimeMillis()
            val replaceId = req.replaceMessageId
            if (replaceId != null) {
                val m = ChatMessage(replaceId, "assistant", content, now, thinking, replyCharId, "", req.existingVariants, rag = ragInfo)
                chats.updateReply(sessionId, m, requestInfo, now)
                _saved.tryEmit(sessionId to m)
                return replaceId
            }
            chats.appendMessage(sessionId, "assistant", content, now, requestInfo, thinking, replyCharId, id = messageId)
            _saved.tryEmit(sessionId to ChatMessage(messageId, "assistant", content, now, thinking, replyCharId, "", rag = ragInfo))
            return messageId
        }

        fun updateRun(transform: (GenerationRun) -> GenerationRun) {
            _runs.update { m -> m[sessionId]?.let { m + (sessionId to transform(it)) } ?: m }
        }

        /** 1.x `historyWithoutLatestUserTurn` for the raw rows (memory's prior-message pointer). */
        fun priorMessages(): List<ChatMessage> {
            val last = req.history.lastOrNull()
            return if (req.userText.isNotEmpty() && last != null && last.role == "user" && last.content == req.userText) {
                req.history.dropLast(1)
            } else {
                req.history
            }
        }

        try {
            val config = prompts.load()
            rules = Displacement.parse(config.wordDisplacements)
            scripts = regexScripts.load()
            seed = Random.nextLong(0x7fffffff)
            val parent = req.character.toPrompt()
            val full = req.history.map { it.toPrompt() }
            val qc = qcReq
            val promptQcs = qcs.map { it.toPrompt() }
            val solo = members == null && qc == null

            val memorySettings = memories.effectiveSettings(req.character.id)
            val memoryConfig = getMemoryConfig(memorySettings, config)
            val memoryScope =
                if (memoryConfig.enabled && solo) memoryScopeId(memoryConfig.scope, req.character.id, sessionId) else null
            val entries = if (solo && req.character.lorebookIds.isNotEmpty()) chats.lorebookEntries(req.character.lorebookIds) else emptyList()
            val wantsRetrieval = solo && (memoryScope != null || entries.isNotEmpty())
            val ragStart = System.currentTimeMillis()
            if (wantsRetrieval) updateRun { it.copy(phase = "rag") }

            val prior = priorMessages()
            val memoryResults = mutableListOf<String>()
            var memoryContext: String? = null
            if (memoryScope != null) {
                try {
                    val context = memories.buildContext(
                        MemoryContextInput(
                            scopeId = memoryScope,
                            sessionId = sessionId,
                            priorLastMessageId = prior.lastOrNull()?.id,
                            userText = req.userText,
                            settings = memorySettings,
                            config = config,
                            continueMode = req.continueMode,
                        ),
                    )
                    memoryContext = context.block.takeIf { it.isNotEmpty() }
                    memoryResults += context.results
                } catch (e: Exception) {
                    Log.w(TAG, "Memory retrieval failed", e)
                    addWarning(sessionId, "Memory retrieval failed: ${e.message ?: e.javaClass.simpleName}")
                }
            }

            var lorebookContext: String? = null
            val retrieved = mutableListOf<String>()
            if (entries.isNotEmpty()) {
                val queryTexts = prior.promptVisibleMessages().map { it.content } + if (req.continueMode) emptyList() else listOf(req.userText)
                try {
                    retrieved += retrieveRelevantLorebook(queryTexts, entries, memoryRagConfig(config), config, embedder)
                    lorebookContext = buildRagInjection(retrieved).takeIf { it.isNotEmpty() }
                } catch (e: Exception) {
                    Log.w(TAG, "Lorebook retrieval failed", e)
                    addWarning(sessionId, "Lorebook retrieval failed: ${e.message ?: e.javaClass.simpleName}")
                }
            }
            ragInfo = if (wantsRetrieval) {
                RetrievalInfo(System.currentTimeMillis() - ragStart, memoryResults + retrieved).also { info ->
                    updateRun { it.copy(phase = "generating", rag = info) }
                }
            } else {
                null
            }

            val visibleChat = prior.promptVisibleMessages()
            val visibleFull = req.history.promptVisibleMessages().map { it.toPrompt() }
            val trimmed = PromptEngine.historyWithoutLatestUserTurn(visibleFull, req.userText)

            var worldState = WorldInfoChatState()
            try {
                worldState = worldChat.load(sessionId)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to load world info chat state", e)
            }
            val localVars = try { LinkedHashMap(macroVars.load(sessionId)) } catch (e: Exception) {
                Log.w(TAG, "Failed to load macro variables", e)
                LinkedHashMap()
            }
            val globalVars = try { LinkedHashMap(macroVars.loadGlobal()) } catch (e: Exception) {
                Log.w(TAG, "Failed to load global macro variables", e)
                LinkedHashMap()
            }
            val initialLocalVars = LinkedHashMap(localVars)
            val initialGlobalVars = LinkedHashMap(globalVars)
            val personaId = req.character.personaId.ifEmpty { config.activePersonaId.orEmpty() }
            val activePersona = config.personas.firstOrNull { it.id == personaId }
            val userName = activePersona?.name?.takeIf { it.isNotBlank() } ?: "User"
            val turn = if (req.replaceMessageId != null) (worldState.turn - 1).coerceAtLeast(0) else worldState.turn
            val macroContext = MacroContext(
                charName = req.character.name,
                userName = userName,
                personaName = activePersona?.name.orEmpty(),
                charDescription = req.character.description,
                charPersonality = req.character.personality,
                charScenario = req.character.scenario,
                charExamples = req.character.exampleMessages,
                chatId = sessionId,
                turn = turn,
                messages = visibleFull,
                groups = members?.map { it.name }.orEmpty(),
                vars = localVars,
                globalVars = globalVars,
                random = Random(seed xor sessionId.hashCode().toLong()),
            )

            var worldScan: WorldScanResult? = null
            var worldInjections: WorldInjections? = null
            val worldBookIds = if (members != null) members.flatMap { it.worldBookIds }.distinct() else req.character.worldBookIds
            if (config.worldInfoEnabled && worldBookIds.isNotEmpty()) {
                try {
                    val books = worldInfo.loadBooks(worldBookIds)
                    if (books.isNotEmpty()) {
                        val scanState = if (req.replaceMessageId != null) worldState.copy(turn = turn) else worldState
                        val scan = WorldInfoScanner.scan(
                            WorldScanInput(
                                history = visibleChat.map { it.toPrompt() },
                                userMessage = if (req.continueMode) "" else req.userText,
                                books = books,
                                settings = config.worldInfoSettings(),
                                chatState = scanState,
                                charName = req.character.name,
                                userName = userName,
                                seed = seed xor sessionId.hashCode().toLong(),
                                macroContext = macroContext.takeIf { config.macroEngineEnabled },
                            ),
                        )
                        worldScan = scan
                        val activated = scan.activated.map { it.bookId to it.entry }
                        if (activated.isNotEmpty()) {
                            val prepared = WorldInfoPrompt.prepareInjections(
                                activated, req.character.name, userName, scripts,
                                macro = macroContext.takeIf { config.macroEngineEnabled },
                            )
                            if (!prepared.isEmpty) worldInjections = prepared
                        }
                        onLog(
                            "world_info_scan",
                            mapOf(
                                "books" to books.size,
                                "activated" to activated.size,
                                "entries" to activated.map { "${it.first}:${it.second.uid}" },
                            ),
                        )
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "World info scan failed", e)
                    addWarning(sessionId, "World Info failed: ${e.message ?: e.javaClass.simpleName}")
                }
            }

            val turns = if (members != null) {
                val all = members.map { it.toPrompt() }
                if (req.continueMode) PromptEngine.buildGroupContinuePrompt(all, parent, trimmed, config, memory = memoryContext, world = worldInjections, macro = macroContext)
                else PromptEngine.buildGroupPrompt(all, parent, req.userText, trimmed, config, memory = memoryContext, world = worldInjections, macro = macroContext)
            } else if (qc != null) {
                PromptEngine.buildQuickCharacterPrompt(qc.toPrompt(), parent, req.userText, visibleFull, config, req.continueMode, promptQcs, world = worldInjections, macro = macroContext)
            } else if (req.continueMode) {
                PromptEngine.buildContinuePrompt(parent, trimmed, config, lorebookContext, quickCharacters = promptQcs, memory = memoryContext, world = worldInjections, macro = macroContext)
            } else {
                PromptEngine.buildPrompt(parent, req.userText, trimmed, config, lorebookContext, quickCharacters = promptQcs, memory = memoryContext, world = worldInjections, macro = macroContext)
            }
            val attachedTurns = PromptEngine.withLatestAttachments(turns, full, req.userText)
            val built = endpoint.buildRequest(
                attachedTurns,
                EndpointConfig(
                    apiUrl = config.apiUrl,
                    apiKey = config.apiKey,
                    model = config.model,
                    temperature = config.temperature,
                    topP = config.topP,
                    extraBody = config.extraBody,
                    apiType = config.apiType,
                ),
            )
            request = built
            // cat's api counts sounds from the last user turn of the built prompt, like 1.x.
            val catText = (attachedTurns.lastOrNull { it.role == "user" && it.content == req.userText }
                ?: attachedTurns.lastOrNull { it.role == "user" })?.content.orEmpty()
            val result = endpoint.stream(built, config.apiKey, catText) { token ->
                raw.append(token)
                val now = System.currentTimeMillis()
                if (now - lastFlush >= STREAM_FLUSH_MS) {
                    lastFlush = now
                    flush()
                }
            }
            flush()
            val finalNames = if (members != null) members.map { it.name } else if (qc != null) listOf(qc.name, parent.name) + qcs.map { it.name } else listOf(parent.name) + qcs.map { it.name }
            // Order matters: strip "[Name]: " prefixes first, then regex scripts, then displacements.
            val content = Displacement.apply(
                PromptEngine.stripSpeakerNamePrefixes(
                    RegexEngine.apply(result.content, scripts, RegexPlacement.AiOutput, mode = RegexMode.Source),
                    finalNames,
                ),
                rules,
                seed,
            )
            if (content.isBlank()) throw EndpointException("The model returned an empty response. Try again, or use Continue.")
            if (thinkingMs == null) {
                val split = splitThinking(content)
                if (split.hasThinking && !split.open) thinkingMs = result.totalMs
            }
            val savedId = save(content, Endpoint.serializeRequest(result.request, ragInfo), thinkingMs)
            try {
                if (localVars != initialLocalVars) macroVars.save(sessionId, localVars)
                if (globalVars != initialGlobalVars) macroVars.saveGlobal(globalVars)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to save macro variables", e)
            }
            if (req.replaceMessageId == null) {
                val fired = worldScan?.lastFired
                try {
                    worldChat.update(sessionId) { latest ->
                        latest.copy(
                            turn = latest.turn + 1,
                            lastFired = fired ?: latest.lastFired,
                        )
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to save world info chat state", e)
                }
            }
            onLog(
                "message_streamed",
                mapOf(
                    "charCount" to content.length,
                    "durationMs" to result.totalMs,
                    "sessionMsgCount" to (req.history.size + 1),
                ),
            )
            if (req.setLastReplyCharacter && members != null) chats.setLastReplyCharacterId(sessionId, req.character.id)
            onReplySaved()

            launchBackground {
                if (req.summarize && getSummarizationConfig(config).enabled) {
                    var marked = false
                    try {
                        summarizer.checkAndSummarize(sessionId, config) {
                            marked = true
                            setSummarizing(sessionId, true)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to summarize session", e)
                        addWarning(sessionId, "Summarization failed: ${e.message ?: e.javaClass.simpleName}")
                    } finally {
                        if (marked) setSummarizing(sessionId, false)
                    }
                }
                if (memoryScope != null) {
                    try {
                        memories.queuePass(
                            MemoryPassInput(
                                sessionId = sessionId,
                                characterName = req.character.name,
                                scopeId = memoryScope,
                                messages = req.history + ChatMessage(savedId, "assistant", content, System.currentTimeMillis()),
                                settings = memorySettings,
                                config = config,
                            ),
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Memory pass failed", e)
                        addWarning(sessionId, "Memory extraction failed: ${e.message ?: e.javaClass.simpleName}")
                    }
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                flush()
                val partial = displayed()
                if (partial.isNotEmpty()) {
                    val split = splitThinking(partial)
                    try {
                        save(partial, request?.let { Endpoint.serializeRequest(it, ragInfo) }.orEmpty(), if (split.hasThinking && !split.open) thinkingMs else null)
                    } catch (pe: Exception) {
                        Log.w(TAG, "Failed to save cancelled reply", pe)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Generation failed", e)
            request?.let { lastErrorRequests[sessionId] = Endpoint.serializeRequest(it, ragInfo) }
            _errors.update { it + (sessionId to (e.message ?: "Something went wrong. Tap to retry.")) }
        } finally {
            _runs.update { it - sessionId }
            synchronized(jobs) { jobs.remove(sessionId) }
        }
    }

    private companion object {
        const val TAG = "BucketGeneration"
        const val STREAM_FLUSH_MS = 50L
    }
}
