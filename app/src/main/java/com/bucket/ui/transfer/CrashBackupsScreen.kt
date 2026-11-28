package com.bucket.ui.transfer

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bucket.AppContainer
import com.bucket.data.crash.CrashBackup
import com.bucket.data.crash.CrashBackups
import com.bucket.data.rag.ModelFiles
import com.bucket.ui.BackBar
import com.bucket.ui.home.ActionStyle
import com.bucket.ui.home.BucketCard
import com.bucket.ui.home.CardActionButton
import com.bucket.ui.home.CardActionRow
import com.bucket.ui.home.CardSubtitle
import com.bucket.ui.home.CardTitle
import com.bucket.ui.settings.MutedNote
import com.bucket.ui.theme.Bucket
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CrashBackupsScreen(container: AppContainer, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    var backups by remember { mutableStateOf<List<CrashBackup>?>(null) }
    var confirmDelete by remember { mutableStateOf<CrashBackup?>(null) }
    var confirmWipe by remember { mutableStateOf(false) }
    var pendingSave by remember { mutableStateOf<CrashBackup?>(null) }

    suspend fun refresh() {
        backups = withContext(Dispatchers.IO) { container.crashBackups.list() }
    }

    LaunchedEffect(Unit) { refresh() }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val b = pendingSave ?: return@rememberLauncherForActivityResult
        pendingSave = null
        val uri = result.data?.data
        if (result.resultCode != android.app.Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { out -> b.file.inputStream().use { it.copyTo(out) } }
                        ?: error("write failed")
                }.isSuccess
            }
            if (!ok) Toast.makeText(ctx, "Could not export this backup.", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(c.bgPrimary)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        BackBar(onBack)
        val list = backups ?: return@Column
        val total = CrashBackups.totalSize(list)
        BucketCard {
            CardTitle("${ModelFiles.formatBytes(total)} used")
            CardSubtitle("${list.size} backup${if (list.size == 1) "" else "s"}")
            if (list.isNotEmpty()) {
                CardActionRow {
                    CardActionButton("Delete all", ActionStyle.Danger) { confirmWipe = true }
                }
            }
        }
        MutedNote("Bucket saves a full backup automatically after a crash. They are stored unencrypted on this device, so export what you need and delete the rest.")

        val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        list.forEach { b ->
            val ts = if (b.time > 0) " · ${fmt.format(Date(b.time))}" else ""
            BucketCard {
                CardTitle(b.name)
                CardSubtitle("${ModelFiles.formatBytes(b.size)}$ts")
                CardActionRow {
                    CardActionButton("Export") {
                        pendingSave = b
                        saver.launch(
                            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "application/octet-stream"
                                putExtra(Intent.EXTRA_TITLE, b.name)
                            },
                        )
                    }
                    CardActionButton("Delete", ActionStyle.Danger) { confirmDelete = b }
                }
            }
        }
    }

    confirmDelete?.let { b ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = c.bgSecondary,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            title = { Text("Delete backup?") },
            text = { Text("${b.name} will be removed for good.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch {
                        withContext(Dispatchers.IO) { container.crashBackups.delete(b) }
                        refresh()
                    }
                }) { Text("Delete", color = c.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel", color = c.textMuted) } },
        )
    }

    if (confirmWipe) {
        val list = backups.orEmpty()
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            containerColor = c.bgSecondary,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            title = { Text("Delete all crash backups?") },
            text = {
                Text("This removes ${list.size} backup${if (list.size == 1) "" else "s"} (${ModelFiles.formatBytes(CrashBackups.totalSize(list))}) for good.")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmWipe = false
                    scope.launch {
                        withContext(Dispatchers.IO) { list.forEach { container.crashBackups.delete(it) } }
                        refresh()
                    }
                }) { Text("Delete all", color = c.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmWipe = false }) { Text("Cancel", color = c.textMuted) } },
        )
    }
}
