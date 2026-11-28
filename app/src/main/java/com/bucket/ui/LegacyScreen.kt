package com.bucket.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bucket.legacy.LegacyReader
import com.bucket.legacy.ReportLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LegacyScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var lines by remember { mutableStateOf<List<ReportLine>?>(null) }
    LaunchedEffect(Unit) {
        lines = withContext(Dispatchers.IO) {
            runCatching { LegacyReader(ctx).report() }
                .getOrElse { listOf(ReportLine("Probe crashed", it.toString(), false)) }
        }
        lines?.forEach { android.util.Log.i("BucketLegacy", "${it.ok} ${it.label}: ${it.detail}") }
    }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Legacy data probe") },
            navigationIcon = { IconButton(onClick = onBack) { Text("←", style = MaterialTheme.typography.titleLarge) } },
        )
    }) { pad ->
        val l = lines
        if (l == null) {
            CircularProgressIndicator(Modifier.padding(pad).padding(24.dp))
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp)) {
            items(l) { line ->
                val mark = when (line.ok) { true -> "✓ "; false -> "✗ "; null -> "" }
                val color = when (line.ok) {
                    false -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                }
                Column(Modifier.padding(vertical = 6.dp)) {
                    Text(mark + line.label, style = MaterialTheme.typography.titleSmall, color = color)
                    if (line.detail.isNotEmpty()) Text(line.detail, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
