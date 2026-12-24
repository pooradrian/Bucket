package com.bucket.prompt

import com.bucket.chat.ChatTurn
import com.bucket.data.transfer.Attachment
import com.bucket.data.worldinfo.WorldEntry
import com.bucket.data.worldinfo.WorldPosition
import com.bucket.data.worldinfo.WorldRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldInfoPromptTest {
    private val config = PromptConfig.defaults()

    private val alice = PromptCharacter(
        id = "c1",
        name = "Alice",
        description = "A curious researcher.",
        personality = "Calm, observant.",
        scenario = "A quiet lab.",
        exampleMessages = "<START>\n{{user}}: Hello\n{{char}}: Hi.",
    )

    private val bob = PromptCharacter(id = "c2", name = "Bob", description = "A mechanic.")

    private val history = listOf(
        PromptMessage("m1", "user", "first"),
        PromptMessage("m2", "assistant", "second", characterId = "c1"),
        PromptMessage("m3", "user", "third"),
    )

    private fun injection(
        content: String,
        position: WorldPosition = WorldPosition.BeforeChar,
        order: Int = 100,
        uid: Int = 0,
        depth: Int = 4,
        role: WorldRole = WorldRole.System,
        bookId: String = "b1",
    ) = WorldInjection(position, depth, role, content, order, bookId, uid)

    private fun entry(
        uid: Int,
        content: String = "",
        position: WorldPosition = WorldPosition.BeforeChar,
        order: Int = 100,
        depth: Int = 4,
        role: WorldRole = WorldRole.System,
        comment: String = "",
        outletName: String = "",
    ) = WorldEntry(
        uid = uid,
        comment = comment,
        content = content,
        position = position,
        order = order,
        depth = depth,
        role = role,
        outletName = outletName,
    )

    @Test fun nullOrEmptyWorldMatchesLegacyOutput() {
        val worldEmpty = WorldInjections()
        val outletOnly = WorldInjections(entries = listOf(injection("x", WorldPosition.Outlet)))
        val cases: List<() -> List<ChatTurn>> = listOf(
            { PromptEngine.buildPrompt(alice, "next", history, config) },
            { PromptEngine.buildPrompt(alice, "next", history, config, "lore", QuickChar("q1", "Q", "d", "p"), listOf(QuickChar("q2", "Q2")), "mem") },
            { PromptEngine.buildContinuePrompt(alice, history, config, "lore", QuickChar("q1", "Q", "d", "p"), listOf(QuickChar("q2", "Q2")), "mem") },
            { PromptEngine.buildGroupPrompt(listOf(alice, bob), bob, "next", history, config, "lore", "mem") },
            { PromptEngine.buildGroupContinuePrompt(listOf(alice, bob), bob, history, config, "mem") },
            { PromptEngine.buildQuickCharacterPrompt(QuickChar("q1", "Q", "d", "p"), alice, "next", history, config, false, listOf(QuickChar("q2", "Q2"))) },
            { PromptEngine.buildQuickCharacterPrompt(QuickChar("q1", "Q", "d", "p"), alice, "next", history, config, true, listOf(QuickChar("q2", "Q2"))) },
        )
        val worldArgs = listOf<(WorldInjections?) -> List<ChatTurn>>(
            { PromptEngine.buildPrompt(alice, "next", history, config, world = it) },
            { PromptEngine.buildPrompt(alice, "next", history, config, "lore", QuickChar("q1", "Q", "d", "p"), listOf(QuickChar("q2", "Q2")), "mem", it) },
            { PromptEngine.buildContinuePrompt(alice, history, config, "lore", QuickChar("q1", "Q", "d", "p"), listOf(QuickChar("q2", "Q2")), "mem", it) },
            { PromptEngine.buildGroupPrompt(listOf(alice, bob), bob, "next", history, config, "lore", "mem", it) },
            { PromptEngine.buildGroupContinuePrompt(listOf(alice, bob), bob, history, config, "mem", it) },
            { PromptEngine.buildQuickCharacterPrompt(QuickChar("q1", "Q", "d", "p"), alice, "next", history, config, false, listOf(QuickChar("q2", "Q2")), it) },
            { PromptEngine.buildQuickCharacterPrompt(QuickChar("q1", "Q", "d", "p"), alice, "next", history, config, true, listOf(QuickChar("q2", "Q2")), it) },
        )
        for (i in cases.indices) {
            val legacy = cases[i]()
            assertEquals(legacy, worldArgs[i](null))
            assertEquals(legacy, worldArgs[i](worldEmpty))
            assertEquals(legacy, worldArgs[i](outletOnly))
        }
    }

    @Test fun positionsWrapCharBlockAndExamplesInOrder() {
        val world = WorldInjections(
            entries = listOf(
                injection("BEFORE_LOW", WorldPosition.BeforeChar, order = 20, uid = 1),
                injection("ANT_TOP", WorldPosition.AntTop, order = 10, uid = 2),
                injection("AFTER_LOW", WorldPosition.AfterChar, order = 20, uid = 3),
                injection("ANT_BOTTOM", WorldPosition.AntBottom, order = 10, uid = 4),
                injection("EX_TOP", WorldPosition.ExampleTop, order = 5, uid = 5),
                injection("EX_BOTTOM", WorldPosition.ExampleBottom, order = 5, uid = 6),
            ),
        )
        val legacy = PromptEngine.buildPrompt(alice, "next", history, config)
        val out = PromptEngine.buildPrompt(alice, "next", history, config, world = world)
        val sys = out.first().content
        assertTrue(out.first().role == "system")
        assertEquals(legacy.drop(1), out.drop(1))
        fun idx(s: String) = sys.indexOf(s)
        assertTrue(idx("ANT_TOP") >= 0)
        assertTrue(idx("ANT_TOP") < idx("BEFORE_LOW"))
        assertTrue(idx("BEFORE_LOW") < idx("Name: Alice"))
        assertTrue(idx("Name: Alice") < idx("EX_TOP"))
        assertTrue(idx("EX_TOP") < idx("Example messages:"))
        assertTrue(idx("Example messages:") < idx("EX_BOTTOM"))
        assertTrue(idx("EX_BOTTOM") < idx("ANT_BOTTOM"))
        assertTrue(idx("ANT_BOTTOM") < idx("AFTER_LOW"))
        assertTrue(idx("AFTER_LOW") < idx("Now write the next message"))
        assertTrue(sys.contains("ANT_TOP\nBEFORE_LOW\nName: Alice"))
        assertTrue(sys.contains("EX_TOP\nExample messages:\n" + alice.exampleMessages))
        assertTrue(sys.contains("EX_BOTTOM\nANT_BOTTOM\nAFTER_LOW"))
    }

    @Test fun fallbackWithoutCharBlockPrependsAndAppendsToSystem() {
        val cfg = config.with("prefix" to "Custom prompt for \$CHARNAME\$.").with("suffix" to "End.")
        val world = WorldInjections(
            entries = listOf(
                injection("BEFORE", WorldPosition.BeforeChar, order = 10),
                injection("EX_TOP", WorldPosition.ExampleTop, order = 10),
                injection("EX_BOTTOM", WorldPosition.ExampleBottom, order = 10),
                injection("AFTER", WorldPosition.AfterChar, order = 10),
            ),
        )
        val out = PromptEngine.buildPrompt(alice, "next", history, cfg, world = world)
        val sys = out.first().content
        assertEquals("BEFORE\nEX_TOP\nCustom prompt for Alice.\n\nEnd.\nEX_BOTTOM\nAFTER", sys)
    }

    @Test fun groupAndQuickCharPromptsApplyAnchors() {
        val world = WorldInjections(
            entries = listOf(
                injection("BEFORE", WorldPosition.BeforeChar, order = 10),
                injection("EX_TOP", WorldPosition.ExampleTop, order = 10),
                injection("EX_BOTTOM", WorldPosition.ExampleBottom, order = 10),
                injection("AFTER", WorldPosition.AfterChar, order = 10),
            ),
        )
        val group = PromptEngine.buildGroupPrompt(listOf(alice, bob), bob, "next", history, config, world = world)
        val gsys = group.first().content
        assertTrue(gsys.contains("BEFORE\nEX_TOP\nName: Alice"))
        assertTrue(gsys.indexOf("Name: Bob") < gsys.indexOf("EX_BOTTOM"))
        assertTrue(gsys.indexOf("EX_BOTTOM") < gsys.indexOf("AFTER"))
        assertTrue(gsys.indexOf("AFTER") < gsys.indexOf("Now write"))

        val quick = PromptEngine.buildQuickCharacterPrompt(QuickChar("q1", "Q", "d", "p"), alice, "next", history, config, world = world)
        val qsys = quick.first().content
        assertTrue(qsys.contains("BEFORE\nBase character: Alice"))
        assertTrue(qsys.indexOf("Scenario: A quiet lab.") < qsys.indexOf("EX_TOP"))
        assertTrue(qsys.indexOf("EX_TOP") < qsys.indexOf("Example messages:"))
        assertTrue(qsys.contains("EX_BOTTOM\nAFTER"))
        assertTrue(qsys.indexOf("Quick character: Q") < qsys.indexOf("BEFORE"))
    }

    @Test fun atDepthInsertsAtClampedPositionsWithRolesAndOrder() {
        val world = WorldInjections(
            entries = listOf(
                injection("D0", WorldPosition.AtDepth, depth = 0, role = WorldRole.User, order = 10, uid = 1),
                injection("D1", WorldPosition.AtDepth, depth = 1, role = WorldRole.Assistant, order = 10, uid = 2),
                injection("D2_HIGH", WorldPosition.AtDepth, depth = 2, role = WorldRole.System, order = 100, uid = 3),
                injection("D2_LOW", WorldPosition.AtDepth, depth = 2, role = WorldRole.System, order = 50, uid = 4),
                injection("D99", WorldPosition.AtDepth, depth = 99, role = WorldRole.User, order = 10, uid = 5),
            ),
        )
        val out = PromptEngine.buildPrompt(alice, "next", history, config, world = world)
        assertEquals("system", out.first().role)
        assertEquals(
            listOf(
                "user" to "D99",
                "user" to "first",
                "assistant" to "[Alice]: second",
                "system" to "D2_HIGH",
                "system" to "D2_LOW",
                "user" to "third",
                "assistant" to "D1",
                "user" to "next",
                "user" to "D0",
            ),
            out.drop(1).map { it.role to it.content },
        )
    }

    @Test fun atDepthDepthOnePlacesBeforeCurrentUserTurn() {
        val world = WorldInjections(entries = listOf(injection("BEFORE_HI", WorldPosition.AtDepth, depth = 1, role = WorldRole.User)))
        val out = PromptEngine.buildPrompt(alice, "hi", emptyList(), config, world = world)
        assertEquals(listOf("system", "user", "user"), out.map { it.role })
        assertEquals("BEFORE_HI", out[1].content)
        assertEquals("hi", out[2].content)
    }

    @Test fun withLatestAttachmentsFindsUserTurnBeforeDepthZeroEntry() {
        val att = Attachment("a1", "image", "a.jpg", "image/jpeg", 10)
        val world = WorldInjections(
            entries = listOf(injection("AFTER", WorldPosition.AtDepth, depth = 0, role = WorldRole.User)),
        )
        val full = listOf(PromptMessage("u1", "user", "hi", attachments = listOf(att)))
        val turns = PromptEngine.buildPrompt(alice, "hi", emptyList(), config, world = world)
        val out = PromptEngine.withLatestAttachments(turns, full, "hi")
        assertEquals("a1", out.last { it.role == "user" && it.content == "hi" }.attachments.single().id)
        assertEquals("AFTER", out.last().content)
    }

    @Test fun atDepthContinueModeCountsSyntheticContinueTurn() {
        val world = WorldInjections(
            entries = listOf(
                injection("D0", WorldPosition.AtDepth, depth = 0, uid = 1),
                injection("D1", WorldPosition.AtDepth, depth = 1, uid = 2),
            ),
        )
        val out = PromptEngine.buildContinuePrompt(alice, history, config, world = world)
        assertEquals("D0", out.last().content)
        assertTrue(out[out.lastIndex - 1].content.startsWith("[Continue your previous reply"))
        assertEquals("D1", out[out.lastIndex - 2].content)
        val empty = PromptEngine.buildContinuePrompt(alice, emptyList(), config, world = world)
        assertEquals(listOf("system", "system", "user", "system"), empty.map { it.role })
        assertEquals("D1", empty[1].content)
        assertTrue(empty[2].content.startsWith("[Continue"))
        assertEquals("D0", empty[3].content)
    }

    @Test fun minimalMacrosExpand() {
        assertEquals(
            "Alice Bob Alice\n",
            WorldInfoPrompt.expandMinimalMacros("{{char}} {{USER}} {{newline}}{{trim}}{{char}}{{newline}}", "Alice", "Bob"),
        )
        assertEquals("line1\nline2", WorldInfoPrompt.expandMinimalMacros("line1{{newline}}line2", "A", "B"))
        assertEquals("orig", WorldInfoPrompt.expandMinimalMacros("{{original}}", "A", "B", original = "orig"))
        assertEquals("{{original}}", WorldInfoPrompt.expandMinimalMacros("{{original}}", "A", "B"))
        assertEquals("plain", WorldInfoPrompt.expandMinimalMacros("plain", "A", "B"))
    }

    @Test fun onlyOutletsLeavesOtherSystemTextIntact() {
        val cfg = config.with("prefix" to "Start {{outlet::FOO}} \$CHARBLOCK\$").with("suffix" to "end")
        val legacy = PromptEngine.buildPrompt(alice, "next", history, cfg)
        val out = PromptEngine.buildPrompt(
            alice, "next", history, cfg,
            world = WorldInjections(outlets = mapOf("FOO" to "inserted")),
        )
        assertEquals(legacy.first().content.replace("{{outlet::FOO}}", "inserted"), out.first().content)
        assertEquals(legacy.drop(1), out.drop(1))
    }

    @Test fun outletOnlyWithoutCharBlockKeepsLegacySystemShape() {
        val cfg = config.with("prefix" to "Custom prompt for \$CHARNAME\$.").with("suffix" to "End.")
        val legacy = PromptEngine.buildPrompt(alice, "next", history, cfg)
        val out = PromptEngine.buildPrompt(
            alice, "next", history, cfg,
            world = WorldInjections(outlets = mapOf("FOO" to "x")),
        )
        assertEquals(legacy, out)
    }

    @Test fun outletReplacementIsExactCaseTrimmedAndNonRecursive() {
        val outlets = mapOf("Foo" to "one", "SELF" to "A{{outlet::SELF}}B")
        assertEquals("x one  y", WorldInfoPrompt.replaceOutlets("x {{outlet:: Foo }} {{outlet::foo}} y", outlets))
        assertEquals("A{{outlet::SELF}}B", WorldInfoPrompt.replaceOutlets("{{outlet::SELF}}", outlets))
        assertEquals("missing:", WorldInfoPrompt.replaceOutlets("missing:{{outlet::NOPE}}", outlets))
        assertEquals("", WorldInfoPrompt.replaceOutlets("{{outlet::NOPE}}", emptyMap()))
    }

    @Test fun prepareInjectionsCollectsOutletsAndAppliesMacrosAndRegex() {
        val activated = listOf(
            "b1" to entry(1, "first {{char}}", WorldPosition.Outlet, order = 20, comment = "Note"),
            "b1" to entry(2, "second {{user}}", WorldPosition.Outlet, order = 10, comment = "ignored", outletName = "Note"),
            "b1" to entry(3, "body {{outlet::Note}}", WorldPosition.BeforeChar, order = 30),
            "b1" to entry(4, "no outlet name", WorldPosition.Outlet, comment = "  "),
            "b1" to entry(5, "", WorldPosition.AfterChar),
            "b1" to entry(6, "{{char}} at {{outlet::Note}}", WorldPosition.AtDepth, depth = 2, role = WorldRole.User),
        )
        val scripts = listOf(
            RegexScript("r1", "regular", "/body/", "content", setOf(RegexPlacement.WorldInfo)),
            RegexScript("r2", "regex", "/content/", "CONTENT", setOf(RegexPlacement.WorldInfo), promptOnly = true),
        )
        val injections = WorldInfoPrompt.prepareInjections(activated, "Alice", "Bob", scripts)
        assertEquals(mapOf("Note" to "second Bob\nfirst Alice"), injections.outlets)
        assertEquals(listOf(WorldPosition.BeforeChar, WorldPosition.AtDepth), injections.entries.map { it.position })
        assertEquals("CONTENT second Bob\nfirst Alice", injections.entries[0].content)
        assertEquals("Alice at second Bob\nfirst Alice", injections.entries[1].content)
        assertFalse(injections.isEmpty)
        assertTrue(WorldInfoPrompt.prepareInjections(emptyList(), "A", "B").isEmpty)
    }

    @Test fun prepareEntrySkipsEmptyAndFiltersRegexByPlacementAndDepth() {
        val scripts = listOf(
            RegexScript("regular", "r", "/cat/", "dog", setOf(RegexPlacement.WorldInfo)),
            RegexScript("prompt", "p", "/dog/", "wolf", setOf(RegexPlacement.WorldInfo), promptOnly = true),
            RegexScript("display", "d", "/wolf/", "nope", setOf(RegexPlacement.WorldInfo), markdownOnly = true),
            RegexScript("other", "o", "/fox/", "bad", setOf(RegexPlacement.AiOutput)),
            RegexScript("deep", "x", "/fox/", "FOX", setOf(RegexPlacement.WorldInfo), minDepth = 2, maxDepth = 2),
        )
        val e = entry(1, "{{char}} cat fox", WorldPosition.AtDepth, depth = 2, role = WorldRole.Assistant)
        val prepared = WorldInfoPrompt.prepareEntry("b", e, "Alice", "Bob", scripts = scripts)
        assertNotNull(prepared)
        assertEquals("Alice wolf FOX", prepared!!.content)
        assertEquals(WorldRole.Assistant, prepared.role)
        assertEquals(2, prepared.depth)
        val shallow = WorldInfoPrompt.prepareEntry("b", e.copy(depth = 1), "Alice", "Bob", scripts = scripts)
        assertEquals("Alice wolf fox", shallow!!.content)
        assertNull(WorldInfoPrompt.prepareEntry("b", entry(2, "{{trim}}"), "A", "B"))
        assertNull(WorldInfoPrompt.prepareEntry("b", entry(2, ""), "A", "B"))
    }

    @Test fun regexReplacementOrderFollowsScriptListOrder() {
        val scripts = listOf(
            RegexScript("a", "a", "/x/", "y", setOf(RegexPlacement.WorldInfo), promptOnly = true),
            RegexScript("b", "b", "/y/", "z", setOf(RegexPlacement.WorldInfo)),
        )
        val out = WorldInfoPrompt.prepareEntry("b", entry(1, "x", WorldPosition.AtDepth, depth = 1), "A", "B", scripts = scripts)
        assertEquals("z", out!!.content)
    }
}
