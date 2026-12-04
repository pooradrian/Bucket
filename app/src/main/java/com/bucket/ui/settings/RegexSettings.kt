package com.bucket.ui.settings

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.AppContainer
import com.bucket.prompt.RegexEngine
import com.bucket.prompt.RegexMode
import com.bucket.prompt.RegexPlacement
import com.bucket.prompt.RegexScript
import com.bucket.prompt.RegexScripts
import com.bucket.ui.theme.Bucket
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun RegexSettings(container: AppContainer) {
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    var scripts by remember { mutableStateOf<List<RegexScript>?>(null) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var saveJob by remember { mutableStateOf<Job?>(null) }

    var pendingExport by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    LaunchedEffect(Unit) { scripts = container.regexScripts.load() }

    val list = scripts.orEmpty()
    val latest = rememberUpdatedState(list)

    fun update(next: List<RegexScript>) {
        scripts = next
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(300)
            container.regexScripts.save(next)
        }
    }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val (json, count) = pendingExport ?: return@rememberLauncherForActivityResult
        pendingExport = null
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                        ?: error("no output stream")
                }.isSuccess
            }
            status = if (ok) "Exported $count script(s)." else "Could not write the file."
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                }.getOrNull()
            }
            if (text == null) {
                status = "Could not read the file."
                return@launch
            }
            val incoming = RegexScripts.parseList(text)
            if (incoming.isEmpty()) {
                status = "No regex scripts found in that file."
                return@launch
            }
            val before = latest.value.size
            val merged = RegexScripts.merge(latest.value, incoming)
            update(merged)
            status = "Imported ${merged.size - before} script(s)."
        }
    }

    if (scripts == null) return

    DisposableEffect(Unit) {
        onDispose {
            saveJob?.cancel()
            container.appScope.launch { container.regexScripts.save(latest.value) }
        }
    }

    fun replace(next: RegexScript) = update(list.map { if (it.id == next.id) next else it })

    fun move(id: String, delta: Int) {
        val i = list.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j !in list.indices) return
        val next = list.toMutableList()
        val tmp = next[i]
        next[i] = next[j]
        next[j] = tmp
        update(next)
    }

    MutedNote("Rules run top to bottom on the model's replies as they stream. Find takes a /pattern/flags literal; Replace understands \$1, \$&, {{match}} and \$\$.")

    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsButton("Import", modifier = Modifier.weight(1f)) {
            importer.launch(arrayOf("application/json", "text/plain"))
        }
        SettingsButton("Export", modifier = Modifier.weight(1f), enabled = list.isNotEmpty()) {
            pendingExport = RegexScripts.serializeListPretty(list) to list.size
            saver.launch(
                Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "regex-scripts.json")
                },
            )
        }
    }
    status?.let { MutedNote(it) }

    list.forEachIndexed { idx, script ->
        key(script.id) {
            Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Bucket.dimens.inputRadius))
                        .background(c.bgSecondary)
                        .border(1.dp, c.borderPrimary, RoundedCornerShape(Bucket.dimens.inputRadius))
                        .padding(12.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                script.name.ifEmpty { "(unnamed script)" },
                                color = c.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                when {
                                    script.disabled -> "Off"
                                    script.markdownOnly -> "On · display only"
                                    else -> "On"
                                },
                                color = c.textMuted,
                                fontSize = 12.sp,
                            )
                        }
                        SettingsButton(if (editingId == script.id) "Done" else "Edit") {
                            editingId = if (editingId == script.id) null else script.id
                            confirmDelete = null
                        }
                    }

                    if (editingId == script.id) {
                        Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                            SettingsTextField("Name", script.name, "New script") { replace(script.copy(name = it)) }
                            SettingsTextField(
                                label = "Find",
                                value = script.find,
                                placeholder = "/\\*\\*(.+?)\\*\\*/g",
                                note = "A regex literal with flags: g replaces every match, i ignores case, m and s match JS behaviour.",
                            ) { replace(script.copy(find = it)) }
                            SettingsTextField(
                                label = "Replace",
                                value = script.replace,
                                placeholder = "\$1",
                                note = "Capture groups are \$1…\$9, the whole match is \$& or {{match}}.",
                            ) { replace(script.copy(replace = it)) }

                            BoolToggle(
                                label = "Display only",
                                note = "Changes what you see but never the saved message or the prompt. Leave this off to rewrite the reply itself.",
                                value = script.markdownOnly,
                            ) { replace(script.copy(markdownOnly = it)) }
                            BoolToggle(
                                label = "Enabled",
                                value = !script.disabled,
                            ) { replace(script.copy(disabled = !it)) }

                            RegexTester(script)

                            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SettingsButton("↑", enabled = idx > 0) { move(script.id, -1) }
                                SettingsButton("↓", enabled = idx < list.lastIndex) { move(script.id, 1) }
                                if (confirmDelete == script.id) {
                                    SettingsButton("Confirm delete", danger = true) {
                                        confirmDelete = null
                                        editingId = null
                                        update(list.filterNot { it.id == script.id })
                                    }
                                } else {
                                    SettingsButton("Delete", danger = true) { confirmDelete = script.id }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    SettingsButton("+ Add Script", modifier = Modifier.fillMaxWidth()) {
        val script = RegexScript(
            id = UUID.randomUUID().toString(),
            name = "",
            find = "",
            replace = "",
            placements = setOf(RegexPlacement.AiOutput),
        )
        update(list + script)
        editingId = script.id
    }
}

@Composable
private fun RegexTester(script: RegexScript) {
    val c = Bucket.colors
    var input by remember(script.id) { mutableStateOf("") }
    val error = remember(script.find) { if (script.find.isEmpty()) null else RegexEngine.compileError(script.find) }
    val mode = if (script.markdownOnly) RegexMode.Display else RegexMode.Source
    val output = remember(input, script.find, script.replace, script.markdownOnly) {
        if (error != null) "" else RegexEngine.apply(input, listOf(script.copy(disabled = false)), RegexPlacement.AiOutput, 0, mode)
    }

    SettingsTextField("Test", input, "Paste a reply here") { input = it }
    Text(
        if (error != null) "Pattern error: $error"
        else if (input.isEmpty()) "The result appears here."
        else output.ifEmpty { "(empty)" },
        color = if (error != null) c.danger else c.textSecondary,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Bucket.dimens.inputRadius))
            .background(Color.Transparent)
            .border(1.dp, if (error != null) c.danger else c.borderPrimary, RoundedCornerShape(Bucket.dimens.inputRadius))
            .padding(10.dp),
    )
}
