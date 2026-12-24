package com.bucket.ui.settings

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.prompt.PromptConfig
import com.bucket.prompt.PromptLayout
import com.bucket.prompt.PromptLayouts
import com.bucket.prompt.PromptPresetJson
import com.bucket.prompt.PromptSection
import com.bucket.prompt.PromptSectionKind
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PromptSectionsSettings(
    config: PromptConfig,
    onChange: (PromptConfig) -> Unit,
) {
    val c = Bucket.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val layout = config.promptLayout
    val latestLayout = rememberUpdatedState(layout)
    val latestConfig = rememberUpdatedState(config)
    var editingId by remember { mutableStateOf<String?>(null) }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragAccum by remember { mutableStateOf(0f) }
    var addOpen by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var pendingExport by remember { mutableStateOf<String?>(null) }
    val rowHeightPx = with(LocalDensity.current) { 58.dp.toPx() }

    fun update(next: PromptLayout, enable: Boolean = true) {
        onChange(latestConfig.value.withPromptLayout(if (enable) next.copy(enabled = true) else next))
    }

    fun move(from: Int, to: Int) {
        val cur = latestLayout.value
        if (from !in cur.sections.indices || to !in cur.sections.indices) return
        val list = cur.sections.toMutableList()
        val item = list.removeAt(from)
        list.add(to, item)
        update(cur.copy(sections = list))
    }

    fun replaceSection(section: PromptSection) {
        val cur = latestLayout.value
        update(cur.copy(sections = cur.sections.map { if (it.id == section.id) section else it }))
    }

    fun deleteSection(id: String) {
        val cur = latestLayout.value
        update(cur.copy(sections = cur.sections.filterNot { it.id == id }))
        if (editingId == id) editingId = null
    }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val json = pendingExport ?: return@rememberLauncherForActivityResult
        pendingExport = null
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                        ?: error("no output stream")
                }.isSuccess
            }
            status = if (ok) "Exported prompt preset." else "Could not write the file."
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                        ?: error("Could not read file")
                    val name = uri.lastPathSegment?.substringAfterLast('/') ?: "preset.json"
                    PromptPresetJson.parse(text, name)
                }
            }
            result.onSuccess { imported ->
                update(imported)
                editingId = null
                status = "Imported ${imported.name} (${imported.sections.size} sections). Custom section order is on."
            }.onFailure { status = "Import failed: ${it.message ?: "invalid preset"}" }
        }
    }

    BoolToggle(
        label = "Use custom prompt section order",
        note = "When on, prompts are built from the ordered sections below instead of Prefix/Suffix. Sections before Chat History are sent before history; sections after it are post-history injections. Text sections support \$PLACEHOLDERS\$ and {{...}} macros.",
        value = layout.enabled,
    ) { enabled ->
        val base = latestLayout.value
        val sections = if (base.sections.isEmpty()) PromptLayouts.default(latestConfig.value.prefix, latestConfig.value.suffix).sections else base.sections
        onChange(latestConfig.value.withPromptLayout(base.copy(sections = sections, enabled = enabled)))
    }

    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsButton("Import ST Preset", modifier = Modifier.weight(1f)) {
            importer.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
        SettingsButton("Export ST Preset", modifier = Modifier.weight(1f)) {
            val json = PromptPresetJson.serialize(latestLayout.value, latestConfig.value)
            pendingExport = json
            saver.launch(
                Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "prompt-preset.json")
                },
            )
        }
    }
    status?.let { MutedNote(it) }

    SettingsSectionHeader("Sections (${layout.sections.size})")
    MutedNote("Long-press and drag the ≡ handle to reorder, or use ↑ / ↓. Editing a section enables custom order.")
    layout.sections.forEachIndexed { idx, section ->
        val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
        val dragging = draggingId == section.id
        val isEditing = editingId == section.id
        Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(if (dragging) c.accent.copy(alpha = 0.18f) else c.bgSecondary)
                    .border(1.dp, if (isEditing || dragging) c.accent else c.borderPrimary, shape)
                    .padding(10.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .pointerInput(section.id) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        draggingId = section.id
                                        dragAccum = 0f
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        dragAccum += dragAmount.y
                                        val cur = latestLayout.value
                                        val at = cur.sections.indexOfFirst { it.id == section.id }
                                        if (at < 0) return@detectDragGesturesAfterLongPress
                                        if (dragAccum > rowHeightPx && at < cur.sections.lastIndex) {
                                            move(at, at + 1)
                                            dragAccum = 0f
                                        } else if (dragAccum < -rowHeightPx && at > 0) {
                                            move(at, at - 1)
                                            dragAccum = 0f
                                        }
                                    },
                                    onDragEnd = {
                                        draggingId = null
                                        dragAccum = 0f
                                    },
                                    onDragCancel = {
                                        draggingId = null
                                        dragAccum = 0f
                                    },
                                )
                            }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                    ) {
                        Text("≡", color = c.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.weight(1f).padding(start = 4.dp)) {
                        Text(
                            section.name.ifEmpty { "(unnamed section)" },
                            color = if (section.enabled) c.textPrimary else c.textMuted,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "${section.kind.label} · ${section.role}" + if (section.enabled) "" else " · off",
                            color = c.textMuted,
                            fontSize = 12.sp,
                        )
                    }
                    SettingsButton(if (isEditing) "Done" else "Edit") {
                        editingId = if (isEditing) null else section.id
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SettingsButton(if (section.enabled) "Disable" else "Enable") {
                        replaceSection(section.copy(enabled = !section.enabled))
                    }
                    SettingsButton("↑", enabled = idx > 0) { move(idx, idx - 1) }
                    SettingsButton("↓", enabled = idx < layout.sections.lastIndex) { move(idx, idx + 1) }
                    SettingsButton("Delete", danger = true) { deleteSection(section.id) }
                }
                if (isEditing) {
                    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                        SettingsTextField("Name", section.name, "Section name", capitalization = KeyboardCapitalization.Sentences) {
                            replaceSection(section.copy(name = it))
                        }
                        OptionRow(
                            label = "Role",
                            options = listOf("system" to "System", "user" to "User", "assistant" to "Assistant"),
                            value = PromptLayouts.normalizeRole(section.role),
                            onChange = { replaceSection(section.copy(role = it)) },
                        )
                        if (section.kind == PromptSectionKind.Template) {
                            SettingsTextField(
                                label = "Content",
                                value = section.content,
                                placeholder = "Text with \$CHARNAME\$, \$USRDESC\$ and {{char}} macros",
                                note = "Supports \$PLACEHOLDERS\$ and {{...}} macros. Role controls the message role.",
                                multiline = true,
                                capitalization = KeyboardCapitalization.Sentences,
                            ) { replaceSection(section.copy(content = it)) }
                        } else {
                            MutedNote("${section.kind.label} is generated automatically from the character, chat, or retrieval data.")
                        }
                    }
                }
            }
        }
    }

    SettingsButton("+ Add Section", modifier = Modifier.fillMaxWidth()) { addOpen = true }

    if (addOpen) {
        AlertDialog(
            onDismissRequest = { addOpen = false },
            containerColor = c.bgSecondary,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            title = { Text("Add section") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PromptSectionKind.entries.forEach { kind ->
                        Text(
                            kind.label,
                            color = c.textPrimary,
                            fontSize = 15.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .pressable {
                                    addOpen = false
                                    val cur = latestLayout.value
                                    val base = if (cur.sections.isEmpty()) PromptLayouts.default(latestConfig.value.prefix, latestConfig.value.suffix).copy(name = cur.name, enabled = cur.enabled) else cur
                                    val next = PromptLayouts.addSection(base, kind)
                                    update(next)
                                    editingId = next.sections.lastOrNull()?.id
                                }
                                .padding(vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { addOpen = false }) { Text("Cancel", color = c.accent) } },
        )
    }
}
