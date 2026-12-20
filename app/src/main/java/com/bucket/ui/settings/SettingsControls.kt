package com.bucket.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.ui.home.pressable
import com.bucket.ui.trapArrows
import com.bucket.ui.theme.Bucket

@Composable
internal fun SettingsTopBar(title: String, onBack: () -> Unit) {
    val c = Bucket.colors
    val rule = c.borderPrimary
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind { drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("‹ Back", color = c.accent, fontSize = 16.sp, modifier = Modifier.pressable(onBack).padding(end = 16.dp))
        Text(title, color = c.textPrimary, fontSize = Bucket.dimens.fontHeader, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun SettingsSectionHeader(title: String) {
    Text(
        title,
        color = Bucket.colors.accent,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 14.dp, bottom = 10.dp),
    )
}

@Composable
internal fun MutedNote(text: String) {
    Text(
        text,
        color = Bucket.colors.textMuted,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
internal fun SettingsButton(
    label: String,
    filled: Boolean = false,
    enabled: Boolean = true,
    danger: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    val borderColor = if (danger) c.danger else c.accent
    Box(
        modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .background(if (filled) c.accent else Color.Transparent)
            .border(1.dp, borderColor, shape)
            .pressable { if (enabled) onClick() }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = when {
                filled -> c.bgPrimary
                danger -> c.danger
                else -> c.accent
            },
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun OptionRow(
    label: String? = null,
    note: String? = null,
    options: List<Pair<String, String>>,
    value: String,
    onChange: (String) -> Unit,
) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        if (!label.isNullOrEmpty()) Text(label, color = c.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 4.dp))
        if (!note.isNullOrEmpty()) MutedNote(note)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (key, text) ->
                val active = key == value
                Box(
                    Modifier
                        .weight(1f)
                        .clip(shape)
                        .background(if (active) c.accent else Color.Transparent)
                        .border(1.dp, if (active) c.accent else c.borderPrimary, shape)
                        .pressable { onChange(key) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text, color = if (active) c.bgPrimary else c.textSecondary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
internal fun ExperimentalTag(modifier: Modifier = Modifier, color: Color = Bucket.colors.accent) {
    Text(
        "Experimental",
        color = color,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = modifier
            .border(1.dp, Bucket.colors.borderPrimary, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
internal fun BoolToggle(
    label: String,
    note: String? = null,
    experimental: Boolean = false,
    value: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(if (value) c.accent else Color.Transparent)
                .border(1.dp, if (value) c.accent else c.borderPrimary, shape)
                .pressable { onChange(!value) }
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, color = if (value) c.bgPrimary else c.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    if (experimental) ExperimentalTag(color = if (value) c.bgPrimary else c.accent)
                }
                Text(if (value) "On" else "Off", color = if (value) c.bgPrimary else c.textMuted, fontSize = 13.sp)
            }
        }
        if (!note.isNullOrEmpty()) {
            Text(note, color = c.textMuted, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
internal fun SettingsTextField(
    label: String,
    value: String,
    placeholder: String = "",
    note: String? = null,
    numeric: Boolean = false,
    multiline: Boolean = false,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    resetTo: String? = null,
    onChange: (String) -> Unit,
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val shape = RoundedCornerShape(d.inputRadius)
    val scrollBox = Bucket.settings.textBoxMode == "scroll" && multiline
    val maxHeight = if (scrollBox) 200.dp else androidx.compose.ui.unit.Dp.Unspecified
    val style = TextStyle(color = c.textPrimary, fontSize = d.fontBody, lineHeight = d.bodyLineHeight)
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Text(label, color = c.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = if (note == null) 6.dp else 2.dp))
        if (!note.isNullOrEmpty()) MutedNote(note)
        Box(
            Modifier
                .fillMaxWidth()
                .then(if (multiline) Modifier.heightIn(min = 96.dp, max = maxHeight) else Modifier)
                .clip(shape)
                .background(c.bgSecondary)
                .border(1.dp, c.borderPrimary, shape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(placeholder, style = style.copy(color = c.textMuted))
            }
            var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
            if (field.text != value) {
                field = TextFieldValue(value, TextRange(value.length))
            }
            BasicTextField(
                value = field,
                onValueChange = { next ->
                    field = next
                    if (next.text != value) onChange(next.text)
                },
                textStyle = style,
                singleLine = !multiline,
                cursorBrush = SolidColor(c.textPrimary),
                keyboardOptions = KeyboardOptions(
                    capitalization = if (numeric) KeyboardCapitalization.None else capitalization,
                    keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text,
                ),
                modifier = Modifier.fillMaxWidth().trapArrows(),
            )
        }
        if (resetTo != null && value != resetTo) {
            Text(
                "reset to default",
                color = c.textMuted,
                fontSize = 12.sp,
                modifier = Modifier.pressable { onChange(resetTo) }.padding(top = 4.dp),
            )
        }
    }
}
