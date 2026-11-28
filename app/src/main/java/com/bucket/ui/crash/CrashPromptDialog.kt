package com.bucket.ui.crash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bucket.AppContainer
import com.bucket.data.crash.CrashBackups
import com.bucket.data.crash.CrashManager
import com.bucket.data.crash.CrashReport
import com.bucket.data.transfer.ExportOutput
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CrashPromptDialog(
    report: CrashReport?,
    container: AppContainer?,
    onDismiss: () -> Unit,
) {
    if (report == null) return
    val ctx = LocalContext.current
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    var exporting by remember(report) { mutableStateOf(false) }
    var pendingOutput by remember { mutableStateOf<ExportOutput?>(null) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val out = pendingOutput ?: return@rememberLauncherForActivityResult
        pendingOutput = null
        val uri = result.data?.data
        if (result.resultCode == android.app.Activity.RESULT_OK && uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        ctx.contentResolver.openOutputStream(uri)?.use { dst -> out.file.inputStream().use { it.copyTo(dst) } }
                            ?: error("write failed")
                    }.isSuccess
                }
                out.file.delete()
                Toast.makeText(ctx, if (ok) "Saved ${out.suggestedName}" else "Could not write backup.", Toast.LENGTH_SHORT).show()
            }
        } else {
            out.file.delete()
        }
    }

    val hasActivity = Bucket.settings.debugLogging || report.events.isNotEmpty()
    val isRoadblock = report.kind == "roadblock"

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(Bucket.dimens.cardRadius))
                .background(c.bgSecondary)
                .border(1.dp, c.borderPrimary, RoundedCornerShape(Bucket.dimens.cardRadius))
                .padding(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (isRoadblock) "Startup problem" else "Bucket crashed",
                    color = c.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (isRoadblock) {
                        "Something went wrong while Bucket was starting. Copy the log or export a full backup of your data."
                    } else {
                        "Bucket closed unexpectedly last time. Copy the log or export a full backup of your data."
                    },
                    color = c.textSecondary,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
                if (hasActivity) {
                    Text(
                        text = "This report includes recent activity recorded by Bucket. Review it before sharing.",
                        color = c.danger,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 80.dp, max = 200.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(c.bgPrimary)
                        .border(1.dp, c.borderPrimary, RoundedCornerShape(8.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text = buildString {
                                append("${report.errorName}: ${report.errorMessage}")
                                if (report.errorStack.isNotBlank()) append("\n\n${report.errorStack}")
                            },
                            color = c.textSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Bucket.dimens.inputRadius))
                        .background(c.accent)
                        .pressable {
                            val text = CrashManager.getCrashLogText(report, container?.events)
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Bucket crash log", text))
                            Toast.makeText(ctx, "Crash log copied to clipboard.", Toast.LENGTH_SHORT).show()
                        }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Copy log to clipboard", color = c.bgPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                if (container != null) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .alpha(if (exporting) 0.5f else 1f)
                            .clip(RoundedCornerShape(Bucket.dimens.inputRadius))
                            .border(1.dp, c.accent, RoundedCornerShape(Bucket.dimens.inputRadius))
                            .background(Color.Transparent)
                            .pressable {
                                if (exporting) return@pressable
                                exporting = true
                                scope.launch {
                                    try {
                                        val dir = File(ctx.cacheDir, "crash_export").apply { deleteRecursively() }
                                        val out = withContext(Dispatchers.IO) {
                                            CrashManager.buildCrashExport(container.transfer, dir, report, container.events)
                                        }
                                        pendingOutput = out
                                        saver.launch(
                                            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                                addCategory(Intent.CATEGORY_OPENABLE)
                                                type = out.mime
                                                putExtra(Intent.EXTRA_TITLE, out.suggestedName)
                                            },
                                        )
                                    } catch (_: Exception) {
                                        Toast.makeText(ctx, "Could not create the backup.", Toast.LENGTH_SHORT).show()
                                    } finally {
                                        exporting = false
                                    }
                                }
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (exporting) "Exporting..." else "Full export", color = c.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .pressable(onDismiss)
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Dismiss", color = c.textMuted, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
fun CrashBackupCleanupDialog(
    count: Int?,
    backups: CrashBackups,
    onDone: () -> Unit,
) {
    if (count == null || count < CrashBackups.WARN_COUNT) return
    val c = Bucket.colors
    val reclaim = remember(count) {
        val list = backups.list()
        com.bucket.data.rag.ModelFiles.formatBytes(CrashBackups.totalSize(list.drop(1)))
    }
    AlertDialog(
        onDismissRequest = onDone,
        containerColor = c.bgSecondary,
        titleContentColor = c.textPrimary,
        textContentColor = c.textSecondary,
        title = { Text("Crash backups are piling up") },
        text = {
            Text(
                "Bucket has kept $count automatic crash backups. Deleting all but the latest would free $reclaim. " +
                    "You can also manage them under Import / Export > Crash Backups.",
            )
        },
        confirmButton = {
            TextButton(onClick = {
                backups.prune(1)
                onDone()
            }) { Text("Delete older", color = c.danger) }
        },
        dismissButton = {
            TextButton(onClick = onDone) { Text("Keep all", color = c.textMuted) }
        },
    )
}
