package com.bucket.prompt

import com.bucket.data.worldinfo.WorldEntry
import com.bucket.data.worldinfo.WorldPosition
import com.bucket.data.worldinfo.WorldRole
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptLayoutTest {
    private val alice = PromptCharacter(
        id = "c1",
        name = "Alice",
        description = "A curious researcher.",
        personality = "Calm, observant.",
        scenario = "A quiet lab.",
        exampleMessages = "Hi",
    )
    private val bob = PromptCharacter(id = "c2", name = "Bob", description = "A mechanic.")
    private val history = listOf(
        PromptMessage("m1", "user", "first"),
        PromptMessage("m2", "assistant", "second", characterId = "c1"),
        PromptMessage("m3", "user", "third"),
    )

    private fun macro(
        vars: MutableMap<String, String> = linkedMapOf(),
        globals: MutableMap<String, String> = linkedMapOf(),
    ) = MacroContext(
        charName = "Alice",
        userName = "Bob",
        personaName = "Bobby",
        charDescription = "A curious researcher.",
        charPersonality = "Calm, observant.",
        charScenario = "A quiet lab.",
        chatId = "chat",
        turn = 2,
        messages = history,
        vars = vars,
        globalVars = globals,
        random = Random(1),
        clock = { 0L },
        timeZone = TimeZone.getTimeZone("UTC"),
        locale = Locale.US,
    )

    private fun injection(content: String, position: WorldPosition, order: Int = 100, uid: Int = 0, depth: Int = 0, role: WorldRole = WorldRole.System) =
        WorldInjection(position, depth, role, content, order, "b1", uid)

    @Test fun defaultLayoutReproducesLegacyPromptWhenEnabled() {
        val base = PromptConfig.defaults()
        val layout = base.promptLayout
        assertFalse(layout.enabled)
        assertEquals(3, layout.sections.size)
        val cfg = base.withPromptLayout(layout.copy(enabled = true))
        val legacy = PromptEngine.buildPrompt(alice, "next", history, base)
        val custom = PromptEngine.buildPrompt(alice, "next", history, cfg)
        assertEquals(legacy, custom)

        val groupLegacy = PromptEngine.buildGroupPrompt(listOf(alice, bob), bob, "next", history, base, "lore", "mem")
        val groupCustom = PromptEngine.buildGroupPrompt(listOf(alice, bob), bob, "next", history, cfg, "lore", "mem")
        assertEquals(groupLegacy, groupCustom)
    }

    @Test fun legacyMacrosStayOffByDefaultAndExpandWhenEnabled() {
        val base = PromptConfig.defaults().with(
            "prefix" to "Actor {{char}} / {{user}} / {{setvar::mood::calm}}{{getvar::mood}}",
            "suffix" to "Suffix {{char}}",
        )
        val vars = linkedMapOf<String, String>()
        val off = PromptEngine.buildPrompt(alice, "hi", emptyList(), base, macro = macro(vars))
        assertTrue(off.first().content.contains("{{char}}"))
        assertTrue(vars.isEmpty())

        val on = base.withElements(PromptConfig.MACRO_ENGINE to kotlinx.serialization.json.JsonPrimitive(true))
        val out = PromptEngine.buildPrompt(alice, "hi", emptyList(), on, macro = macro(vars))
        assertEquals("Actor Alice / Bob / calm\n\nSuffix Alice", out.first().content)
        assertEquals("calm", vars["mood"])
    }

    @Test fun authorNoteAndPostHistoryInjectAtDepth() {
        val cfg = PromptConfig.defaults()
            .withAuthorNote(enabled = true, text = "Note for {{char}}", depth = 1, role = "user")
            .withPostHistory("Stay in character {{user}}")
        val out = PromptEngine.buildPrompt(alice, "next", history, cfg, macro = macro())
        assertEquals("system", out.first().role)
        assertTrue(out.any { it.role == "user" && it.content == "Note for Alice" })
        assertEquals("Stay in character Bob", out.last().content)
        assertEquals("system", out.last().role)
        val userIdx = out.indexOfFirst { it.role == "user" && it.content == "next" }
        val noteIdx = out.indexOfFirst { it.role == "user" && it.content == "Note for Alice" }
        assertTrue(noteIdx in 0..userIdx)
        assertEquals("next", out[userIdx].content)

        val cfg0 = cfg.withAuthorNote(depth = 0, role = "assistant")
        val out0 = PromptEngine.buildPrompt(alice, "next", history, cfg0, macro = macro())
        val note0 = out0.indexOfFirst { it.content == "Note for Alice" }
        val next0 = out0.indexOfFirst { it.content == "next" }
        assertTrue(note0 > next0)
        assertEquals("assistant", out0[note0].role)
    }

    @Test fun customSectionsOrderDepthAndPostHistory() {
        val layout = PromptLayout(
            name = "Test",
            enabled = true,
            sections = listOf(
                PromptSection("m", PromptSectionKind.Template, "Main", "system", "System {{char}}", true),
                PromptSection("w", PromptSectionKind.WorldBefore, "World Before", "system", "", true),
                PromptSection("d", PromptSectionKind.CharDescription, "Desc", "system", "", true),
                PromptSection("p", PromptSectionKind.CharPersonality, "Pers", "system", "", true),
                PromptSection("s", PromptSectionKind.Scenario, "Scen", "system", "", true),
                PromptSection("e", PromptSectionKind.Examples, "Ex", "system", "", true),
                PromptSection("w2", PromptSectionKind.WorldAfter, "World After", "system", "", true),
                PromptSection("h", PromptSectionKind.ChatHistory, "History", "system", "", true),
                PromptSection("j", PromptSectionKind.Template, "Jailbreak", "system", "Post {{user}}", true),
            ),
        )
        val cfg = PromptConfig.defaults().withPromptLayout(layout).withPostHistory("Final")
        val world = WorldInjections(
            entries = listOf(
                injection("WB", WorldPosition.BeforeChar, order = 10),
                injection("WA", WorldPosition.AfterChar, order = 10),
                injection("DEPTH", WorldPosition.AtDepth, depth = 1, role = WorldRole.User, uid = 2),
            ),
        )
        val out = PromptEngine.buildPrompt(alice, "next", history, cfg, world = world, macro = macro())
        val sys = out.first().content
        assertTrue(sys.indexOf("System Alice") < sys.indexOf("WB"))
        assertTrue(sys.indexOf("WB") < sys.indexOf("Description: A curious researcher."))
        assertTrue(sys.indexOf("Description: A curious researcher.") < sys.indexOf("Personality: Calm, observant."))
        assertTrue(sys.indexOf("Personality: Calm, observant.") < sys.indexOf("Scenario: A quiet lab."))
        assertTrue(sys.indexOf("Scenario: A quiet lab.") < sys.indexOf("Example messages:\nHi"))
        assertTrue(sys.indexOf("Example messages:\nHi") < sys.indexOf("WA"))
        assertTrue(out.any { it.content == "DEPTH" && it.role == "user" })
        assertEquals("Post Bob", out[out.size - 2].content)
        assertEquals("Final", out.last().content)
        assertEquals("system", out.last().role)
    }

    @Test fun stPresetImportExportRoundTrip() {
        val preset = """
        {
          "name": "My Preset",
          "temperature": 0.7,
          "prompts": [
            {"identifier":"main","name":"Main","role":"system","content":"You are {{char}} talking to {{user}}.","enabled":true},
            {"identifier":"worldInfoBefore","name":"WI Before","role":"system","content":"","marker":true,"enabled":true},
            {"identifier":"charDescription","name":"Char Desc","role":"system","content":"","marker":true,"enabled":true},
            {"identifier":"worldInfoAfter","name":"WI After","role":"system","content":"","marker":true,"enabled":true},
            {"identifier":"chatHistory","name":"History","role":"system","content":"","marker":true,"enabled":true},
            {"identifier":"jailbreak","name":"Jailbreak","role":"system","content":"Do not break character.","enabled":true}
          ],
          "prompt_order": [
            {"character_id": 100001, "order": [
              {"identifier":"main","enabled":true},
              {"identifier":"worldInfoBefore","enabled":true},
              {"identifier":"charDescription","enabled":false},
              {"identifier":"worldInfoAfter","enabled":true},
              {"identifier":"chatHistory","enabled":true},
              {"identifier":"jailbreak","enabled":true}
            ]}
          ]
        }
        """.trimIndent()
        val layout = PromptPresetJson.parse(preset, "preset.json")
        assertEquals("My Preset", layout.name)
        assertTrue(layout.enabled)
        assertEquals(
            listOf(
                PromptSectionKind.Template,
                PromptSectionKind.WorldBefore,
                PromptSectionKind.CharDescription,
                PromptSectionKind.WorldAfter,
                PromptSectionKind.ChatHistory,
                PromptSectionKind.Template,
            ),
            layout.sections.map { it.kind },
        )
        assertFalse(layout.sections[2].enabled)
        val text = PromptPresetJson.serialize(layout, PromptConfig.defaults())
        val again = PromptPresetJson.parse(text, "again.json")
        assertEquals(layout.sections.map { it.kind }, again.sections.map { it.kind })
        assertEquals(layout.sections.map { it.enabled }, again.sections.map { it.enabled })
        assertEquals("You are {{char}} talking to {{user}}.", again.sections.first().content)
        assertTrue(text.contains("\"prompt_order\""))
        assertTrue(text.contains("\"worldInfoBefore\""))
    }

    @Test fun presetRenderingPlacesImportedSectionsAndWorldEntries() {
        val preset = """
        {
          "name": "P",
          "prompts": [
            {"identifier":"main","name":"Main","role":"system","content":"Main {{char}}","enabled":true},
            {"identifier":"worldInfoBefore","name":"WB","role":"system","content":"","marker":true,"enabled":true},
            {"identifier":"charDescription","name":"CD","role":"system","content":"","marker":true,"enabled":true},
            {"identifier":"chatHistory","name":"H","role":"system","content":"","marker":true,"enabled":true},
            {"identifier":"jailbreak","name":"J","role":"system","content":"Jail","enabled":true}
          ],
          "prompt_order": [{"character_id":1,"order":[
            {"identifier":"main","enabled":true},
            {"identifier":"worldInfoBefore","enabled":true},
            {"identifier":"charDescription","enabled":true},
            {"identifier":"chatHistory","enabled":true},
            {"identifier":"jailbreak","enabled":true}
          ]}]
        }
        """.trimIndent()
        val cfg = PromptConfig.defaults().withPromptLayout(PromptPresetJson.parse(preset))
        val world = WorldInjections(entries = listOf(injection("WORLD", WorldPosition.BeforeChar)))
        val out = PromptEngine.buildPrompt(alice, "next", history, cfg, world = world, macro = macro())
        val sys = out.first().content
        assertTrue(sys.indexOf("Main Alice") < sys.indexOf("WORLD"))
        assertTrue(sys.indexOf("WORLD") < sys.indexOf("Description: A curious researcher."))
        assertEquals("Jail", out.last().content)
        assertEquals("system", out.last().role)
    }

    @Test fun sectionReorderCrud() {
        val layout = PromptLayouts.default("P", "S")
        val added = PromptLayouts.addSection(layout, PromptSectionKind.CharacterBlock, afterId = "main")
        assertEquals("main", added.sections[0].id)
        assertEquals(PromptSectionKind.CharacterBlock, added.sections[1].kind)
        val moved = added.copy(sections = added.sections.reversed())
        assertEquals(PromptSectionKind.ChatHistory, moved.sections.first().kind)
        val parsed = PromptLayouts.parse(PromptLayouts.toJson(moved))
        assertEquals(moved.sections.map { it.id }, parsed?.sections?.map { it.id })
        assertEquals(moved.enabled, parsed?.enabled)
    }

    @Test fun worldInfoEntriesExpandFullMacrosAndVariables() {
        val vars = linkedMapOf("mood" to "calm")
        val entry = WorldEntry(
            uid = 1,
            content = "{{char}} feels {{getvar::mood}}{{setvar::seen::yes}} / {{random::A::B}}",
            position = WorldPosition.BeforeChar,
        )
        val injections = WorldInfoPrompt.prepareInjections(
            listOf("b1" to entry), "Alice", "Bob", emptyList(), macro = macro(vars),
        )
        val content = injections.entries.single().content
        assertTrue(content.startsWith("Alice feels calm"))
        assertTrue(content.endsWith(" / A") || content.endsWith(" / B"))
        assertEquals("yes", vars["seen"])
    }

    @Test fun depthInsertionsAnchorToChatHistoryNotPostSections() {
        val layout = PromptLayout(
            name = "Depth",
            enabled = true,
            sections = listOf(
                PromptSection("m", PromptSectionKind.Template, "Main", "system", "Sys", true),
                PromptSection("h", PromptSectionKind.ChatHistory, "History", "system", "", true),
                PromptSection("j", PromptSectionKind.Template, "Jailbreak", "system", "Post", true),
            ),
        )
        val cfg = PromptConfig.defaults().withPromptLayout(layout)
            .withAuthorNote(enabled = true, text = "Note", depth = 0, role = "assistant")
        val world = WorldInjections(entries = listOf(injection("DEPTH", WorldPosition.AtDepth, depth = 1, role = WorldRole.User)))
        val out = PromptEngine.buildPrompt(alice, "next", history, cfg, world = world, macro = macro())
        val depthIdx = out.indexOfFirst { it.content == "DEPTH" }
        val nextIdx = out.indexOfFirst { it.content == "next" }
        val noteIdx = out.indexOfFirst { it.content == "Note" }
        val postIdx = out.indexOfFirst { it.content == "Post" }
        assertEquals(nextIdx - 1, depthIdx)
        assertTrue(nextIdx < noteIdx && noteIdx < postIdx)
        assertEquals("assistant", out[noteIdx].role)
    }
}
