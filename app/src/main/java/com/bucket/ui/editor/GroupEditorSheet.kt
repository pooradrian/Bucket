package com.bucket.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.bucket.data.chat.ChatRepository.Companion.newId
import com.bucket.data.home.HomeCharacter
import com.bucket.data.library.EditableGroup
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket

/**
 * 1.x GroupEditor. [group] null creates one; [fixedMemberId] is always a member and listed first (Convert to Group).
 */
@Composable
fun GroupEditorSheet(
    characters: List<HomeCharacter>,
    group: EditableGroup?,
    onClose: () -> Unit,
    onSave: (EditableGroup) -> Unit,
    title: String = "Edit Group Chat",
    saveLabel: String = "Save Group",
    fixedMemberId: String? = null,
    defaultName: String = "",
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    var name by remember { mutableStateOf(group?.name ?: defaultName) }
    var description by remember { mutableStateOf(group?.description.orEmpty()) }
    var selected by remember { mutableStateOf(group?.memberIds ?: listOfNotNull(fixedMemberId)) }
    var query by remember { mutableStateOf("") }
    val valid = name.isNotBlank() && selected.isNotEmpty()

    BottomSheet(title, 0.85f, onClose) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Label("Group Name")
            BoxedInput(name, { name = it }, "Enter group name", c.accent, d.cardRadius, 12.dp, d.fontBody, modifier = Modifier.padding(bottom = 16.dp))
            Label("Description (optional)")
            BoxedInput(
                description, { description = it }, "What is this group about?", c.accent, d.cardRadius, 12.dp, d.fontBody,
                minHeight = 60.dp, modifier = Modifier.padding(bottom = 16.dp),
            )
            Label("Select Characters")
            BoxedInput(
                query, { query = it }, "Search characters...", c.borderPrimary, d.cardRadius, 10.dp, d.fontBody,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            val q = query.trim().lowercase()
            val shown = if (q.isEmpty()) characters else characters.filter {
                it.id == fixedMemberId || it.name.lowercase().contains(q) || it.description.lowercase().contains(q)
            }
            val rule = c.borderPrimary
            shown.forEach { ch ->
                val fixed = ch.id == fixedMemberId
                val on = fixed || ch.id in selected
                Row(
                    Modifier
                        .fillMaxWidth()
                        .drawBehind { drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
                        .pressable { if (!fixed) selected = if (ch.id in selected) selected - ch.id else selected + ch.id }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.padding(end = 12.dp).size(40.dp).clip(CircleShape).background(c.bgSecondary), contentAlignment = Alignment.Center) {
                        if (ch.icon.isNotEmpty()) {
                            AsyncImage(ch.icon, null, Modifier.size(40.dp), contentScale = ContentScale.Crop)
                        } else {
                            Text(ch.name.take(1), color = c.textMuted, fontSize = 16.sp)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(ch.name, color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        if (ch.description.isNotEmpty()) {
                            Text(ch.description, color = c.textMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Box(
                        Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(if (on) c.accent else androidx.compose.ui.graphics.Color.Transparent)
                            .border(2.dp, if (on) c.accent else c.borderPrimary, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (on) Text("✓", color = c.bgPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (characters.isEmpty()) EmptyNote("No characters yet.\nCreate some characters first.")
            else if (shown.isEmpty()) EmptyNote("No matching characters.")
            Box(
                Modifier
                    .padding(top = 16.dp)
                    .fillMaxWidth()
                    .alpha(if (valid) 1f else 0.4f)
                    .clip(RoundedCornerShape(d.cardRadius))
                    .background(c.accent)
                    .pressable {
                        if (!valid) return@pressable
                        val ids = if (fixedMemberId != null && fixedMemberId !in selected) listOf(fixedMemberId) + selected else selected
                        onSave(EditableGroup(group?.id ?: newId(), name.trim(), description.trim(), ids))
                    }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) { Text(saveLabel, color = c.bgPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, color = Bucket.colors.accent, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 6.dp))
}
