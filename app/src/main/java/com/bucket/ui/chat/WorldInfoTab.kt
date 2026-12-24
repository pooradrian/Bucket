package com.bucket.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.data.worldinfo.WorldBook
import com.bucket.data.worldinfo.WorldInfoChatState
import com.bucket.data.worldinfo.WorldPosition
import com.bucket.data.worldinfo.entryKey
import com.bucket.ui.settings.BoolToggle
import com.bucket.ui.theme.Bucket
import kotlinx.coroutines.launch

@Composable
fun WorldInfoTab(controller: ChatController) {
    val c = Bucket.colors
    val container = controller.container
    val scope = rememberCoroutineScope()
    val sessionId = controller.sessionId
    val linkedIds = remember(controller.character?.worldBookIds, controller.members) {
        if (controller.isGroup) controller.members.flatMap { it.worldBookIds }.distinct()
        else controller.character?.worldBookIds.orEmpty()
    }
    var books by remember { mutableStateOf<List<WorldBook>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(linkedIds) {
        loaded = false
        books = container.worldInfo.loadBooks(linkedIds)
        loaded = true
    }

    if (sessionId == null) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            item {
                Text(
                    "Send a message first to configure per-chat World Info toggles.",
                    color = c.textMuted,
                    fontSize = 14.sp,
                )
            }
        }
        return
    }

    val state by remember(sessionId) { container.worldChat.observe(sessionId) }
        .collectAsStateWithLifecycle(WorldInfoChatState())

    fun toggleBook(bookId: String) {
        scope.launch {
            container.worldChat.update(sessionId) { st ->
                st.copy(disabledBooks = if (bookId in st.disabledBooks) st.disabledBooks - bookId else st.disabledBooks + bookId)
            }
        }
    }

    fun toggleEntry(key: String) {
        scope.launch {
            container.worldChat.update(sessionId) { st ->
                st.copy(disabledEntries = if (key in st.disabledEntries) st.disabledEntries - key else st.disabledEntries + key)
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(
                    "Toggles here apply only to this chat.",
                    color = c.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
                if (loaded && books.isEmpty()) {
                    Text(
                        if (linkedIds.isEmpty()) "No world books are linked to this chat's character."
                        else "The linked world books could not be loaded.",
                        color = c.textMuted,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
        if (!loaded) {
            item {
                Text("Loading…", color = c.textMuted, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
            }
        }
        books.forEach { book ->
            val bookEnabled = book.id !in state.disabledBooks
            item(key = "book:${book.id}") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    BoolToggle(
                        label = book.name,
                        note = if (bookEnabled) "${book.entries.size} entries" else "Off for this chat",
                        value = bookEnabled,
                    ) { toggleBook(book.id) }
                }
            }
            if (bookEnabled) {
                items(book.entries, key = { entry -> "entry:${book.id}:${entry.uid}" }) { entry ->
                    val key = entryKey(book.id, entry.uid)
                    val entryEnabled = key !in state.disabledEntries
                    val title = entry.comment.ifEmpty { "(untitled entry)" }
                    val note = buildList {
                        if (entry.disabled) add("disabled in book")
                        if (entry.constant) add("constant")
                        else if (entry.keys.isNotEmpty()) add(entry.keys.take(3).joinToString(", "))
                        if (entry.position == WorldPosition.AtDepth) add("depth ${entry.depth}")
                        if (entry.group.isNotEmpty()) add("group ${entry.group}")
                    }.joinToString(" · ")
                    Column(Modifier.padding(horizontal = 22.dp)) {
                        BoolToggle(
                            label = title,
                            note = note.ifEmpty { null },
                            value = entryEnabled && !entry.disabled,
                        ) { if (!entry.disabled) toggleEntry(key) }
                    }
                }
            }
        }
    }
}
