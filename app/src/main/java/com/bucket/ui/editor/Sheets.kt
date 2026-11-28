package com.bucket.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.data.home.HomeFolder
import com.bucket.ui.chat.FormButton
import com.bucket.ui.home.pressable
import com.bucket.ui.EndCursorTextField
import com.bucket.ui.theme.Bucket
import kotlin.math.roundToInt

/** The 1.x bottom-sheet modal (lorebook/persona/folder pickers, group editor): slides up 300 → 0 in 250 ms. */
@Composable
fun BottomSheet(title: String, maxHeight: Float, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = Bucket.colors
    val slide = remember { Animatable(300f) }
    LaunchedEffect(Unit) { slide.animateTo(0f, tween(250)) }
    BackHandler(onBack = onClose)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color(0x99000000)).pressable(onClose).imePadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val density = LocalDensity.current
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = this.maxHeight * maxHeight)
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
                Text(title, color = c.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Box(
                    Modifier.size(30.dp).clip(CircleShape).background(c.bgSecondary).pressable(onClose),
                    contentAlignment = Alignment.Center,
                ) { Text("×", color = c.textSecondary, fontSize = 16.sp) }
            }
            content()
        }
    }
}

@Composable
fun PickerOption(label: String, active: Boolean, sub: String? = null, onClick: () -> Unit) {
    val c = Bucket.colors
    val rule = c.borderPrimary
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (active) c.bgSecondary else Color.Transparent)
            .drawBehind { drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
            .pressable(onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            label,
            color = if (active) c.textPrimary else c.textSecondary,
            fontSize = 15.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        )
        if (!sub.isNullOrEmpty()) {
            Text(sub, color = c.textMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
fun EmptyNote(text: String) {
    Text(
        text,
        color = Bucket.colors.textMuted,
        fontSize = 14.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 40.dp, bottom = 20.dp),
    )
}

/** A bordered text field; [minHeight] makes it multi-line and growing (1.x AutoGrowTextInput). */
@Composable
fun BoxedInput(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    border: Color,
    radius: Dp,
    padding: Dp,
    fontSize: TextUnit,
    minHeight: Dp? = null,
    modifier: Modifier = Modifier,
    onDone: (() -> Unit)? = null,
) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(radius)
    val style = TextStyle(color = c.textPrimary, fontSize = fontSize)
    val scrollBox = Bucket.settings.textBoxMode == "scroll" && minHeight != null
    val fieldHeight = if (minHeight != null) {
        Modifier.heightIn(min = minHeight, max = if (scrollBox) (minHeight * 2.5f).coerceAtLeast(160.dp) else Dp.Unspecified)
    } else {
        Modifier
    }
    Box(modifier.fillMaxWidth().border(1.dp, border, shape).padding(padding)) {
        if (value.isEmpty()) Text(placeholder, style = style.copy(color = c.textMuted))
        EndCursorTextField(
            value = value,
            onValueChange = onChange,
            textStyle = style,
            singleLine = minHeight == null,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = if (onDone != null) ImeAction.Done else ImeAction.Unspecified,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
            cursorBrush = SolidColor(c.textPrimary),
            modifier = Modifier.fillMaxWidth().then(fieldHeight),
        )
    }
}

@Composable
fun FolderPickerSheet(
    folders: List<HomeFolder>,
    selectedId: String,
    onSelect: (String) -> Unit,
    onCreate: (String) -> Unit,
    onClose: () -> Unit,
) {
    val c = Bucket.colors
    var name by remember { mutableStateOf("") }
    fun create() {
        val n = name.trim()
        if (n.isNotEmpty()) onCreate(n)
    }
    BottomSheet("Choose Folder", 0.7f, onClose) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            PickerOption("No folder", active = selectedId.isEmpty()) { onSelect("") }
            folders.forEach { f -> PickerOption(f.name, active = f.id == selectedId) { onSelect(f.id) } }
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
            BoxedInput(
                name, { name = it }, "New folder name...", c.borderPrimary, Bucket.dimens.inputRadius, 10.dp, 14.sp,
                modifier = Modifier.padding(bottom = 8.dp), onDone = ::create,
            )
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                FormButton("Create Folder", enabled = name.isNotBlank(), onClick = ::create)
            }
        }
    }
}
