package com.bucket.ui.settings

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.prompt.Persona
import com.bucket.prompt.PromptConfig
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import java.util.UUID

@Composable
internal fun PersonasSettings(
    config: PromptConfig,
    loaded: Boolean,
    onChange: (PromptConfig) -> Unit,
) {
    val c = Bucket.colors
    var editingIdx by remember { mutableStateOf<Int?>(null) }
    var confirmDelete by remember { mutableStateOf<Int?>(null) }
    val shape = RoundedCornerShape(Bucket.dimens.inputRadius)

    MutedNote("Create persona profiles to quickly switch your user description.")

    config.personas.forEachIndexed { idx, persona ->
        val isActive = config.activePersonaId == persona.id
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
                    persona.name,
                    color = if (isActive) c.bgPrimary else c.accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!isEditing) {
                    Text(
                        persona.description.ifEmpty { "(no description)" },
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
                    SettingsTextField("Name", persona.name, "Persona name", capitalization = KeyboardCapitalization.Sentences) {
                        onChange(config.updatePersona(idx, name = it))
                    }
                    SettingsTextField("Description", persona.description, "Describe yourself for the AI", multiline = true, capitalization = KeyboardCapitalization.Sentences) {
                        onChange(config.updatePersona(idx, description = it))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        if (confirmDelete == idx) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SettingsButton("Confirm", danger = true) {
                                    confirmDelete = null
                                    editingIdx = null
                                    onChange(config.deletePersona(idx))
                                }
                                SettingsButton("Cancel") { confirmDelete = null }
                            }
                        } else {
                            SettingsButton("Delete", danger = true) { confirmDelete = idx }
                        }
                        SettingsButton(if (isActive) "Active" else "Use this persona", filled = !isActive) {
                            onChange(config.activatePersona(idx))
                            editingIdx = null
                        }
                    }
                }
            }
        }
    }

    SettingsButton(
        label = if (loaded) "+ Add Persona" else "Loading personas...",
        enabled = loaded,
        modifier = Modifier.fillMaxWidth(),
    ) {
        val next = Persona(UUID.randomUUID().toString(), "New Persona", "")
        onChange(config.addPersona(next))
        editingIdx = config.personas.size
    }
}
