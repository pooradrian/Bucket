package com.bucket.ui.debug

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.AppContainer
import com.bucket.debug.DebuggerEngine
import com.bucket.debug.DebuggerIO
import com.bucket.debug.DebuggerLogType
import com.bucket.debug.VerboseController
import com.bucket.ui.home.pressable
import com.bucket.ui.trapArrows
import com.bucket.ui.theme.Bucket
import kotlinx.coroutines.launch

private data class DebugLogEntry(val id: Long, val type: DebuggerLogType, val text: String)

@Composable
fun DebuggerScreen(container: AppContainer, onClose: () -> Unit) {
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var nextId by remember { mutableStateOf(1L) }
    val logs = remember {
        mutableStateListOf(
            DebugLogEntry(0L, DebuggerLogType.Info, "Debugger ready. Type \"help\" for available commands."),
        )
    }
    var input by remember { mutableStateOf("") }
    var verboseOn by remember { mutableStateOf(false) }

    fun append(type: DebuggerLogType, text: String) {
        logs += DebugLogEntry(nextId++, type, text)
        if (logs.size > 500) logs.removeAt(0)
    }

    val io = remember {
        object : DebuggerIO {
            override fun log(type: DebuggerLogType, text: String) = append(type, text)
            override fun clear() { logs.clear() }
        }
    }

    val verbose = remember {
        object : VerboseController {
            override fun enable() {
                if (verboseOn) return
                verboseOn = true
                container.endpoint.verboseLogger = { isErr, msg ->
                    scope.launch { append(if (isErr) DebuggerLogType.Error else DebuggerLogType.Info, msg) }
                }
                append(DebuggerLogType.Output, "Verbose HTTP logging ON")
            }

            override fun disable() {
                if (!verboseOn) return
                verboseOn = false
                container.endpoint.verboseLogger = null
                append(DebuggerLogType.Output, "Verbose HTTP logging OFF")
            }

            override fun isEnabled() = verboseOn
        }
    }

    DisposableEffect(Unit) {
        onDispose { container.endpoint.verboseLogger = null }
    }

    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) listState.scrollToItem(logs.lastIndex)
    }

    fun submit() {
        val cmd = input.trim()
        if (cmd.isEmpty()) return
        input = ""
        scope.launch { DebuggerEngine.execute(container, cmd, io, verbose) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .imePadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Close", color = c.accent, fontSize = 15.sp, modifier = Modifier.pressable(onClose))
            Text("Debugger", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        HorizontalDivider(color = c.borderPrimary)

        SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(logs, key = { it.id }) { entry ->
                    val color = when (entry.type) {
                        DebuggerLogType.Input -> Color(0xFF77BBFF)
                        DebuggerLogType.Output -> Color(0xFF88EE88)
                        DebuggerLogType.Error -> Color(0xFFFF6666)
                        DebuggerLogType.Info -> Color(0xFFBBBBBB)
                    }
                    Text(
                        text = entry.text,
                        color = color,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        HorizontalDivider(color = c.borderPrimary)
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF0A0A0A))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, c.borderPrimary, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            ) {
                if (input.isEmpty()) {
                    Text("$ ", color = Color(0xFF555555), fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                }
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submit() }),
                    modifier = Modifier.fillMaxWidth().trapArrows(),
                )
            }
            Box(
                Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.accent)
                    .pressable(::submit),
                contentAlignment = Alignment.Center,
            ) {
                Text("›", color = c.bgPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
