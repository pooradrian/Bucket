package com.bucket.ui.settings

import android.content.Intent
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.AppContainer
import com.bucket.data.chat.ChatRepository.Companion.newId
import com.bucket.data.library.LorebookSummary
import com.bucket.data.rag.EmbeddingRuntime
import com.bucket.data.rag.LocalModel
import com.bucket.data.rag.ModelFiles
import com.bucket.data.rag.RuntimePackage
import com.bucket.data.transfer.TransferRepository
import com.bucket.prompt.PromptConfig
import com.bucket.ui.editor.BottomSheet
import com.bucket.ui.editor.BoxedInput
import com.bucket.ui.home.ActionStyle
import com.bucket.ui.home.BucketCard
import com.bucket.ui.home.CardActionButton
import com.bucket.ui.home.CardActionRow
import com.bucket.ui.home.CardSubtitle
import com.bucket.ui.home.CardTitle
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class LorebooksSection { List, Rag }

@Composable
internal fun LorebooksSettings(
    section: LorebooksSection,
    container: AppContainer,
    config: PromptConfig,
    onChange: (PromptConfig) -> Unit,
) {
    if (section == LorebooksSection.Rag) {
        val local = config.ragSource == "local"
        OptionRow(
            label = "Embeddings source",
            note = if (local) "Vectors are computed on this device" else "Vectors come from your provider /embeddings endpoint",
            options = listOf("api" to "API", "local" to "On-device"),
            value = if (local) "local" else "api",
            onChange = { onChange(config.with("ragSource" to it)) },
        )
        if (local) {
            OnDeviceEmbeddingsSection(
                container = container,
                activeModel = config.ragLocalModel,
                onChangeModel = { onChange(config.with("ragLocalModel" to it)) },
            )
        } else {
            SettingsTextField("Embedding Model (leave blank to use main model)", config.ragModel, "e.g. nomic-embed-text") {
                onChange(config.with("ragModel" to it))
            }
        }
        SettingsTextField("Max entries to embed per retrieval", config.ragMaxEntriesToSend, "50", numeric = true) {
            onChange(config.with("ragMaxEntriesToSend" to it))
        }
        SettingsTextField("Max relevant facts returned", config.ragMaxResults, "5", numeric = true) {
            onChange(config.with("ragMaxResults" to it))
        }
        return
    }

    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lorebooks by remember { container.library.observeLorebooks() }.collectAsStateWithLifecycle(emptyList())
    var loading by remember { mutableStateOf(false) }
    var editingBook by remember { mutableStateOf<LorebookSummary?>(null) }
    var editorOpen by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            loading = true
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val fileName = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0 && c.moveToFirst()) c.getString(i) else null
                    } ?: uri.lastPathSegment ?: "lorebook"
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Could not read file")
                    container.transfer.importLorebook(bytes, fileName)
                }.isSuccess
            }
            loading = false
            if (!ok) Toast.makeText(ctx, "Could not import the selected lorebook file.", Toast.LENGTH_SHORT).show()
        }
    }

    BucketCard(Modifier.pressable { editingBook = null; editorOpen = true }) {
        CardTitle("New Lorebook")
        CardSubtitle("Create and edit entries in the app")
    }
    BucketCard(Modifier.pressable { if (!loading) picker.launch(arrayOf("text/plain", "text/*")) }) {
        CardTitle(if (loading) "Loading..." else "Import Lorebook")
        CardSubtitle("Import a .txt file (one fact per line)")
    }

    lorebooks.forEach { lb ->
        BucketCard(Modifier.pressable { editingBook = lb; editorOpen = true }) {
            CardTitle(lb.fileName)
            CardSubtitle("${lb.entryCount} entries · tap to edit")
            CardActionRow {
                CardActionButton("Remove", com.bucket.ui.home.ActionStyle.Danger) {
                    scope.launch { container.library.deleteLorebook(lb.id) }
                }
            }
        }
    }

    if (lorebooks.isEmpty()) {
        MutedNote("No lorebooks yet. Create one or import a .txt file.")
    }

    if (editorOpen) {
        LorebookEditorSheet(
            container = container,
            lorebook = editingBook,
            onClose = { editorOpen = false },
        )
    }
}

@Composable
private fun LorebookEditorSheet(
    container: AppContainer,
    lorebook: LorebookSummary?,
    onClose: () -> Unit,
) {
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    var name by remember(lorebook) { mutableStateOf(lorebook?.fileName ?: "") }
    val entries = remember(lorebook) { mutableStateListOf<String>() }
    var bulk by remember { mutableStateOf("") }
    var loaded by remember(lorebook) { mutableStateOf(lorebook == null) }

    LaunchedEffect(lorebook) {
        if (lorebook != null) {
            entries.clear()
            entries += container.library.lorebookEntries(lorebook.id)
            loaded = true
        } else {
            entries.clear()
            entries += ""
        }
    }

    BottomSheet(if (lorebook != null) "Edit Lorebook" else "New Lorebook", 0.85f, onClose) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            if (!loaded) {
                MutedNote("Loading entries…")
                return@Column
            }
            SettingsTextField("Name", name, "e.g. World Lore", capitalization = KeyboardCapitalization.Sentences) { name = it }
            SettingsSectionHeader("Entries (${entries.size})")
            entries.forEachIndexed { idx, text ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .clip(RoundedCornerShape(Bucket.dimens.inputRadius))
                        .border(1.dp, c.borderPrimary, RoundedCornerShape(Bucket.dimens.inputRadius))
                        .padding(10.dp),
                ) {
                    BoxedInput(
                        value = text,
                        onChange = { entries[idx] = it },
                        placeholder = "Entry fact...",
                        border = c.borderPrimary,
                        radius = Bucket.dimens.inputRadius,
                        padding = 8.dp,
                        fontSize = 14.sp,
                        minHeight = 44.dp,
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        if (idx > 0) SettingsButton("↑") {
                            val item = entries.removeAt(idx)
                            entries.add(idx - 1, item)
                        }
                        if (idx < entries.lastIndex) SettingsButton("↓") {
                            val item = entries.removeAt(idx)
                            entries.add(idx + 1, item)
                        }
                        SettingsButton("Delete", danger = true) { entries.removeAt(idx) }
                    }
                }
            }
            SettingsButton("+ Add entry", modifier = Modifier.fillMaxWidth()) { entries += "" }
            Spacer(Modifier.size(12.dp))
            SettingsTextField("Bulk add (one entry per line)", bulk, "Paste lines here...", multiline = true, capitalization = KeyboardCapitalization.Sentences) { bulk = it }
            if (bulk.isNotBlank()) {
                SettingsButton("Add lines") {
                    entries += TransferRepository.parseLorebook(bulk)
                    bulk = ""
                }
            }
            Spacer(Modifier.size(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Bucket.dimens.inputRadius))
                    .background(c.accent)
                    .pressable {
                        val cleaned = entries.map { it.trim() }.filter { it.isNotEmpty() }
                        val finalName = name.trim().ifEmpty { "Lorebook" }
                        scope.launch {
                            container.library.saveLorebook(lorebook?.id ?: newId(), finalName, cleaned)
                            onClose()
                        }
                    }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Save Lorebook", color = c.bgPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.size(16.dp))
        }
    }
}

@Composable
private fun OnDeviceEmbeddingsSection(
    container: AppContainer,
    activeModel: String,
    onChangeModel: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    val runtime = container.embeddingRuntime
    val modelFiles = container.modelFiles

    var runtimeReady by remember { mutableStateOf<Boolean?>(null) }
    var models by remember { mutableStateOf<List<LocalModel>>(emptyList()) }
    var busy by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf("") }
    var alert by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingPackage by remember { mutableStateOf<Pair<ByteArray, RuntimePackage>?>(null) }
    var confirmRemoveRuntime by remember { mutableStateOf(false) }
    var confirmDeleteModel by remember { mutableStateOf<LocalModel?>(null) }
    var pendingExportFile by remember { mutableStateOf<File?>(null) }

    suspend fun refresh() {
        val (ready, list) = withContext(Dispatchers.IO) {
            runtime.isInstalled() to modelFiles.listModels()
        }
        runtimeReady = ready
        models = list
    }

    LaunchedEffect(Unit) { refresh() }

    val packagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            }
            if (bytes == null) {
                alert = "On-device runtime" to "Could not read the selected file."
                return@launch
            }
            val pkg = withContext(Dispatchers.IO) { EmbeddingRuntime.readPackage(bytes) }
            if (pkg == null) {
                alert = "On-device runtime" to "That file is not an embedding runtime package."
                return@launch
            }
            pendingPackage = bytes to pkg
        }
    }

    val runtimeSaver = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val file = pendingExportFile ?: return@rememberLauncherForActivityResult
        pendingExportFile = null
        val uri = result.data?.data
        if (result.resultCode != android.app.Activity.RESULT_OK || uri == null) {
            file.delete()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                        ?: error("Could not open the chosen file for writing.")
                }.exceptionOrNull()
            }
            file.delete()
            if (err != null) alert = "On-device runtime" to (err.message ?: "Could not save runtime.")
        }
    }

    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = "import"
            try {
                val imported = withContext(Dispatchers.IO) { modelFiles.importFromUri(ctx, uri) }
                refresh()
                onChangeModel(imported.name)
            } catch (e: Exception) {
                alert = "Import model" to (e.message ?: "Could not import model.")
            } finally {
                busy = ""
            }
        }
    }

    SettingsSectionHeader("On-device embedding model")
    MutedNote("Runs entirely on this device. Import a GGUF embedding model you already have (for example nomic-embed-text, bge-small or all-MiniLM).")

    if (runtimeReady == false) {
        BucketCard(Modifier.pressable {
            if (busy.isNotEmpty()) return@pressable
            scope.launch {
                busy = "runtime"
                progress = "0%"
                try {
                    runtime.install { p ->
                        val pct = if (p.bytesExpected > 0) ((p.bytesWritten * 100) / p.bytesExpected).toInt() else 0
                        progress = "$pct% · file ${p.index + 1}/${p.total}"
                    }
                    runtimeReady = true
                } catch (e: Exception) {
                    alert = "On-device runtime" to (e.message ?: "Could not install runtime.")
                    refresh()
                } finally {
                    busy = ""
                    progress = ""
                }
            }
        }) {
            CardTitle(if (busy == "runtime") "Downloading… $progress" else "Install runtime (~6 MB)")
            CardSubtitle("Downloads the CPU inference libraries once, from the project's GitHub releases")
        }

        BucketCard(Modifier.pressable { if (busy.isEmpty()) packagePicker.launch(arrayOf("*/*")) }) {
            CardTitle(if (busy == "runtime-file") "Installing…" else "Install runtime from file")
            CardSubtitle("Pick a runtime .buk package from storage. It contains native code, so only install packages you trust.")
        }
    }

    if (runtimeReady == true) {
        BucketCard {
            CardTitle("Runtime installed")
            CardSubtitle("llama.cpp · CPU")
            CardActionRow {
                CardActionButton("Remove", ActionStyle.Danger) {
                    if (busy.isEmpty()) confirmRemoveRuntime = true
                }
            }
        }

        BucketCard(Modifier.pressable {
            if (busy.isNotEmpty()) return@pressable
            scope.launch {
                busy = "export"
                try {
                    val file = runtime.exportPackage(ctx.cacheDir)
                    pendingExportFile = file
                    runtimeSaver.launch(
                        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/octet-stream"
                            putExtra(Intent.EXTRA_TITLE, runtime.packageName())
                        },
                    )
                } catch (e: Exception) {
                    alert = "On-device runtime" to (e.message ?: "Could not export runtime.")
                } finally {
                    busy = ""
                }
            }
        }) {
            CardTitle(if (busy == "export") "Saving…" else "Save runtime to Downloads")
            CardSubtitle("Writes ${runtime.packageName()} so you can install it on another device")
        }
    }

    if (busy == "test") {
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = c.accent, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
        }
    }

    models.forEach { model ->
        val selected = model.name == activeModel
        BucketCard(Modifier.pressable { onChangeModel(model.name) }) {
            Text(
                text = if (selected) "✓ ${model.name}" else model.name,
                color = if (selected) c.accent else c.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            CardSubtitle("${ModelFiles.formatBytes(model.bytes)}${if (selected) " · in use" else " · tap to use"}")
            CardActionRow {
                CardActionButton("Remove", ActionStyle.Danger) { confirmDeleteModel = model }
            }
        }
    }

    BucketCard(Modifier.pressable { if (busy.isEmpty()) modelPicker.launch(arrayOf("*/*")) }) {
        CardTitle(if (busy == "import") "Importing…" else "Import GGUF model")
        CardSubtitle("Pick a .gguf file from storage. It is copied into the app.")
    }

    if (activeModel.isNotEmpty() && runtimeReady == true) {
        BucketCard(Modifier.pressable {
            if (busy.isNotEmpty()) return@pressable
            scope.launch {
                busy = "test"
                try {
                    val probe = container.localEmbeddings.testModel(activeModel)
                    alert = "On-device embeddings" to listOf(
                        "${probe.dimensions} dimensions in ${probe.ms} ms",
                        probe.description,
                        "context ${probe.contextSize} · pooling ${probe.pooling}",
                    ).joinToString("\n")
                } catch (e: Exception) {
                    alert = "On-device embeddings" to (e.message ?: "Model test failed.")
                } finally {
                    busy = ""
                }
            }
        }) {
            CardTitle("Test model")
            CardSubtitle("Embeds one sample sentence and reports dimensions and speed")
        }
    }

    if (models.isEmpty()) {
        MutedNote("No models imported yet.")
    }

    alert?.let { (title, message) ->
        AlertDialog(
            onDismissRequest = { alert = null },
            containerColor = c.bgSecondary,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { alert = null }) { Text("OK", color = c.accent) } },
        )
    }

    pendingPackage?.let { (bytes, pkg) ->
        AlertDialog(
            onDismissRequest = { pendingPackage = null },
            containerColor = c.bgSecondary,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            title = { Text("Runtime module") },
            text = { Text(runtime.packageWarning(pkg)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingPackage = null
                    scope.launch {
                        busy = "runtime-file"
                        try {
                            runtime.installFromPackage(bytes)
                            runtimeReady = true
                        } catch (e: Exception) {
                            alert = "On-device runtime" to (e.message ?: "Could not install runtime.")
                            refresh()
                        } finally {
                            busy = ""
                        }
                    }
                }) { Text("Install", color = c.danger) }
            },
            dismissButton = { TextButton(onClick = { pendingPackage = null }) { Text("Cancel", color = c.textMuted) } },
        )
    }

    if (confirmRemoveRuntime) {
        AlertDialog(
            onDismissRequest = { confirmRemoveRuntime = false },
            containerColor = c.bgSecondary,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            title = { Text("Remove on-device runtime") },
            text = { Text("On-device embeddings stop working until you install it again. Your model files are kept.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemoveRuntime = false
                    scope.launch {
                        busy = "runtime"
                        try {
                            container.localEmbeddings.release()
                            runtime.remove()
                            runtimeReady = false
                        } catch (e: Exception) {
                            alert = "On-device runtime" to (e.message ?: "Could not remove runtime.")
                        } finally {
                            busy = ""
                        }
                    }
                }) { Text("Remove", color = c.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmRemoveRuntime = false }) { Text("Cancel", color = c.textMuted) } },
        )
    }

    confirmDeleteModel?.let { model ->
        AlertDialog(
            onDismissRequest = { confirmDeleteModel = null },
            containerColor = c.bgSecondary,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            title = { Text("Remove model") },
            text = { Text("Delete ${model.name}?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteModel = null
                    scope.launch {
                        try {
                            if (activeModel == model.name) {
                                container.localEmbeddings.release()
                                onChangeModel("")
                            }
                            withContext(Dispatchers.IO) { modelFiles.deleteModel(model.name) }
                            refresh()
                        } catch (e: Exception) {
                            alert = "Remove model" to (e.message ?: "Could not remove model.")
                        }
                    }
                }) { Text("Delete", color = c.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteModel = null }) { Text("Cancel", color = c.textMuted) } },
        )
    }
}
