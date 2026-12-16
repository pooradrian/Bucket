package com.bucket.data.prompt

import com.bucket.prompt.PromptConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

interface PromptKv {
    suspend fun get(key: String): String?
    suspend fun set(key: String, value: String)
}

class PromptConfigStore(private val kv: PromptKv, private val providerKey: suspend (String) -> String?) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun load(): PromptConfig {
        try {
            val stored = kv.get(KEY)
            if (!stored.isNullOrEmpty()) {
                val parsed = json.parseToJsonElement(stored)
                val config = PromptConfig.defaults()
                if (parsed is JsonObject) config.values.putAll(parsed)
                // modelPresets.map(p => ({...p, topP: p.topP ?? ''}))
                val presets = config.values["modelPresets"]
                config.values["modelPresets"] = JsonArray(
                    ((presets as? JsonArray) ?: JsonArray(emptyList())).map { p ->
                        val o = p as? JsonObject ?: return@map p
                        val topP = o["topP"]
                        if (topP == null || topP is JsonNull) JsonObject(LinkedHashMap(o).apply { put("topP", JsonPrimitive("")) }) else o
                    },
                )
                val migrated = migrate(config)
                val withProvider = resolveProvider(config)
                if (migrated) save(withProvider)
                return withProvider
            }
        } catch (_: Exception) {
        }
        val defaults = PromptConfig.defaults()
        val activeId = kv.get(ACTIVE_PROVIDER_KEY)
        if (!activeId.isNullOrEmpty()) {
            defaults.values["providerId"] = JsonPrimitive(activeId)
            return resolveProvider(defaults)
        }
        return defaults
    }

    suspend fun save(config: PromptConfig) = kv.set(KEY, config.toStoredJson())

    suspend fun update(patch: Map<String, String>) {
        val c = load()
        patch.forEach { (k, v) -> c.values[k] = JsonPrimitive(v) }
        save(c)
    }

    suspend fun setFlag(key: String, value: Boolean) {
        val c = load()
        c.values[key] = JsonPrimitive(value)
        save(c)
    }

    private suspend fun resolveProvider(config: PromptConfig): PromptConfig {
        val providers = runCatching { json.parseToJsonElement(kv.get(PROVIDERS_KEY) ?: "[]") as? JsonArray }.getOrNull().orEmpty()
        fun find(id: String): JsonObject? =
            if (id.isEmpty()) null else providers.firstOrNull { (it as? JsonObject)?.get("id")?.let(PromptConfig::jsString) == id } as? JsonObject
        val activeId = kv.get(ACTIVE_PROVIDER_KEY).orEmpty()
        val provider = find(config.providerId) ?: find(activeId) ?: return config.also {
            it.values["apiUrl"] = JsonPrimitive("")
            it.values["apiKey"] = JsonPrimitive("")
            it.apiType = "openai"
        }
        val resolvedId = PromptConfig.jsString(provider["id"])
        val key = providerKey(resolvedId)
        config.values["providerId"] = JsonPrimitive(resolvedId)
        config.values["apiUrl"] = provider["url"] ?: JsonNull
        config.values["apiKey"] = JsonPrimitive(key.orEmpty())
        config.apiType = PromptConfig.jsString(provider["apiType"]).ifEmpty { "openai" }
        return config
    }

    private suspend fun migrate(config: PromptConfig): Boolean {
        val v = config.values
        fun s(k: String): String? = (v[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        var changed = false
        if (s("prefix") == LEGACY_DEFAULT_PREFIX) { v["prefix"] = JsonPrimitive(PromptConfig.DEFAULT_PREFIX); changed = true }
        if (s("suffix") == LEGACY_SUFFIX) { v["suffix"] = JsonPrimitive(PromptConfig.DEFAULT_SUFFIX); changed = true }
        if (s("quickCharacterPrompt") == PREVIOUS_QUICK_CHARACTER_PROMPT) {
            v["quickCharacterPrompt"] = JsonPrimitive(PromptConfig.DEFAULT_QUICK_CHARACTER_PROMPT); changed = true
        }
        if (s("prefix") == LEGACY_PREFIX) { v["prefix"] = JsonPrimitive(PromptConfig.DEFAULT_PREFIX); changed = true }
        val qc = s("quickCharacterPrompt")
        var repaired = false
        if (qc != null && CORRUPTED.any { qc.contains(it) }) {
            v["quickCharacterPrompt"] = JsonPrimitive(
                qc.split("- \$QUICKCHARNAME\$ is a persona of \$QUICKCHARNAME\$,")
                    .joinToString("- \$QUICKCHARNAME\$ is a quick character of \$CHARNAME\$,")
                    .split("- \$QUICKCHARNAME\$ is a quick character of \$QUICKCHARNAME\$,")
                    .joinToString("- \$QUICKCHARNAME\$ is a quick character of \$CHARNAME\$,"),
            )
            changed = true
            repaired = true
        }
        if (!kv.get(MIGRATED_KEY).isNullOrEmpty()) return changed
        kv.set(MIGRATED_KEY, "1")
        if (qc != null && !repaired) {
            val migrated = when {
                qc == LEGACY_QUICK_CHARACTER_PROMPT -> PromptConfig.DEFAULT_QUICK_CHARACTER_PROMPT
                qc.contains("\$QUICKCHAR") -> qc
                else -> qc.replace("\$CHARNAME\$", "\$QUICKCHARNAME\$").replace("\$PERSONALITY\$", "\$QUICKCHARPERSONALITY\$")
            }
            if (migrated != qc) { v["quickCharacterPrompt"] = JsonPrimitive(migrated); changed = true }
        }
        return changed
    }

    companion object {
        const val KEY = "promptConfig"
        const val MIGRATED_KEY = "promptConfigMigrated"
        const val ACTIVE_PROVIDER_KEY = "activeProvider"
        const val PROVIDERS_KEY = "providers"

        private const val LEGACY_PREFIX = "You are a roleplay companion."
        private const val LEGACY_SUFFIX = "Now write the next message as the assistant."
        private val LEGACY_DEFAULT_PREFIX = "You are a roleplay companion.\n\$USRDESC\$\n\$GROUPINSTRUCTION\$\n\n\$CHARBLOCK\$\n\n\$LOREBOOK\$"
        private val CORRUPTED = listOf(
            "- \$QUICKCHARNAME\$ is a persona of \$QUICKCHARNAME\$",
            "- \$QUICKCHARNAME\$ is a quick character of \$QUICKCHARNAME\$",
        )
        private val PREVIOUS_QUICK_CHARACTER_PROMPT = """You are roleplaying as ${'$'}QUICKCHARNAME${'$'}.

Write this reply as ${'$'}QUICKCHARNAME${'$'} and nobody else:
- ${'$'}QUICKCHARNAME${'$'} is a persona of ${'$'}CHARNAME${'$'}, the base character described below. The base character is context only, never write as them.
- Do not imitate, continue or switch to any other character's voice, no matter who spoke earlier in the conversation.
- Do not write dialogue, actions or thoughts for the user.
- Stay in ${'$'}QUICKCHARNAME${'$'}'s personality and voice from the first word to the last.

${'$'}USRDESC${'$'}

${'$'}QUICKCHARBLOCK${'$'}

${'$'}CHARBLOCK${'$'}"""
        private val LEGACY_QUICK_CHARACTER_PROMPT = """You are roleplaying as ${'$'}CHARNAME${'$'}.

Write this reply as ${'$'}CHARNAME${'$'} and nobody else:
- ${'$'}CHARNAME${'$'} is a persona of the base character described below. The base character is context only, never write as them.
- Do not imitate, continue or switch to any other character's voice, no matter who spoke earlier in the conversation.
- Do not write dialogue, actions or thoughts for the user.
- Stay in ${'$'}CHARNAME${'$'}'s personality and voice from the first word to the last."""

    }
}
