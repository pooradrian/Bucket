package com.bucket.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.data.rag.MemorySettings
import com.bucket.data.rag.StoredMemory
import com.bucket.data.rag.groupMemoriesByChat
import com.bucket.data.rag.memoryScopeId
import com.bucket.prompt.PromptConfig
import com.bucket.ui.OutlinedField
import com.bucket.ui.trapArrows
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun MemoryTab(controller: ChatController) {
    val c = Bucket.colors
    val character = controller.character ?: return
    val container = controller.container
    val scope = rememberCoroutineScope()
    var settings by remember(character.id) { mutableStateOf(MemorySettings()) }
    var loaded by remember(character.id) { mutableStateOf(false) }
    var config by remember(character.id) { mutableStateOf<PromptConfig?>(null) }
    var memories by remember { mutableStateOf<List<StoredMemory>>(emptyList()) }
    var version by remember { mutableIntStateOf(0) }
    var newMemory by remember { mutableStateOf("") }
    var editingId by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var pickerOpen by remember { mutableStateOf(false) }
    var loadingTarget by remember { mutableStateOf<String?>(null) }
    var backfill by remember { mutableStateOf<BackfillRequest?>(null) }

    LaunchedEffect(character.id) {
        settings = container.memories.loadSettings(character.id)
        config = container.prompts.load()
        loaded = true
    }
    LaunchedEffect(version, controller.sessions) {
        val ids = controller.sessions.map { it.id }.toSet()
        memories = container.memories.allMemories().filter { memory ->
            memory.scopeId == "character:${character.id}" ||
                (memory.scopeId.startsWith("session:") && memory.scopeId.removePrefix("session:") in ids)
        }
    }
    LaunchedEffect(settings, loaded) {
        if (!loaded) return@LaunchedEffect
        delay(400)
        container.memories.saveSettings(character.id, settings)
    }

    val activeSessionId = controller.sessionId
    val activeScopeId = memoryScopeId(if (settings.scope == "session") "session" else "character", character.id, activeSessionId.orEmpty())

    fun startBackfill(sessionId: String, scopeId: String) {
        pickerOpen = false
        loadingTarget = sessionId
        scope.launch {
            val messages = container.chats.messages(sessionId)
            val cfg = config
            loadingTarget = null
            when {
                messages.isEmpty() -> note = "This chat has no messages yet."
                cfg != null -> backfill = BackfillRequest(sessionId, character.name, scopeId, settings, cfg, messages)
            }
        }
    }

    fun addMemory() {
        val text = newMemory.trim()
        if (text.isEmpty()) return
        if (settings.scope == "session" && activeSessionId == null) {
            note = "Open a chat before adding a memory."
            return
        }
        val cfg = config ?: return
        val target = if (settings.scope == "session") activeScopeId else "character:${character.id}"
        note = null
        scope.launch {
            val stored = container.memories.saveIndexed(target, text, cfg, activeSessionId.orEmpty())
            if (!stored) {
                note = "This memory already exists."
            } else {
                newMemory = ""
                version++
            }
        }
    }

    fun refresh() {
        version++
    }

    val prefix = config?.prefix.orEmpty()
    val suffix = config?.suffix.orEmpty()
    val placeholderMissing = config != null && !prefix.contains("\$MEMORY\$") && !suffix.contains("\$MEMORY\$")
    val sessions = controller.sessions

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                MemorySection("Long-term memory · ${character.name}")
                MemoryToggle(
                    label = "Enable long-term memory",
                    note = "After each reply a small model call extracts durable facts and caches retrieval queries for the next turn. On send, the cached queries and your message are embedded and matched against the stored facts. Settings apply to this character only.",
                    value = settings.enabled,
                ) { settings = settings.copy(enabled = it) }
                MemoryOptions(
                    label = "Memory scope",
                    note = "Character shares memories across every chat with the same character. Chat keeps each conversation separate.",
                    options = listOf("character" to "Character", "session" to "Chat"),
                    value = settings.scope,
                ) { settings = settings.copy(scope = it) }
                OutlinedField(
                    label = "Memory model",
                    value = settings.model,
                    placeholder = "Uses main model",
                    note = "Used for the background extraction and query calls. Leave blank to use the main model.",
                ) { settings = settings.copy(model = it) }

                MemorySection("Retrieval")
                OutlinedField("Max memories injected", settings.maxResults, numeric = true) { settings = settings.copy(maxResults = it) }
                OutlinedField(
                    label = "Minimum similarity",
                    value = settings.minSimilarity,
                    note = "Lower keeps more distant memories, higher only strong matches.",
                    numeric = true,
                ) { settings = settings.copy(minSimilarity = it) }
                OutlinedField("Queries per turn", settings.maxQueries, numeric = true) { settings = settings.copy(maxQueries = it) }

                MemorySection("Extraction")
                OutlinedField(
                    label = "Extract every N messages",
                    value = settings.everyNMessages,
                    note = "How many new messages accumulate before another memory extraction call.",
                    numeric = true,
                ) { settings = settings.copy(everyNMessages = it) }
                OutlinedField(
                    label = "Max stored memories",
                    value = settings.maxStored,
                    note = "Pinned memories are never pruned.",
                    numeric = true,
                ) { settings = settings.copy(maxStored = it) }
                OutlinedField("Messages per backfill call", settings.backfillChunk, numeric = true) { settings = settings.copy(backfillChunk = it) }
                if (placeholderMissing) {
                    Text(
                        "Your system prompt does not contain \$MEMORY\$, so retrieved memories will not reach the model. Add it in Prompt & Context → System Prompt.",
                        color = c.textMuted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }

                MemorySection("Backfill")
                Text(
                    "Reads existing messages and stores facts from them, useful before memory was enabled. " +
                        if (settings.scope == "session") "Backfills the open chat." else "Pick which chat to process.",
                    color = c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                MemoryAction(
                    text = when {
                        loadingTarget != null -> "Loading…"
                        settings.scope == "session" -> "Backfill this chat"
                        pickerOpen -> "Hide chats"
                        else -> "Backfill a chat"
                    },
                ) {
                    if (settings.scope == "session") {
                        val id = activeSessionId
                        if (id == null) note = "Open a chat before backfilling." else startBackfill(id, activeScopeId)
                    } else {
                        pickerOpen = !pickerOpen
                    }
                }
            }
        }
        if (pickerOpen && settings.scope == "character") {
            if (sessions.isEmpty()) {
                item {
                    Text("No chats yet", color = c.textMuted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
            }
            items(sessions, key = { "backfill-${it.id}" }) { session ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(if (session.id == activeSessionId) c.bgSecondary else Color.Transparent)
                        .pressable { if (loadingTarget == null) startBackfill(session.id, "character:${character.id}") }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            session.name.ifEmpty { DateFormat.getDateTimeInstance().format(Date(session.updatedAt)) },
                            color = c.textPrimary,
                            fontSize = 14.sp,
                            maxLines = 1,
                        )
                        Text(
                            "${session.messageCount} message${if (session.messageCount == 1) "" else "s"}",
                            color = c.textMuted,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                MemorySection("Stored memories (${memories.size})")
                Text(
                    "Memories are encrypted with the same key as chat messages and grouped by the chat they came from. Editing text re-embeds it on the next reply.",
                    color = c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                OutlinedField("", newMemory, placeholder = "Add a memory…", capitalization = KeyboardCapitalization.Sentences) { newMemory = it }
                MemoryAction("+ Add memory", enabled = newMemory.trim().isNotEmpty()) { addMemory() }
                Text(
                    "refresh",
                    color = c.textSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.pressable { refresh() }.padding(vertical = 6.dp),
                )
                note?.let { Text(it, color = c.textMuted, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(bottom = 6.dp)) }
                if (memories.isEmpty()) {
                    Text(
                        "No memories yet. They appear after a chat has run for a while, or after you backfill a chat.",
                        color = c.textMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }
        }
        val grouped = groupMemoriesByChat(memories, sessions.map { it.id to it.updatedAt })
        grouped.forEach { group ->
            val session = sessions.firstOrNull { it.id == group.sessionId }
            val title = when {
                session != null -> session.name.ifEmpty { "Untitled chat" }
                group.sessionId.isEmpty() -> "No chat"
                else -> "Deleted chat"
            }
            item(key = "group-${group.sessionId}") {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    MemorySection("$title (${group.memories.size})${if (group.sessionId == activeSessionId) " · open now" else ""}")
                }
            }
            items(group.memories, key = { it.id }) { memory ->
                MemoryItem(
                    memory = memory,
                    editing = editingId == memory.id,
                    draft = draft,
                    onDraft = { draft = it },
                    onEdit = { editingId = memory.id; draft = memory.text },
                    onSave = {
                        val text = draft.trim()
                        if (text.isNotEmpty()) {
                            scope.launch {
                                container.memories.editText(memory.id, text)
                                editingId = null
                                draft = ""
                                refresh()
                            }
                        }
                    },
                    onCancel = { editingId = null; draft = "" },
                    onPin = { scope.launch { container.memories.setPinned(memory.id, !memory.pinned); refresh() } },
                    onDelete = { scope.launch { container.memories.delete(memory.id); refresh() } },
                )
            }
        }
    }

    backfill?.let { request ->
        MemoryBackfillDialog(request, container) {
            backfill = null
            refresh()
        }
    }
}

@Composable
private fun MemorySection(title: String) {
    Text(
        title,
        color = Bucket.colors.textSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
    )
}

@Composable
private fun MemoryToggle(label: String, note: String, value: Boolean, onChange: (Boolean) -> Unit) {
    val c = Bucket.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier
                .padding(top = 2.dp, end = 10.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (value) c.accent else Color.Transparent)
                .border(1.dp, if (value) c.accent else c.borderPrimary, RoundedCornerShape(4.dp))
                .pressable { onChange(!value) }
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(if (value) "✓" else " ", color = c.bgPrimary, fontSize = 12.sp)
        }
        Column(Modifier.weight(1f)) {
            Text(label, color = c.textPrimary, fontSize = 14.sp)
            Text(note, color = c.textMuted, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
private fun MemoryOptions(label: String, note: String, options: List<Pair<String, String>>, value: String, onChange: (String) -> Unit) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(label, color = c.textPrimary, fontSize = 14.sp)
        Text(note, color = c.textMuted, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (key, text) ->
                val active = key == value
                Box(
                    Modifier
                        .clip(shape)
                        .background(if (active) c.accent else Color.Transparent)
                        .border(1.dp, if (active) c.accent else c.borderPrimary, shape)
                        .pressable { onChange(key) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(text, color = if (active) c.bgPrimary else c.textSecondary, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun MemoryAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    Box(
        Modifier
            .padding(vertical = 8.dp)
            .clip(shape)
            .border(1.dp, if (enabled) c.accent else c.borderPrimary, shape)
            .pressable { if (enabled) onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(text, color = if (enabled) c.accent else c.textMuted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun MemoryItem(
    memory: StoredMemory,
    editing: Boolean,
    draft: String,
    onDraft: (String) -> Unit,
    onEdit: () -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onPin: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(shape)
            .border(1.dp, c.borderPrimary, shape)
            .padding(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            if (editing) {
                BasicTextField(
                    value = draft,
                    onValueChange = onDraft,
                    textStyle = TextStyle(color = c.textPrimary, fontSize = 14.sp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    cursorBrush = SolidColor(c.textPrimary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(c.bgSecondary)
                        .border(1.dp, c.borderPrimary, shape)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .trapArrows(),
                )
            } else {
                Text(memory.text, color = c.textPrimary, fontSize = 14.sp)
            }
            Text(
                "${if (memory.scopeId.startsWith("session:")) "this chat" else "all chats"} · " +
                    DateFormat.getDateInstance().format(Date(memory.createdAt)) +
                    (if (memory.pinned) " · pinned" else "") +
                    (if (memory.vector.isEmpty()) " · not indexed" else ""),
                color = c.textMuted,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (editing) {
                    Text("save", color = c.accent, fontSize = 12.sp, modifier = Modifier.pressable(onSave))
                    Text("cancel", color = c.textMuted, fontSize = 12.sp, modifier = Modifier.pressable(onCancel))
                } else {
                    Text("edit", color = c.accent, fontSize = 12.sp, modifier = Modifier.pressable(onEdit))
                    Text(if (memory.pinned) "unpin" else "pin", color = c.textMuted, fontSize = 12.sp, modifier = Modifier.pressable(onPin))
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier
                .clip(shape)
                .border(1.dp, c.danger, shape)
                .pressable(onDelete)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text("Delete", color = c.danger, fontSize = 12.sp)
        }
    }
}
