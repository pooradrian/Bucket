package com.bucket.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.AppContainer
import com.bucket.data.library.LorebookSummary
import com.bucket.data.settings.AppSettings
import com.bucket.data.settings.withPreset
import com.bucket.data.worldinfo.WorldBookSummary
import com.bucket.prompt.PromptConfig
import com.bucket.ui.home.BucketCard
import com.bucket.ui.home.CardSubtitle
import com.bucket.ui.home.CardTitle
import com.bucket.ui.theme.Bucket
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class SettingsPage(val title: String) {
    Main("Settings"),
    Customization("Customization"),
    CustomizationTheme("Theme"),
    CustomizationColors("Colors"),
    CustomizationSizes("Sizes & Spacing"),
    CustomizationFonts("Fonts"),
    CustomizationDisplay("Display"),
    Prompt("Prompt & Context"),
    PromptPresets("Model Presets"),
    PromptSystem("System Prompt"),
    PromptPlaceholders("Placeholders"),
    PromptHistory("History & Summarization"),
    PromptDisplacement("Word Displacement"),
    PromptRegex("Regex Scripts"),
    PromptSections("Prompt Sections"),
    PromptAuthorNote("Author's Note"),
    Personas("Personas"),
    Lorebooks("Lorebooks & RAG"),
    LorebooksList("Lorebooks"),
    WorldInfo("World Info"),
    LorebooksRag("RAG Settings"),
    Memory("Long-term Memory"),
    Providers("Providers"),
    ProvidersList("API Providers"),
    ProvidersModel("Model & Sampling"),
    Notifications("Notifications"),
    AppLock("Security"),
    Developer("Developer"),
}

private data class MenuEntry(val page: SettingsPage, val title: String, val description: String)

private val MAIN_ENTRIES = listOf(
    MenuEntry(SettingsPage.Customization, "Customization", "Theme, colors, sizes, and display"),
    MenuEntry(SettingsPage.Prompt, "Prompt & Context", "System prompt, history, and summarization"),
    MenuEntry(SettingsPage.Personas, "Personas", "User persona profiles for the AI"),
    MenuEntry(SettingsPage.Lorebooks, "Lorebooks & RAG", "Lorebooks and retrieval settings"),
    MenuEntry(SettingsPage.Providers, "Providers", "API providers, model, and sampling"),
)

private val SUB_MENUS: Map<SettingsPage, List<MenuEntry>> = mapOf(
    SettingsPage.Customization to listOf(
        MenuEntry(SettingsPage.CustomizationTheme, "Theme", "Dark/light mode, app icon, and sharing"),
        MenuEntry(SettingsPage.CustomizationColors, "Colors", "Backgrounds, text, accents, and bubbles"),
        MenuEntry(SettingsPage.CustomizationSizes, "Sizes & Spacing", "Corner radii, buttons, and widths"),
        MenuEntry(SettingsPage.CustomizationFonts, "Fonts", "Body, header, and tab text sizes"),
        MenuEntry(SettingsPage.CustomizationDisplay, "Display", "Icons, thinking, italics, and carousel"),
    ),
    SettingsPage.Prompt to listOf(
        MenuEntry(SettingsPage.PromptPresets, "Model Presets", "Per-model instructions and sampling"),
        MenuEntry(SettingsPage.PromptSystem, "System Prompt", "Prefix, suffix, and quick characters"),
        MenuEntry(SettingsPage.PromptPlaceholders, "Placeholders", "Every value you can insert"),
        MenuEntry(SettingsPage.PromptHistory, "History & Summarization", "Context cutoff and summary limits"),
        MenuEntry(SettingsPage.PromptDisplacement, "Word Displacement", "Rewrite rules applied to replies"),
        MenuEntry(SettingsPage.PromptRegex, "Regex Scripts", "Find-and-replace rules for replies"),
        MenuEntry(SettingsPage.PromptSections, "Prompt Sections", "Order, ST presets, and post-history injections"),
        MenuEntry(SettingsPage.PromptAuthorNote, "Author's Note", "Depth and post-history injections"),
    ),
    SettingsPage.Lorebooks to listOf(
        MenuEntry(SettingsPage.LorebooksList, "Lorebooks", "Create, import, and edit lorebooks"),
        MenuEntry(SettingsPage.WorldInfo, "World Info", "Keyword-triggered world books and injection"),
        MenuEntry(SettingsPage.LorebooksRag, "RAG Settings", "Embedding model and retrieval limits"),
        MenuEntry(SettingsPage.Memory, "Long-term Memory", "Extraction, retrieval, and scope"),
    ),
    SettingsPage.Providers to listOf(
        MenuEntry(SettingsPage.ProvidersList, "API Providers", "Endpoints and API keys"),
        MenuEntry(SettingsPage.ProvidersModel, "Model & Sampling", "Model, temperature, and request body"),
    ),
)

@Composable
fun SettingsScreen(
    container: AppContainer,
    onClose: () -> Unit,
    onTransfer: () -> Unit,
    onLegacyProbe: () -> Unit,
    onOpenDebugger: () -> Unit,
    onLocalUrlSaved: (String) -> Unit,
) {
    val c = Bucket.colors
    val scope = rememberCoroutineScope()
    val settings by remember { container.settings }.collectAsStateWithLifecycle(AppSettings.DEFAULT)
    var stack by remember { mutableStateOf(listOf(SettingsPage.Main)) }
    val current = stack.last()

    var promptConfig by remember { mutableStateOf(PromptConfig.defaults()) }
    var promptLoaded by remember { mutableStateOf(false) }
    var promptSaveJob by remember { mutableStateOf<Job?>(null) }
    var pendingPrompt by remember { mutableStateOf<PromptConfig?>(null) }

    val numericDrafts = remember { mutableStateMapOf<String, String>() }
    var numericJob by remember { mutableStateOf<Job?>(null) }

    var lorebookEditorOpen by remember { mutableStateOf(false) }
    var editingLorebook by remember { mutableStateOf<LorebookSummary?>(null) }
    val openLorebookEditor: (LorebookSummary?) -> Unit = { book ->
        editingLorebook = book
        lorebookEditorOpen = true
    }
    var worldBookEditorOpen by remember { mutableStateOf(false) }
    var editingWorldBook by remember { mutableStateOf<WorldBookSummary?>(null) }
    val openWorldBookEditor: (WorldBookSummary?) -> Unit = { book ->
        editingWorldBook = book
        worldBookEditorOpen = true
    }

    LaunchedEffect(Unit) {
        promptConfig = container.prompts.load()
        promptLoaded = true
    }

    fun applySettings(next: AppSettings) {
        numericDrafts.clear()
        scope.launch { container.settingsStore.save(next) }
    }

    fun applyNumericDrafts(base: AppSettings, applyBlankDefault: Boolean, launchScope: kotlinx.coroutines.CoroutineScope = scope) {
        if (numericDrafts.isEmpty()) return
        val defaults = AppSettings.DEFAULT.withPreset(base.themeMode)
        fun resolved(key: String, cur: Double, def: Double): Double {
            val raw = numericDrafts[key] ?: return cur
            if (raw.isBlank()) return if (applyBlankDefault) def else cur
            val n = raw.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return cur
            val r = AppSettings.RANGES[key]
            return if (r != null) n.coerceIn(r.start, r.endInclusive) else n
        }
        val updated = base.copy(
            cardRadius = resolved("cardRadius", base.cardRadius, defaults.cardRadius),
            pillRadius = resolved("pillRadius", base.pillRadius, defaults.pillRadius),
            bubbleRadius = resolved("bubbleRadius", base.bubbleRadius, defaults.bubbleRadius),
            inputRadius = resolved("inputRadius", base.inputRadius, defaults.inputRadius),
            bubbleMaxWidth = resolved("bubbleMaxWidth", base.bubbleMaxWidth, defaults.bubbleMaxWidth),
            fontSizeBody = resolved("fontSizeBody", base.fontSizeBody, defaults.fontSizeBody),
            fontSizeHeader = resolved("fontSizeHeader", base.fontSizeHeader, defaults.fontSizeHeader),
            fontSizeTab = resolved("fontSizeTab", base.fontSizeTab, defaults.fontSizeTab),
            bottomBarPad = resolved("bottomBarPad", base.bottomBarPad, defaults.bottomBarPad),
            sideBtnSize = resolved("sideBtnSize", base.sideBtnSize, defaults.sideBtnSize),
            sendBtnSize = resolved("sendBtnSize", base.sendBtnSize, defaults.sendBtnSize),
            carouselAnimMs = resolved("carouselAnimMs", base.carouselAnimMs, defaults.carouselAnimMs),
        )
        if (updated != base) launchScope.launch { container.settingsStore.save(updated) }
    }

    fun onDraftNumeric(key: String, text: String) {
        numericDrafts[key] = text
        numericJob?.cancel()
        numericJob = scope.launch {
            delay(400)
            applyNumericDrafts(settings, applyBlankDefault = false)
        }
    }

    fun updatePrompt(next: PromptConfig) {
        promptConfig = next
        pendingPrompt = next
        promptSaveJob?.cancel()
        promptSaveJob = scope.launch {
            delay(350)
            pendingPrompt = null
            container.prompts.save(next)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            numericJob?.cancel()
            if (numericDrafts.isNotEmpty()) applyNumericDrafts(settings, applyBlankDefault = true, launchScope = container.appScope)
            promptSaveJob?.cancel()
            pendingPrompt?.let { cfg -> container.appScope.launch { container.prompts.save(cfg) } }
        }
    }

    fun goBack() {
        if (stack.size > 1) stack = stack.dropLast(1) else onClose()
    }
    BackHandler(onBack = ::goBack)

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(c.bgPrimary).safeDrawingPadding().imePadding()) {
            SettingsTopBar(current.title, onBack = ::goBack)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
                val subMenu = SUB_MENUS[current]
                if (current == SettingsPage.Main) {
                    MAIN_ENTRIES.forEach { entry ->
                        BucketCard(onClick = { stack = stack + entry.page }) {
                            CardTitle(entry.title)
                            CardSubtitle(entry.description)
                        }
                    }
                    BucketCard(onClick = onTransfer) {
                        CardTitle("Import / Export")
                        CardSubtitle("Backup and transfer characters")
                    }
                    BucketCard(onClick = { stack = stack + SettingsPage.Notifications }) {
                        CardTitle("Notifications")
                        CardSubtitle("Chat completion alerts")
                    }
                    BucketCard(onClick = { stack = stack + SettingsPage.AppLock }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { CardTitle("Security") }
                            ExperimentalTag()
                        }
                        CardSubtitle("App lock: PIN, password, biometrics, and auto-lock")
                    }
                    BucketCard(onClick = { stack = stack + SettingsPage.Developer }) {
                        CardTitle("Developer")
                        CardSubtitle("Activity logging and debugger")
                    }
                } else if (subMenu != null) {
                    subMenu.forEach { entry ->
                        BucketCard(onClick = { stack = stack + entry.page }) {
                            CardTitle(entry.title)
                            CardSubtitle(entry.description)
                        }
                    }
                } else {
                    when (current) {
                        SettingsPage.CustomizationTheme -> CustomizationSettings(CustomizationSection.Theme, settings, numericDrafts, ::onDraftNumeric, ::applySettings)
                        SettingsPage.CustomizationColors -> CustomizationSettings(CustomizationSection.Colors, settings, numericDrafts, ::onDraftNumeric, ::applySettings)
                        SettingsPage.CustomizationSizes -> CustomizationSettings(CustomizationSection.Sizes, settings, numericDrafts, ::onDraftNumeric, ::applySettings)
                        SettingsPage.CustomizationFonts -> CustomizationSettings(CustomizationSection.Fonts, settings, numericDrafts, ::onDraftNumeric, ::applySettings)
                        SettingsPage.CustomizationDisplay -> CustomizationSettings(CustomizationSection.Display, settings, numericDrafts, ::onDraftNumeric, ::applySettings)
                        SettingsPage.PromptPresets -> PromptSettings(PromptSection.Presets, promptConfig, ::updatePrompt)
                        SettingsPage.PromptSystem -> PromptSettings(PromptSection.System, promptConfig, ::updatePrompt)
                        SettingsPage.PromptPlaceholders -> PromptSettings(PromptSection.Placeholders, promptConfig, ::updatePrompt)
                        SettingsPage.PromptHistory -> PromptSettings(PromptSection.History, promptConfig, ::updatePrompt)
                        SettingsPage.PromptDisplacement -> PromptSettings(PromptSection.Displacement, promptConfig, ::updatePrompt)
                        SettingsPage.PromptRegex -> RegexSettings(container)
                        SettingsPage.PromptSections -> PromptSectionsSettings(promptConfig, ::updatePrompt)
                        SettingsPage.PromptAuthorNote -> PromptSettings(PromptSection.AuthorNote, promptConfig, ::updatePrompt)
                        SettingsPage.Personas -> PersonasSettings(promptConfig, promptLoaded, ::updatePrompt)
                        SettingsPage.LorebooksList -> LorebooksSettings(LorebooksSection.List, container, promptConfig, ::updatePrompt, openLorebookEditor)
                        SettingsPage.WorldInfo -> WorldInfoSettings(container, promptConfig, ::updatePrompt, openWorldBookEditor)
                        SettingsPage.LorebooksRag -> LorebooksSettings(LorebooksSection.Rag, container, promptConfig, ::updatePrompt, openLorebookEditor)
                        SettingsPage.Memory -> MemorySettingsPage(container, promptConfig)
                        SettingsPage.ProvidersList -> ProvidersSettings(ProvidersSection.Providers, container, promptConfig, ::updatePrompt, onLocalUrlSaved)
                        SettingsPage.ProvidersModel -> ProvidersSettings(ProvidersSection.Model, container, promptConfig, ::updatePrompt, onLocalUrlSaved)
                        SettingsPage.Notifications -> NotificationsSettings(container, settings, ::applySettings)
                        SettingsPage.AppLock -> AppLockSettings(container)
                        SettingsPage.Developer -> DeveloperSettings(container, settings, ::applySettings, onLegacyProbe, onOpenDebugger)
                        else -> Unit
                    }
                }
                Spacer(Modifier.size(32.dp))
            }
        }
        if (lorebookEditorOpen) {
            LorebookEditorSheet(container = container, lorebook = editingLorebook, onClose = { lorebookEditorOpen = false })
        }
        if (worldBookEditorOpen) {
            WorldBookEditorSheet(container = container, book = editingWorldBook, onClose = { worldBookEditorOpen = false })
        }
    }
}
