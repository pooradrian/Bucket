package com.bucket.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.AppContainer
import com.bucket.data.providers.Provider
import com.bucket.data.providers.ProviderRepository
import com.bucket.data.providers.ProviderUrls
import com.bucket.prompt.PromptConfig
import com.bucket.ui.OutlinedField
import com.bucket.ui.home.ActionStyle
import com.bucket.ui.home.BucketCard
import com.bucket.ui.home.CardActionButton
import com.bucket.ui.home.CardActionRow
import com.bucket.ui.home.CardSubtitle
import com.bucket.ui.home.CardTitle
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import kotlinx.coroutines.launch

internal enum class ProvidersSection { Providers, Model }

@Composable
internal fun ProvidersSettings(
    section: ProvidersSection,
    container: AppContainer,
    config: PromptConfig,
    onConfigChange: (PromptConfig) -> Unit,
    onLocalUrlSaved: (String) -> Unit,
) {
    if (section == ProvidersSection.Model) {
        SettingsTextField("Model", config.model, "gpt-4o") {
            onConfigChange(config.applyModelField(it))
        }
        SettingsTextField("Temperature", config.temperature, "1", numeric = true) {
            onConfigChange(config.detachModelPreset("temperature" to it))
        }
        SettingsTextField("Top P", config.topP, "1", numeric = true) {
            onConfigChange(config.detachModelPreset("topP" to it))
        }
        SettingsTextField(
            label = "Extra body",
            value = config.extraBody,
            placeholder = "{}",
            note = "Merged into every request body (your keys win). JSON object only, e.g. {\"reasoning_effort\": \"high\"}",
            multiline = true,
        ) {
            onConfigChange(config.with("extraBody" to it))
        }
        return
    }

    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    val providers by remember { container.providers.observeProviders() }.collectAsStateWithLifecycle(emptyList())
    val activeId by remember { container.providers.observeActiveId() }.collectAsStateWithLifecycle(null)
    var keyVersion by remember { mutableIntStateOf(0) }
    val masked = remember { mutableStateOf(mapOf<String, String>()) }
    LaunchedEffect(providers, keyVersion) {
        masked.value = providers.associate { it.id to ProviderRepository.maskKey(container.providers.getKey(it.id)) }
    }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var editUrl by remember { mutableStateOf("") }
    var editKey by remember { mutableStateOf("") }
    var editError by remember { mutableStateOf<String?>(null) }

    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }

    suspend fun selectProvider(id: String) {
        container.providers.setActive(id)
        onConfigChange(config.with("providerId" to id))
    }

    fun startEdit(p: Provider) {
        editingId = p.id
        editUrl = p.url
        editKey = ""
        editError = null
        confirmDelete = null
    }

    if (providers.isEmpty()) {
        MutedNote("No providers yet. Add one below, or use the URL \"cat's api\" to test without a server.")
    }
    providers.forEach { p ->
        val active = p.id == (config.providerId.ifEmpty { activeId.orEmpty() })
        val editing = editingId == p.id
        BucketCard(if (editing) Modifier else Modifier.pressable { scope.launch { selectProvider(p.id) } }) {
            CardTitle(if (active) "● ${p.name}" else p.name)
            if (editing) {
                OutlinedField("Base URL", editUrl, "https://api.openai.com/v1") { editUrl = it }
                if (ProviderUrls.isPlainHttp(editUrl)) CardSubtitle("⚠ Plain HTTP: the API key is sent unencrypted.")
                OutlinedField("New API key (leave blank to keep)", editKey, "sk-...", secret = true) { editKey = it }
                editError?.let { Text(it, color = c.danger, fontSize = 13.sp) }
                CardActionRow {
                    CardActionButton("Cancel") { editingId = null; editError = null }
                    CardActionButton("Save") {
                        if (!ProviderUrls.isValidInput(editUrl)) {
                            editError = "URL must start with http:// or https:// (or be \"cat's api\")."
                            return@CardActionButton
                        }
                        editError = null
                        scope.launch {
                            val normalized = ProviderUrls.normalize(editUrl)
                            container.providers.update(p.copy(url = normalized))
                            if (editKey.isNotBlank()) {
                                container.providers.setKey(p.id, editKey.trim())
                                keyVersion++
                            }
                            onLocalUrlSaved(normalized)
                            editingId = null
                        }
                    }
                }
            } else {
                CardSubtitle(p.url)
                masked.value[p.id]?.takeIf { it.isNotEmpty() }?.let { CardSubtitle(it) }
                if (ProviderUrls.isPlainHttp(p.url)) CardSubtitle("⚠ Plain HTTP: the API key is sent unencrypted.")
                CardActionRow {
                    if (confirmDelete == p.id) {
                        CardActionButton("Confirm", ActionStyle.Confirm) {
                            confirmDelete = null
                            scope.launch {
                                container.providers.delete(p.id)
                                val nextId = container.providers.activeId().orEmpty()
                                if (active) onConfigChange(config.with("providerId" to nextId))
                            }
                        }
                        CardActionButton("Cancel") { confirmDelete = null }
                    } else {
                        if (!active) CardActionButton("Select") { scope.launch { selectProvider(p.id) } }
                        CardActionButton("Edit") { startEdit(p) }
                        CardActionButton("Delete", ActionStyle.Danger) { confirmDelete = p.id }
                    }
                }
            }
        }
    }

    SettingsSectionHeader("Add Provider")
    OutlinedField("Name", name, "e.g. OpenAI, Claude, Local") { name = it }
    OutlinedField("Base URL", url, "https://api.openai.com/v1") { url = it }
    if (ProviderUrls.isPlainHttp(url)) CardSubtitle("⚠ Plain HTTP: fine for a LAN server, unsafe over the internet.")
    OutlinedField("API key", key, "sk-... (leave empty for local)", secret = true) { key = it }
    addError?.let { Text(it, color = c.danger, fontSize = 13.sp) }
    CardActionRow {
        CardActionButton("Add Provider") {
            if (name.isBlank() || url.isBlank()) {
                addError = "Name and URL are required."
                return@CardActionButton
            }
            if (!ProviderUrls.isValidInput(url)) {
                addError = "URL must start with http:// or https:// (or be \"cat's api\")."
                return@CardActionButton
            }
            addError = null
            scope.launch {
                val hadNone = activeId.isNullOrEmpty()
                val p = container.providers.add(name, url, key)
                if (hadNone || container.prompts.load().apiUrl.isEmpty()) selectProvider(p.id)
                onLocalUrlSaved(p.url)
                name = ""; url = ""; key = ""
            }
        }
    }
    Spacer(Modifier.size(16.dp))
}
