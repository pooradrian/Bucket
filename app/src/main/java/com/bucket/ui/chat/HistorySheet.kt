package com.bucket.ui.chat

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.bucket.data.chat.SessionSummary
import com.bucket.data.icons.IconStore
import com.bucket.ui.formatRelativeTime
import com.bucket.ui.home.pressable
import com.bucket.ui.EndCursorTextField
import com.bucket.ui.theme.Bucket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private enum class HistoryTab { Threads, Characters, Memory, WorldInfo }

private data class QcForm(val editingId: String?, val name: String = "", val description: String = "", val personality: String = "", val icon: String = "")

@Composable
fun HistorySheet(controller: ChatController, onClose: () -> Unit, onEditGroup: () -> Unit, onConvertToGroup: () -> Unit) {
    val c = Bucket.colors
    val d = Bucket.dimens
    var tab by remember { mutableStateOf(HistoryTab.Threads) }
    var confirmingDelete by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<Pair<String, String>?>(null) }
    var form by remember { mutableStateOf<QcForm?>(null) }
    val slide = remember { Animatable(300f) }
    LaunchedEffect(Unit) { slide.animateTo(0f, tween(250)) }
    BackHandler { if (renaming != null) renaming = null else onClose() }

    fun switchTab(next: HistoryTab) {
        tab = next
        confirmingDelete = null
        renaming = null
        if (next == HistoryTab.Characters) form = null
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .pressable(onClose)
            .imePadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val density = LocalDensity.current
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight * 0.8f)
                .offset { IntOffset(0, with(density) { slide.value.dp.toPx() }.roundToInt()) }
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(c.bgPrimary)
                .pressable {}
                .padding(bottom = 30.dp),
        ) {
            val rule = c.borderPrimary
            Row(
                Modifier
                    .fillMaxWidth()
                    .drawBehind { drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Chat History", color = c.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Box(
                    Modifier.size(30.dp).clip(CircleShape).background(c.bgSecondary).pressable(onClose),
                    contentAlignment = Alignment.Center,
                ) { Text("×", color = c.textSecondary, fontSize = 16.sp) }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val showMemory = !controller.isGroup && controller.character != null
                HistoryTab.entries.filter { it != HistoryTab.Memory || showMemory }.forEach { t ->
                    val active = tab == t
                    val shape = RoundedCornerShape(d.inputRadius)
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(shape)
                            .background(c.bgSecondary)
                            .border(1.dp, if (active) c.accent else c.borderPrimary, shape)
                            .pressable { switchTab(t) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (t == HistoryTab.WorldInfo) "World" else t.name,
                            color = if (active) c.accent else c.textMuted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
            when (tab) {
                HistoryTab.Threads -> ThreadsTab(
                    controller = controller,
                    confirmingDelete = confirmingDelete,
                    onConfirmDelete = { confirmingDelete = it },
                    onRename = { renaming = it.id to it.name },
                )
                HistoryTab.Characters ->
                    if (controller.isGroup) MembersTab(controller, onEditGroup)
                    else CharactersTab(controller, form, { form = it }, onConvertToGroup)
                HistoryTab.Memory -> MemoryTab(controller)
                HistoryTab.WorldInfo -> WorldInfoTab(controller)
            }
        }
        renaming?.let { (id, draft) ->
            NamePopup(
                title = "Rename Chat",
                placeholder = "Chat name...",
                draft = draft,
                onDraft = { renaming = id to it },
                onCancel = { renaming = null },
                onSave = {
                    if (draft.isNotBlank()) {
                        controller.renameSession(id, draft.trim())
                        renaming = null
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThreadsTab(
    controller: ChatController,
    confirmingDelete: String?,
    onConfirmDelete: (String?) -> Unit,
    onRename: (SessionSummary) -> Unit,
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val rule = c.borderPrimary
    val divider = Modifier.drawBehind { drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
    LazyColumn {
        item {
            Box(Modifier.fillMaxWidth().then(divider).pressable(controller::newChat).padding(16.dp, 14.dp)) {
                Text("+ New Chat", color = c.accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (controller.sessions.isEmpty()) {
            item {
                Text(
                    "No chats yet",
                    color = c.textMuted,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 40.dp),
                )
            }
        }
        items(controller.sessions, key = { it.id }) { item ->
            val active = item.id == controller.sessionId
            val confirming = confirmingDelete == item.id
            val date = Date(item.updatedAt)
            val title = item.name.ifEmpty {
                SimpleDateFormat("MMM d", Locale.getDefault()).format(date) + " " + timeLabel(item.updatedAt)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(divider)
                    .background(if (active) c.bgSecondary else Color.Transparent)
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { if (!confirming) controller.switchSession(item.id) },
                        onLongClick = { onRename(item) },
                    )
                    .padding(16.dp, 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        color = if (active) c.textPrimary else c.textSecondary,
                        fontSize = 15.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${formatRelativeTime(item.updatedAt)} · ${item.messageCount} message${if (item.messageCount != 1) "s" else ""}",
                        color = c.textMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    if (!confirming && !item.preview.isNullOrEmpty()) {
                        Text(
                            item.preview,
                            color = c.textMuted,
                            fontSize = 13.sp,
                            fontStyle = FontStyle.Italic,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                if (confirming) {
                    val shape = RoundedCornerShape(d.inputRadius)
                    listOf(
                        Triple("Confirm", c.danger, c.danger) to { controller.deleteSession(item.id); onConfirmDelete(null) },
                        Triple("Cancel", c.borderPrimary, c.textSecondary) to { onConfirmDelete(null) },
                    ).forEach { (style, action) ->
                        Box(
                            Modifier
                                .padding(start = 6.dp)
                                .clip(shape)
                                .border(1.dp, style.second, shape)
                                .pressable(action)
                                .padding(vertical = 5.dp, horizontal = 10.dp),
                        ) { Text(style.first, color = style.third, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
                    }
                } else {
                    Box(
                        Modifier.padding(end = 4.dp).size(30.dp).clip(CircleShape).pressable { onRename(item) },
                        contentAlignment = Alignment.Center,
                    ) { Text("✎", color = c.textSecondary, fontSize = 15.sp) }
                    Box(
                        Modifier.size(30.dp).clip(CircleShape).pressable { onConfirmDelete(item.id) },
                        contentAlignment = Alignment.Center,
                    ) { Text("×", color = c.danger, fontSize = 18.sp) }
                }
            }
        }
    }
}

@Composable
private fun MembersTab(controller: ChatController, onEditGroup: () -> Unit) {
    val c = Bucket.colors
    val rule = c.borderPrimary
    val divider = Modifier.drawBehind { drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
    LazyColumn {
        item {
            Text(
                "Members",
                color = c.accent,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 4.dp),
            )
        }
        items(controller.members, key = { it.id }) { m ->
            Row(Modifier.fillMaxWidth().then(divider).padding(16.dp, 10.dp)) {
                Text(m.name, color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (controller.members.isEmpty()) {
            item {
                Text(
                    "No members yet",
                    color = c.textMuted,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 40.dp),
                )
            }
        }
        item {
            Box(Modifier.fillMaxWidth().then(divider).pressable(onEditGroup).padding(16.dp, 14.dp)) {
                Text("Edit Group Members", color = c.accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun CharactersTab(controller: ChatController, form: QcForm?, setForm: (QcForm?) -> Unit, onConvertToGroup: () -> Unit) {
    val c = Bucket.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rule = c.borderPrimary
    val divider = Modifier.drawBehind { drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = IconStore.importPicked(ctx, uri, "qc")
                if (saved != null) form?.let { setForm(it.copy(icon = saved)) }
            }
        }
    }
    LazyColumn {
        item {
            Text(
                "Quick Characters",
                color = c.accent,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 4.dp),
            )
        }
        items(controller.quickCharacters, key = { it.id }) { qc ->
            Row(Modifier.fillMaxWidth().then(divider).padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    if (qc.icon.isNotEmpty()) {
                        AsyncImage(qc.icon, null, Modifier.padding(end = 8.dp).size(32.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(qc.name, color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        if (qc.description.isNotEmpty()) {
                            Text(
                                qc.description,
                                color = c.textMuted,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
                QcAction("✎", c.textSecondary) { setForm(QcForm(qc.id, qc.name, qc.description, qc.personality, qc.icon)) }
                QcAction(if (qc.starred) "★" else "☆", if (qc.starred) Color(0xFFF39C12) else c.textMuted) { controller.toggleQcStar(qc.id) }
                QcAction("×", c.danger) { controller.deleteQc(qc.id) }
            }
        }
        item {
            val f = form
            if (f != null) {
                QcFormView(
                    form = f,
                    onChange = setForm,
                    onPickIcon = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onCancel = { setForm(null) },
                    onSubmit = {
                        if (f.name.isNotBlank()) {
                            val draft = QcDraft(f.name.trim(), f.description.trim(), f.personality.trim(), f.icon)
                            if (f.editingId != null) controller.updateQc(f.editingId, draft) else controller.createQc(draft)
                            setForm(null)
                        }
                    },
                )
            } else {
                Box(Modifier.fillMaxWidth().then(divider).pressable { setForm(QcForm(null)) }.padding(16.dp, 14.dp)) {
                    Text("+ Quick Character", color = c.accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        if (controller.sessionId != null) {
            item {
                Box(Modifier.fillMaxWidth().then(divider).pressable(onConvertToGroup).padding(16.dp, 14.dp)) {
                    Text("Convert to Group", color = c.accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun QcAction(label: String, color: Color, onClick: () -> Unit) {
    Box(Modifier.padding(start = 8.dp).size(30.dp).pressable(onClick), contentAlignment = Alignment.Center) {
        Text(label, color = color, fontSize = 15.sp)
    }
}

@Composable
private fun QcFormView(form: QcForm, onChange: (QcForm) -> Unit, onPickIcon: () -> Unit, onCancel: () -> Unit, onSubmit: () -> Unit) {
    val c = Bucket.colors
    val rule = c.borderPrimary
    Column(
        Modifier
            .fillMaxWidth()
            .background(c.bgSecondary)
            .drawBehind { drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
            .padding(16.dp),
    ) {
        Box(
            Modifier
                .padding(bottom = 8.dp)
                .size(64.dp)
                .clip(CircleShape)
                .background(c.bgPrimary)
                .border(1.dp, c.borderPrimary, CircleShape)
                .pressable(onPickIcon),
            contentAlignment = Alignment.Center,
        ) {
            if (form.icon.isNotEmpty()) {
                AsyncImage(form.icon, null, Modifier.size(64.dp), contentScale = ContentScale.Crop)
            } else {
                Text("Tap to pick image", color = c.textMuted, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 8.dp))
            }
        }
        FormInput(form.name, "Name...") { onChange(form.copy(name = it)) }
        FormInput(form.description, "Description...") { onChange(form.copy(description = it)) }
        FormInput(form.personality, "Personality...") { onChange(form.copy(personality = it)) }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
            FormButton("Cancel", onClick = onCancel)
            FormButton(if (form.editingId != null) "Save" else "Add", onClick = onSubmit)
        }
    }
}

@Composable
fun FormInput(value: String, placeholder: String, focus: FocusRequester? = null, onDone: (() -> Unit)? = null, onChange: (String) -> Unit) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    val style = TextStyle(color = c.textPrimary, fontSize = 14.sp)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .border(1.dp, c.borderPrimary, shape)
            .padding(10.dp),
    ) {
        if (value.isEmpty()) Text(placeholder, style = style.copy(color = c.textMuted))
        EndCursorTextField(
            value = value,
            onValueChange = onChange,
            textStyle = style,
            singleLine = onDone != null,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = if (onDone != null) ImeAction.Done else ImeAction.Unspecified,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
            cursorBrush = SolidColor(c.textPrimary),
            modifier = Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
        )
    }
}

@Composable
fun FormButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    Box(
        Modifier
            .padding(start = 8.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .border(1.dp, c.accent, shape)
            .pressable(onClick)
            .padding(vertical = 6.dp, horizontal = 12.dp),
    ) { Text(label, color = c.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
}

@Composable
fun NamePopup(title: String, placeholder: String, draft: String, onDraft: (String) -> Unit, onCancel: () -> Unit, onSave: () -> Unit) {
    val c = Bucket.colors
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // Without this, Compose hands focus to the next text field on screen (Home search) and the keyboard stays up.
    DisposableEffect(Unit) {
        onDispose {
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Box(
        Modifier.fillMaxSize().background(Color(0x99000000)).pressable {}.padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(Bucket.dimens.cardRadius)
        Column(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp)
                .clip(shape)
                .background(c.bgPrimary)
                .border(1.dp, c.borderPrimary, shape)
                .padding(16.dp),
        ) {
            Text(title, color = c.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 12.dp))
            FormInput(draft, placeholder, focus = focus, onDone = onSave, onChange = onDraft)
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                FormButton("Cancel", onClick = onCancel)
                FormButton("Save", enabled = draft.isNotBlank(), onClick = onSave)
            }
        }
    }
}
