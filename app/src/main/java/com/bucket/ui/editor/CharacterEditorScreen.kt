package com.bucket.ui.editor

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.bucket.AppContainer
import com.bucket.data.chat.ChatRepository.Companion.newId
import com.bucket.data.home.HomeData
import com.bucket.data.icons.IconStore
import com.bucket.data.library.EditableCharacter
import com.bucket.prompt.Persona
import com.bucket.prompt.PromptEngine
import com.bucket.ui.home.pressable
import com.bucket.ui.EndCursorTextField
import com.bucket.ui.theme.Bucket
import java.text.NumberFormat
import kotlinx.coroutines.launch

private enum class Picker { Lorebooks, WorldInfo, Persona, Folder }

/** 1.x CharacterEditor. [characterId] null creates a character. */
@Composable
fun CharacterEditorScreen(
    container: AppContainer,
    characterId: String?,
    home: HomeData?,
    onClose: () -> Unit,
    onSaved: () -> Unit,
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf<EditableCharacter?>(null) }
    var personas by remember { mutableStateOf<List<Persona>>(emptyList()) }
    var picker by remember { mutableStateOf<Picker?>(null) }
    val lorebooks by remember { container.library.observeLorebooks() }.collectAsStateWithLifecycle(emptyList())
    val worldBooks by remember { container.worldInfo.observeSummaries() }.collectAsStateWithLifecycle(emptyList())
    val folders = home?.folders.orEmpty()

    LaunchedEffect(characterId) {
        draft = characterId?.let { container.library.editable(it) } ?: EditableCharacter(newId())
        personas = container.prompts.load().personas
    }
    val iconPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch { IconStore.importPicked(ctx, uri, "char")?.let { saved -> draft = draft?.copy(icon = saved) } }
        }
    }
    BackHandler(enabled = picker == null, onBack = onClose)

    val e = draft
    Box(Modifier.fillMaxSize().background(c.bgPrimary).safeDrawingPadding()) {
        Column(Modifier.fillMaxSize()) {
            val rule = c.borderPrimary
            Row(
                Modifier
                    .fillMaxWidth()
                    .drawBehind { drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Cancel", color = c.accent, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(end = 12.dp).pressable(onClose))
                Text(
                    if (characterId != null) "Edit Character" else "New Character",
                    color = c.textPrimary,
                    fontSize = d.fontHeader,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "Save",
                    color = c.accent,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.pressable {
                        val cur = draft ?: return@pressable
                        if (cur.name.isBlank()) return@pressable
                        scope.launch {
                            container.library.saveCharacter(cur)
                            onSaved()
                        }
                    },
                )
            }
            if (e == null) return@Column
            Column(Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 80.dp)) {
                EditorCard("Avatar") {
                    val dashed = c.borderPrimary
                    Box(
                        Modifier
                            .size(80.dp)
                            .clip(CircleShape)
                            .background(c.bgSecondary)
                            .drawBehind {
                                val w = 2.dp.toPx()
                                drawCircle(
                                    dashed,
                                    radius = size.minDimension / 2 - w / 2,
                                    style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3 * w, 3 * w))),
                                )
                            }
                            .pressable { iconPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (e.icon.isNotEmpty()) {
                            AsyncImage(e.icon, null, Modifier.size(80.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                        } else {
                            Text("Tap to\npick image", color = c.textMuted, fontSize = 12.sp, textAlign = TextAlign.Center)
                        }
                    }
                }
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                EditorCard("Name") { CardField(e.name, "Character name", null, Modifier.focusRequester(focus)) { draft = e.copy(name = it) } }
                EditorCard("Description") {
                    CardField(e.description, "A short description of who this character is", 80.dp) { draft = e.copy(description = it) }
                }
                EditorCard("Personality") {
                    CardField(e.personality, "Describe their personality traits, quirks, and demeanor", 80.dp) { draft = e.copy(personality = it) }
                }
                EditorCard("Writing Style") {
                    CardField(e.writingStyle, "How do they write? Formal, casual, verbose, terse, poetic...", 80.dp) { draft = e.copy(writingStyle = it) }
                }
                EditorCard("Scenario") {
                    CardField(e.scenario, "The setting or context of the conversation", 80.dp) { draft = e.copy(scenario = it) }
                }
                EditorCard("Example Messages") {
                    CardField(e.exampleMessages, "Sample dialogue showing how the character speaks (one example per line)", 100.dp) {
                        draft = e.copy(exampleMessages = it)
                    }
                }
                EditorCard("First Message") {
                    CardField(e.initialMessage, "The character's opening message when a new chat starts", 100.dp) { draft = e.copy(initialMessage = it) }
                }
                EditorCard("Lorebooks") {
                    Assignment(
                        text = if (e.lorebookIds.isEmpty()) "No lorebooks assigned"
                        else e.lorebookIds.joinToString(", ") { id -> lorebooks.firstOrNull { it.id == id }?.fileName ?: "Unknown" },
                        removeLabel = "Remove all assignments".takeIf { e.lorebookIds.isNotEmpty() },
                        onOpen = { picker = Picker.Lorebooks },
                        onRemove = { draft = e.copy(lorebookIds = emptyList()) },
                    )
                }
                EditorCard("World Info") {
                    Assignment(
                        text = if (e.worldBookIds.isEmpty()) "No world books assigned"
                        else e.worldBookIds.joinToString(", ") { id -> worldBooks.firstOrNull { it.id == id }?.name ?: "Unknown" },
                        removeLabel = "Remove all assignments".takeIf { e.worldBookIds.isNotEmpty() },
                        onOpen = { picker = Picker.WorldInfo },
                        onRemove = { draft = e.copy(worldBookIds = emptyList()) },
                    )
                }
                EditorCard("Persona") {
                    Assignment(
                        text = if (e.personaId.isEmpty()) "No persona assigned (follows global settings)"
                        else personas.firstOrNull { it.id == e.personaId }?.name ?: "Unknown persona",
                        removeLabel = "Remove assignment".takeIf { e.personaId.isNotEmpty() },
                        onOpen = { picker = Picker.Persona },
                        onRemove = { draft = e.copy(personaId = "") },
                    )
                }
                EditorCard("Folder") {
                    Assignment(
                        text = if (e.folderId.isEmpty()) "No folder" else folders.firstOrNull { it.id == e.folderId }?.name ?: "Unknown folder",
                        removeLabel = "Remove from folder".takeIf { e.folderId.isNotEmpty() },
                        onOpen = { picker = Picker.Folder },
                        onRemove = { draft = e.copy(folderId = "") },
                    )
                }
                val tokens = listOf(e.name, e.description, e.initialMessage, e.writingStyle, e.personality, e.scenario, e.exampleMessages)
                    .sumOf { PromptEngine.estimateTokens(it) }
                val shape = RoundedCornerShape(d.cardRadius)
                Row(
                    Modifier
                        .padding(top = 2.dp)
                        .fillMaxWidth()
                        .clip(shape)
                        .background(c.bgSecondary)
                        .border(1.dp, c.borderPrimary, shape)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Estimated tokens", color = c.textSecondary, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Text("~" + NumberFormat.getInstance().format(tokens), color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (e != null) {
            when (picker) {
                Picker.Lorebooks -> BottomSheet("Choose Lorebooks", 0.7f, { picker = null }) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        lorebooks.forEach { lb ->
                            val on = lb.id in e.lorebookIds
                            PickerOption(lb.fileName, on, "${lb.entryCount} entries") {
                                draft = e.copy(lorebookIds = if (on) e.lorebookIds - lb.id else e.lorebookIds + lb.id)
                            }
                        }
                        if (lorebooks.isEmpty()) EmptyNote("No lorebooks imported yet.\nImport one in Settings.")
                    }
                }
                Picker.WorldInfo -> BottomSheet("Choose World Books", 0.7f, { picker = null }) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        worldBooks.forEach { wb ->
                            val on = wb.id in e.worldBookIds
                            PickerOption(wb.name, on, "${wb.entryCount} entries") {
                                draft = e.copy(worldBookIds = if (on) e.worldBookIds - wb.id else e.worldBookIds + wb.id)
                            }
                        }
                        if (worldBooks.isEmpty()) EmptyNote("No world books yet.\nCreate one in Settings → Lorebooks & RAG.")
                    }
                }
                Picker.Persona -> BottomSheet("Choose Persona", 0.7f, { picker = null }) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        PickerOption("None (follow global settings)", e.personaId.isEmpty()) {
                            draft = e.copy(personaId = "")
                            picker = null
                        }
                        personas.forEach { p ->
                            PickerOption(p.name, e.personaId == p.id, p.description) {
                                draft = e.copy(personaId = p.id)
                                picker = null
                            }
                        }
                        if (personas.isEmpty()) EmptyNote("No personas defined yet.\nCreate them in Settings → System Prompt.")
                    }
                }
                Picker.Folder -> FolderPickerSheet(
                    folders = folders,
                    selectedId = e.folderId,
                    onSelect = {
                        draft = e.copy(folderId = it)
                        picker = null
                    },
                    onCreate = { name ->
                        val id = newId()
                        scope.launch { container.library.saveFolder(id, name) }
                        draft = e.copy(folderId = id)
                        picker = null
                    },
                    onClose = { picker = null },
                )
                null -> Unit
            }
        }
    }
}

@Composable
private fun EditorCard(title: String, content: @Composable () -> Unit) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.cardRadius)
    Column(Modifier.padding(bottom = 18.dp).fillMaxWidth().border(1.dp, c.accent, shape).padding(16.dp)) {
        Text(title, color = c.accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 4.dp))
        content()
    }
}

@Composable
private fun CardField(value: String, placeholder: String, minHeight: Dp?, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val c = Bucket.colors
    val scrollBox = Bucket.settings.textBoxMode == "scroll" && minHeight != null
    val maxHeight = if (minHeight != null && Bucket.settings.textBoxMode == "scroll") minHeight * 2f else Dp.Unspecified
    val style = TextStyle(color = c.textPrimary, fontSize = Bucket.dimens.fontBody, lineHeight = Bucket.dimens.bodyLineHeight)
    val boxSize = if (minHeight != null) Modifier.heightIn(min = minHeight, max = maxHeight) else Modifier
    val fieldSize = if (minHeight != null) {
        Modifier.heightIn(min = minHeight - 8.dp, max = if (scrollBox) maxHeight - 8.dp else Dp.Unspecified)
    } else {
        Modifier
    }
    Box(Modifier.fillMaxWidth().then(boxSize).padding(vertical = 4.dp)) {
        if (value.isEmpty()) Text(placeholder, style = style.copy(color = c.textMuted))
        EndCursorTextField(
            value = value,
            onValueChange = onChange,
            singleLine = minHeight == null,
            textStyle = style,
            cursorBrush = SolidColor(c.textPrimary),
            modifier = modifier.fillMaxWidth().then(fieldSize),
        )
    }
}

@Composable
private fun Assignment(text: String, removeLabel: String?, onOpen: () -> Unit, onRemove: () -> Unit) {
    val c = Bucket.colors
    Text(text, color = c.textMuted, fontSize = 13.sp, modifier = Modifier.pressable(onOpen))
    if (removeLabel != null) {
        Text(removeLabel, color = c.textMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, start = 4.dp).pressable(onRemove))
    }
}
