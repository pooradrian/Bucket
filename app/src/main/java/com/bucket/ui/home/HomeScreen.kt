package com.bucket.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.data.home.HomeCharacter
import com.bucket.data.home.HomeData
import com.bucket.data.home.HomeFolder
import com.bucket.data.home.HomeGroup
import com.bucket.data.home.MenuItem
import com.bucket.data.home.WELCOME_ID
import com.bucket.data.home.buildMenuItems
import com.bucket.ui.theme.Bucket
import com.bucket.ui.trapArrows

class HomeActions(
    val openCharacter: (HomeCharacter) -> Unit,
    val openGroup: (HomeGroup) -> Unit,
    val dismissWelcome: () -> Unit,
    val editCharacter: (HomeCharacter) -> Unit,
    val moveCharacter: (HomeCharacter) -> Unit,
    val deleteCharacter: (HomeCharacter) -> Unit,
    val renameFolder: (HomeFolder) -> Unit,
    val deleteFolder: (HomeFolder) -> Unit,
    val editGroup: (HomeGroup) -> Unit,
    val deleteGroup: (HomeGroup) -> Unit,
)

@Composable
fun MenuList(
    data: HomeData?,
    actions: HomeActions,
    expandedFolders: Set<String>,
    onToggleFolder: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    var query by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier
                .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                .fillMaxWidth()
                .border(1.dp, c.borderPrimary, RoundedCornerShape(d.inputRadius))
                .background(c.bgSecondary, RoundedCornerShape(d.inputRadius))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val style = TextStyle(color = c.textPrimary, fontSize = d.fontBody)
            Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                if (query.isEmpty()) Text("Search characters and groups...", style = style.copy(color = c.textMuted))
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = style,
                    cursorBrush = SolidColor(c.textPrimary),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Search),
                    modifier = Modifier.fillMaxWidth().trapArrows(),
                )
            }
            if (query.isNotEmpty()) {
                Text(
                    "✕",
                    color = c.textMuted,
                    fontSize = 18.sp,
                    modifier = Modifier.pressable { query = "" }.padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
                )
            }
        }

        if (data == null) {
            Box(Modifier.fillMaxWidth().padding(top = 56.dp), contentAlignment = Alignment.TopCenter) {
                CircularProgressIndicator(color = c.textMuted, strokeWidth = 2.dp, modifier = Modifier.padding(4.dp))
            }
            return@Column
        }
        val items = remember(data, query, expandedFolders) { buildMenuItems(data, query, expandedFolders) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            if (items.isEmpty()) {
                item {
                    Text(
                        if (query.isNotBlank()) "No matches" else "No characters yet",
                        color = c.textMuted,
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            items(items, key = { it.key }) { item ->
                when (item) {
                    is MenuItem.Folder -> FolderCard(
                        item.folder,
                        item.characterCount,
                        item.expanded,
                        confirming = confirmDelete == item.key,
                        onToggle = { onToggleFolder(item.folder.id) },
                        onRename = { actions.renameFolder(item.folder) },
                        onDelete = { confirmDelete = item.key },
                        onConfirm = { confirmDelete = null; actions.deleteFolder(item.folder) },
                        onCancel = { confirmDelete = null },
                    )
                    is MenuItem.Character -> CharacterCard(
                        item.character,
                        nested = item.nested,
                        confirming = confirmDelete == item.key,
                        onOpen = { actions.openCharacter(item.character) },
                        onMove = { actions.moveCharacter(item.character) },
                        onEdit = { actions.editCharacter(item.character) },
                        onDelete = { confirmDelete = item.key },
                        onConfirm = {
                            confirmDelete = null
                            if (item.character.id == WELCOME_ID) actions.dismissWelcome()
                            else actions.deleteCharacter(item.character)
                        },
                        onCancel = { confirmDelete = null },
                    )
                    is MenuItem.Group -> GroupCard(
                        item.group,
                        confirming = confirmDelete == item.key,
                        onOpen = { actions.openGroup(item.group) },
                        onEdit = { actions.editGroup(item.group) },
                        onDelete = { confirmDelete = item.key },
                        onConfirm = { confirmDelete = null; actions.deleteGroup(item.group) },
                        onCancel = { confirmDelete = null },
                    )
                }
            }
        }
    }
}

@Composable
private fun DeleteRow(confirming: Boolean, onConfirm: () -> Unit, onCancel: () -> Unit, others: @Composable () -> Unit, onDelete: () -> Unit) {
    CardActionRow {
        if (confirming) {
            CardActionButton("Confirm", ActionStyle.Confirm, onConfirm)
            CardActionButton("Cancel", onClick = onCancel)
        } else {
            others()
            CardActionButton("Delete", ActionStyle.Danger, onDelete)
        }
    }
}

@Composable
private fun CharacterCard(
    ch: HomeCharacter,
    nested: Boolean,
    confirming: Boolean,
    onOpen: () -> Unit,
    onMove: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val isWelcome = ch.id == WELCOME_ID
    val showIcon = Bucket.settings.showCharacterIcons && ch.icon.isNotEmpty()
    BucketCard(
        modifier = if (nested) Modifier.padding(start = 16.dp) else Modifier,
        onClick = onOpen,
        leading = if (showIcon) ({ AvatarImage(ch.icon) }) else null,
    ) {
        Column {
            CardTitle(ch.name)
            if (ch.description.isNotEmpty()) CardSubtitle(ch.description, maxLines = 2)
        }
        DeleteRow(confirming, onConfirm, onCancel, others = {
            if (!isWelcome) {
                CardActionButton("Move", onClick = onMove)
                CardActionButton("Edit", onClick = onEdit)
            }
        }, onDelete = onDelete)
    }
}

@Composable
private fun FolderCard(
    folder: HomeFolder,
    count: Int,
    expanded: Boolean,
    confirming: Boolean,
    onToggle: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    BucketCard(onClick = onToggle, leading = { AvatarGlyph(if (expanded) "▾" else "▸") }) {
        Column {
            CardTitle(folder.name)
            CardSubtitle("$count character${if (count != 1) "s" else ""}")
        }
        DeleteRow(confirming, onConfirm, onCancel, others = { CardActionButton("Rename", onClick = onRename) }, onDelete = onDelete)
    }
}

@Composable
private fun GroupCard(
    group: HomeGroup,
    confirming: Boolean,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val n = group.memberIds.size
    BucketCard(onClick = onOpen, leading = { AvatarGlyph(n.toString()) }) {
        Column {
            CardTitle(group.name)
            if (group.description.isNotEmpty()) CardSubtitle(group.description, maxLines = 2)
            CardSubtitle("$n character${if (n != 1) "s" else ""}")
        }
        DeleteRow(confirming, onConfirm, onCancel, others = { CardActionButton("Edit", onClick = onEdit) }, onDelete = onDelete)
    }
}
