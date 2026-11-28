package com.bucket.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.bucket.ui.theme.Bucket

@Composable
fun BucketCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.cardRadius)
    Row(
        modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .border(1.dp, c.accent, shape)
            .clip(shape)
            .then(if (onClick != null) Modifier.pressable(onClick) else Modifier)
            .padding(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.size(12.dp))
        }
        Column(Modifier.weight(1f)) { content() }
    }
}

@Composable
fun AvatarSlot(onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(Bucket.colors.bgSecondary)
            .then(if (onClick != null) Modifier.pressable(onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
fun AvatarImage(uri: String) {
    AvatarSlot {
        AsyncImage(
            model = uri,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(48.dp).clip(CircleShape),
        )
    }
}

@Composable
fun AvatarGlyph(text: String, onClick: (() -> Unit)? = null) {
    AvatarSlot(onClick) { Text(text, color = Bucket.colors.textMuted, fontSize = 20.sp) }
}

@Composable
fun CardTitle(name: String) {
    Text(
        name,
        color = Bucket.colors.textPrimary,
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(bottom = 4.dp),
    )
}

@Composable
fun CardSubtitle(text: String, maxLines: Int = Int.MAX_VALUE) {
    Text(
        text,
        color = Bucket.colors.textSecondary,
        fontSize = 14.sp,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun CardActionRow(content: @Composable RowScope.() -> Unit) {
    val rule = Bucket.colors.borderPrimary
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .drawBehind { drawLine(rule, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        content = content,
    )
}

enum class ActionStyle { Normal, Danger, Confirm }

@Composable
fun CardActionButton(label: String, style: ActionStyle = ActionStyle.Normal, onClick: () -> Unit) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    val base = Modifier.clip(shape).pressable(onClick)
    val boxed = when (style) {
        ActionStyle.Confirm -> base.background(c.danger)
        else -> base.border(1.dp, c.accent, shape)
    }
    Box(boxed.padding(horizontal = 14.dp, vertical = 6.dp)) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (style == ActionStyle.Confirm) FontWeight.SemiBold else FontWeight.Medium,
            color = when (style) {
                ActionStyle.Normal -> c.accent
                ActionStyle.Danger -> c.danger
                ActionStyle.Confirm -> Color.White
            },
        )
    }
}

@Composable
fun Modifier.pressable(onClick: () -> Unit): Modifier =
    clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
