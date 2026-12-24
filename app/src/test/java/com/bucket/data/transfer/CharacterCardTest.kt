package com.bucket.data.transfer

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterCardTest {
    private fun json(text: String) = parseJson(text) as JsonObject

    @Test fun v1ReadsOnlyFlatFields() {
        val card = CharacterCardSchema.parseV1(
            json(
                """{"name":"Mira","description":"d","personality":"p","scenario":"s",
                   "first_mes":"hello","mes_example":"<START>","extensions":{"lorebookIds":["x"]}}""",
            ),
            id = "id-1",
        )
        assertEquals("id-1", card.id)
        assertEquals("Mira", card.name)
        assertEquals("hello", card.initialMessage)
        assertEquals("<START>", card.exampleMessages)
        assertTrue(card.lorebookIds.isEmpty())
        assertTrue(card.customFields.isEmpty())
    }

    @Test fun v2ReadsDataAndBucketExtensions() {
        val card = CharacterCardSchema.parseV2(
            json(
                """{"spec":"chara_card_v2","data":{"name":"Kai","description":"d","first_mes":"hi",
                   "extensions":{"lorebookIds":["a","b"],
                     "bucket":{"customFields":[{"id":"writingStyle","value":"terse"}],"personaId":"p1"}}}}""",
            ),
        )
        assertEquals("Kai", card.name)
        assertEquals("hi", card.initialMessage)
        assertEquals(listOf("a", "b"), card.lorebookIds)
        assertEquals("p1", card.personaId)
        assertEquals("terse", card.writingStyle())
    }

    @Test fun v2ReadsCharacterBookAsWorldBook() {
        val card = CharacterCardSchema.parseV2(
            json(
                """{"spec":"chara_card_v2","data":{"name":"Kai",
                   "character_book":{"entries":[{"keys":["dragon"],"content":"Dragons fly.",
                     "enabled":true,"insertion_order":5,"position":"after_char"}]},
                   "extensions":{"bucket":{"worldBookIds":["wb1"]}}}}""",
            ),
        )
        assertEquals(listOf("wb1"), card.worldBookIds)
        val book = card.characterBook!!
        assertEquals("Kai", book.name)
        assertEquals(listOf("dragon"), book.entries.single().keys)
        assertEquals("Dragons fly.", book.entries.single().content)
        assertEquals(5, book.entries.single().order)
    }

    @Test fun v2FallsBackToSingleLorebookIdAndFlatShape() {
        val card = CharacterCardSchema.parseV2(
            json("""{"name":"Flat","extensions":{"lorebookId":"one"}}"""),
        )
        assertEquals("Flat", card.name)
        assertEquals(listOf("one"), card.lorebookIds)
        assertEquals("", card.personaId)
        assertTrue(card.customFields.isEmpty())
    }

    @Test fun v2PrefersLorebookIdsOverLorebookId() {
        val card = CharacterCardSchema.parseV2(
            json("""{"data":{"name":"X","extensions":{"lorebookIds":["a"],"lorebookId":"b"}}}"""),
        )
        assertEquals(listOf("a"), card.lorebookIds)
    }

    @Test fun serializeV1HasOnlyTheLegacyKeys() {
        val out = CharacterCardSchema.serializeV1(character())
        assertEquals(setOf("name", "description", "personality", "scenario", "first_mes", "mes_example"), out.keys)
        assertEquals("hello", out["first_mes"]!!.jsonPrimitive.content)
    }

    @Test fun serializeV2OmitsEmptyExtensions() {
        val out = CharacterCardSchema.serializeV2(character())
        assertEquals("chara_card_v2", out["spec"]!!.jsonPrimitive.content)
        val data = out["data"]!!.jsonObject
        assertEquals("Exported from Bucket", data["creator_notes"]!!.jsonPrimitive.content)
        assertEquals(0, data["extensions"]!!.jsonObject.size)
    }

    @Test fun serializeV2CarriesBucketExtensions() {
        val fields = listOf<kotlinx.serialization.json.JsonElement>(
            JsonObject(mapOf("id" to JsonPrimitive("writingStyle"), "value" to JsonPrimitive("poetic"))),
        )
        val out = CharacterCardSchema.serializeV2(character(), listOf("lb"), fields, "persona", listOf("wb"))
        val ext = out["data"]!!.jsonObject["extensions"]!!.jsonObject
        assertEquals(listOf("lb"), ext["lorebookIds"]!!.jsonArray.map { it.jsonPrimitive.content })
        val bucket = ext["bucket"]!!.jsonObject
        assertEquals("persona", bucket["personaId"]!!.jsonPrimitive.content)
        assertEquals(1, bucket["customFields"]!!.jsonArray.size)
        assertEquals(listOf("wb"), bucket["worldBookIds"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun serializeV3WrapsTheSameData() {
        val v2 = CharacterCardSchema.serializeV2(character())
        val v3 = CharacterCardSchema.serializeV3(character())
        assertEquals("chara_card_v3", v3["spec"]!!.jsonPrimitive.content)
        assertEquals("3.0", v3["spec_version"]!!.jsonPrimitive.content)
        assertEquals(v2["data"], v3["data"])
        assertNull(v3["name"])
    }

    @Test fun parsedV3DataRoundTripsThroughParseV2() {
        val original = CharacterCardSchema.serializeV3(character(), lorebookIds = listOf("lb"))
        val card = CharacterCardSchema.parseV2(original)
        assertEquals("Mira", card.name)
        assertEquals("hello", card.initialMessage)
        assertEquals(listOf("lb"), card.lorebookIds)
    }

    @Test fun freshIdsAreUnique() {
        val a = CharacterCardSchema.parseV1(json("""{"name":"A"}"""))
        val b = CharacterCardSchema.parseV1(json("""{"name":"A"}"""))
        assertNotEquals(a.id, b.id)
    }

    private fun character() = ImportedCharacter(
        id = "c1",
        name = "Mira",
        description = "desc",
        personality = "person",
        scenario = "scene",
        initialMessage = "hello",
        exampleMessages = "<START>",
    )
}
