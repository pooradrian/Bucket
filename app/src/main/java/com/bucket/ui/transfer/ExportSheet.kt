package com.bucket.ui.transfer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.data.transfer.ExportCandidates
import com.bucket.ui.editor.BottomSheet
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket

internal enum class ExportFormatOption { CCV1, CCV2, BUK }

@Composable
internal fun ExportSheet(
    candidates: ExportCandidates?,
    format: ExportFormatOption?,
    onFormat: (ExportFormatOption) -> Unit,
    selectedChars: Set<String>,
    onChars: (Set<String>) -> Unit,
    selectedGroups: Set<String>,
    onGroups: (Set<String>) -> Unit,
    selectedFolders: Set<String>,
    onFolders: (Set<String>) -> Unit,
    includeSettings: Boolean,
    onSettings: (Boolean) -> Unit,
    includeLorebooks: Boolean,
    onLorebooks: (Boolean) -> Unit,
    includeChats: Boolean,
    onChats: (Boolean) -> Unit,
    exporting: Boolean,
    onExport: () -> Unit,
    onClose: () -> Unit,
) {
    val c = Bucket.colors
    BottomSheet("Export", 0.85f, onClose) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            if (candidates == null) {
                Text("Loading…", color = c.textMuted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 20.dp))
                return@Column
            }
            SectionLabel("Format")
            for (option in ExportFormatOption.entries) {
                ToggleRow(
                    when (option) {
                        ExportFormatOption.CCV1 -> "Character Card V1"
                        ExportFormatOption.CCV2 -> "Character Card V2"
                        ExportFormatOption.BUK -> "Bucket (.buk)"
                    },
                    format == option,
                ) { onFormat(option) }
            }
            val hasCustomFields = candidates.characters.any { it.id in selectedChars && it.hasCustomFields }
            if (hasCustomFields && format != null && format != ExportFormatOption.BUK) {
                Hint("Custom fields (e.g. Writing Style) are not saved in this format and will be lost.")
            }
            if (format == ExportFormatOption.BUK) {
                Hint("Custom fields (e.g. Writing Style) are stored in this .buk file but can only be read by Bucket. Importing this file into any other app will lose them.")
                SectionLabel("Include")
                ToggleRow("Settings", includeSettings) { onSettings(!includeSettings) }
                ToggleRow("Lorebooks & World Info", includeLorebooks) { onLorebooks(!includeLorebooks) }
                ToggleRow("Chat History", includeChats) { onChats(!includeChats) }
            }
            if (format != null) {
                CandidateSection(
                    title = "Characters",
                    items = candidates.characters.map { it.id to it.name },
                    selected = selectedChars,
                    onChange = onChars,
                    selectAllLabel = "Select All",
                    deselectAllLabel = "Deselect All",
                )
            }
            if (format == ExportFormatOption.BUK) {
                CandidateSection(
                    title = "Group Chats",
                    items = candidates.groups.map { it.id to it.name },
                    selected = selectedGroups,
                    onChange = onGroups,
                    selectAllLabel = "Select All Groups",
                    deselectAllLabel = "Deselect All Groups",
                    emptyMessage = "No group chats yet",
                )
                CandidateSection(
                    title = "Folders",
                    items = candidates.folders.map { it.id to it.name },
                    selected = selectedFolders,
                    onChange = onFolders,
                    selectAllLabel = "Select All Folders",
                    deselectAllLabel = "Deselect All Folders",
                    emptyMessage = "No folders yet",
                )
            }
            if (format != null) {
                if (selectedChars.isEmpty() && (format != ExportFormatOption.BUK || selectedGroups.isEmpty())) {
                    Muted("Select at least one character or group to export")
                } else {
                    Box(
                        Modifier.fillMaxWidth().padding(top = 16.dp)
                            .clip(RoundedCornerShape(Bucket.dimens.inputRadius))
                            .background(c.accent)
                            .alpha(if (exporting) 0.4f else 1f)
                            .pressable { if (!exporting) onExport() }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (exporting) "Exporting…" else "Export Now", color = c.bgPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Box(Modifier.padding(bottom = 20.dp))
        }
    }
}

@Composable
private fun CandidateSection(
    title: String,
    items: List<Pair<String, String>>,
    selected: Set<String>,
    onChange: (Set<String>) -> Unit,
    selectAllLabel: String,
    deselectAllLabel: String,
    emptyMessage: String? = null,
) {
    SectionLabel("$title (${selected.size}/${items.size})")
    Text(
        if (selected.size == items.size) deselectAllLabel else selectAllLabel,
        color = Bucket.colors.accent,
        fontSize = 13.sp,
        modifier = Modifier
            .pressable {
                onChange(if (selected.size == items.size) emptySet() else items.mapTo(LinkedHashSet()) { it.first })
            }
            .padding(bottom = 8.dp),
    )
    for ((id, name) in items) {
        ToggleRow(name, id in selected) {
            onChange(if (id in selected) selected - id else selected + id)
        }
    }
    if (items.isEmpty() && emptyMessage != null) Muted(emptyMessage)
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        color = Bucket.colors.accent,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 16.dp, bottom = 10.dp),
    )
}

@Composable
private fun ToggleRow(label: String, active: Boolean, onClick: () -> Unit) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    Box(
        Modifier.fillMaxWidth().padding(bottom = 6.dp)
            .clip(shape)
            .background(if (active) c.accent else Color.Transparent)
            .border(1.dp, c.accent, shape)
            .pressable(onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(label, color = if (active) c.bgPrimary else c.accent, fontSize = 14.sp)
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        color = Bucket.colors.textMuted,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
}

@Composable
private fun Muted(text: String) {
    Text(
        text,
        color = Bucket.colors.textMuted,
        fontSize = 13.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    )
}
