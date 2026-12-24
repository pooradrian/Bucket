package com.bucket.data.transfer

import com.bucket.data.worldinfo.WorldBook
import com.bucket.data.worldinfo.WorldInfoJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class ImportedCharacter(
    val id: String = newId(),
    val name: String = "",
    val description: String = "",
    val personality: String = "",
    val scenario: String = "",
    val initialMessage: String = "",
    val exampleMessages: String = "",
    val customFields: List<JsonElement> = emptyList(),
    val lorebookIds: List<String> = emptyList(),
    val worldBookIds: List<String> = emptyList(),
    val characterBook: WorldBook? = null,
    val personaId: String = "",
    val icon: String = "",
) {
    fun writingStyle(): String = customFields.firstNotNullOfOrNull { el ->
        val o = el as? JsonObject ?: return@firstNotNullOfOrNull null
        if (o.str("id") == "writingStyle") jsonString(o["value"]) else null
    }.orEmpty()
}

object CharacterCardSchema {
    /** V1 cards have no extensions: custom fields and lorebook ids are dropped (1.x parity). */
    fun parseV1(json: JsonObject, id: String? = null) = ImportedCharacter(
        id = id ?: newId(),
        name = json.str("name").orEmpty(),
        description = json.str("description").orEmpty(),
        personality = json.str("personality").orEmpty(),
        scenario = json.str("scenario").orEmpty(),
        initialMessage = json.str("first_mes").orEmpty(),
        exampleMessages = json.str("mes_example").orEmpty(),
    )

    /** `data` when present; `extensions.lorebookIds` wins over the legacy `lorebookId`; `bucket` carries customFields/personaId. */
    fun parseV2(json: JsonObject, id: String? = null): ImportedCharacter {
        val data = json.obj("data") ?: json
        val extensions = data.obj("extensions")
        val lorebookIds = when {
            extensions?.arr("lorebookIds") != null -> stringArray(extensions["lorebookIds"])
            else -> listOfNotNull(extensions?.str("lorebookId")?.takeIf { it.isNotEmpty() })
        }
        val bucket = extensions?.obj("bucket")
        val customFields = bucket?.arr("customFields")?.toList().orEmpty()
        val worldBookIds = bucket?.arr("worldBookIds")?.let(::stringArray).orEmpty()
        val name = data.str("name").orEmpty()
        val characterBook = data.obj("character_book")?.let { WorldInfoJson.parseCharacterBook(it, name) }
        return ImportedCharacter(
            id = id ?: newId(),
            name = name,
            description = data.str("description").orEmpty(),
            personality = data.str("personality").orEmpty(),
            scenario = data.str("scenario").orEmpty(),
            initialMessage = data.str("first_mes").orEmpty(),
            exampleMessages = data.str("mes_example").orEmpty(),
            customFields = customFields,
            lorebookIds = lorebookIds,
            worldBookIds = worldBookIds,
            characterBook = characterBook,
            personaId = bucket?.str("personaId").orEmpty(),
        )
    }

    fun serializeV1(c: ImportedCharacter): JsonObject = buildJsonObject {
        put("name", c.name)
        put("description", c.description)
        put("personality", c.personality)
        put("scenario", c.scenario)
        put("first_mes", c.initialMessage)
        put("mes_example", c.exampleMessages)
    }

    /** Same fields as v2 under the v3 envelope, so the `ccv3` chunk reads as a valid card. */
    fun serializeV3(
        c: ImportedCharacter,
        lorebookIds: List<String> = emptyList(),
        customFields: List<JsonElement> = emptyList(),
        personaId: String = "",
        worldBookIds: List<String> = emptyList(),
    ): JsonObject =
        buildJsonObject {
            put("spec", "chara_card_v3")
            put("spec_version", "3.0")
            put("data", serializeV2(c, lorebookIds, customFields, personaId, worldBookIds)["data"]!!)
        }

    fun serializeV2(
        c: ImportedCharacter,
        lorebookIds: List<String> = emptyList(),
        customFields: List<JsonElement> = emptyList(),
        personaId: String = "",
        worldBookIds: List<String> = emptyList(),
    ): JsonObject =
        buildJsonObject {
            put("spec", "chara_card_v2")
            putJsonObject("data") {
                put("name", c.name)
                put("description", c.description)
                put("personality", c.personality)
                put("scenario", c.scenario)
                put("first_mes", c.initialMessage)
                put("mes_example", c.exampleMessages)
                putJsonArray("alternate_greetings") {}
                put("system_prompt", "")
                put("post_history_instructions", "")
                put("creator_notes", "Exported from Bucket")
                putJsonArray("tags") {}
                put("creator", "")
                put("character_version", "1.0")
                putJsonObject("extensions") {
                    if (lorebookIds.isNotEmpty()) {
                        putJsonArray("lorebookIds") { lorebookIds.forEach { add(JsonPrimitive(it)) } }
                    }
                    if (customFields.isNotEmpty() || personaId.isNotEmpty() || worldBookIds.isNotEmpty()) {
                        putJsonObject("bucket") {
                            if (customFields.isNotEmpty()) put("customFields", JsonArray(customFields))
                            if (personaId.isNotEmpty()) put("personaId", personaId)
                            if (worldBookIds.isNotEmpty()) {
                                putJsonArray("worldBookIds") { worldBookIds.forEach { add(JsonPrimitive(it)) } }
                            }
                        }
                    }
                }
            }
        }
}
