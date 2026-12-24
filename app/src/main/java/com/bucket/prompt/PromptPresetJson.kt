package com.bucket.prompt

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object PromptPresetJson {
    private val json = Json { ignoreUnknownKeys = true }
    private val pretty = Json { prettyPrint = true }

    private val ID_KIND = mapOf(
        "worldInfoBefore" to PromptSectionKind.WorldBefore,
        "worldInfoAfter" to PromptSectionKind.WorldAfter,
        "charDescription" to PromptSectionKind.CharDescription,
        "charPersonality" to PromptSectionKind.CharPersonality,
        "scenario" to PromptSectionKind.Scenario,
        "dialogueExamples" to PromptSectionKind.Examples,
        "personaDescription" to PromptSectionKind.Persona,
        "chatHistory" to PromptSectionKind.ChatHistory,
    )

    private val KIND_ID = mapOf(
        PromptSectionKind.WorldBefore to "worldInfoBefore",
        PromptSectionKind.WorldAfter to "worldInfoAfter",
        PromptSectionKind.CharDescription to "charDescription",
        PromptSectionKind.CharPersonality to "charPersonality",
        PromptSectionKind.Scenario to "scenario",
        PromptSectionKind.Examples to "dialogueExamples",
        PromptSectionKind.Persona to "personaDescription",
        PromptSectionKind.ChatHistory to "chatHistory",
    )

    private data class StPrompt(
        val identifier: String,
        val name: String,
        val role: String,
        val content: String,
        val marker: Boolean,
        val enabled: Boolean,
    )

    fun parse(text: String, fileName: String = ""): PromptLayout {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: throw IllegalArgumentException("Not a valid SillyTavern prompt preset JSON file")
        val name = root.str("name")?.trim().orEmpty().ifEmpty { nameFromFile(fileName) }
        val prompts = parsePrompts(root["prompts"])
        if (prompts.isEmpty()) throw IllegalArgumentException("No prompt sections found in this preset")
        val order = parseOrder(root["prompt_order"])
        val sections = mutableListOf<PromptSection>()
        val usedIds = HashSet<String>()
        fun add(def: StPrompt, enabled: Boolean) {
            val id = promptId(def.identifier, usedIds)
            val markerKind = ID_KIND[def.identifier]
            if (markerKind != null) {
                sections += PromptSection(
                    id = id,
                    kind = markerKind,
                    name = def.name.ifEmpty { markerKind.label },
                    role = PromptLayouts.normalizeRole(def.role),
                    content = "",
                    enabled = enabled,
                    identifier = def.identifier,
                )
                return
            }
            if (def.marker && def.content.isBlank()) return
            if (def.content.isBlank() && def.identifier != "main") return
            val content = def.content
            sections += PromptSection(
                id = id,
                kind = PromptSectionKind.Template,
                name = def.name.ifEmpty { def.identifier.ifEmpty { "Prompt" } },
                role = PromptLayouts.normalizeRole(def.role),
                content = content,
                enabled = enabled,
                identifier = def.identifier.ifEmpty { id },
            )
        }
        if (order.isNotEmpty()) {
            val seen = HashSet<String>()
            for ((identifier, enabled) in order) {
                if (!seen.add(identifier)) continue
                val def = prompts[identifier] ?: continue
                add(def, enabled && def.enabled)
            }
            for (def in prompts.values) {
                if (def.identifier in seen) continue
                if (def.enabled) add(def, def.enabled)
            }
        } else {
            for (def in prompts.values) add(def, def.enabled)
        }
        if (sections.isEmpty()) throw IllegalArgumentException("No usable prompt sections found in this preset")
        return PromptLayout(name = name, enabled = true, sections = sections)
    }

    fun serialize(layout: PromptLayout, config: PromptConfig? = null): String {
        val prompts = buildJsonArray {
            layout.sections.forEach { section ->
                add(buildJsonObject {
                    val identifier = identifierFor(section)
                    put("identifier", identifier)
                    put("name", section.name)
                    put("role", PromptLayouts.normalizeRole(section.role))
                    put("content", if (section.kind == PromptSectionKind.Template) section.content else "")
                    put("marker", section.isMarker)
                    put("system_prompt", false)
                    put("enabled", section.enabled)
                })
            }
        }
        val order = buildJsonArray {
            layout.sections.forEach { section ->
                add(buildJsonObject {
                    put("identifier", identifierFor(section))
                    put("enabled", section.enabled)
                })
            }
        }
        val root = buildJsonObject {
            put("name", layout.name.ifEmpty { "Bucket Preset" })
            if (config != null) {
                config.temperature.trim().toDoubleOrNull()?.let { put("temperature", it) }
                config.topP.trim().toDoubleOrNull()?.let { put("top_p", it) }
            }
            put("prompts", prompts)
            put("prompt_order", buildJsonArray {
                add(buildJsonObject {
                    put("character_id", 100001)
                    put("order", order)
                })
            })
        }
        return pretty.encodeToString(JsonObject.serializer(), root)
    }

    private fun identifierFor(section: PromptSection): String {
        if (section.identifier.isNotBlank()) return section.identifier
        KIND_ID[section.kind]?.let { return it }
        if (section.kind == PromptSectionKind.Template && section.id.isNotBlank()) return "bucket_${sanitize(section.id)}"
        return "bucket_${sanitize(section.id)}"
    }

    private fun sanitize(value: String): String = value.replace(Regex("[^A-Za-z0-9_]+"), "_").trim('_').ifEmpty { "section" }

    private fun promptId(identifier: String, used: MutableSet<String>): String {
        val base = "st:$identifier"
        var candidate = base
        var i = 2
        while (!used.add(candidate)) candidate = "$base#${i++}"
        return candidate
    }

    private fun parsePrompts(el: JsonElement?): Map<String, StPrompt> {
        val out = LinkedHashMap<String, StPrompt>()
        fun add(value: JsonElement, keyIdentifier: String? = null) {
            val o = value as? JsonObject ?: return
            val identifier = o.str("identifier") ?: keyIdentifier ?: return
            if (identifier.isBlank()) return
            out[identifier] = StPrompt(
                identifier = identifier,
                name = o.str("name").orEmpty(),
                role = o.str("role") ?: "system",
                content = o.str("content").orEmpty(),
                marker = (o["marker"] as? JsonPrimitive)?.booleanOrNull == true,
                enabled = (o["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true,
            )
        }
        when (el) {
            is JsonArray -> el.forEach { add(it) }
            is JsonObject -> el.forEach { (k, v) -> add(v, k) }
            else -> Unit
        }
        return out
    }

    private fun parseOrder(el: JsonElement?): List<Pair<String, Boolean>> {
        val arr = el as? JsonArray ?: return emptyList()
        fun readList(list: JsonArray): List<Pair<String, Boolean>> {
            val out = mutableListOf<Pair<String, Boolean>>()
            for (item in list) {
                when (item) {
                    is JsonObject -> {
                        val id = item.str("identifier") ?: continue
                        val enabled = (item["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true
                        out += id to enabled
                    }
                    is JsonPrimitive -> {
                        if (item.isString && item.content.isNotBlank()) out += item.content to true
                    }
                    else -> Unit
                }
            }
            return out
        }
        if (arr.any { (it as? JsonObject)?.containsKey("identifier") == true }) {
            val direct = readList(arr)
            if (direct.isNotEmpty()) return direct
        }
        for (entry in arr) {
            val o = entry as? JsonObject ?: continue
            val orderEl = o["order"] as? JsonArray ?: continue
            val out = readList(orderEl)
            if (out.isNotEmpty()) return out
        }
        return emptyList()
    }

    private fun nameFromFile(fileName: String): String {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\')
        return Regex("(?i)\\.json$").replace(base, "").trim().ifEmpty { "Imported Preset" }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { if (it.isString) it.content else it.content }
}
