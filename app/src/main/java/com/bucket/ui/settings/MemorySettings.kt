package com.bucket.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.AppContainer
import com.bucket.data.rag.MemorySettings
import com.bucket.prompt.PromptConfig
import com.bucket.ui.theme.Bucket
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun MemorySettingsPage(container: AppContainer, config: PromptConfig) {
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(MemorySettings()) }
    var loaded by remember { mutableStateOf(false) }
    val latestSettings = rememberUpdatedState(settings)

    LaunchedEffect(Unit) {
        settings = container.memories.loadSettings()
        loaded = true
    }
    LaunchedEffect(settings, loaded) {
        if (!loaded) return@LaunchedEffect
        delay(400)
        container.memories.saveSettings(settings)
    }
    DisposableEffect(loaded) {
        if (!loaded) return@DisposableEffect onDispose {}
        onDispose { container.appScope.launch { container.memories.saveSettings(latestSettings.value) } }
    }

    val prefix = config.prefix
    val suffix = config.suffix
    val placeholderMissing = !prefix.contains("\$MEMORY\$") && !suffix.contains("\$MEMORY\$")

    SettingsSectionHeader("Long-term memory")
    BoolToggle(
        label = "Enable long-term memory",
        note = "After each reply a small model call extracts durable facts and caches retrieval queries for the next turn. On send, the cached queries and your message are embedded and matched against the stored facts. Applies to every character.",
        value = settings.enabled,
    ) { settings = settings.copy(enabled = it) }
    OptionRow(
        label = "Memory scope",
        note = "Character shares memories across every chat with the same character. Chat keeps each conversation separate.",
        options = listOf("character" to "Character", "session" to "Chat"),
        value = settings.scope,
    ) { settings = settings.copy(scope = it) }
    SettingsTextField(
        label = "Memory model",
        value = settings.model,
        placeholder = "Uses main model",
        note = "Used for the background extraction and query calls. Leave blank to use the main model.",
    ) { settings = settings.copy(model = it) }

    SettingsSectionHeader("Retrieval")
    SettingsTextField("Max memories injected", settings.maxResults, numeric = true) { settings = settings.copy(maxResults = it) }
    SettingsTextField(
        label = "Minimum similarity",
        value = settings.minSimilarity,
        note = "Lower keeps more distant memories, higher only strong matches.",
        numeric = true,
    ) { settings = settings.copy(minSimilarity = it) }
    SettingsTextField("Queries per turn", settings.maxQueries, numeric = true) { settings = settings.copy(maxQueries = it) }

    SettingsSectionHeader("Extraction")
    SettingsTextField(
        label = "Extract every N messages",
        value = settings.everyNMessages,
        note = "How many new messages accumulate before another memory extraction call.",
        numeric = true,
    ) { settings = settings.copy(everyNMessages = it) }
    SettingsTextField(
        label = "Max stored memories",
        value = settings.maxStored,
        note = "Pinned memories are never pruned.",
        numeric = true,
    ) { settings = settings.copy(maxStored = it) }
    SettingsTextField("Messages per backfill call", settings.backfillChunk, numeric = true) { settings = settings.copy(backfillChunk = it) }
    if (placeholderMissing) {
        Text(
            "Your system prompt does not contain \$MEMORY\$, so retrieved memories will not reach the model. Add it in Prompt & Context → System Prompt.",
            color = c.textMuted,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(vertical = 8.dp),
        )
    }
}
