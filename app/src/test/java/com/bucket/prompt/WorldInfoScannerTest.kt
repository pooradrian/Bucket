package com.bucket.prompt

import com.bucket.data.worldinfo.SelectiveLogic
import com.bucket.data.worldinfo.WorldBook
import com.bucket.data.worldinfo.WorldEntry
import com.bucket.data.worldinfo.WorldInfoChatState
import com.bucket.data.worldinfo.WorldInfoSettings
import com.bucket.data.worldinfo.WorldPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldInfoScannerTest {
    private fun entry(
        uid: Int,
        content: String = "content-$uid",
        keys: List<String> = emptyList(),
        secondary: List<String> = emptyList(),
        selective: Boolean = true,
        logic: SelectiveLogic = SelectiveLogic.AndAny,
        constant: Boolean = false,
        disabled: Boolean = false,
        order: Int = 100,
        probability: Int = 100,
        useProbability: Boolean = true,
        caseSensitive: Boolean? = null,
        wholeWords: Boolean? = null,
        scanDepth: Int? = null,
        group: String = "",
        groupOverride: Boolean = false,
        groupWeight: Int = 100,
        useGroupScoring: Boolean? = null,
        excludeRecursion: Boolean = false,
        preventRecursion: Boolean = false,
        delayUntilRecursion: Int = 0,
        sticky: Int = 0,
        cooldown: Int = 0,
        delay: Int = 0,
    ) = WorldEntry(
        uid = uid,
        content = content,
        keys = keys,
        secondaryKeys = secondary,
        selective = selective,
        selectiveLogic = logic,
        constant = constant,
        disabled = disabled,
        order = order,
        probability = probability,
        useProbability = useProbability,
        caseSensitive = caseSensitive,
        matchWholeWords = wholeWords,
        scanDepth = scanDepth,
        group = group,
        groupOverride = groupOverride,
        groupWeight = groupWeight,
        useGroupScoring = useGroupScoring,
        excludeRecursion = excludeRecursion,
        preventRecursion = preventRecursion,
        delayUntilRecursion = delayUntilRecursion,
        sticky = sticky,
        cooldown = cooldown,
        delay = delay,
    )

    private fun history(vararg texts: String) = texts.mapIndexed { i, t ->
        PromptMessage("m$i", if (i % 2 == 0) "user" else "assistant", t)
    }

    private fun scan(
        entries: List<WorldEntry>,
        messages: List<PromptMessage> = history("hello"),
        userMessage: String = "",
        settings: WorldInfoSettings = WorldInfoSettings(),
        state: WorldInfoChatState = WorldInfoChatState(),
        books: List<WorldBook>? = null,
        seed: Long = 1L,
    ): WorldScanResult = WorldInfoScanner.scan(
        WorldScanInput(
            history = messages,
            userMessage = userMessage,
            books = books ?: listOf(WorldBook("b1", "Book", entries)),
            settings = settings,
            chatState = state,
            charName = "Alice",
            userName = "Bob",
            seed = seed,
        ),
    )

    private fun WorldScanResult.selected(): List<Int> = activated.map { it.entry.uid }
    private fun WorldScanResult.trace(uid: Int) = trace.first { it.entry.uid == uid }

    @Test fun disabledSettingsAndEntriesAndBooks() {
        val disabled = scan(listOf(entry(0, keys = listOf("hello"))), settings = WorldInfoSettings(enabled = false))
        assertTrue(disabled.activated.isEmpty())
        assertTrue(disabled.trace.isEmpty())

        val res = scan(
            listOf(entry(0, keys = listOf("hello"), disabled = true), entry(1, keys = listOf("hello"))),
            state = WorldInfoChatState(disabledBooks = setOf("b2"), disabledEntries = setOf("b1:1")),
            books = listOf(
                WorldBook("b1", "One", listOf(entry(0, keys = listOf("hello"), disabled = true))),
                WorldBook("b2", "Two", listOf(entry(1, keys = listOf("hello")))),
            ),
        )
        assertTrue(res.activated.isEmpty())
        assertEquals("disabled", res.trace(0).reason)
        assertEquals("book disabled", res.trace.first { it.bookId == "b2" }.reason)
    }

    @Test fun constantAndNoKeys() {
        val c = scan(listOf(entry(0, constant = true), entry(1, keys = emptyList())))
        assertEquals(listOf(0), c.selected())
        assertEquals("constant", c.trace(0).reason)
        assertTrue(c.trace(0).activated)
        val e0 = c.activated.single()
        assertEquals("constant", e0.reason)
        assertEquals("no keys", c.trace(1).reason)
    }

    @Test fun primaryOrAndCurrentMessage() {
        val res = scan(listOf(entry(0, keys = listOf("missing", "dragon"))), userMessage = "I see a DRAGON")
        assertEquals(listOf(0), res.selected())
        assertEquals("keyword", res.activated.single().reason)
        assertTrue(res.activated.single().matchedKeys.contains("dragon"))
    }

    @Test fun doesNotDuplicateCurrentUserMessage() {
        val messages = history("hi", "there")
        val withCurrentLast = history("hi", "there", "dragon")
        val r1 = scan(listOf(entry(0, keys = listOf("dragon"), scanDepth = 1)), messages = withCurrentLast, userMessage = "dragon")
        val r2 = scan(listOf(entry(0, keys = listOf("dragon"), scanDepth = 1)), messages = messages, userMessage = "dragon")
        assertEquals(listOf(0), r1.selected())
        assertEquals(listOf(0), r2.selected())
    }

    @Test fun caseSensitivityAndInheritance() {
        val entries = listOf(
            entry(0, keys = listOf("dragon")),
            entry(1, keys = listOf("dragon"), caseSensitive = true),
            entry(2, keys = listOf("dragon"), caseSensitive = false),
        )
        val default = scan(entries, messages = history("DRAGON"))
        assertEquals(listOf(0, 2), default.selected())

        val sensitiveDefault = scan(entries, messages = history("DRAGON"), settings = WorldInfoSettings(caseSensitive = true))
        assertEquals(listOf(2), sensitiveDefault.selected())
    }

    @Test fun wholeWordsVariant() {
        val entries = listOf(
            entry(0, keys = listOf("cat")),
            entry(1, keys = listOf("cat"), wholeWords = true),
            entry(2, keys = listOf("cat dog"), wholeWords = true),
        )
        val res = scan(entries, messages = history("concatenate"))
        assertTrue(res.activated.isEmpty())
        val found = scan(entries, messages = history("cat dog"))
        assertEquals(listOf(0, 1, 2), found.selected())

        val hyphen = scan(listOf(entry(0, keys = listOf("cat"), wholeWords = true)), messages = history("cat-like"))
        assertEquals(listOf(0), hyphen.selected())
        val underscore = scan(listOf(entry(0, keys = listOf("cat"), wholeWords = true)), messages = history("cat_1"))
        assertTrue(underscore.activated.isEmpty())
        val defaultWholeOff = scan(
            listOf(entry(0, keys = listOf("cat"))),
            messages = history("concatenate"),
            settings = WorldInfoSettings(matchWholeWords = false),
        )
        assertEquals(listOf(0), defaultWholeOff.selected())
    }

    @Test fun regexKeysAndInvalidRegex() {
        val entries = listOf(
            entry(0, keys = listOf("/dra+gon/i")),
            entry(1, keys = listOf("/[unclosed/")),
            entry(2, keys = listOf("/dragon/")),
        )
        val res = scan(entries, messages = history("DRAAAAGON"))
        assertEquals(listOf(0), res.selected())
        assertTrue(res.trace(1).reason == "not matched")
        assertTrue(res.trace(2).reason == "not matched")
    }

    @Test fun selectiveLogicAllFourModes() {
        fun run(logic: SelectiveLogic, text: String, selective: Boolean = true) = scan(
            listOf(entry(0, keys = listOf("atk"), secondary = listOf("fire", "ice"), logic = logic, selective = selective)),
            messages = history(text),
        ).activated.isNotEmpty()

        assertTrue(run(SelectiveLogic.AndAny, "atk fire"))
        assertTrue(run(SelectiveLogic.AndAny, "atk fire ice"))
        assertFalse(run(SelectiveLogic.AndAny, "atk"))

        assertTrue(run(SelectiveLogic.NotAll, "atk fire"))
        assertFalse(run(SelectiveLogic.NotAll, "atk fire ice"))
        assertTrue(run(SelectiveLogic.NotAll, "atk"))

        assertTrue(run(SelectiveLogic.NotAny, "atk nothing"))
        assertFalse(run(SelectiveLogic.NotAny, "atk fire"))
        assertTrue(run(SelectiveLogic.NotAny, "atk"))

        assertTrue(run(SelectiveLogic.AndAll, "atk fire ice"))
        assertFalse(run(SelectiveLogic.AndAll, "atk fire"))
        assertFalse(run(SelectiveLogic.AndAll, "atk"))

        assertTrue(run(SelectiveLogic.AndAny, "atk", selective = false))
        assertTrue(run(SelectiveLogic.NotAny, "atk", selective = false))
    }

    @Test fun scanDepthGlobalAndPerEntry() {
        val messages = history("dragon", "filler1", "filler2", "latest")
        val entries = listOf(
            entry(0, keys = listOf("dragon")),
            entry(1, keys = listOf("dragon"), scanDepth = 4),
            entry(2, keys = listOf("dragon"), scanDepth = 0),
        )
        val res = scan(entries, messages = messages, settings = WorldInfoSettings(scanDepth = 2))
        assertEquals(listOf(1), res.selected())
    }

    @Test fun recursionChainPreventExcludeDelayAndCycles() {
        val entries = listOf(
            entry(0, keys = listOf("start"), content = "mentions alpha"),
            entry(1, keys = listOf("alpha"), content = "mentions beta"),
            entry(2, keys = listOf("beta"), content = "mentions gamma"),
            entry(3, keys = listOf("gamma"), content = "mentions delta"),
        )
        val off = scan(entries, messages = history("start"))
        assertEquals(listOf(0), off.selected())

        val two = scan(entries, messages = history("start"), settings = WorldInfoSettings(maxRecursionSteps = 2))
        assertEquals(listOf(0, 1, 2), two.selected())
        assertEquals("recursion", two.activated.first { it.entry.uid == 2 }.reason)
        assertEquals(2, two.activated.first { it.entry.uid == 2 }.recursionDepth)

        val prevent = scan(
            listOf(
                entry(0, keys = listOf("start"), content = "alpha", preventRecursion = true),
                entry(1, keys = listOf("alpha"), content = "beta"),
            ),
            messages = history("start"),
            settings = WorldInfoSettings(maxRecursionSteps = 3),
        )
        assertEquals(listOf(0), prevent.selected())

        val exclude = scan(
            listOf(
                entry(0, keys = listOf("start"), content = "alpha"),
                entry(1, keys = listOf("alpha"), content = "beta", excludeRecursion = true),
            ),
            messages = history("start"),
            settings = WorldInfoSettings(maxRecursionSteps = 3),
        )
        assertEquals(listOf(0), exclude.selected())
        assertFalse(exclude.trace(1).activated)

        val delayed = scan(
            listOf(
                entry(0, keys = listOf("start"), content = "alpha"),
                entry(1, keys = listOf("alpha"), content = "beta", delayUntilRecursion = 2),
                entry(2, keys = listOf("beta"), content = "gamma"),
            ),
            messages = history("start"),
            settings = WorldInfoSettings(maxRecursionSteps = 3),
        )
        assertEquals(listOf(0, 1, 2), delayed.selected())
        assertEquals(2, delayed.activated.first { it.entry.uid == 1 }.recursionDepth)
        assertEquals(3, delayed.activated.first { it.entry.uid == 2 }.recursionDepth)

        val cycle = scan(
            listOf(
                entry(0, keys = listOf("start"), content = "alpha"),
                entry(1, keys = listOf("alpha"), content = "start"),
            ),
            messages = history("start"),
            settings = WorldInfoSettings(maxRecursionSteps = 5),
        )
        assertEquals(listOf(0, 1), cycle.selected())
    }

    @Test fun recursionRespectsMaxStepsAndBudgetStopsIt() {
        val chain = listOf(
            entry(0, keys = listOf("start"), content = "alpha"),
            entry(1, keys = listOf("alpha"), content = "beta"),
            entry(2, keys = listOf("beta"), content = "gamma"),
        )
        val capped = scan(chain, messages = history("start"), settings = WorldInfoSettings(maxRecursionSteps = 1))
        assertEquals(listOf(0, 1), capped.selected())

        val budgeted = scan(
            chain,
            messages = history("start"),
            settings = WorldInfoSettings(maxRecursionSteps = 3, budgetTokens = 2),
        )
        assertEquals(listOf(0), budgeted.selected())
        assertEquals("budget", budgeted.trace(1).reason)
    }

    @Test fun inclusionGroupOverrideScoringAndWeighted() {
        val overrideRes = scan(
            listOf(
                entry(0, keys = listOf("x"), group = "g", order = 100, content = "a"),
                entry(1, keys = listOf("x"), group = "g", order = 200, content = "b", groupOverride = true),
                entry(2, keys = listOf("x"), group = "g", order = 300, content = "c", groupOverride = true),
            ),
            messages = history("x"),
        )
        assertEquals(listOf(2), overrideRes.selected())
        assertEquals("group lost", overrideRes.trace(0).reason)
        assertEquals("group lost", overrideRes.trace(1).reason)

        val scoreRes = scan(
            listOf(
                entry(0, keys = listOf("x", "y"), group = "g", content = "a", useGroupScoring = true),
                entry(1, keys = listOf("x"), group = "g", content = "b", useGroupScoring = true),
                entry(2, keys = listOf("x"), group = "g", content = "c", useGroupScoring = true),
            ),
            messages = history("x y"),
        )
        assertEquals(listOf(0), scoreRes.selected())

        val single = scan(listOf(entry(0, keys = listOf("x"), group = "g")), messages = history("x"))
        assertEquals(listOf(0), single.selected())

        val w1 = scan(
            listOf(
                entry(0, keys = listOf("x"), group = "g", groupWeight = 1),
                entry(1, keys = listOf("x"), group = "g", groupWeight = 100),
            ),
            messages = history("x"),
            seed = 42L,
        )
        val w2 = scan(
            listOf(
                entry(0, keys = listOf("x"), group = "g", groupWeight = 1),
                entry(1, keys = listOf("x"), group = "g", groupWeight = 100),
            ),
            messages = history("x"),
            seed = 42L,
        )
        assertEquals(w1.selected(), w2.selected())
        assertEquals(1, w1.selected().size)
    }

    @Test fun probabilityBoundariesAndDeterminism() {
        fun run(p: Int, use: Boolean = true, seed: Long = 5L) = scan(
            listOf(entry(0, keys = listOf("x"), probability = p, useProbability = use)),
            messages = history("x"),
            seed = seed,
        )

        assertTrue(run(0).activated.isEmpty())
        assertEquals("probability", run(0).trace(0).reason)
        assertEquals(listOf(0), run(100).selected())
        assertTrue(run(0, use = false).activated.isNotEmpty())
        assertEquals(run(50, seed = 99L).activated.map { it.entry.uid }, run(50, seed = 99L).activated.map { it.entry.uid })

        val constant = scan(listOf(entry(0, constant = true, probability = 0)), messages = history("x"))
        assertTrue(constant.activated.isEmpty())
    }

    @Test fun stickyCooldownAndDelayAcrossTurns() {
        val e = entry(0, keys = listOf("x"), content = "hi", sticky = 1, cooldown = 1)
        val turn1 = scan(listOf(e), messages = history("x"), state = WorldInfoChatState(turn = 0))
        assertEquals(listOf(0), turn1.selected())
        assertEquals("keyword", turn1.trace(0).reason)
        assertEquals(mapOf("b1:0" to 1), turn1.lastFired)

        val turn2NoKeyword = scan(
            listOf(e),
            messages = history("unrelated"),
            state = WorldInfoChatState(turn = 1, lastFired = turn1.lastFired),
        )
        assertEquals(listOf(0), turn2NoKeyword.selected())
        assertEquals("sticky", turn2NoKeyword.trace(0).reason)
        assertEquals(mapOf("b1:0" to 1), turn2NoKeyword.lastFired)

        val turn3Cooldown = scan(
            listOf(e),
            messages = history("x"),
            state = WorldInfoChatState(turn = 2, lastFired = turn2NoKeyword.lastFired),
        )
        assertTrue(turn3Cooldown.activated.isEmpty())
        assertEquals("cooldown", turn3Cooldown.trace(0).reason)

        val turn4Free = scan(
            listOf(e),
            messages = history("x"),
            state = WorldInfoChatState(turn = 3, lastFired = turn3Cooldown.lastFired),
        )
        assertEquals(listOf(0), turn4Free.selected())
        assertEquals(mapOf("b1:0" to 4), turn4Free.lastFired)

        val delayEntry = entry(0, keys = listOf("x"), delay = 3)
        assertTrue(scan(listOf(delayEntry), messages = history("x"), state = WorldInfoChatState(turn = 0)).activated.isEmpty())
        assertEquals("delay", scan(listOf(delayEntry), messages = history("x"), state = WorldInfoChatState(turn = 0)).trace(0).reason)
        assertTrue(scan(listOf(delayEntry), messages = history("x"), state = WorldInfoChatState(turn = 1)).activated.isEmpty())
        assertEquals(listOf(0), scan(listOf(delayEntry), messages = history("x"), state = WorldInfoChatState(turn = 2)).selected())
    }

    @Test fun stickyBypassesCooldownAndProbability() {
        val e = entry(0, keys = listOf("x"), sticky = 2, cooldown = 5, probability = 0)
        val t1 = scan(listOf(e), messages = history("x"), state = WorldInfoChatState(turn = 1, lastFired = mapOf("b1:0" to 1)))
        assertEquals(listOf(0), t1.selected())
        assertEquals("sticky", t1.trace(0).reason)
        val t2 = scan(listOf(e), messages = history("unrelated"), state = WorldInfoChatState(turn = 2, lastFired = mapOf("b1:0" to 1)))
        assertEquals("sticky", t2.trace(0).reason)
        val t3 = scan(listOf(e), messages = history("unrelated"), state = WorldInfoChatState(turn = 3, lastFired = mapOf("b1:0" to 1)))
        assertTrue(t3.activated.isEmpty())
    }

    @Test fun lastFiredPruning() {
        val timed = entry(0, keys = listOf("x"), sticky = 2)
        val plain = entry(1, keys = listOf("x"))
        val res = scan(listOf(timed, plain), messages = history("x"), state = WorldInfoChatState(turn = 0))
        assertEquals(setOf("b1:0"), res.lastFired.keys)

        val expired = scan(
            listOf(timed, plain),
            messages = history("nothing"),
            state = WorldInfoChatState(turn = 20, lastFired = mapOf("b1:0" to 1, "gone:9" to 9)),
        )
        assertTrue(expired.lastFired.isEmpty())
    }

    @Test fun budgetOrderingSkippingAndUnlimited() {
        val entries = listOf(
            entry(0, keys = listOf("x"), order = 100, content = "aaaa"),
            entry(1, keys = listOf("x"), order = 300, content = "bbbb"),
            entry(2, keys = listOf("x"), order = 200, content = "cccc"),
        )
        val res = scan(entries, messages = history("x"), settings = WorldInfoSettings(budgetTokens = 2))
        assertEquals(listOf(1, 2), res.selected())
        assertEquals("budget", res.trace(0).reason)
        assertEquals("keyword", res.trace(1).reason)
        assertEquals("keyword", res.trace(2).reason)

        val skip = scan(
            listOf(
                entry(0, keys = listOf("x"), order = 300, content = "123456789"),
                entry(1, keys = listOf("x"), order = 200, content = "123456789"),
                entry(2, keys = listOf("x"), order = 100, content = "12"),
            ),
            messages = history("x"),
            settings = WorldInfoSettings(budgetTokens = 2),
        )
        assertEquals(listOf(2), skip.selected())
        assertEquals("budget", skip.trace(0).reason)
        assertEquals("budget", skip.trace(1).reason)

        val unlimited = scan(entries, messages = history("x"), settings = WorldInfoSettings(budgetTokens = 0))
        assertEquals(listOf(1, 2, 0), unlimited.selected())

        val macro = scan(
            listOf(entry(0, keys = listOf("x"), content = "{{char}}")),
            messages = history("x"),
            settings = WorldInfoSettings(budgetTokens = 2),
        )
        assertEquals(2, macro.activated.single().tokens)
    }

    @Test fun traceRecordsEveryEntry() {
        val res = scan(
            listOf(
                entry(0, keys = listOf("x")),
                entry(1, keys = listOf("y")),
                entry(2, constant = true),
            ),
            messages = history("x"),
        )
        assertEquals(3, res.trace.size)
        assertEquals(listOf("keyword", "not matched", "constant"), res.trace.map { it.reason })
        assertEquals(listOf(true, false, true), res.trace.map { it.activated })
    }
}
