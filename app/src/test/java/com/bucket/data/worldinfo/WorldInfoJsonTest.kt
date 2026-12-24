package com.bucket.data.worldinfo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldInfoJsonTest {
    @Test fun parsesStObjectEntriesAndFilenameFallback() {
        val book = WorldInfoJson.parse(
            """
            {"entries":{
              "1":{"uid":1,"key":["Dragon","wyrm"],"keysecondary":"fire, scale","comment":"Dragons",
                   "content":"Dragons breathe fire.","constant":true,"disable":false,"selective":true,
                   "selectiveLogic":3,"order":"250","position":4,"depth":"2","role":2,
                   "probability":"75","useProbability":true,"caseSensitive":null,"matchWholeWords":null,
                   "scanDepth":null,"group":"monsters","groupOverride":false,"groupWeight":"120",
                   "useGroupScoring":null,"excludeRecursion":false,"preventRecursion":true,
                   "delayUntilRecursion":2,"sticky":"3","cooldown":"4","delay":"1",
                   "displayIndex":1,"addMemo":false,"outletName":"main","unknown":{"kept":true}},
              "0":{"uid":0,"key":["castle"],"comment":"Castle","content":"A castle.","displayIndex":0,
                   "delayUntilRecursion":true}
            }}
            """.trimIndent(),
            "my_world.json",
        )
        assertEquals("my_world", book.name)
        assertEquals(listOf(0, 1), book.entries.map { it.uid })
        val castle = book.entries[0]
        assertEquals(1, castle.delayUntilRecursion)
        assertEquals(WorldPosition.BeforeChar, castle.position)
        val dragon = book.entries[1]
        assertEquals(1, dragon.uid)
        assertEquals(listOf("Dragon", "wyrm"), dragon.keys)
        assertEquals(listOf("fire", "scale"), dragon.secondaryKeys)
        assertEquals("Dragons", dragon.comment)
        assertTrue(dragon.constant)
        assertEquals(SelectiveLogic.AndAll, dragon.selectiveLogic)
        assertEquals(250, dragon.order)
        assertEquals(WorldPosition.AtDepth, dragon.position)
        assertEquals(2, dragon.depth)
        assertEquals(WorldRole.Assistant, dragon.role)
        assertEquals(75, dragon.probability)
        assertNull(dragon.caseSensitive)
        assertNull(dragon.matchWholeWords)
        assertNull(dragon.scanDepth)
        assertEquals("monsters", dragon.group)
        assertEquals(120, dragon.groupWeight)
        assertTrue(dragon.preventRecursion)
        assertEquals(2, dragon.delayUntilRecursion)
        assertEquals(3, dragon.sticky)
        assertEquals(4, dragon.cooldown)
        assertEquals(1, dragon.delay)
        assertEquals("main", dragon.outletName)
        assertEquals(JsonPrimitive(true), dragon.extra["unknown"]?.jsonObject?.get("kept"))
    }

    @Test fun parsesArrayEntriesAndStringKeys() {
        val book = WorldInfoJson.parse(
            """{"name":"Array Book","entries":[
                {"key":"a, b ,, c","content":"one"},
                {"uid":7,"key":"dragon","content":"two"}
            ]}""",
        )
        assertEquals("Array Book", book.name)
        assertEquals(listOf(0, 7), book.entries.map { it.uid })
        assertEquals(listOf("a", "b", "c"), book.entries[0].keys)
        assertEquals(listOf("dragon"), book.entries[1].keys)
    }

    @Test fun toleratesMissingAndMalformedFields() {
        val book = WorldInfoJson.parse(
            """{"entries":[{"uid":"not-a-number","position":"bogus","key":123,"constant":"true",
                "sticky":null,"unknownField":"x"}]}""",
        )
        val e = book.entries.single()
        assertEquals(0, e.uid)
        assertEquals(WorldPosition.BeforeChar, e.position)
        assertTrue(e.keys.isEmpty())
        assertTrue(e.constant)
        assertEquals(0, e.sticky)
        assertEquals(JsonPrimitive("x"), e.extra["unknownField"])
    }

    @Test fun rejectsInvalidRoots() {
        for (raw in listOf("not json", "[]", "{}", "{\"entries\":{}}")) {
            try {
                WorldInfoJson.parse(raw, "x.json")
                throw AssertionError("expected failure for $raw")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test fun exportImportRoundTripPreservesKnownAndUnknownFields() {
        val original = WorldBook(
            id = "book",
            name = "Lore",
            entries = listOf(
                WorldEntry(
                    uid = 3,
                    comment = "Entry",
                    content = "Some content {{char}}",
                    keys = listOf("alpha", "/regex/i"),
                    secondaryKeys = listOf("beta"),
                    constant = true,
                    disabled = true,
                    selective = false,
                    selectiveLogic = SelectiveLogic.NotAny,
                    order = 42,
                    position = WorldPosition.Outlet,
                    depth = 1,
                    role = WorldRole.User,
                    probability = 50,
                    useProbability = false,
                    caseSensitive = true,
                    matchWholeWords = false,
                    scanDepth = 5,
                    group = "g1, g2",
                    groupOverride = true,
                    groupWeight = 7,
                    useGroupScoring = true,
                    excludeRecursion = true,
                    preventRecursion = true,
                    delayUntilRecursion = 2,
                    sticky = 2,
                    cooldown = 3,
                    delay = 4,
                    displayIndex = 9,
                    addMemo = false,
                    outletName = "front",
                    extra = JsonObject(mapOf("vectorized" to JsonPrimitive(true), "custom" to JsonPrimitive("x"))),
                ),
            ),
        )
        val text = WorldInfoJson.serialize(original)
        val parsed = Json.parseToJsonElement(text).jsonObject
        assertEquals("Lore", parsed["name"]!!.jsonPrimitive.content)
        val reimported = WorldInfoJson.parse(text, "ignored.json")
        assertEquals(original.entries, reimported.entries)
        assertEquals("Lore", reimported.name)
        assertEquals("front", reimported.entries.single().outletName)
        assertTrue(WorldInfoJson.entryToJson(original.entries.single()).containsKey("vectorized"))
    }

    @Test fun duplicateUidsAreMadeUnique() {
        val book = WorldInfoJson.parse(
            """{"name":"Dup","entries":[
                {"uid":1,"displayIndex":0,"content":"a"},
                {"uid":1,"displayIndex":1,"content":"b"},
                {"content":"c","displayIndex":2}
            ]}""",
        )
        assertEquals(3, book.entries.map { it.uid }.toSet().size)
        assertEquals(listOf("a", "b", "c"), book.entries.map { it.content })
    }

    @Test fun allowEmptyParsesBookWithNoEntries() {
        val book = WorldInfoJson.parse("""{"name":"Empty","entries":{}}""", "x.json", allowEmpty = true)
        assertEquals("Empty", book.name)
        assertTrue(book.entries.isEmpty())
    }

    @Test fun parsesV2CharacterBook() {
        val book = WorldInfoJson.parseCharacterBook(
            Json.parseToJsonElement(
                """
                {"name":"Card Book","entries":[
                  {"id":2,"keys":["moon","lunar"],"secondary_keys":"silver","content":"Moon lore",
                   "enabled":true,"insertion_order":25,"position":"after_char","selective":true,
                   "extensions":{"depth":3,"role":1,"probability":60,"useProbability":true,
                     "case_sensitive":true,"match_whole_words":false,"scan_depth":6,
                     "group":"sky","group_override":true,"group_weight":30,"use_group_scoring":true,
                     "exclude_recursion":true,"prevent_recursion":true,"delay_until_recursion":true,
                     "sticky":2,"cooldown":3,"delay":4,"display_index":1,"outlet_name":"moonOut"}},
                  {"id":1,"keys":["sun"],"content":"Sun lore","enabled":false,
                   "insertion_order":10,"position":"before_char","comment":"Sun",
                   "extensions":{"display_index":0}}
                ]}
                """.trimIndent(),
            ).jsonObject,
            "Fallback",
        )!!
        assertEquals("Card Book", book.name)
        assertEquals(listOf(1, 2), book.entries.map { it.uid })
        val sun = book.entries[0]
        assertEquals("Sun", sun.comment)
        assertEquals(WorldPosition.BeforeChar, sun.position)
        assertTrue(sun.disabled)
        val moon = book.entries[1]
        assertEquals(listOf("moon", "lunar"), moon.keys)
        assertEquals(listOf("silver"), moon.secondaryKeys)
        assertEquals(25, moon.order)
        assertEquals(WorldPosition.AfterChar, moon.position)
        assertEquals(3, moon.depth)
        assertEquals(WorldRole.User, moon.role)
        assertEquals(60, moon.probability)
        assertEquals(true, moon.caseSensitive)
        assertEquals(false, moon.matchWholeWords)
        assertEquals(6, moon.scanDepth)
        assertEquals("sky", moon.group)
        assertTrue(moon.groupOverride)
        assertEquals(30, moon.groupWeight)
        assertEquals(true, moon.useGroupScoring)
        assertTrue(moon.excludeRecursion)
        assertTrue(moon.preventRecursion)
        assertEquals(1, moon.delayUntilRecursion)
        assertEquals(2, moon.sticky)
        assertEquals(3, moon.cooldown)
        assertEquals(4, moon.delay)
        assertEquals("moonOut", moon.outletName)
    }

    @Test fun characterBookDefaultsNameAndSkipsEmpty() {
        assertEquals(null, WorldInfoJson.parseCharacterBook(Json.parseToJsonElement("""{"entries":[]}""").jsonObject))
        val book = WorldInfoJson.parseCharacterBook(
            Json.parseToJsonElement("""{"entries":[{"keys":["a"],"content":"b"}]}""").jsonObject,
            "Mira",
        )!!
        assertEquals("Mira", book.name)
        assertEquals(false, book.entries.single().disabled)
    }

    @Test fun legacyOutletNameExtensionIsRead() {
        val entry = WorldInfoJson.entryFromJson(
            Json.parseToJsonElement("""{"content":"x","extensions":{"outlet_name":"legacy"}}"""),
        )!!
        assertEquals("legacy", entry.outletName)
        assertEquals("legacy", entry.outlet())
    }

    @Test fun enumTablesMatchSillyTavernNumbers() {
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7), WorldPosition.entries.map { it.st })
        assertEquals(listOf(0, 1, 2), WorldRole.entries.map { it.st })
        assertEquals(listOf(0, 1, 2, 3), SelectiveLogic.entries.map { it.st })
        assertEquals(WorldPosition.ExampleTop, WorldPosition.from(5))
        assertEquals(SelectiveLogic.NotAll, SelectiveLogic.from(1))
        assertEquals(WorldRole.User, WorldRole.from(1))
    }
}
