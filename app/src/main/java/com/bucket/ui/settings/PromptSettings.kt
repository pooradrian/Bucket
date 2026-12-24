package com.bucket.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.prompt.ModelPreset
import com.bucket.prompt.PromptConfig
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import java.util.UUID
import kotlinx.serialization.json.JsonPrimitive

internal enum class PromptSection { Presets, System, Placeholders, History, Displacement, AuthorNote, Sections }

@Composable
internal fun PromptSettings(
    section: PromptSection,
    config: PromptConfig,
    onChange: (PromptConfig) -> Unit,
) {
    val c = Bucket.colors
    when (section) {
        PromptSection.Presets -> ModelPresetsView(config, onChange)
        PromptSection.System -> {
            val activePreset = config.modelPresets.firstOrNull { it.id == config.activeModelPresetId }
            BoolToggle(
                label = "Full SillyTavern macro engine",
                note = "Expand {{char}}, {{user}}, {{date}}, {{random}}, {{roll}}, {{setvar}}/{{getvar}} and other {{...}} macros in the legacy prefix, suffix, quick character prompt and character fields. Off keeps the 1.x prompt byte-identical.",
                value = config.macroEngineEnabled,
            ) { onChange(config.withElements(PromptConfig.MACRO_ENGINE to JsonPrimitive(it))) }
            if (config.promptLayout.enabled) {
                MutedNote("Custom prompt sections are enabled. Prefix and Suffix below are ignored; edit sections in Prompt Sections.")
            }
            if (activePreset != null) {
                MutedNote("Controlled by the \"${activePreset.model}\" preset. Edit it in Model Presets to change these instructions.")
            } else {
                SettingsTextField(
                    label = "Prefix (start of system message)",
                    value = config.prefix,
                    placeholder = PromptConfig.DEFAULT_PREFIX,
                    note = "Nothing is added to this unless you ask for it. No character block, no persona, no lorebook unless the placeholders pull them in.",
                    multiline = true,
                    capitalization = KeyboardCapitalization.Sentences,
                    resetTo = PromptConfig.DEFAULT_PREFIX,
                ) { onChange(config.detachModelPreset("prefix" to it)) }

                SettingsTextField(
                    label = "Suffix (end of system message)",
                    value = config.suffix,
                    placeholder = PromptConfig.DEFAULT_SUFFIX,
                    note = "Always appended after the prefix. Placeholders work here too.",
                    multiline = true,
                    capitalization = KeyboardCapitalization.Sentences,
                    resetTo = PromptConfig.DEFAULT_SUFFIX,
                ) { onChange(config.detachModelPreset("suffix" to it)) }
            }

            SettingsTextField(
                label = "Quick Character System Prompt",
                value = config.quickCharacterPrompt,
                placeholder = PromptConfig.DEFAULT_QUICK_CHARACTER_PROMPT,
                note = "Used instead of the prefix when you send a message as a quick character. Nothing is added unless you ask for it: \$CHAR… placeholders describe the base character, \$QUICKCHAR… placeholders describe the quick character you picked, so the two are never glued together. With no quick character selected the \$QUICKCHAR… fields fall back to the character you are chatting with, and \$QUICKCHARBLOCK\$ is empty.",
                multiline = true,
                capitalization = KeyboardCapitalization.Sentences,
                resetTo = PromptConfig.DEFAULT_QUICK_CHARACTER_PROMPT,
            ) { onChange(config.with("quickCharacterPrompt" to it)) }
        }
        PromptSection.Placeholders -> {
            Text("Available Placeholders", color = c.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 10.dp))
            var lastGroup = ""
            for (p in PromptConfig.PLACEHOLDERS + PromptConfig.MACRO_PLACEHOLDERS) {
                if (p.group != lastGroup) {
                    lastGroup = p.group
                    SettingsSectionHeader(p.group)
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .clip(RoundedCornerShape(Bucket.dimens.inputRadius))
                        .background(c.bgSecondary)
                        .border(1.dp, c.borderPrimary, RoundedCornerShape(Bucket.dimens.inputRadius))
                        .padding(10.dp),
                ) {
                    Text(p.key, color = c.accent, fontSize = 13.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                    Text(p.description, color = c.textSecondary, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
        PromptSection.History -> {
            SettingsSectionHeader("History Cutoff")
            OptionRow(
                label = "Cutoff Mode",
                options = listOf("messages" to "Messages", "tokens" to "Tokens"),
                value = config.historyCutoffMode.ifEmpty { "messages" },
                onChange = { onChange(config.with("historyCutoffMode" to it)) },
            )
            SettingsTextField(
                label = if (config.historyCutoffMode == "tokens") "Max Estimated Tokens" else "Max Messages",
                value = config.historyCutoffAmount,
                placeholder = "20",
                numeric = true,
            ) { onChange(config.with("historyCutoffAmount" to it)) }

            OptionRow(
                label = "Strip thinking from history",
                note = "Leave <think> blocks out of earlier replies sent to the model.",
                options = listOf("on" to "On", "off" to "Off"),
                value = if (config.stripThinkingFromHistory) "on" else "off",
                onChange = { onChange(config.withElements(PromptConfig.STRIP_THINKING to JsonPrimitive(it == "on"))) },
            )

            SettingsSectionHeader("Chat Summarization")
            OptionRow(
                label = "Enable Summarization",
                options = listOf("on" to "On", "off" to "Off"),
                value = if (config.summarizationEnabled) "on" else "off",
                onChange = { onChange(config.withElements("summarizationEnabled" to JsonPrimitive(it == "on"))) },
            )
            if (config.summarizationEnabled) {
                SettingsTextField(
                    label = "Token Threshold",
                    value = config.summarizationTokenThreshold,
                    placeholder = "4000",
                    numeric = true,
                ) { onChange(config.with("summarizationTokenThreshold" to it)) }
                SettingsTextField(
                    label = "Max Summaries",
                    value = config.summarizationMaxSummaries,
                    placeholder = "3",
                    numeric = true,
                ) { onChange(config.with("summarizationMaxSummaries" to it)) }
                SettingsTextField(
                    label = "Summarization Model",
                    value = config.summarizationModel,
                    placeholder = "Uses main model",
                ) { onChange(config.with("summarizationModel" to it)) }
            }
        }
        PromptSection.Displacement -> {
            SettingsTextField(
                label = "Word Displacement",
                value = config.wordDisplacements,
                placeholder = "word1\nword2 =>\nword3 => word4\nword5 => word6 ~ word7\nword8 <=> word9",
                note = "Rewrites replies as they generate, one rule per line: a bare word is deleted · \"w =>\" becomes a space · \"w => new\" replaces · \"w => a ~ b\" picks randomly · \"a <=> b\" swaps. // starts a comment.",
                multiline = true,
            ) { onChange(config.with("wordDisplacements" to it)) }
        }
        PromptSection.AuthorNote -> {
            SettingsSectionHeader("Author's Note")
            BoolToggle(
                label = "Enable Author's Note",
                note = "Insert a note into the conversation at a chosen depth and role",
                value = config.authorNoteEnabled,
            ) { onChange(config.withAuthorNote(enabled = it)) }
            if (config.authorNoteEnabled) {
                SettingsTextField(
                    label = "Author's Note",
                    value = config.authorNoteText,
                    placeholder = "Keep the tone tense and keep the scene moving.",
                    note = "Supports \$PLACEHOLDERS\$ and {{...}} macros.",
                    multiline = true,
                    capitalization = KeyboardCapitalization.Sentences,
                ) { onChange(config.withAuthorNote(text = it)) }
                var depthText by remember { mutableStateOf(config.authorNoteDepth.toString()) }
                SettingsTextField(
                    label = "Depth",
                    value = depthText,
                    placeholder = "4",
                    note = "0 = after the latest message; 1 = before the latest message; N = before the Nth message from the end",
                    numeric = true,
                ) { raw ->
                    depthText = raw
                    raw.trim().toIntOrNull()?.let { onChange(config.withAuthorNote(depth = it.coerceAtLeast(0))) }
                }
                OptionRow(
                    label = "Role",
                    options = listOf("system" to "System", "user" to "User", "assistant" to "Assistant"),
                    value = config.authorNoteRole,
                    onChange = { onChange(config.withAuthorNote(role = it)) },
                )
            }
            SettingsSectionHeader("Post-History Instructions")
            SettingsTextField(
                label = "Post-History Instructions",
                value = config.postHistoryInstructions,
                placeholder = "Stay in character. Write only the next reply.",
                note = "Sent as a system message after the chat history and the current user turn. Supports \$PLACEHOLDERS\$ and {{...}} macros. In custom prompt sections, sections placed after Chat History are also sent post-history.",
                multiline = true,
                capitalization = KeyboardCapitalization.Sentences,
            ) { onChange(config.withPostHistory(it)) }
        }
        PromptSection.Sections -> Unit
    }
}

@Composable
private fun ModelPresetsView(config: PromptConfig, onChange: (PromptConfig) -> Unit) {
    val c = Bucket.colors
    var editingIdx by remember { mutableStateOf<Int?>(null) }
    var confirmDelete by remember { mutableStateOf<Int?>(null) }
    val presets = config.modelPresets
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)

    MutedNote("Each preset stores system instructions and sampling settings for one exact model name. Matching presets apply automatically when you change the model; tap one to switch manually.")

    presets.forEachIndexed { idx, preset ->
        val isActive = config.activeModelPresetId == preset.id
        val isEditing = editingIdx == idx
        Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(if (isActive) c.accent else Color.Transparent)
                    .border(1.dp, if (isActive) c.accent else c.borderPrimary, shape)
                    .pressable { editingIdx = if (isEditing) null else idx; confirmDelete = null }
                    .padding(14.dp),
            ) {
                Text(
                    (preset.model.ifEmpty { "(unnamed model)" }) + if (isActive) " · active" else "",
                    color = if (isActive) c.bgPrimary else c.accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!isEditing) {
                    Text(
                        preset.prefix.ifEmpty { "(no instructions)" },
                        color = if (isActive) c.bgSecondary else c.textMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (isEditing) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(Bucket.dimens.cardRadius))
                        .border(1.dp, c.accent, RoundedCornerShape(Bucket.dimens.cardRadius))
                        .padding(12.dp),
                ) {
                    SettingsTextField("Model (exact name)", preset.model, "e.g. gpt-4o") {
                        onChange(config.updateModelPreset(idx, preset.copy(model = it)))
                    }
                    SettingsTextField("Prefix", preset.prefix, "System instructions for this model", multiline = true, capitalization = KeyboardCapitalization.Sentences) {
                        onChange(config.updateModelPreset(idx, preset.copy(prefix = it)))
                    }
                    SettingsTextField("Suffix", preset.suffix, "End of system message", multiline = true, capitalization = KeyboardCapitalization.Sentences) {
                        onChange(config.updateModelPreset(idx, preset.copy(suffix = it)))
                    }
                    SettingsTextField("Temperature", preset.temperature, "1", numeric = true) {
                        onChange(config.updateModelPreset(idx, preset.copy(temperature = it)))
                    }
                    SettingsTextField("Top P", preset.topP, "1", numeric = true) {
                        onChange(config.updateModelPreset(idx, preset.copy(topP = it)))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        if (confirmDelete == idx) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SettingsButton("Confirm", danger = true) {
                                    confirmDelete = null
                                    editingIdx = null
                                    onChange(config.deleteModelPreset(idx))
                                }
                                SettingsButton("Cancel") { confirmDelete = null }
                            }
                        } else {
                            SettingsButton("Delete", danger = true) { confirmDelete = idx }
                        }
                        SettingsButton(if (isActive) "Active" else "Use this preset", filled = !isActive) {
                            onChange(config.applyModelPreset(idx))
                            editingIdx = null
                        }
                    }
                }
            }
        }
    }

    SettingsButton("+ Add Preset", modifier = Modifier.fillMaxWidth()) {
        val next = ModelPreset(
            id = UUID.randomUUID().toString(),
            model = config.model,
            prefix = config.prefix,
            suffix = config.suffix,
            temperature = config.temperature,
            topP = config.topP,
        )
        onChange(config.addModelPreset(next))
        editingIdx = presets.size
    }
}
