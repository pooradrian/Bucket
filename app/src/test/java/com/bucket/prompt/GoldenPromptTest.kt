package com.bucket.prompt

import com.bucket.chat.ChatTurn
import com.bucket.data.prompt.PromptConfigStore
import com.bucket.data.prompt.PromptKv
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays fixtures generated from the RN app's own PromptHandler/displacement code
 * (tools/golden/run.sh) and requires identical output.
 */
class GoldenPromptTest {
    private val cases: List<JsonObject> by lazy {
        val text = javaClass.classLoader!!.getResource("golden/prompt.json")!!.readText()
        Json.parseToJsonElement(text).jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
    }

    private fun JsonElement?.s(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun config(o: JsonObject): PromptConfig {
        val c = PromptConfig.defaults()
        o.forEach { (k, v) -> c.values[k] = v }
        return c
    }

    private fun character(o: JsonObject): PromptCharacter {
        val style = (o["customFields"] as? JsonArray).orEmpty()
            .map { it.jsonObject }.firstOrNull { it["id"].s() == "writingStyle" }?.get("value").s().orEmpty()
        return PromptCharacter(
            id = o["id"].s()!!,
            name = o["name"].s()!!,
            description = o["description"].s().orEmpty(),
            personality = o["personality"].s().orEmpty(),
            scenario = o["scenario"].s().orEmpty(),
            exampleMessages = o["exampleMessages"].s().orEmpty(),
            writingStyle = style,
            personaId = o["personaId"].s(),
        )
    }

    private fun qc(e: JsonElement?): QuickChar? = (e as? JsonObject)?.let {
        QuickChar(it["id"].s()!!, it["name"].s()!!, it["description"].s().orEmpty(), it["personality"].s().orEmpty())
    }

    private fun qcs(e: JsonElement?): List<QuickChar> = (e as? JsonArray).orEmpty().mapNotNull(::qc)

    private fun history(e: JsonElement?): List<PromptMessage> = e!!.jsonArray.map {
        val o = it.jsonObject
        PromptMessage(o["id"].s()!!, o["role"].s()!!, o["content"].s()!!, o["characterId"].s(), o["speakerName"].s())
    }

    private fun turns(e: JsonElement?): List<ChatTurn> = e!!.jsonArray.map {
        ChatTurn(it.jsonObject["role"].s()!!, it.jsonObject["content"].s()!!)
    }

    private fun runCase(c: JsonObject): Pair<Any?, Any?> {
        val kind = c["kind"].s()
        val cfg by lazy { config(c["config"]!!.jsonObject) }
        return when (kind) {
            "prompt" -> turns(c["expected"]) to PromptEngine.buildPrompt(
                character(c["character"]!!.jsonObject), c["userMessage"].s()!!, history(c["history"]), cfg,
                c["lorebook"].s(), qc(c["qc"]), qcs(c["quickCharacters"]), c["memory"].s(),
            )
            "continue" -> turns(c["expected"]) to PromptEngine.buildContinuePrompt(
                character(c["character"]!!.jsonObject), history(c["history"]), cfg,
                c["lorebook"].s(), qc(c["qc"]), qcs(c["quickCharacters"]), c["memory"].s(),
            )
            "group" -> turns(c["expected"]) to PromptEngine.buildGroupPrompt(
                c["characters"]!!.jsonArray.map { character(it.jsonObject) }, character(c["selected"]!!.jsonObject),
                c["userMessage"].s()!!, history(c["history"]), cfg, c["lorebook"].s(), c["memory"].s(),
            )
            "groupContinue" -> turns(c["expected"]) to PromptEngine.buildGroupContinuePrompt(
                c["characters"]!!.jsonArray.map { character(it.jsonObject) }, character(c["selected"]!!.jsonObject),
                history(c["history"]), cfg, c["memory"].s(),
            )
            "qc" -> turns(c["expected"]) to PromptEngine.buildQuickCharacterPrompt(
                qc(c["qc"])!!, character(c["character"]!!.jsonObject), c["userMessage"].s()!!, history(c["history"]), cfg,
                c["continueMode"]!!.jsonPrimitive.booleanOrNull!!, qcs(c["quickCharacters"]),
            )
            "withoutLatest" -> c["expectedIds"]!!.jsonArray.map { it.s() } to
                PromptEngine.historyWithoutLatestUserTurn(history(c["history"]), c["userMessage"].s()!!).map { it.id }
            "strip" -> c["expected"].s() to PromptEngine.stripSpeakerNamePrefixes(
                c["content"].s()!!, c["names"]!!.jsonArray.map { it.s() },
            )
            "tokens" -> c["expected"]!!.jsonPrimitive.content.toInt() to PromptEngine.estimateTokens(c["text"].s()!!)
            "usage" -> c["expected"]!!.jsonPrimitive.doubleOrNull to PromptEngine.historyUsageRatio(
                history(c["history"]), c["mode"].s()!!, c["amount"]!!.jsonPrimitive.doubleOrNull!!,
            )
            "displace" -> {
                val rules = Displacement.parse(c["raw"].s()!!)
                assertEquals("rules ${c["name"]}", c["rules"], rulesJson(rules))
                c["expected"].s() to Displacement.apply(c["text"].s()!!, rules, c["seed"]!!.jsonPrimitive.content.toLong())
            }
            "loadConfig" -> runBlocking {
                val kv = c["store"]!!.jsonObject.mapValues { it.value.s() }.toMutableMap()
                val writes = mutableListOf<Pair<String, String>>()
                val store = PromptConfigStore(
                    object : PromptKv {
                        override suspend fun get(key: String) = kv[key]
                        override suspend fun set(key: String, value: String) {
                            writes += key to value
                            kv[key] = value
                        }
                    },
                    providerKey = { "sk-secret" },
                )
                val loaded = store.load()
                val expectedWrites = c["writes"]!!.jsonArray.map { w ->
                    val k = w.jsonArray[0].s()!!
                    val v = w.jsonArray[1].s()!!
                    k to if (k == "promptConfig") Json.parseToJsonElement(v) else JsonPrimitive(v)
                }
                val actualWrites = writes.map { (k, v) -> k to if (k == "promptConfig") Json.parseToJsonElement(v) else JsonPrimitive(v) }
                assertEquals("writes ${c["name"]}", expectedWrites, actualWrites)
                c["expected"] to JsonObject(loaded.values)
            }
            else -> error("unknown kind $kind")
        }
    }

    private fun rulesJson(rules: List<DisplacementRule>): JsonArray = JsonArray(
        rules.map {
            when (it) {
                is DisplacementRule.Remove -> JsonObject(mapOf("kind" to JsonPrimitive("remove"), "word" to JsonPrimitive(it.word)))
                is DisplacementRule.Replace -> JsonObject(
                    mapOf(
                        "kind" to JsonPrimitive("replace"),
                        "word" to JsonPrimitive(it.word),
                        "replacements" to JsonArray(it.replacements.map(::JsonPrimitive)),
                    ),
                )
                is DisplacementRule.Swap -> JsonObject(
                    mapOf("kind" to JsonPrimitive("swap"), "a" to JsonPrimitive(it.a), "b" to JsonPrimitive(it.b)),
                )
            }
        },
    )

    @Test fun allGoldenCasesMatchRn() {
        assertTrue("fixture loaded", cases.size > 400)
        val failures = mutableListOf<String>()
        for (c in cases) {
            val name = c["name"].s()
            try {
                val (expected, actual) = runCase(c)
                if (expected != actual) failures += "$name\n  expected: ${expected.toString().take(600)}\n  actual:   ${actual.toString().take(600)}"
            } catch (e: Throwable) {
                failures += "$name: ${e.message?.take(1200)}"
            }
        }
        assertTrue("${failures.size}/${cases.size} golden cases differ:\n" + failures.take(15).joinToString("\n"), failures.isEmpty())
    }
}
