package com.bucket.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import kotlin.math.roundToInt

internal data class Speaker(val name: String, val icon: String)

@Composable
internal fun ChatHeader(controller: ChatController, onHistory: () -> Unit) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val s = Bucket.settings
    val ch = controller.character
    val rule = c.borderPrimary
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind { drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (controller.isGroup) {
            Box(Modifier.size(32.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                Text(controller.members.size.toString(), color = c.textMuted, fontSize = 14.sp)
            }
        } else if (s.showCharacterIcons && ch != null && ch.icon.isNotEmpty()) {
            AsyncImage(ch.icon, null, Modifier.size(32.dp).clip(CircleShape), contentScale = ContentScale.Crop)
        }
        Text(
            controller.title,
            color = c.textPrimary,
            fontSize = d.fontHeader,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp).weight(1f),
        )
        if (controller.cutoff != null && (s.showContextUsage || s.showContextPercent)) {
            val usage = controller.contextUsage
            Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (s.showContextPercent) {
                    Text(
                        "${(usage * 100).roundToInt()}%",
                        color = c.textSecondary,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(end = if (s.showContextUsage) 6.dp else 0.dp),
                    )
                }
                if (s.showContextUsage) ContextRing(usage, c.accent, c.borderPrimary)
            }
        }
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(c.bgSecondary)
                .border(1.dp, c.accent, CircleShape)
                .pressable(onHistory),
            contentAlignment = Alignment.Center,
        ) { Text("≡", color = c.accent, fontSize = 16.sp) }
    }
}

@Composable
private fun ContextRing(progress: Double, accent: Color, track: Color) {
    val segments = 24
    val filled = (progress.coerceIn(0.0, 1.0) * segments).roundToInt()
    Canvas(Modifier.size(34.dp)) {
        val tickW = 2.dp.toPx()
        val tickH = 4.dp.toPx()
        val radius = size.width / 2 - tickH / 2
        for (i in 0 until segments) {
            rotate(i * 360f / segments) {
                drawRoundRect(
                    color = if (i < filled) accent else track,
                    topLeft = Offset(center.x - tickW / 2, center.y - radius - tickH / 2),
                    size = Size(tickW, tickH),
                    cornerRadius = CornerRadius(tickW / 2),
                )
            }
        }
    }
}

@Composable
internal fun SmallAvatar(name: String, icon: String, size: Dp, fontSize: TextUnit, active: Boolean? = null) {
    val c = Bucket.colors
    val s = Bucket.settings
    val ring = when (active) {
        null -> Modifier
        true -> Modifier.border(1.dp, c.accent, CircleShape)
        false -> Modifier.border(1.dp, Color.Transparent, CircleShape)
    }
    if (s.showCharacterIcons && icon.isNotEmpty()) {
        AsyncImage(icon, null, Modifier.size(size).clip(CircleShape).then(ring), contentScale = ContentScale.Crop)
    } else {
        Box(
            Modifier.size(size).clip(CircleShape).background(if (active == null) c.bgSecondary else c.bgPrimary).then(ring),
            contentAlignment = Alignment.Center,
        ) {
            Text(name.take(1).ifEmpty { "?" }, color = if (active == true) c.accent else c.textMuted, fontSize = fontSize)
        }
    }
}

@Composable
internal fun SelectorChip(name: String, icon: String, active: Boolean, onClick: () -> Unit) {
    val c = Bucket.colors
    val mode = Bucket.settings.showGroupCharNames
    val showAvatar = mode == "avatar" || mode == "both"
    val showName = mode == "name" || mode == "both"
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier
            .padding(end = 8.dp)
            .alpha(if (active) 1f else 0.5f)
            .clip(shape)
            .background(c.bgSecondary)
            .border(1.dp, if (active) c.accent else c.borderPrimary, shape)
            .pressable(onClick)
            .padding(vertical = 5.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showAvatar) SmallAvatar(name, icon, 30.dp, 14.sp, active)
        if (showName) {
            Text(
                name,
                color = if (active) c.accent else c.textMuted,
                fontSize = 12.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                modifier = Modifier.padding(start = if (showAvatar) 6.dp else 0.dp),
            )
        }
    }
}

@Composable
internal fun EmptyState(name: String, group: Boolean) {
    val c = Bucket.colors
    Column(Modifier.fillMaxWidth().padding(top = 80.dp, start = 40.dp, end = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(60.dp).clip(CircleShape).background(c.bgSecondary).border(1.dp, c.borderPrimary, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text("···", color = c.textMuted, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp) }
        Spacer(Modifier.size(16.dp))
        Text(if (group) "Start a group conversation" else "Start a conversation", color = c.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.size(6.dp))
        Text("Say something to $name...", color = c.textMuted, fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}
