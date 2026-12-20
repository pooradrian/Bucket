package com.bucket.ui.settings

import android.content.ClipData
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.data.settings.AppSettings
import com.bucket.data.settings.ThemeShare
import com.bucket.data.settings.themePreset
import com.bucket.data.settings.withPreset
import com.bucket.ui.theme.IconHelper
import kotlinx.coroutines.launch

internal enum class CustomizationSection { Theme, Colors, Sizes, Fonts, Display }

private val COLOR_FIELDS: List<Triple<String, (AppSettings) -> String, (AppSettings, String) -> AppSettings>> = listOf(
    Triple("Background (primary)", { it.bgPrimary }, { s, v -> s.copy(bgPrimary = v) }),
    Triple("Background (secondary)", { it.bgSecondary }, { s, v -> s.copy(bgSecondary = v) }),
    Triple("Tab pill color", { it.bgPill }, { s, v -> s.copy(bgPill = v) }),
    Triple("Border color", { it.borderPrimary }, { s, v -> s.copy(borderPrimary = v) }),
    Triple("Text (primary)", { it.textPrimary }, { s, v -> s.copy(textPrimary = v) }),
    Triple("Text (secondary)", { it.textSecondary }, { s, v -> s.copy(textSecondary = v) }),
    Triple("Text (muted)", { it.textMuted }, { s, v -> s.copy(textMuted = v) }),
    Triple("Accent color", { it.accentColor }, { s, v -> s.copy(accentColor = v) }),
    Triple("User bubble color", { it.userBubbleBg }, { s, v -> s.copy(userBubbleBg = v) }),
    Triple("Danger color (delete buttons)", { it.dangerColor }, { s, v -> s.copy(dangerColor = v) }),
)

private val SIZE_FIELDS: List<Triple<String, String, (AppSettings) -> Double>> = listOf(
    Triple("cardRadius", "Card border radius", { it.cardRadius }),
    Triple("pillRadius", "Pill border radius", { it.pillRadius }),
    Triple("bubbleRadius", "Bubble border radius", { it.bubbleRadius }),
    Triple("inputRadius", "Input border radius", { it.inputRadius }),
    Triple("bubbleMaxWidth", "Message max width %", { it.bubbleMaxWidth }),
    Triple("bottomBarPad", "Chat input gap above keyboard", { it.bottomBarPad }),
    Triple("sideBtnSize", "Side button size", { it.sideBtnSize }),
    Triple("sendBtnSize", "Send button size", { it.sendBtnSize }),
)

private val FONT_FIELDS: List<Triple<String, String, (AppSettings) -> Double>> = listOf(
    Triple("fontSizeBody", "Body font size", { it.fontSizeBody }),
    Triple("fontSizeHeader", "Header font size", { it.fontSizeHeader }),
    Triple("fontSizeTab", "Tab font size", { it.fontSizeTab }),
)

@Composable
internal fun CustomizationSettings(
    section: CustomizationSection,
    settings: AppSettings,
    drafts: Map<String, String>,
    onDraftNumeric: (String, String) -> Unit,
    onApply: (AppSettings) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val defaults = AppSettings.DEFAULT.withPreset(settings.themeMode)

    fun numText(key: String, actual: Double): String =
        drafts[key] ?: if (actual == Math.floor(actual) && Math.abs(actual) < 1e15) actual.toLong().toString() else actual.toString()

    fun rangeNote(key: String): String? {
        val r = AppSettings.RANGES[key] ?: return null
        return "Range ${r.start.toInt()}–${r.endInclusive.toInt()}"
    }

    when (section) {
        CustomizationSection.Theme -> {
            OptionRow(
                options = listOf("dark" to "Dark", "light" to "Light"),
                value = settings.themeMode,
                onChange = { mode ->
                    val next = settings.withPreset(mode)
                    onApply(next)
                    if (next.dynamicIcon) IconHelper.setLauncherIcon(ctx, mode)
                },
            )
            BoolToggle(
                label = "Material 3 theme",
                note = "Uses Material You dynamic colors on Android 12+, or the default Material 3 palette. Overrides the colors set under Colors.",
                experimental = true,
                value = settings.material3Theme,
            ) { onApply(settings.copy(material3Theme = it)) }
            BoolToggle("Match icon to theme", value = settings.dynamicIcon) { next ->
                onApply(settings.copy(dynamicIcon = next))
                if (next) IconHelper.setLauncherIcon(ctx, settings.themeMode)
            }
            SettingsSectionHeader("Share")
            Text("Shareable theme", color = com.bucket.ui.theme.Bucket.colors.textPrimary, fontSize = 14.sp, modifier = Modifier.padding(bottom = 4.dp))
            MutedNote("Encode the current colors into a URL you can send to someone else.")
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsButton("Share", filled = true, modifier = Modifier.weight(1f).fillMaxHeight()) {
                    val url = ThemeShare.encodeUrl(settings)
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("theme", url))) }
                    runCatching {
                        ctx.startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, url)
                                },
                                "Share theme",
                            ),
                        )
                    }.onFailure { Toast.makeText(ctx, "Theme URL copied to clipboard.", Toast.LENGTH_SHORT).show() }
                }
                SettingsButton("Import from clipboard", modifier = Modifier.weight(1f).fillMaxHeight()) {
                    scope.launch {
                        val clip = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                        val theme = ThemeShare.decodeUrl(clip)
                        if (theme == null) {
                            Toast.makeText(ctx, "No valid Bucket theme URL found on the clipboard.", Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        val updated = ThemeShare.apply(settings, theme)
                        onApply(updated)
                        if (updated.dynamicIcon) IconHelper.setLauncherIcon(ctx, updated.themeMode)
                        val label = theme.name?.takeIf { it.isNotEmpty() }?.let { "Applied \"$it\"." } ?: "Theme applied."
                        Toast.makeText(ctx, label, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        CustomizationSection.Colors -> {
            val preset = themePreset(settings.themeMode)
            val defaultsByLabel = mapOf(
                "Background (primary)" to preset.bgPrimary,
                "Background (secondary)" to preset.bgSecondary,
                "Tab pill color" to preset.bgPill,
                "Border color" to preset.borderPrimary,
                "Text (primary)" to preset.textPrimary,
                "Text (secondary)" to preset.textSecondary,
                "Text (muted)" to preset.textMuted,
                "Accent color" to preset.accentColor,
                "User bubble color" to preset.userBubbleBg,
                "Danger color (delete buttons)" to AppSettings.DEFAULT.dangerColor,
            )
            COLOR_FIELDS.forEach { (label, getter, setter) ->
                val def = defaultsByLabel.getValue(label)
                SettingsTextField(label, getter(settings), placeholder = def, resetTo = def) { text ->
                    onApply(setter(settings, text))
                }
            }
        }
        CustomizationSection.Sizes -> {
            SIZE_FIELDS.forEach { (key, label, getter) ->
                val defText = numText("__def_$key", getter(defaults))
                SettingsTextField(label, numText(key, getter(settings)), placeholder = defText, note = rangeNote(key), numeric = true, resetTo = defText) {
                    onDraftNumeric(key, it)
                }
            }
        }
        CustomizationSection.Fonts -> {
            FONT_FIELDS.forEach { (key, label, getter) ->
                val defText = numText("__def_$key", getter(defaults))
                SettingsTextField(label, numText(key, getter(settings)), placeholder = defText, note = rangeNote(key), numeric = true, resetTo = defText) {
                    onDraftNumeric(key, it)
                }
            }
        }
        CustomizationSection.Display -> {
            BoolToggle("Show character icons", value = settings.showCharacterIcons) { onApply(settings.copy(showCharacterIcons = it)) }
            OptionRow(
                label = "Group chat selector",
                note = "How group members appear in the chat selector bar.",
                options = listOf("avatar" to "Avatar", "both" to "Both", "name" to "Name"),
                value = settings.showGroupCharNames,
                onChange = { onApply(settings.copy(showGroupCharNames = it)) },
            )
            BoolToggle(
                "Show thinking",
                note = "Shows the model's reasoning above replies. Turn off to display answers only.",
                value = settings.showThinking,
            ) { onApply(settings.copy(showThinking = it)) }
            BoolToggle(
                "Show RAG details",
                note = "Shows how long lorebook and memory retrieval took above replies, with the retrieved entries.",
                value = settings.showRag,
            ) { onApply(settings.copy(showRag = it)) }
            BoolToggle(
                "Show context usage ring",
                note = "Shows a small ring in the chat header that fills as the conversation approaches your history cutoff.",
                value = settings.showContextUsage,
            ) { onApply(settings.copy(showContextUsage = it)) }
            BoolToggle(
                "Show context percentage",
                note = "Also shows the filled percentage next to the ring.",
                value = settings.showContextPercent,
            ) { onApply(settings.copy(showContextPercent = it)) }
            BoolToggle(
                "Force italic (font fallback)",
                note = "Skews *italic* text geometrically for fonts without an italic face.",
                value = settings.forceItalic,
            ) { onApply(settings.copy(forceItalic = it)) }
            OptionRow(
                label = "Message editing",
                note = "Carousel opens a studio on tap with swipeable variants. Traditional edits in place: long-press a message for variant arrows, Edit, Fork, Fresh and Regen.",
                options = listOf("carousel" to "Carousel", "inline" to "Traditional"),
                value = settings.messageEditMode,
                onChange = { onApply(settings.copy(messageEditMode = it)) },
            )
            OptionRow(
                label = "Text boxes",
                note = "Stretching boxes grow with your text, which suits short entries. Scrolling boxes stop at a fixed height and scroll inside, so long texts never take over the screen.",
                options = listOf("stretch" to "Stretching", "scroll" to "Scrolling"),
                value = settings.textBoxMode,
                onChange = { onApply(settings.copy(textBoxMode = it)) },
            )
            val defAnim = numText("__def_carouselAnimMs", defaults.carouselAnimMs)
            SettingsTextField(
                label = "Carousel animation (ms)",
                value = numText("carouselAnimMs", settings.carouselAnimMs),
                placeholder = defAnim,
                note = "How long the message studio carousel takes to appear. ${rangeNote("carouselAnimMs")}.",
                numeric = true,
                resetTo = defAnim,
            ) { onDraftNumeric("carouselAnimMs", it) }
        }
    }
}
