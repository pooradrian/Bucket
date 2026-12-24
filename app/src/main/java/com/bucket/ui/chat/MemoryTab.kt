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
import com.bucket.data.rag.MemoryOverride
import com.bucket.data.rag.MemorySettings
import com.bucket.data.rag.StoredMemory
import com.bucket.data.rag.groupMemoriesByChat
import com.bucket.data.rag.memoryScopeId
import com.bucket.prompt.PromptConfig
import com.bucket.ui.OutlinedField
import com.bucket.ui.trapArrows
import com.bucket.ui.home.pressable
import com.bucket.ui.settings.BoolToggle
import com.bucket.ui.settings.SettingsButton
import com.bucket.ui.theme.Bucket
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

@Composable
fun MemoryTab(controller: ChatController) {
    val c = Bucket.colors
    val character = controller.character ?: return
    val container = controller.container
    val scope = rememberCoroutineScope()
    var settings by remember(character.id) { mutableStateOf(MemorySettings()) }
    var override by remember(character.id) { mutableStateOf(MemoryOverride()) }
    var config by remember(character.id) { mutableStateOf<PromptConfig?>(null) }
    var memories by remember { mutableStateOf<List<StoredMemory>>(emptyList()) }
    var version by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var newMemory by remember { mutableStateOf("") }
    var editingId by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var pickerOpen by remember { mutableStateOf(false) }
    var loadingTarget by remember { mutableStateOf<String?>(null) }
    var backfill by remember { mutableStateOf<BackfillRequest?>(null) }

    LaunchedEffect(character.id) {
        settings = container.memories.loadSettings()
        override = container.memories.loadOverride(character.id)
        config = container.prompts.load()
    }
    LaunchedEffect(version, controller.sessions) {
        val ids = controller.sessions.map { it.id }.toSet()
        memories = container.memories.allMemories().filter { memory ->
            memory.scopeId == "character:${character.id}" ||
                (memory.scopeId.startsWith("session:") && memory.scopeId.removePrefix("session:") in ids)
        }
    }

    val effective = settings.copy(
        enabled = override.enabled ?: settings.enabled,
        scope = override.scope ?: settings.scope,
    )
    val activeSessionId = controller.sessionId
    val activeScopeId = memoryScopeId(effective.scope, character.id, activeSessionId.orEmpty())

    fun saveOverride(next: MemoryOverride) {
        override = next
        scope.launch { container.memories.saveOverride(character.id, next) }
    }

    fun startBackfill(sessionId: String, scopeId: String) {
        pickerOpen = false
        loadingTarget = sessionId
        scope.launch {
            val messages = container.chats.messages(sessionId)
            val cfg = config
            loadingTarget = null
            when {
                messages.isEmpty() -> note = "This chat has no messages yet."
                cfg != null -> backfill = BackfillRequest(sessionId, character.name, scopeId, effective, cfg, messages)
            }
        }
    }

    fun addMemory() {
        val text = newMemory.trim()
        if (text.isEmpty()) return
        if (effective.scope == "session" && activeSessionId == null) {
            note = "Open a chat before adding a memory."
            return
        }
        val cfg = config ?: return
        val target = if (effective.scope == "session") activeScopeId else "character:${character.id}"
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

    val sessions = controller.sessions
    val search = query.trim()
    val filtered = if (search.isEmpty()) memories else memories.filter { it.text.contains(search, ignoreCase = true) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                MemorySection("Long-term memory · ${character.name}")
                BoolToggle(
                    label = "Enable long-term memory",
                    note = if (override.enabled == null) {
                        "Using global default (${if (settings.enabled) "On" else "Off"}). Change it here to override this character."
                    } else {
                        "Custom for this character. Global default is ${if (settings.enabled) "On" else "Off"}."
                    },
                    value = effective.enabled,
                ) {
                    val next = !effective.enabled
                    saveOverride(override.copy(enabled = if (next == settings.enabled) null else next))
                }
                MemoryOptions(
                    label = "Memory scope",
                    note = if (override.scope == null) {
                        "Using global default (${if (settings.scope == "session") "Chat" else "Character"}). Character shares memories across every chat with this character; Chat keeps each conversation separate."
                    } else {
                        "Custom for this character. Character shares memories across every chat with this character; Chat keeps each conversation separate."
                    },
                    options = listOf("character" to "Character", "session" to "Chat"),
                    value = effective.scope,
                ) { picked ->
                    saveOverride(override.copy(scope = if (picked == settings.scope) null else picked))
                }
                if (override.enabled != null || override.scope != null) {
                    Text(
                        "reset to global defaults",
                        color = c.textSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.pressable { saveOverride(MemoryOverride()) }.padding(vertical = 4.dp),
                    )
                }
                Text(
                    "Model, retrieval, and extraction settings are global: Settings → Lorebooks & RAG → Long-term Memory.",
                    color = c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )

                MemorySection("Backfill")
                Text(
                    "Reads existing messages and stores facts from them, useful before memory was enabled. " +
                        if (effective.scope == "session") "Backfills the open chat." else "Pick which chat to process.",
                    color = c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                SettingsButton(
                    label = when {
                        loadingTarget != null -> "Loading…"
                        effective.scope == "session" -> "Backfill this chat"
                        pickerOpen -> "Hide chats"
                        else -> "Backfill a chat"
                    },
                    enabled = loadingTarget == null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (effective.scope == "session") {
                        val id = activeSessionId
                        if (id == null) note = "Open a chat before backfilling." else startBackfill(id, activeScopeId)
                    } else {
                        pickerOpen = !pickerOpen
                    }
                }
            }
        }
        if (pickerOpen && effective.scope == "character") {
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
                MemorySection(
                    if (search.isEmpty()) "Memories (${memories.size})" else "Matches (${filtered.size} of ${memories.size})",
                )
                Text(
                    "Memories are encrypted with the same key as chat messages and grouped by the chat they came from. Pinned memories are always included in the prompt. Editing text re-embeds it on the next reply.",
                    color = c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                OutlinedField("", newMemory, placeholder = "Add a memory…", capitalization = KeyboardCapitalization.Sentences) { newMemory = it }
                MemoryAction("+ Add memory", enabled = newMemory.trim().isNotEmpty()) { addMemory() }
                OutlinedField("", query, placeholder = "Search memories…") { query = it }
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
                } else if (filtered.isEmpty()) {
                    Text(
                        "No memories match your search.",
                        color = c.textMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }
        }
        val grouped = groupMemoriesByChat(filtered, sessions.map { it.id to it.updatedAt })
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
