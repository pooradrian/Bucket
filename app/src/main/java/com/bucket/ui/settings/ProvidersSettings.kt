package com.bucket.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.AppContainer
import com.bucket.data.providers.ApiType
import com.bucket.data.providers.CatalogModel
import com.bucket.data.providers.ModelCatalog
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
        ModelCatalogPicker(container, config, onConfigChange)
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
    var editType by remember { mutableStateOf(ApiType.OpenAI.id) }
    var editError by remember { mutableStateOf<String?>(null) }

    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(ApiType.OpenAI.id) }
    var addError by remember { mutableStateOf<String?>(null) }

    suspend fun selectProvider(id: String) {
        container.providers.setActive(id)
        onConfigChange(config.with("providerId" to id))
    }

    fun startEdit(p: Provider) {
        editingId = p.id
        editUrl = p.url
        editKey = ""
        editType = ApiType.from(p.apiType).id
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
                ApiTypePicker(editType) { editType = it }
                OutlinedField("Base URL", editUrl, urlPlaceholder(editType)) { editUrl = it }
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
                            val normalized = ProviderUrls.normalize(editUrl, editType)
                            container.providers.update(p.copy(url = normalized, apiType = editType))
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
                CardSubtitle("${ApiType.from(p.apiType).label} · ${p.url}")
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
    ApiTypePicker(type) { type = it }
    OutlinedField("Base URL", url, urlPlaceholder(type)) { url = it }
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
                val p = container.providers.add(name, url, key, type)
                if (hadNone || container.prompts.load().apiUrl.isEmpty()) selectProvider(p.id)
                onLocalUrlSaved(p.url)
                name = ""; url = ""; key = ""
            }
        }
    }
    Spacer(Modifier.size(16.dp))
}

private const val MAX_CATALOG_ROWS = 50

@Composable
private fun ModelCatalogPicker(
    container: AppContainer,
    config: PromptConfig,
    onConfigChange: (PromptConfig) -> Unit,
) {
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    val providers by remember { container.providers.observeProviders() }.collectAsStateWithLifecycle(emptyList())
    val activeId by remember { container.providers.observeActiveId() }.collectAsStateWithLifecycle(null)
    val provider = providers.firstOrNull { it.id == config.providerId.ifEmpty { activeId.orEmpty() } }
    var models by remember { mutableStateOf(emptyList<CatalogModel>()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("") }

    SettingsSectionHeader("Fetch Models")
    if (provider == null) {
        MutedNote("Add a provider under API Providers to fetch its model list.")
        return
    }
    MutedNote("Loads the model list from ${provider.name}. Tap one to fill the Model field above.")
    SettingsButton(if (loading) "Fetching..." else if (models.isEmpty()) "Fetch models" else "Refresh models", enabled = !loading) {
        loading = true
        error = null
        scope.launch {
            runCatching {
                ModelCatalog.fetch(container.endpoint.rawHttpClient(), provider.url, provider.apiType, container.providers.getKey(provider.id))
            }.onSuccess { fetched ->
                models = fetched
                error = if (fetched.isEmpty()) "The provider returned no models." else null
            }.onFailure { error = it.message ?: it.javaClass.simpleName }
            loading = false
        }
    }
    error?.let { Text(it, color = c.danger, fontSize = 13.sp) }
    if (models.isEmpty()) return

    Spacer(Modifier.size(16.dp))
    SettingsTextField("Search", filter, "e.g. gpt-4") { filter = it }
    val query = filter.trim()
    val matches = if (query.isEmpty()) models else models.filter {
        it.id.contains(query, ignoreCase = true) || it.name.contains(query, ignoreCase = true)
    }
    val shown = matches.take(MAX_CATALOG_ROWS)
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    shown.forEach { m ->
        val selected = m.id == config.model
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp)
                .clip(shape)
                .background(if (selected) c.accent else Color.Transparent)
                .border(1.dp, if (selected) c.accent else c.borderPrimary, shape)
                .pressable { onConfigChange(config.applyModelField(m.id)) }
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                m.id,
                color = if (selected) c.bgPrimary else c.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            val meta = listOfNotNull(
                m.name.takeIf { it.isNotEmpty() },
                m.contextLength?.let { "$it context" },
            ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    meta,
                    color = if (selected) c.bgSecondary else c.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    if (matches.size > shown.size) {
        MutedNote("Showing ${shown.size} of ${matches.size} models. Type to narrow the list.")
    }
}

private fun urlPlaceholder(apiType: String): String = when (ApiType.from(apiType)) {
    ApiType.OpenAI -> "https://api.openai.com/v1"
    ApiType.Responses -> "https://api.openai.com/v1"
    ApiType.Anthropic -> "https://api.anthropic.com"
    ApiType.Gemini -> "https://generativelanguage.googleapis.com/v1beta"
    ApiType.GeminiInteractions -> "https://generativelanguage.googleapis.com/v1beta"
    ApiType.Ollama -> "http://192.168.1.10:11434"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApiTypePicker(value: String, onChange: (String) -> Unit) {
    val c = Bucket.colors
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Text("API type", color = c.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 6.dp))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ApiType.options.forEach { (key, label) ->
                val active = key == value
                Box(
                    Modifier
                        .clip(shape)
                        .background(if (active) c.accent else Color.Transparent)
                        .border(1.dp, if (active) c.accent else c.borderPrimary, shape)
                        .pressable { onChange(key) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, color = if (active) c.bgPrimary else c.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
