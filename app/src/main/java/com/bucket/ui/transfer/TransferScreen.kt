package com.bucket.ui.transfer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.AppContainer
import com.bucket.data.rag.EmbeddingRuntime
import com.bucket.data.rag.RuntimePackage
import com.bucket.data.transfer.BukExportOptions
import com.bucket.data.transfer.BukSummary
import com.bucket.data.transfer.ExportCandidates
import com.bucket.data.transfer.ExportOutput
import com.bucket.data.transfer.TransferFormat
import com.bucket.data.transfer.TransferRepository
import com.bucket.ui.BackBar
import com.bucket.ui.home.BucketCard
import com.bucket.ui.home.CardSubtitle
import com.bucket.ui.home.CardTitle
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PerchancePending(val bytes: ByteArray, val icons: Boolean? = null)

@Composable
fun TransferScreen(container: AppContainer, onBack: () -> Unit, onCrashBackups: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = Bucket.colors
    var busy by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pending by remember { mutableStateOf<PerchancePending?>(null) }
    var pendingRuntime by remember { mutableStateOf<Pair<ByteArray, RuntimePackage>?>(null) }
    var sheetOpen by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf<ExportCandidates?>(null) }
    var format by remember { mutableStateOf<ExportFormatOption?>(null) }
    var selectedChars by remember { mutableStateOf(emptySet<String>()) }
    var selectedGroups by remember { mutableStateOf(emptySet<String>()) }
    var selectedFolders by remember { mutableStateOf(emptySet<String>()) }
    var includeSettings by remember { mutableStateOf(true) }
    var includeLorebooks by remember { mutableStateOf(true) }
    var includeChats by remember { mutableStateOf(true) }
    var pendingOutput by remember { mutableStateOf<ExportOutput?>(null) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val out = pendingOutput ?: return@rememberLauncherForActivityResult
        pendingOutput = null
        val uri = result.data?.data
        if (result.resultCode != android.app.Activity.RESULT_OK || uri == null) {
            out.file.delete()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { stream -> out.file.inputStream().use { it.copyTo(stream) } }
                        ?: error("Could not open the chosen file for writing.")
                }.isSuccess
            }
            out.file.delete()
            dialog = if (ok) "Export Complete" to "Saved ${out.suggestedName}" else "Export Failed" to "Could not write the file."
        }
    }

    fun saveAs(out: ExportOutput) {
        pendingOutput = out
        saver.launch(
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = out.mime
                putExtra(Intent.EXTRA_TITLE, out.suggestedName)
            },
        )
    }

    fun runPerchance(p: PerchancePending, lorebooks: Boolean) {
        scope.launch {
            busy = "Importing..."
            try {
                val s = withContext(Dispatchers.IO) { container.transfer.importPerchance(p.bytes, p.icons == true, lorebooks) }
                dialog = "Import Complete" to buildString {
                    append("Imported ${s.characters} characters")
                    if (s.sessions > 0) append(", ${s.sessions} chat sessions")
                    if (s.skippedCharacters.isNotEmpty()) {
                        append("\n\nSkipped ${s.skippedCharacters.size} duplicate(s): ${s.skippedCharacters.joinToString(", ")}")
                    }
                }
            } catch (e: Exception) {
                dialog = "Import Failed" to (e.message ?: "Could not import file")
            } finally {
                busy = null
            }
        }
    }

    fun handleImport(bytes: ByteArray, fileName: String) {
        scope.launch {
            busy = "Importing..."
            try {
                when (withContext(Dispatchers.IO) { container.transfer.detect(bytes, fileName) }) {
                    TransferFormat.BUK -> {
                        val pkg = withContext(Dispatchers.IO) { EmbeddingRuntime.readPackage(bytes) }
                        if (pkg != null) {
                            pendingRuntime = bytes to pkg
                        } else if (withContext(Dispatchers.IO) { TransferRepository.isRuntimePackage(bytes) }) {
                            dialog = "Import Failed" to "That .buk file is not an embedding runtime package."
                        } else {
                            val s = withContext(Dispatchers.IO) { container.transfer.importBuk(bytes) }
                            dialog = "Import Complete" to bukMessage(s)
                        }
                    }
                    TransferFormat.PERCHANCE -> pending = PerchancePending(bytes)
                    TransferFormat.LOREBOOK -> {
                        val s = withContext(Dispatchers.IO) { container.transfer.importLorebook(bytes, fileName) }
                        dialog = "Import Complete" to "Imported lorebook \"${s.fileName}\" with ${s.entries} entries"
                    }
                    TransferFormat.WORLDINFO -> {
                        val s = withContext(Dispatchers.IO) { container.worldInfo.importStJson(bytes, fileName) }
                        dialog = "Import Complete" to "Imported world book \"${s.name}\" with ${s.entryCount} entries"
                    }
                    TransferFormat.CCV1, TransferFormat.CCV2 -> {
                        val s = withContext(Dispatchers.IO) { container.transfer.importCard(bytes, fileName) }
                        val kind = if (s.format == TransferFormat.CCV1) "Character Card V1" else "Character Card V2"
                        dialog = "Import Complete" to "Imported \"${s.name}\" as $kind"
                    }
                }
            } catch (e: Exception) {
                dialog = "Import Failed" to (e.message ?: "Could not import file")
            } finally {
                busy = null
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val fileName = displayName(ctx, uri)
            val bytes = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            }
            if (bytes == null) dialog = "Import Failed" to "Could not read the selected file." else handleImport(bytes, fileName)
        }
    }

    fun openExport() {
        sheetOpen = true
        candidates = null
        format = null
        includeSettings = true
        includeLorebooks = true
        includeChats = true
        scope.launch {
            val loaded = container.transfer.exportCandidates()
            candidates = loaded
            selectedChars = loaded.characters.mapTo(LinkedHashSet()) { it.id }
            selectedGroups = loaded.groups.mapTo(LinkedHashSet()) { it.id }
            selectedFolders = loaded.folders.mapTo(LinkedHashSet()) { it.id }
        }
    }

    fun doExport() {
        val chosen = format ?: return
        scope.launch {
            busy = "Exporting..."
            try {
                val dir = File(ctx.cacheDir, "export").apply { deleteRecursively() }
                val out = when (chosen) {
                    ExportFormatOption.CCV1 -> container.transfer.exportCCv1(selectedChars.toList(), dir)
                    ExportFormatOption.CCV2 -> container.transfer.exportCCv2(selectedChars.toList(), dir)
                    ExportFormatOption.BUK -> container.transfer.exportBuk(
                        BukExportOptions(
                            characterIds = selectedChars.toList(),
                            groupIds = selectedGroups.toList(),
                            folderIds = selectedFolders.toList(),
                            includeSettings = includeSettings,
                            includeLorebooks = includeLorebooks,
                            includeChats = includeChats,
                        ),
                        dir,
                    )
                }
                sheetOpen = false
                saveAs(out)
            } catch (e: Exception) {
                dialog = "Export Failed" to (e.message ?: "Could not export")
            } finally {
                busy = null
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().background(c.bgPrimary).safeDrawingPadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
        ) {
            BackBar(onBack)
            BucketCard(Modifier.pressable { picker.launch(arrayOf("*/*")) }) {
                CardTitle("Import")
                CardSubtitle("Character Card V1/V2 (.json, .png), .buk (saves and runtime modules), Perchance exports, .txt lorebooks, and SillyTavern world info .json files")
            }
            BucketCard(Modifier.pressable(::openExport)) {
                CardTitle("Export")
                CardSubtitle("Character Card V1, V2, or a .buk bundle")
            }
            BucketCard(Modifier.pressable(onCrashBackups)) {
                CardTitle("Crash Backups")
                CardSubtitle("Extra automatic backups saved after a crash, in case the crash prompt export doesn't go through")
            }
            busy?.let {
                Text(it, color = c.textSecondary, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            }
        }

        if (sheetOpen) {
            ExportSheet(
                candidates = candidates,
                format = format,
                onFormat = { format = it },
                selectedChars = selectedChars,
                onChars = { selectedChars = it },
                selectedGroups = selectedGroups,
                onGroups = { selectedGroups = it },
                selectedFolders = selectedFolders,
                onFolders = { selectedFolders = it },
                includeSettings = includeSettings,
                onSettings = { includeSettings = it },
                includeLorebooks = includeLorebooks,
                onLorebooks = { includeLorebooks = it },
                includeChats = includeChats,
                onChats = { includeChats = it },
                exporting = busy == "Exporting...",
                onExport = ::doExport,
                onClose = { sheetOpen = false },
            )
        }

        dialog?.let { (title, message) ->
            NoteDialog(title, message) { dialog = null }
        }

        pendingRuntime?.let { (bytes, pkg) ->
            AlertDialog(
                onDismissRequest = { pendingRuntime = null },
                containerColor = c.bgSecondary,
                titleContentColor = c.textPrimary,
                textContentColor = c.textSecondary,
                title = { Text("Runtime module") },
                text = { Text(container.embeddingRuntime.packageWarning(pkg)) },
                confirmButton = {
                    TextButton(onClick = {
                        pendingRuntime = null
                        scope.launch {
                            busy = "Installing runtime..."
                            try {
                                container.embeddingRuntime.installFromPackage(bytes)
                                dialog = "Runtime installed" to "On-device embeddings are ready to use."
                            } catch (e: Exception) {
                                dialog = "Import Failed" to (e.message ?: "Could not install runtime")
                            } finally {
                                busy = null
                            }
                        }
                    }) { Text("Install", color = c.danger) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingRuntime = null }) { Text("Cancel", color = c.textMuted) }
                },
            )
        }

        pending?.let { p ->
            if (p.icons == null) {
                ConfirmDialog(
                    title = "Download Icons?",
                    message = "This Perchance export references icon URLs. Download icons from the internet?",
                    confirm = "Download",
                    onConfirm = { pending = p.copy(icons = true) },
                    onSkip = { pending = p.copy(icons = false) },
                )
            } else {
                ConfirmDialog(
                    title = "Download Lorebooks?",
                    message = "This Perchance export references lorebook URLs. Download lorebooks from the internet?",
                    confirm = "Download",
                    onConfirm = { pending = null; runPerchance(p, true) },
                    onSkip = { pending = null; runPerchance(p, false) },
                )
            }
        }
    }
}

@Composable
private fun NoteDialog(title: String, message: String, onClose: () -> Unit) {
    val c = Bucket.colors
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = c.bgSecondary,
        titleContentColor = c.textPrimary,
        textContentColor = c.textSecondary,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onClose) { Text("OK", color = c.accent) } },
    )
}

@Composable
private fun ConfirmDialog(title: String, message: String, confirm: String, onConfirm: () -> Unit, onSkip: () -> Unit) {
    val c = Bucket.colors
    AlertDialog(
        onDismissRequest = {},
        containerColor = c.bgSecondary,
        titleContentColor = c.textPrimary,
        textContentColor = c.textSecondary,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = c.accent) } },
        dismissButton = { TextButton(onClick = onSkip) { Text("Skip", color = c.textMuted) } },
    )
}

private fun displayName(ctx: Context, uri: Uri): String {
    val fromProvider = runCatching {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    }.getOrNull()
    return fromProvider ?: uri.lastPathSegment ?: "file"
}

private fun bukMessage(s: BukSummary): String = buildString {
    append("Imported ${s.characters} characters")
    if (s.lorebooks > 0) append(", ${s.lorebooks} lorebooks")
    if (s.worldBooks > 0) append(", ${s.worldBooks} world books")
    if (s.sessions > 0) append(", ${s.sessions} chat sessions")
    if (s.groups > 0) append(", ${s.groups} group chats")
    if (s.quickCharacters > 0) append(", ${s.quickCharacters} quick characters")
    if (s.folders > 0) append(", ${s.folders} folders")
    if (s.memories > 0) append(", ${s.memories} memories")
    if (s.regexScripts > 0) append(", ${s.regexScripts} regex scripts")
    if (s.settings) append(", and settings")
    if (s.skippedCharacters.isNotEmpty()) {
        append("\n\nSkipped ${s.skippedCharacters.size} duplicate(s): ${s.skippedCharacters.joinToString(", ")}")
    }
}
