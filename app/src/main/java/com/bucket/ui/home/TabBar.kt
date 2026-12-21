package com.bucket.ui.home

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.bucket.ui.theme.Bucket

@Composable
fun TabBar(
    hasChat: Boolean,
    isChat: Boolean,
    onSettings: () -> Unit,
    onNewCharacter: () -> Unit,
    onNewGroup: () -> Unit,
    onMenu: () -> Unit,
    onChat: () -> Unit,
    onCloseChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Bucket.colors
    val d = Bucket.dimens
    val density = LocalDensity.current
    var chatW by remember { mutableStateOf(0.dp) }
    var menuW by remember { mutableStateOf(0.dp) }
    var lastChatTap by remember { mutableLongStateOf(0L) }
    var addOpen by remember { mutableStateOf(false) }

    val pillAlpha by animateFloatAsState(if (hasChat) 1f else 0f, tween(if (hasChat) 250 else 300), label = "pill")
    val indicatorW by animateDpAsState(if (!hasChat) 0.dp else if (isChat) chatW else menuW, tween(300), label = "w")
    val indicatorX by animateDpAsState(if (isChat) 0.dp else chatW, tween(300), label = "x")

    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SideButton("☰", d.sideBtnSize, onClick = onSettings)
        if (hasChat) {
            val pillShape = RoundedCornerShape(d.pillRadius)
            Box(
                Modifier
                    .border(1.dp, c.borderPrimary, pillShape)
                    .background(c.bgPrimary, pillShape)
                    .padding(horizontal = 4.dp),
            ) {
                Box(Modifier.matchParentSize().padding(vertical = 3.dp)) {
                    Box(
                        Modifier
                            .offset(x = indicatorX)
                            .width(indicatorW)
                            .fillMaxHeight()
                            .alpha(pillAlpha)
                            .background(c.bgPill, pillShape),
                    )
                }
                Row {
                    TabButton("Chat", active = isChat, onSize = { chatW = with(density) { it.toDp() } }) {
                        val now = System.currentTimeMillis()
                        val isDouble = now - lastChatTap < 300
                        lastChatTap = now
                        if (isDouble) onCloseChat() else onChat()
                    }
                    TabButton("Menu", active = !isChat, onSize = { menuW = with(density) { it.toDp() } }, onClick = onMenu)
                }
            }
        }
        Box {
            val plusRotation by animateFloatAsState(if (addOpen) -45f else 0f, tween(200), label = "plus")
            SideButton("+", d.sideBtnSize, rotation = plusRotation) { addOpen = !addOpen }
            if (addOpen) {
                val gap = with(density) { 8.dp.roundToPx() }
                Popup(
                    remember(gap) { AboveAnchor(gap) },
                    onDismissRequest = { addOpen = false },
                    properties = PopupProperties(focusable = true),
                ) {
                    val shape = RoundedCornerShape(d.cardRadius)
                    Column(
                        Modifier
                            .clip(shape)
                            .background(c.bgPrimary)
                            .border(1.dp, c.borderPrimary, shape)
                            .padding(vertical = 4.dp),
                    ) {
                        BubbleItem("New Character") { addOpen = false; onNewCharacter() }
                        BubbleItem("New Group") { addOpen = false; onNewGroup() }
                    }
                }
            }
        }
    }
}

private class AboveAnchor(private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (anchorBounds.right - popupContentSize.width).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val y = (anchorBounds.top - popupContentSize.height - gap).coerceAtLeast(0)
        return IntOffset(x, y)
    }
}

@Composable
private fun BubbleItem(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = Bucket.colors.textPrimary,
        fontSize = Bucket.dimens.fontBody,
        modifier = Modifier.pressable(onClick).padding(horizontal = 18.dp, vertical = 12.dp),
    )
}

@Composable
private fun TabButton(label: String, active: Boolean, onSize: (Int) -> Unit, onClick: () -> Unit) {
    val c = Bucket.colors
    Box(
        Modifier
            .onSizeChanged { onSize(it.width) }
            .clip(RoundedCornerShape(Bucket.dimens.pillRadius))
            .pressable(onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(
            label,
            color = if (active) c.textPrimary else c.textMuted,
            fontSize = Bucket.dimens.fontTab,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

@Composable
private fun SideButton(glyph: String, size: Dp, rotation: Float = 0f, onClick: () -> Unit) {
    val c = Bucket.colors
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(c.bgPrimary)
            .border(1.dp, c.borderPrimary, CircleShape)
            .pressable(onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, color = c.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.graphicsLayer { rotationZ = rotation })
    }
}
