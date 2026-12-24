package com.bucket.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.AppContainer
import com.bucket.data.worldinfo.WorldBook
import com.bucket.data.worldinfo.WorldBookSummary
import com.bucket.data.worldinfo.WorldEntry
import com.bucket.data.worldinfo.WorldInfoRepository
import com.bucket.data.worldinfo.WorldInfoSettings as WorldSettings
import com.bucket.data.worldinfo.WorldPosition
import com.bucket.data.worldinfo.WorldRole
import com.bucket.data.worldinfo.SelectiveLogic
import com.bucket.prompt.PromptConfig
import com.bucket.ui.editor.BottomSheet
import com.bucket.ui.home.ActionStyle
import com.bucket.ui.home.BucketCard
import com.bucket.ui.home.CardActionButton
import com.bucket.ui.home.CardActionRow
import com.bucket.ui.home.CardSubtitle
import com.bucket.ui.home.CardTitle
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun WorldInfoSettings(
    container: AppContainer,
    config: PromptConfig,
    onChange: (PromptConfig) -> Unit,
    onOpenEditor: (WorldBookSummary?) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val books by remember { container.worldInfo.observeSummaries() }.collectAsStateWithLifecycle(emptyList())
    var loading by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<WorldBookSummary?>(null) }
    var pendingExport by remember { mutableStateOf<Pair<String, String>?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            loading = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val fileName = displayName(ctx, uri)
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("Could not read file")
                    container.worldInfo.importStJson(bytes, fileName)
                }
            }
            loading = false
            result.onSuccess { Toast.makeText(ctx, "Imported ${it.name} (${it.entryCount} entries)", Toast.LENGTH_SHORT).show() }
                .onFailure { Toast.makeText(ctx, "Could not import: ${it.message ?: "invalid file"}", Toast.LENGTH_LONG).show() }
        }
    }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pending = pendingExport ?: return@rememberLauncherForActivityResult
        pendingExport = null
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                runCatching {
                    val json = container.worldInfo.exportStJson(pending.first)
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                        ?: error("Could not open the chosen file for writing.")
                }.exceptionOrNull()
            }
            Toast.makeText(
                ctx,
                if (err == null) "Exported ${pending.second}" else "Export failed: ${err.message ?: "unknown error"}",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun exportBook(book: WorldBookSummary) {
        val safe = book.name.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifEmpty { "world-info" } + ".json"
        pendingExport = book.id to book.name
        exporter.launch(
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, safe)
            },
        )
    }

    val settings = config.worldInfoSettings()
    fun update(next: WorldSettings) = onChange(config.withWorldInfoSettings(next))

    BoolToggle(
        label = "World Info",
        note = "Scan books linked to the character and inject activated entries into the prompt",
        value = settings.enabled,
    ) { update(settings.copy(enabled = it)) }

    BucketCard(Modifier.pressable { onOpenEditor(null) }) {
        CardTitle("New World Book")
        CardSubtitle("Create keyword-triggered entries in the app")
    }
    BucketCard(Modifier.pressable { if (!loading) picker.launch(arrayOf("application/json", "text/*", "*/*")) }) {
        CardTitle(if (loading) "Loading..." else "Import World Info")
        CardSubtitle("Import a SillyTavern world .json file")
    }

    books.forEach { book ->
        BucketCard(Modifier.pressable { onOpenEditor(book) }) {
            CardTitle(book.name)
            CardSubtitle("${book.entryCount} entries · tap to edit")
            CardActionRow {
                CardActionButton("Export") { exportBook(book) }
                CardActionButton("Remove", ActionStyle.Danger) { confirmDelete = book }
            }
        }
    }

    if (books.isEmpty() && !loading) {
        MutedNote("No world books yet. Create one or import a SillyTavern .json file.")
    }

    SettingsSectionHeader("Scanning defaults")
    IntSettingField("Scan depth", settings.scanDepth, "Messages scanned for keywords", resetTo = 2) {
        update(settings.copy(scanDepth = it.coerceAtLeast(0)))
    }
    IntSettingField("Token budget", settings.budgetTokens, "0 = unlimited", resetTo = 4096) {
        update(settings.copy(budgetTokens = it.coerceAtLeast(0)))
    }
    IntSettingField("Max recursion steps", settings.maxRecursionSteps, "0 = off; entries can trigger other entries", resetTo = 0) {
        update(settings.copy(maxRecursionSteps = it.coerceAtLeast(0)))
    }
    OptionRow(
        label = "Case sensitive",
        note = "Default for entries that inherit this setting",
        options = listOf("false" to "Ignore case", "true" to "Case-sensitive"),
        value = settings.caseSensitive.toString(),
    ) { update(settings.copy(caseSensitive = it == "true")) }
    OptionRow(
        label = "Match whole words",
        note = "Default for entries that inherit this setting",
        options = listOf("true" to "Whole words", "false" to "Substring"),
        value = settings.matchWholeWords.toString(),
    ) { update(settings.copy(matchWholeWords = it == "true")) }

    confirmDelete?.let { book ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = Bucket.colors.bgSecondary,
            titleContentColor = Bucket.colors.textPrimary,
            textContentColor = Bucket.colors.textSecondary,
            title = { Text("Remove world book") },
            text = { Text("Delete \"${book.name}\" and its ${book.entryCount} entries?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch { container.worldInfo.deleteBook(book.id) }
                }) { Text("Delete", color = Bucket.colors.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel", color = Bucket.colors.textMuted) } },
        )
    }
}

private fun displayName(ctx: Context, uri: Uri): String =
    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (i >= 0 && c.moveToFirst()) c.getString(i) else null
    } ?: uri.lastPathSegment ?: "world-info.json"

@Composable
internal fun WorldBookEditorSheet(
    container: AppContainer,
    book: WorldBookSummary?,
    onClose: () -> Unit,
) {
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    var name by remember(book) { mutableStateOf(book?.name ?: "") }
    val entries = remember(book) { mutableStateListOf<WorldEntry>() }
    var loaded by remember(book) { mutableStateOf(book == null) }
    var editingIndex by remember(book) { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(book) {
        if (book != null) {
            entries.clear()
            entries += container.worldInfo.loadBook(book.id)?.entries.orEmpty()
            loaded = true
        } else {
            entries.clear()
            loaded = true
        }
    }

    val closeSheet = { if (editingIndex != null) editingIndex = null else onClose() }
    val title = when {
        editingIndex != null -> "Edit Entry"
        book != null -> "Edit World Book"
        else -> "New World Book"
    }
    BottomSheet(title, 0.9f, closeSheet) {
        val idx = editingIndex
        if (idx != null && idx in entries.indices) {
            val entry = entries[idx]
            EntryEditor(
                entry = entry,
                modifier = Modifier.weight(1f, fill = false),
                onChange = { next -> if (idx in entries.indices) entries[idx] = next },
            )
        } else {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                if (!loaded) {
                    MutedNote("Loading entries…")
                    return@Column
                }
                SettingsTextField("Name", name, "e.g. Fantasy World", capitalization = KeyboardCapitalization.Sentences) { name = it }
                SettingsSectionHeader("Entries (${entries.size})")
                entries.forEachIndexed { i, entry ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                            .clip(RoundedCornerShape(Bucket.dimens.inputRadius))
                            .border(1.dp, c.borderPrimary, RoundedCornerShape(Bucket.dimens.inputRadius))
                            .padding(10.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().pressable { editingIndex = i }.padding(bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.comment.ifEmpty { "(untitled)" },
                                    color = if (entry.disabled) c.textMuted else c.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    entrySummary(entry),
                                    color = c.textMuted,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            SettingsButton(if (entry.disabled) "Enable" else "Disable") {
                                entries[i] = entry.copy(disabled = !entry.disabled)
                            }
                            if (i > 0) SettingsButton("↑") {
                                val item = entries.removeAt(i)
                                entries.add(i - 1, item)
                            }
                            if (i < entries.lastIndex) SettingsButton("↓") {
                                val item = entries.removeAt(i)
                                entries.add(i + 1, item)
                            }
                            SettingsButton("Delete", danger = true) { entries.removeAt(i) }
                        }
                    }
                }
                SettingsButton("+ Add entry", modifier = Modifier.fillMaxWidth()) {
                    val nextUid = (entries.maxOfOrNull { it.uid } ?: -1) + 1
                    entries += WorldEntry(uid = nextUid)
                }
                Spacer(Modifier.size(12.dp))
                SettingsButton("Save", filled = true, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
                    if (saving) return@SettingsButton
                    saving = true
                    scope.launch {
                        container.worldInfo.saveBook(
                            WorldBook(
                                id = book?.id ?: WorldInfoRepository.newId(),
                                name = name.trim().ifEmpty { "World Book" },
                                entries = entries.mapIndexed { i, e -> e.copy(displayIndex = i) },
                            ),
                        )
                        saving = false
                        onClose()
                    }
                }
                Spacer(Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun EntryEditor(
    entry: WorldEntry,
    modifier: Modifier = Modifier,
    onChange: (WorldEntry) -> Unit,
) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        SettingsTextField(
            "Title",
            entry.comment,
            "Short name for this entry",
            capitalization = KeyboardCapitalization.Sentences,
        ) { onChange(entry.copy(comment = it)) }
        SettingsTextField(
            "Content",
            entry.content,
            "Text injected into the prompt when this entry activates",
            multiline = true,
            capitalization = KeyboardCapitalization.Sentences,
        ) { onChange(entry.copy(content = it)) }

        SettingsSectionHeader("Trigger")
        CsvKeysField(
            "Keywords",
            entry.keys,
            "comma, separated, keywords",
            "Any keyword matches. /regex/flags is supported.",
        ) { onChange(entry.copy(keys = it)) }
        CsvKeysField(
            "Secondary keywords",
            entry.secondaryKeys,
            "optional, secondary, keywords",
            "Used with Selective logic when Selective is on.",
        ) { onChange(entry.copy(secondaryKeys = it)) }
        BoolToggle("Constant", note = "Always activate without keyword matching (still respects probability)", value = entry.constant) {
            onChange(entry.copy(constant = it))
        }
        BoolToggle("Enabled", value = !entry.disabled) { onChange(entry.copy(disabled = !it)) }
        BoolToggle("Selective", note = "Require secondary keywords to match using the selected logic", value = entry.selective) {
            onChange(entry.copy(selective = it))
        }
        if (entry.selective) {
            ChoiceField(
                "Selective logic",
                entry.selectiveLogic,
                listOf(
                    SelectiveLogic.AndAny to "And any",
                    SelectiveLogic.NotAll to "Not all",
                    SelectiveLogic.NotAny to "Not any",
                    SelectiveLogic.AndAll to "And all",
                ),
            ) { onChange(entry.copy(selectiveLogic = it)) }
        }

        SettingsSectionHeader("Injection")
        IntField("Order", entry.order, "100", "Higher order inserts first within the same position") {
            onChange(entry.copy(order = it))
        }
        ChoiceField(
            "Position",
            entry.position,
            WorldPosition.entries.map { it to positionLabel(it) },
        ) { onChange(entry.copy(position = it)) }
        if (entry.position == WorldPosition.AtDepth) {
            IntField("Depth", entry.depth, "4", "0 = after the latest message; 1 = before the latest message") {
                onChange(entry.copy(depth = it.coerceAtLeast(0)))
            }
            ChoiceField(
                "Role",
                entry.role,
                listOf(WorldRole.System to "System", WorldRole.User to "User", WorldRole.Assistant to "Assistant"),
            ) { onChange(entry.copy(role = it)) }
        }
        if (entry.position == WorldPosition.Outlet) {
            SettingsTextField(
                "Outlet name",
                entry.outletName,
                "Leave blank to use the title",
                note = "Entries with this name are inserted into {{outlet::Name}} placeholders",
            ) { onChange(entry.copy(outletName = it)) }
        }

        SettingsSectionHeader("Probability")
        IntField("Probability (%)", entry.probability, "100", "0 = never, 100 = always") {
            onChange(entry.copy(probability = it.coerceIn(0, 100)))
        }
        BoolToggle("Use probability", value = entry.useProbability) { onChange(entry.copy(useProbability = it)) }

        SettingsSectionHeader("Inclusion group")
        SettingsTextField("Group", entry.group, "e.g. location", "Only one entry from the same group is normally chosen") {
            onChange(entry.copy(group = it))
        }
        BoolToggle("Group override", note = "This entry wins its group when active", value = entry.groupOverride) {
            onChange(entry.copy(groupOverride = it))
        }
        IntField("Group weight", entry.groupWeight, "100") { onChange(entry.copy(groupWeight = it.coerceAtLeast(1))) }
        TriStateField("Use group scoring", entry.useGroupScoring) { onChange(entry.copy(useGroupScoring = it)) }

        SettingsSectionHeader("Matching")
        OptionalIntField("Scan depth", entry.scanDepth, "Default", "Leave blank to use the global default") {
            onChange(entry.copy(scanDepth = it?.coerceAtLeast(0)))
        }
        TriStateField("Case sensitive", entry.caseSensitive) { onChange(entry.copy(caseSensitive = it)) }
        TriStateField("Match whole words", entry.matchWholeWords) { onChange(entry.copy(matchWholeWords = it)) }

        SettingsSectionHeader("Timing")
        IntField("Sticky", entry.sticky, "0", "Stay active for this many extra replies") {
            onChange(entry.copy(sticky = it.coerceAtLeast(0)))
        }
        IntField("Cooldown", entry.cooldown, "0", "Replies to wait after sticky ends before reactivating") {
            onChange(entry.copy(cooldown = it.coerceAtLeast(0)))
        }
        IntField("Delay", entry.delay, "0", "Replies to wait before this entry can activate") {
            onChange(entry.copy(delay = it.coerceAtLeast(0)))
        }

        SettingsSectionHeader("Recursion")
        BoolToggle("Exclude recursion", note = "Never activate from another entry's content", value = entry.excludeRecursion) {
            onChange(entry.copy(excludeRecursion = it))
        }
        BoolToggle("Prevent recursion", note = "Do not let this entry trigger other entries", value = entry.preventRecursion) {
            onChange(entry.copy(preventRecursion = it))
        }
        IntField("Delay until recursion", entry.delayUntilRecursion, "0", "0 = immediate; N = recursion step N or later") {
            onChange(entry.copy(delayUntilRecursion = it.coerceAtLeast(0)))
        }
        Spacer(Modifier.size(24.dp))
    }
}

@Composable
private fun IntSettingField(
    label: String,
    value: Int,
    note: String? = null,
    resetTo: Int? = null,
    onChange: (Int) -> Unit,
) {
    var text by remember { mutableStateOf(value.toString()) }
    LaunchedEffect(value) {
        if (text.trim().toIntOrNull() != value) text = value.toString()
    }
    SettingsTextField(
        label,
        text,
        placeholder = value.toString(),
        note = note,
        numeric = true,
        resetTo = resetTo?.toString(),
    ) { raw ->
        text = raw
        raw.trim().toIntOrNull()?.let(onChange)
    }
}

@Composable
private fun IntField(
    label: String,
    value: Int,
    placeholder: String = "",
    note: String? = null,
    onChange: (Int) -> Unit,
) {
    var text by remember { mutableStateOf(value.toString()) }
    LaunchedEffect(value) {
        if (text.trim().toIntOrNull() != value) text = value.toString()
    }
    SettingsTextField(label, text, placeholder, note, numeric = true) { raw ->
        text = raw
        raw.trim().toIntOrNull()?.let(onChange)
    }
}

@Composable
private fun OptionalIntField(
    label: String,
    value: Int?,
    placeholder: String = "",
    note: String? = null,
    onChange: (Int?) -> Unit,
) {
    var text by remember { mutableStateOf(value?.toString().orEmpty()) }
    LaunchedEffect(value) {
        if (value == null) {
            if (text.isNotBlank()) text = ""
        } else if (text.trim().toIntOrNull() != value) {
            text = value.toString()
        }
    }
    SettingsTextField(label, text, placeholder, note, numeric = true) { raw ->
        text = raw
        if (raw.isBlank()) onChange(null) else raw.trim().toIntOrNull()?.let(onChange)
    }
}

@Composable
private fun CsvKeysField(
    label: String,
    keys: List<String>,
    placeholder: String,
    note: String? = null,
    onChange: (List<String>) -> Unit,
) {
    var text by remember { mutableStateOf(keys.joinToString(", ")) }
    LaunchedEffect(keys) {
        if (parseKeys(text) != keys) text = keys.joinToString(", ")
    }
    SettingsTextField(label, text, placeholder, note) { raw ->
        text = raw
        onChange(parseKeys(raw))
    }
}

private fun parseKeys(raw: String): List<String> =
    raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

@Composable
private fun TriStateField(
    label: String,
    value: Boolean?,
    onChange: (Boolean?) -> Unit,
) {
    OptionRow(
        label = label,
        options = listOf("inherit" to "Inherit", "true" to "Yes", "false" to "No"),
        value = when (value) {
            null -> "inherit"
            true -> "true"
            false -> "false"
        },
    ) {
        onChange(
            when (it) {
                "true" -> true
                "false" -> false
                else -> null
            },
        )
    }
}

@Composable
private fun <T> ChoiceField(
    label: String,
    value: T,
    options: List<Pair<T, String>>,
    onChange: (T) -> Unit,
) {
    val c = Bucket.colors
    var open by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.first == value }?.second ?: ""
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)

    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Text(
            label,
            color = c.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        Box(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(c.bgSecondary)
                .border(1.dp, c.borderPrimary, shape)
                .pressable { open = true }
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            Text(current, color = c.textPrimary, fontSize = Bucket.dimens.fontBody)
        }
    }

    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            containerColor = c.bgSecondary,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            title = { Text(label) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    options.forEach { (option, text) ->
                        Text(
                            (if (option == value) "✓ " else "") + text,
                            color = if (option == value) c.accent else c.textPrimary,
                            fontSize = 15.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .pressable {
                                    open = false
                                    onChange(option)
                                }
                                .padding(vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Cancel", color = c.accent) } },
        )
    }
}

private fun positionLabel(position: WorldPosition): String = when (position) {
    WorldPosition.BeforeChar -> "Before character"
    WorldPosition.AfterChar -> "After character"
    WorldPosition.AntTop -> "Author's note top"
    WorldPosition.AntBottom -> "Author's note bottom"
    WorldPosition.AtDepth -> "At depth"
    WorldPosition.ExampleTop -> "Before examples"
    WorldPosition.ExampleBottom -> "After examples"
    WorldPosition.Outlet -> "Outlet"
}

private fun entrySummary(entry: WorldEntry): String = buildList {
    if (entry.disabled) add("disabled")
    if (entry.constant) add("constant") else if (entry.keys.isEmpty()) add("no keywords") else add(entry.keys.take(3).joinToString(", "))
    add(positionLabel(entry.position))
    if (entry.position == WorldPosition.AtDepth) add("depth ${entry.depth}")
    if (entry.group.isNotEmpty()) add("group ${entry.group}")
}.joinToString(" · ")
