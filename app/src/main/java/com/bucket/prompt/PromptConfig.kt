package com.bucket.prompt

import com.bucket.chat.Endpoint
import com.bucket.data.worldinfo.WorldInfoSettings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class Persona(val id: String, val name: String, val description: String)

data class ModelPreset(
    val id: String,
    val model: String,
    val prefix: String,
    val suffix: String,
    val temperature: String,
    val topP: String,
)

data class Placeholder(val group: String, val key: String, val description: String)

/** Kept as the ordered JSON object (`{...DEFAULT_PROMPT_CONFIG, ...stored}`) so unknown keys and odd types survive a save. */
class PromptConfig(val values: LinkedHashMap<String, JsonElement>) {
    /** JS `String(value)` for the fields the engine treats as text. null/undefined → "". */
    fun str(key: String): String = jsString(values[key])

    val prefix get() = str("prefix")
    val suffix get() = str("suffix")
    val userDescription get() = str("userDescription")
    val activePersonaId get() = (values["activePersonaId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val activeModelPresetId get() = (values["activeModelPresetId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val historyCutoffMode get() = str("historyCutoffMode")
    val historyCutoffAmount get() = str("historyCutoffAmount")
    val providerId get() = str("providerId")
    val apiUrl get() = str("apiUrl")
    val apiKey get() = str("apiKey")
    var apiType: String = "openai"
    val model get() = str("model")
    val temperature get() = str("temperature")
    val topP get() = str("topP")
    val extraBody get() = str("extraBody")
    val wordDisplacements get() = str("wordDisplacements")
    val ragModel get() = str("ragModel")
    val ragSource get() = str("ragSource")
    val ragLocalModel get() = str("ragLocalModel")
    val ragMaxEntriesToSend get() = str("ragMaxEntriesToSend")
    val ragMaxResults get() = str("ragMaxResults")
    val summarizationEnabled get() = (values["summarizationEnabled"] as? JsonPrimitive)?.booleanOrNull == true
    val summarizationTokenThreshold get() = str("summarizationTokenThreshold")
    val summarizationMaxSummaries get() = str("summarizationMaxSummaries")
    val summarizationModel get() = str("summarizationModel")
    val stripThinkingFromHistory get() = (values[STRIP_THINKING] as? JsonPrimitive)?.booleanOrNull == true
    val macroEngineEnabled get() = boolValue(MACRO_ENGINE, false)
    val authorNoteEnabled get() = boolValue(AUTHOR_NOTE_ENABLED, false)
    val authorNoteText get() = str(AUTHOR_NOTE_TEXT)
    val authorNoteDepth get() = intValue(AUTHOR_NOTE_DEPTH, 4).coerceAtLeast(0)
    val authorNoteRole get() = str(AUTHOR_NOTE_ROLE).trim().lowercase().let { if (it in setOf("system", "user", "assistant")) it else "system" }
    val postHistoryInstructions get() = str(POST_HISTORY_INSTRUCTIONS)
    val promptLayout: PromptLayout
        get() = PromptLayouts.parse(values[PROMPT_LAYOUT]) ?: PromptLayouts.default(this)
    val worldInfoEnabled get() = boolValue(WORLD_ENABLED, true)
    val worldInfoScanDepth get() = intValue(WORLD_SCAN_DEPTH, 2)
    val worldInfoBudgetTokens get() = intValue(WORLD_BUDGET_TOKENS, 4096)
    val worldInfoMaxRecursionSteps get() = intValue(WORLD_MAX_RECURSION, 0)
    val worldInfoCaseSensitive get() = boolValue(WORLD_CASE_SENSITIVE, false)
    val worldInfoMatchWholeWords get() = boolValue(WORLD_MATCH_WHOLE_WORDS, true)

    fun worldInfoSettings() = WorldInfoSettings(
        enabled = worldInfoEnabled,
        scanDepth = worldInfoScanDepth.coerceAtLeast(0),
        budgetTokens = worldInfoBudgetTokens.coerceAtLeast(0),
        maxRecursionSteps = worldInfoMaxRecursionSteps.coerceAtLeast(0),
        caseSensitive = worldInfoCaseSensitive,
        matchWholeWords = worldInfoMatchWholeWords,
    )

    fun withWorldInfoSettings(s: WorldInfoSettings): PromptConfig = withElements(
        WORLD_ENABLED to JsonPrimitive(s.enabled),
        WORLD_SCAN_DEPTH to JsonPrimitive(s.scanDepth.coerceAtLeast(0)),
        WORLD_BUDGET_TOKENS to JsonPrimitive(s.budgetTokens.coerceAtLeast(0)),
        WORLD_MAX_RECURSION to JsonPrimitive(s.maxRecursionSteps.coerceAtLeast(0)),
        WORLD_CASE_SENSITIVE to JsonPrimitive(s.caseSensitive),
        WORLD_MATCH_WHOLE_WORDS to JsonPrimitive(s.matchWholeWords),
    )

    fun withPromptLayout(layout: PromptLayout): PromptConfig =
        withElements(PROMPT_LAYOUT to PromptLayouts.toJson(layout))

    fun withAuthorNote(enabled: Boolean = authorNoteEnabled, text: String = authorNoteText, depth: Int = authorNoteDepth, role: String = authorNoteRole): PromptConfig =
        withElements(
            AUTHOR_NOTE_ENABLED to JsonPrimitive(enabled),
            AUTHOR_NOTE_TEXT to JsonPrimitive(text),
            AUTHOR_NOTE_DEPTH to JsonPrimitive(depth.coerceAtLeast(0)),
            AUTHOR_NOTE_ROLE to JsonPrimitive(PromptLayouts.normalizeRole(role)),
        )

    fun withPostHistory(instructions: String): PromptConfig =
        withElements(POST_HISTORY_INSTRUCTIONS to JsonPrimitive(instructions))

    private fun boolValue(key: String, default: Boolean): Boolean {
        val p = values[key] as? JsonPrimitive ?: return default
        p.booleanOrNull?.let { return it }
        return when (p.content.trim().lowercase()) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> default
        }
    }

    private fun intValue(key: String, default: Int): Int {
        val p = values[key] as? JsonPrimitive ?: return default
        val raw = p.content.trim()
        return raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt() ?: default
    }

    /** RN `config.quickCharacterPrompt ?? DEFAULT_QUICK_CHARACTER_PROMPT`. */
    val quickCharacterPrompt: String
        get() = values["quickCharacterPrompt"].let { if (it == null || it is JsonNull) DEFAULT_QUICK_CHARACTER_PROMPT else jsString(it) }

    val personas: List<Persona>
        get() = (values["personas"] as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            Persona(jsString(o["id"]), jsString(o["name"]), jsString(o["description"]))
        }

    val modelPresets: List<ModelPreset>
        get() = (values["modelPresets"] as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            ModelPreset(
                id = jsString(o["id"]),
                model = jsString(o["model"]),
                prefix = jsString(o["prefix"]),
                suffix = jsString(o["suffix"]),
                temperature = jsString(o["temperature"]),
                topP = jsString(o["topP"]),
            )
        }

    fun with(vararg pairs: Pair<String, String>): PromptConfig =
        PromptConfig(LinkedHashMap(values).apply { pairs.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }).also { it.apiType = apiType }

    fun withElements(vararg pairs: Pair<String, JsonElement>): PromptConfig =
        PromptConfig(LinkedHashMap(values).apply { pairs.forEach { (k, v) -> put(k, v) } }).also { it.apiType = apiType }

    fun withPersonas(list: List<Persona>, activeId: String? = activePersonaId, userDesc: String = userDescription): PromptConfig =
        withElements(
            "personas" to JsonArray(list.map { p ->
                buildJsonObject {
                    put("id", p.id)
                    put("name", p.name)
                    put("description", p.description)
                }
            }),
            "activePersonaId" to (activeId?.let(::JsonPrimitive) ?: JsonNull),
            "userDescription" to JsonPrimitive(userDesc),
        )

    fun withModelPresets(list: List<ModelPreset>, activeId: String? = activeModelPresetId): PromptConfig =
        withElements(
            "modelPresets" to JsonArray(list.map { p ->
                buildJsonObject {
                    put("id", p.id)
                    put("model", p.model)
                    put("prefix", p.prefix)
                    put("suffix", p.suffix)
                    put("temperature", p.temperature)
                    put("topP", p.topP)
                }
            }),
            "activeModelPresetId" to (activeId?.let(::JsonPrimitive) ?: JsonNull),
        )

    fun addPersona(persona: Persona) = withPersonas(personas + persona)

    fun updatePersona(idx: Int, name: String? = null, description: String? = null): PromptConfig {
        val list = personas.toMutableList()
        val cur = list.getOrNull(idx) ?: return this
        val updated = cur.copy(name = name ?: cur.name, description = description ?: cur.description)
        list[idx] = updated
        val desc = if (updated.id == activePersonaId) updated.description else userDescription
        return withPersonas(list, activePersonaId, desc)
    }

    fun deletePersona(idx: Int): PromptConfig {
        val list = personas
        val deleted = list.getOrNull(idx)
        val remaining = list.filterIndexed { i, _ -> i != idx }
        return if (deleted != null && activePersonaId == deleted.id) {
            withPersonas(remaining, activeId = null, userDesc = "")
        } else {
            withPersonas(remaining)
        }
    }

    fun activatePersona(idx: Int): PromptConfig {
        val p = personas.getOrNull(idx) ?: return this
        return withPersonas(personas, activeId = p.id, userDesc = p.description)
    }

    fun addModelPreset(preset: ModelPreset) = withModelPresets(modelPresets + preset)

    fun updateModelPreset(idx: Int, updated: ModelPreset): PromptConfig {
        val list = modelPresets.toMutableList()
        if (idx !in list.indices) return this
        list[idx] = updated
        val next = withModelPresets(list)
        return if (updated.id == activeModelPresetId) {
            next.with(
                "model" to updated.model,
                "prefix" to updated.prefix,
                "suffix" to updated.suffix,
                "temperature" to updated.temperature,
                "topP" to updated.topP,
            )
        } else {
            next
        }
    }

    fun deleteModelPreset(idx: Int): PromptConfig {
        val list = modelPresets
        val deleted = list.getOrNull(idx)
        val remaining = list.filterIndexed { i, _ -> i != idx }
        val nextActive = if (deleted != null && activeModelPresetId == deleted.id) null else activeModelPresetId
        return withModelPresets(remaining, nextActive)
    }

    fun applyModelPreset(idx: Int): PromptConfig {
        val p = modelPresets.getOrNull(idx) ?: return this
        return withElements(
            "model" to JsonPrimitive(p.model),
            "prefix" to JsonPrimitive(p.prefix),
            "suffix" to JsonPrimitive(p.suffix),
            "temperature" to JsonPrimitive(p.temperature),
            "topP" to JsonPrimitive(p.topP),
            "activeModelPresetId" to JsonPrimitive(p.id),
        )
    }

    fun applyModelField(nextModel: String): PromptConfig {
        val p = modelPresets.firstOrNull { it.model == nextModel }
            ?: return withElements("model" to JsonPrimitive(nextModel), "activeModelPresetId" to JsonNull)
        return withElements(
            "model" to JsonPrimitive(nextModel),
            "prefix" to JsonPrimitive(p.prefix),
            "suffix" to JsonPrimitive(p.suffix),
            "temperature" to JsonPrimitive(p.temperature),
            "topP" to JsonPrimitive(p.topP),
            "activeModelPresetId" to JsonPrimitive(p.id),
        )
    }

    fun detachModelPreset(vararg pairs: Pair<String, String>): PromptConfig =
        with(*pairs).withElements("activeModelPresetId" to JsonNull)

    fun toStoredJson(): String = JsonObject(values.filterKeys { it != "apiUrl" && it != "apiKey" }).toString()

    companion object {
        fun jsString(el: JsonElement?): String = when (el) {
            null, JsonNull -> ""
            is JsonPrimitive -> if (el.isString) el.content else el.booleanOrNull?.toString() ?: jsNumberToString(el.content)
            else -> el.toString()
        }

        private fun jsNumberToString(s: String): String {
            val d = s.toDoubleOrNull() ?: return s
            return if (d == Math.floor(d) && Math.abs(d) < 1e21) d.toLong().toString() else d.toString()
        }

        /** 2.x-only key, absent from DEFAULT_VALUES so the stored 1.x shape doesn't change until it's toggled. */
        const val STRIP_THINKING = "stripThinkingFromHistory"
        const val MACRO_ENGINE = "macroEngineEnabled"
        const val AUTHOR_NOTE_ENABLED = "authorNoteEnabled"
        const val AUTHOR_NOTE_TEXT = "authorNoteText"
        const val AUTHOR_NOTE_DEPTH = "authorNoteDepth"
        const val AUTHOR_NOTE_ROLE = "authorNoteRole"
        const val POST_HISTORY_INSTRUCTIONS = "postHistoryInstructions"
        const val PROMPT_LAYOUT = "promptLayout"
        const val WORLD_ENABLED = "worldInfoEnabled"
        const val WORLD_SCAN_DEPTH = "worldInfoScanDepth"
        const val WORLD_BUDGET_TOKENS = "worldInfoBudgetTokens"
        const val WORLD_MAX_RECURSION = "worldInfoMaxRecursionSteps"
        const val WORLD_CASE_SENSITIVE = "worldInfoCaseSensitive"
        const val WORLD_MATCH_WHOLE_WORDS = "worldInfoMatchWholeWords"

        fun defaults(): PromptConfig = PromptConfig(LinkedHashMap(DEFAULT_VALUES))

        val DEFAULT_PREFIX = "You are a roleplay companion.\n\$USRDESC\$\n\$GROUPINSTRUCTION\$\n\n\$CHARBLOCK\$\n\n\$LOREBOOK\$\n\$MEMORY\$"
        const val DEFAULT_SUFFIX = "Now write the next message as \$QUICKCHARNAME\$."
        val DEFAULT_QUICK_CHARACTER_PROMPT = """You are roleplaying as ${'$'}QUICKCHARNAME${'$'}.

Write this reply as ${'$'}QUICKCHARNAME${'$'} and nobody else:
- ${'$'}QUICKCHARNAME${'$'} is a quick character of ${'$'}CHARNAME${'$'}, the base character described below. The base character is context only, never write as them.
- Do not imitate, continue or switch to any other character's voice, no matter who spoke earlier in the conversation.
- Do not write dialogue, actions or thoughts for the user.
- Stay in ${'$'}QUICKCHARNAME${'$'}'s personality and voice from the first word to the last.

${'$'}USRDESC${'$'}

${'$'}QUICKCHARBLOCK${'$'}

${'$'}CHARBLOCK${'$'}"""

        val PLACEHOLDERS: List<Placeholder> = listOf(
            Placeholder("Base character", "\$CHARNAME\$", "Base character name"),
            Placeholder("Base character", "\$CHARDESC\$", "Base character description"),
            Placeholder("Base character", "\$CHARPERSONALITY\$", "Base character personality traits"),
            Placeholder("Base character", "\$CHARWRITINGSTYLE\$", "Base character writing style"),
            Placeholder("Base character", "\$CHARSCENARIO\$", "Base character scenario / setting"),
            Placeholder("Base character", "\$CHAREXAMPLES\$", "Base character example messages"),
            Placeholder("Base character", "\$CHARBLOCK\$", "Every base character field above as one block. In a group chat, every group member"),
            Placeholder("Quick character", "\$QUICKCHARNAME\$", "Quick character name. Same as \$CHARNAME\$ when no quick character is selected"),
            Placeholder("Quick character", "\$QUICKCHARDESC\$", "Quick character description. Same as \$CHARDESC\$ when no quick character is selected"),
            Placeholder("Quick character", "\$QUICKCHARPERSONALITY\$", "Quick character personality traits. Same as \$CHARPERSONALITY\$ when no quick character is selected"),
            Placeholder("Quick character", "\$QUICKCHARBLOCK\$", "Quick character name, description and personality as one block. Empty when no quick character is selected"),
            Placeholder("Conversation", "\$USRDESC\$", "Your active persona / user description. Empty when you have none"),
            Placeholder("Conversation", "\$LOREBOOK\$", "RAG-retrieved lorebook entries for this message. Empty when RAG is off or finds nothing"),
            Placeholder("Conversation", "\$MEMORY\$", "Long-term memories retrieved for this message. Empty when long-term memory is off or finds nothing"),
            Placeholder("Conversation", "\$GROUPINSTRUCTION\$", "Who is speaking in a group chat and who to write as. Empty outside group chats"),
            Placeholder("Old names, still supported", "\$PERSONALITY\$", "Same as \$CHARPERSONALITY\$"),
            Placeholder("Old names, still supported", "\$WRITINGSTYLE\$", "Same as \$CHARWRITINGSTYLE\$"),
            Placeholder("Old names, still supported", "\$SCENARIO\$", "Same as \$CHARSCENARIO\$"),
            Placeholder("Old names, still supported", "\$EXAMPLES\$", "Same as \$CHAREXAMPLES\$"),
        )

        val MACRO_PLACEHOLDERS: List<Placeholder> = MacroEngine.MACROS.map { Placeholder("Macros", it.key, it.description) }

        /** Same key order as 1.x. */
        val DEFAULT_VALUES: Map<String, JsonElement> = linkedMapOf(
            "prefix" to JsonPrimitive(DEFAULT_PREFIX),
            "suffix" to JsonPrimitive(DEFAULT_SUFFIX),
            "quickCharacterPrompt" to JsonPrimitive(DEFAULT_QUICK_CHARACTER_PROMPT),
            "userDescription" to JsonPrimitive(""),
            "personas" to JsonArray(emptyList()),
            "activePersonaId" to JsonNull,
            "modelPresets" to JsonArray(emptyList()),
            "activeModelPresetId" to JsonNull,
            "historyCutoffMode" to JsonPrimitive("messages"),
            "historyCutoffAmount" to JsonPrimitive("20"),
            "providerId" to JsonPrimitive(""),
            "apiUrl" to JsonPrimitive(""),
            "apiKey" to JsonPrimitive(""),
            "model" to JsonPrimitive("gpt-4o"),
            "temperature" to JsonPrimitive("1"),
            "topP" to JsonPrimitive(""),
            "ragModel" to JsonPrimitive(""),
            "ragEnabled" to JsonPrimitive(false),
            "ragSource" to JsonPrimitive("api"),
            "ragLocalModel" to JsonPrimitive(""),
            "ragMaxEntriesToSend" to JsonPrimitive("50"),
            "ragMaxResults" to JsonPrimitive("5"),
            "summarizationEnabled" to JsonPrimitive(false),
            "summarizationTokenThreshold" to JsonPrimitive("4000"),
            "summarizationMaxSummaries" to JsonPrimitive("3"),
            "summarizationModel" to JsonPrimitive(""),
            "wordDisplacements" to JsonPrimitive(""),
            "extraBody" to JsonPrimitive(""),
        )

        /** JS `Number(s)`; NaN → null. */
        fun jsNumber(s: String): Double? = Endpoint.jsNumber(s)
    }
}
