package com.bucket.prompt

import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class PromptSectionKind(val storage: String, val label: String) {
    Template("template", "Text / placeholders"),
    CharacterBlock("charBlock", "Character block"),
    CharDescription("charDescription", "Character description"),
    CharPersonality("charPersonality", "Character personality"),
    Scenario("scenario", "Scenario"),
    Examples("examples", "Example messages"),
    Persona("persona", "Persona / user description"),
    WorldBefore("worldBefore", "World Info before character"),
    WorldAfter("worldAfter", "World Info after character"),
    QuickCharacter("quickCharacter", "Quick character block"),
    Lorebook("lorebook", "Lorebook (RAG)"),
    Memory("memory", "Long-term memory"),
    GroupInstruction("groupInstruction", "Group instruction"),
    ChatHistory("chatHistory", "Chat history"),
    ;

    companion object {
        fun from(value: String?): PromptSectionKind =
            entries.firstOrNull { it.storage == value } ?: Template
    }
}

data class PromptSection(
    val id: String,
    val kind: PromptSectionKind,
    val name: String,
    val role: String = "system",
    val content: String = "",
    val enabled: Boolean = true,
    val identifier: String = "",
) {
    val isTemplate: Boolean get() = kind == PromptSectionKind.Template
    val isMarker: Boolean get() = !isTemplate
}

data class PromptLayout(
    val name: String = "Default",
    val enabled: Boolean = false,
    val sections: List<PromptSection> = emptyList(),
)

object PromptLayouts {
    fun newId(): String = UUID.randomUUID().toString()

    fun default(prefix: String, suffix: String): PromptLayout = PromptLayout(
        name = "Default",
        enabled = false,
        sections = listOf(
            PromptSection("main", PromptSectionKind.Template, "Main Prompt", "system", prefix, true, "main"),
            PromptSection("suffix", PromptSectionKind.Template, "Suffix", "system", suffix, true, "suffix"),
            PromptSection("history", PromptSectionKind.ChatHistory, "Chat History", "system", "", true, "chatHistory"),
        ),
    )

    fun default(config: PromptConfig): PromptLayout = default(config.prefix, config.suffix)

    fun parse(el: JsonElement?): PromptLayout? {
        val o = el as? JsonObject ?: return null
        val sectionsRaw = o["sections"] as? JsonArray ?: return null
        val sections = sectionsRaw.mapNotNull { item ->
            val s = item as? JsonObject ?: return@mapNotNull null
            val id = s.str("id")?.takeIf { it.isNotBlank() } ?: newId()
            PromptSection(
                id = id,
                kind = PromptSectionKind.from(s.str("kind")),
                name = s.str("name").orEmpty().ifEmpty { "Section" },
                role = normalizeRole(s.str("role")),
                content = s.str("content").orEmpty(),
                enabled = (s["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true,
                identifier = s.str("identifier").orEmpty(),
            )
        }
        return PromptLayout(
            name = o.str("name").orEmpty().ifEmpty { "Custom" },
            enabled = (o["enabled"] as? JsonPrimitive)?.booleanOrNull ?: false,
            sections = sections,
        )
    }

    fun toJson(layout: PromptLayout): JsonObject = buildJsonObject {
        put("name", layout.name)
        put("enabled", layout.enabled)
        put("sections", buildJsonArray {
            layout.sections.forEach { s ->
                add(buildJsonObject {
                    put("id", s.id)
                    put("kind", s.kind.storage)
                    put("name", s.name)
                    put("role", normalizeRole(s.role))
                    put("content", s.content)
                    put("enabled", s.enabled)
                    put("identifier", s.identifier)
                })
            }
        })
    }

    fun addSection(layout: PromptLayout, kind: PromptSectionKind, afterId: String? = null): PromptLayout {
        val id = newId()
        val name = when (kind) {
            PromptSectionKind.Template -> "Custom Section"
            PromptSectionKind.CharacterBlock -> "Character Block"
            PromptSectionKind.CharDescription -> "Char Description"
            PromptSectionKind.CharPersonality -> "Char Personality"
            PromptSectionKind.Scenario -> "Scenario"
            PromptSectionKind.Examples -> "Chat Examples"
            PromptSectionKind.Persona -> "Persona Description"
            PromptSectionKind.WorldBefore -> "World Info (before)"
            PromptSectionKind.WorldAfter -> "World Info (after)"
            PromptSectionKind.QuickCharacter -> "Quick Character"
            PromptSectionKind.Lorebook -> "Lorebook"
            PromptSectionKind.Memory -> "Memory"
            PromptSectionKind.GroupInstruction -> "Group Instruction"
            PromptSectionKind.ChatHistory -> "Chat History"
        }
        val section = PromptSection(
            id = id,
            kind = kind,
            name = name,
            role = "system",
            content = when (kind) {
                PromptSectionKind.CharacterBlock -> "\$CHARBLOCK\$"
                PromptSectionKind.QuickCharacter -> "\$QUICKCHARBLOCK\$"
                PromptSectionKind.Lorebook -> "\$LOREBOOK\$"
                PromptSectionKind.Memory -> "\$MEMORY\$"
                PromptSectionKind.GroupInstruction -> "\$GROUPINSTRUCTION\$"
                else -> ""
            },
            enabled = true,
            identifier = "",
        )
        val list = layout.sections.toMutableList()
        val idx = if (afterId == null) list.size else list.indexOfFirst { it.id == afterId }.let { if (it < 0) list.size else it + 1 }
        list.add(idx.coerceIn(0, list.size), section)
        return layout.copy(sections = list)
    }

    fun normalizeRole(role: String?): String = when (role?.trim()?.lowercase()) {
        "user" -> "user"
        "assistant" -> "assistant"
        else -> "system"
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.content }
}
