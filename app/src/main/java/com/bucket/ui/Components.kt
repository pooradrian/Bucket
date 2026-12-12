package com.bucket.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket

@Composable
fun BackBar(onBack: () -> Unit) {
    Text(
        "‹ Back",
        color = Bucket.colors.accent,
        fontSize = 16.sp,
        modifier = Modifier.pressable(onBack).padding(bottom = 16.dp),
    )
}

@Composable
fun SectionHeader(text: String) {
    Text(
        text,
        color = Bucket.colors.accent,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
    )
}

@Composable
fun OutlinedField(
    label: String,
    value: String,
    placeholder: String = "",
    note: String? = null,
    secret: Boolean = false,
    numeric: Boolean = false,
    singleLine: Boolean = true,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    onChange: (String) -> Unit,
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val shape = RoundedCornerShape(d.inputRadius)
    val scrollBox = Bucket.settings.textBoxMode == "scroll" && !singleLine
    val style = TextStyle(color = c.textPrimary, fontSize = d.fontBody, lineHeight = d.bodyLineHeight)
    Column(Modifier.padding(bottom = 12.dp)) {
        if (label.isNotEmpty()) {
            Text(label, color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = if (note == null) 4.dp else 2.dp))
        }
        if (note != null) {
            Text(note, color = c.textMuted, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(bottom = 6.dp))
        }
        Box(
            Modifier
                .fillMaxWidth()
                .then(if (scrollBox) Modifier.heightIn(max = 200.dp) else Modifier)
                .clip(shape)
                .background(c.bgSecondary)
                .border(1.dp, c.borderPrimary, shape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(placeholder, style = style.copy(color = c.textMuted))
            }
            BasicTextField(
                value = value,
                onValueChange = onChange,
                textStyle = style,
                singleLine = singleLine,
                minLines = if (singleLine) 1 else 3,
                cursorBrush = SolidColor(c.textPrimary),
                keyboardOptions = KeyboardOptions(
                    capitalization = if (numeric || secret) KeyboardCapitalization.None else capitalization,
                    keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
                ),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                modifier = Modifier.fillMaxWidth().trapArrows(),
            )
        }
    }
}
