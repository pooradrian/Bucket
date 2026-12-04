package com.bucket.prompt

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegexScriptsTest {
    private fun script(
        find: String,
        replace: String,
        placements: Set<RegexPlacement> = setOf(RegexPlacement.AiOutput),
        disabled: Boolean = false,
        markdownOnly: Boolean = false,
        promptOnly: Boolean = false,
        minDepth: Int? = null,
        maxDepth: Int? = null,
        trimStrings: List<String> = emptyList(),
    ) = RegexScript(
        id = "1",
        name = "test",
        find = find,
        replace = replace,
        placements = placements,
        disabled = disabled,
        markdownOnly = markdownOnly,
        promptOnly = promptOnly,
        minDepth = minDepth,
        maxDepth = maxDepth,
        trimStrings = trimStrings,
    )

    private fun apply(
        text: String,
        s: RegexScript,
        placement: RegexPlacement = RegexPlacement.AiOutput,
        depth: Int = 0,
        mode: RegexMode = RegexMode.Source,
    ) = RegexEngine.apply(text, listOf(s), placement, depth, mode)

    @Test fun globalFlagReplacesEveryMatch() {
        assertEquals("bbb", apply("aaa", script("/a/g", "b")))
        assertEquals("baa", apply("aaa", script("/a/", "b")))
    }

    @Test fun flagsMapToJavaOptions() {
        assertEquals("x x", apply("a A", script("/a/gi", "x")))
        assertEquals("> a\n> b", apply("a\nb", script("/^/mg", "> ")))
        assertEquals("y", apply("a\nb", script("/a.b/s", "y")))
        assertEquals("a\nb", apply("a\nb", script("/a.b/", "y")))
    }

    @Test fun captureGroupsAndNamedGroups() {
        assertEquals("b a", apply("a b", script("/(\\w+) (\\w+)/", "\$2 \$1")))
        assertEquals("[b]", apply("b", script("/(?<w>\\w+)/", "[\$<w>]")))
        assertEquals("a0", apply("a", script("/(a)/", "\$10")))
    }

    @Test fun jsReplacementForms() {
        assertEquals("[a]", apply("a", script("/a/", "[\$&]")))
        assertEquals("a", apply("a", script("/a/", "\$&")))
        assertEquals("2", apply("2", script("/\\d+/", "{{match}}")))
        assertEquals("2", apply("2", script("/\\d+/", "{{MATCH}}")))
        assertEquals("$", apply("a", script("/a/", "\$\$")))
        assertEquals("a<a|c>c", apply("abc", script("/b/", "<\$`|\$'>")))
        assertEquals("\$x", apply("a", script("/a/", "\$x")))
    }

    @Test fun trimStringsRunAfterReplacement() {
        assertEquals("", apply("xyx", script("/x/g", "", trimStrings = listOf("y"))))
        assertEquals("ab", apply("a-b", script("/-/", "", trimStrings = listOf("-"))))
    }

    @Test fun disabledScriptsAreSkipped() {
        assertEquals("aaa", apply("aaa", script("/a/g", "b", disabled = true)))
    }

    @Test fun placementFilters() {
        assertEquals("aaa", apply("aaa", script("/a/g", "b", placements = setOf(RegexPlacement.UserInput))))
        assertEquals("bbb", apply("aaa", script("/a/g", "b", placements = setOf(RegexPlacement.AiOutput))))
    }

    @Test fun depthBounds() {
        assertEquals("aaa", apply("aaa", script("/a/g", "b", minDepth = 1), depth = 0))
        assertEquals("bbb", apply("aaa", script("/a/g", "b", minDepth = 1), depth = 1))
        assertEquals("aaa", apply("aaa", script("/a/g", "b", maxDepth = 0), depth = 1))
        assertEquals("bbb", apply("aaa", script("/a/g", "b", maxDepth = 0), depth = 0))
    }

    @Test fun displayOnlyOnlyRunsForDisplay() {
        val s = script("/a/g", "b", markdownOnly = true)
        assertEquals("aaa", apply("aaa", s, mode = RegexMode.Source))
        assertEquals("bbb", apply("aaa", s, mode = RegexMode.Display))
        assertEquals("aaa", apply("aaa", s, mode = RegexMode.Prompt))
    }

    @Test fun promptOnlyOnlyRunsForPrompt() {
        val s = script("/a/g", "b", promptOnly = true)
        assertEquals("aaa", apply("aaa", s, mode = RegexMode.Source))
        assertEquals("aaa", apply("aaa", s, mode = RegexMode.Display))
        assertEquals("bbb", apply("aaa", s, mode = RegexMode.Prompt))
    }

    @Test fun barePatternsAndEscapedSlashes() {
        assertEquals("b", apply("aa", script("a+", "b")))
        assertEquals("x", apply("a/b", script("/a\\/b/g", "x")))
    }

    @Test fun invalidPatternsAreReportedAndSkipped() {
        assertNotNull(RegexEngine.compileError("/[/"))
        assertNotNull(RegexEngine.compileError("/a/z"))
        assertNotNull(RegexEngine.compileError("/(?<x>a)(?<x>b)/"))
        assertNotNull(RegexEngine.compileError(""))
        assertNull(RegexEngine.compileError("/a/g"))
        assertEquals("a", apply("a", script("/[/", "b")))
    }

    @Test fun jsonRoundTripKeepsSillyTavernShape() {
        val s = RegexScript(
            id = "abc",
            name = "Quotes",
            find = "/\"(.+?)\"/g",
            replace = "“\$1”",
            placements = setOf(RegexPlacement.AiOutput, RegexPlacement.UserInput),
            disabled = true,
            markdownOnly = true,
            promptOnly = false,
            runOnEdit = true,
            minDepth = 1,
            maxDepth = 4,
            trimStrings = listOf("x", "y"),
        )
        val json = RegexScripts.serializeList(listOf(s))
        assertEquals(listOf(s), RegexScripts.parseList(json))

        val st = Json.parseToJsonElement(
            """[{"id":"z","scriptName":"Bold","findRegex":"/\\*\\*(.+?)\\*\\*/g","replaceString":"<b>${'$'}1</b>","placement":[2],"disabled":false,"markdownOnly":true,"promptOnly":false,"runOnEdit":false,"minDepth":null,"maxDepth":null,"trimStrings":[]}]""",
        ) as JsonArray
        val parsed = RegexScripts.fromJson(st[0])!!
        assertEquals("Bold", parsed.name)
        assertEquals(setOf(RegexPlacement.AiOutput), parsed.placements)
        assertTrue(parsed.markdownOnly)
        assertEquals("<b>\$1</b>", parsed.replace)
    }

    @Test fun malformedStoreReadsAsEmpty() {
        assertEquals(emptyList<RegexScript>(), RegexScripts.parseList(null))
        assertEquals(emptyList<RegexScript>(), RegexScripts.parseList("not json"))
        assertEquals(emptyList<RegexScript>(), RegexScripts.parseList("{}"))
    }

    @Test fun mergeAppendsAndRepairsCollidingIds() {
        val a = script("/a/g", "x").copy(id = "same", name = "A")
        val b = script("/b/g", "y").copy(id = "same", name = "B")
        val c = script("/c/g", "z").copy(id = "", name = "C")
        val merged = RegexScripts.merge(listOf(a), listOf(b, c))
        assertEquals(listOf("A", "B", "C"), merged.map { it.name })
        assertEquals(3, merged.map { it.id }.toSet().size)
        assertEquals("same", merged[0].id)
        assertTrue(merged[1].id.isNotEmpty() && merged[1].id != "same")
    }

    @Test fun prettyExportRoundTrips() {
        val s = script("/a/g", "b").copy(id = "pretty")
        val pretty = RegexScripts.serializeListPretty(listOf(s))
        assertTrue(pretty.contains("\n"))
        assertEquals(listOf(s), RegexScripts.parseList(pretty))
    }

    @Test fun numericSillyTavernIdsBecomeStrings() {
        val parsed = RegexScripts.fromJson(
            Json.parseToJsonElement("""{"id":123,"scriptName":"N","findRegex":"/n/","replaceString":"m","placement":[2]}"""),
        )!!
        assertEquals("123", parsed.id)
    }
}
