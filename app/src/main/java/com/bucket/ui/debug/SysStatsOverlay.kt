package com.bucket.ui.debug

import android.os.Debug
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.ui.home.pressable
import kotlinx.coroutines.delay
import java.util.Locale

private data class SysStatsSnapshot(
    val jvmUsedMb: Double,
    val jvmTotalMb: Double,
    val jvmMaxMb: Double,
    val nativeUsedMb: Double,
    val nativeTotalMb: Double,
    val cores: Int,
)

@Composable
fun SysStatsOverlay(visible: Boolean, onClose: () -> Unit) {
    if (!visible) return
    var fps by remember { mutableIntStateOf(0) }
    var snap by remember { mutableStateOf<SysStatsSnapshot?>(null) }

    LaunchedEffect(Unit) {
        var frames = 0
        var lastNs = System.nanoTime()
        while (true) {
            withFrameNanos { now ->
                frames++
                val elapsed = now - lastNs
                if (elapsed >= 1_000_000_000L) {
                    fps = ((frames * 1_000_000_000L) / elapsed).toInt()
                    frames = 0
                    lastNs = now
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        val mb = 1024.0 * 1024.0
        while (true) {
            val rt = Runtime.getRuntime()
            val jvmUsed = (rt.totalMemory() - rt.freeMemory()) / mb
            val jvmTotal = rt.totalMemory() / mb
            val jvmMax = rt.maxMemory() / mb
            val natAlloc = Debug.getNativeHeapAllocatedSize() / mb
            val natTotal = Debug.getNativeHeapSize() / mb
            snap = SysStatsSnapshot(jvmUsed, jvmTotal, jvmMax, natAlloc, natTotal, rt.availableProcessors())
            delay(500)
        }
    }

    val s = snap ?: return
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .statusBarsPadding()
            .padding(top = 60.dp, start = 16.dp)
            .width(260.dp)
            .clip(shape)
            .background(Color(0xD9000000))
            .border(1.dp, Color(0x33FFFFFF), shape),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("SYSSTATS", color = Color(0xFF00FF88), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                Text("X", color = Color(0xFFFF4444), fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.pressable(onClose).padding(2.dp))
            }
            HorizontalDivider(color = Color(0x1AFFFFFF))
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatRow("FPS", "$fps", if (fps < 30) Color(0xFFFF4444) else Color.White)
                StatRow("JVM Heap", "${fmtMb(s.jvmUsedMb)} / ${fmtMb(s.jvmTotalMb)}")
                Text("max ${fmtMb(s.jvmMaxMb)}", color = Color(0xFF888888), fontSize = 10.sp)
                StatRow("Native Heap", "${fmtMb(s.nativeUsedMb)} / ${fmtMb(s.nativeTotalMb)}")
                StatRow("CPU", "${s.cores} cores")
            }
        }
    }
}

@Composable
private fun StatRow(label: String, value: String, valueColor: Color = Color.White) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color(0xFFAAAAAA), fontSize = 11.sp)
        Text(value, color = valueColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun fmtMb(mb: Double): String =
    if (mb >= 1024.0) String.format(Locale.US, "%.1f GB", mb / 1024.0) else String.format(Locale.US, "%.1f MB", mb)
