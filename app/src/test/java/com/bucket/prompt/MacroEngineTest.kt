package com.bucket.prompt

import com.bucket.data.prompt.MacroVarStore
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class MacroEngineTest {
    private fun ctx(
        vars: MutableMap<String, String> = linkedMapOf(),
        globals: MutableMap<String, String> = linkedMapOf(),
        random: Random = Random(1),
    ) = MacroContext(
        charName = "Alice",
        userName = "Bob",
        personaName = "Bobby",
        charDescription = "A detective",
        charPersonality = "Calm",
        charScenario = "Rainy city",
        charExamples = "Hi",
        chatId = "chat-1",
        turn = 3,
        messages = listOf(
            PromptMessage("m1", "user", "hello"),
            PromptMessage("m2", "assistant", "hi there"),
            PromptMessage("m3", "user", "latest"),
        ),
        groups = listOf("Alice", "Carol"),
        vars = vars,
        globalVars = globals,
        outlets = mapOf("Main" to "Outcome"),
        original = "before edit",
        random = random,
        clock = { 0L },
        timeZone = TimeZone.getTimeZone("UTC"),
        locale = Locale.US,
    )

    @Test fun basicAndChatStateMacros() {
        val c = ctx()
        assertEquals(
            "Alice/Bob/Bobby/A detective/Calm/Rainy city/Hi/Alice, Carol",
            MacroEngine.expand("{{char}}/{{user}}/{{persona}}/{{description}}/{{personality}}/{{scenario}}/{{examples}}/{{group}}", c),
        )
        assertEquals(
            "latest/latest/hi there/m3/3/3/chat-1",
            MacroEngine.expand("{{lastMessage}}/{{lastUserMessage}}/{{lastCharMessage}}/{{lastMessageId}}/{{messageCount}}/{{turn}}/{{chatId}}", c),
        )
        assertEquals("m1/m3", MacroEngine.expand("{{firstIncludedMessageId}}/{{lastIncludedMessageId}}", c))
        assertEquals("before edit", MacroEngine.expand("{{original}}", c))
        assertEquals("unknown {{nope}}", MacroEngine.expand("unknown {{nope}}", c))
    }

    @Test fun dateTimeMacrosUseContextClockAndFormat() {
        val c = ctx()
        assertEquals("1970-01-01", MacroEngine.expand("{{date}}", c))
        assertEquals("1970-01-01", MacroEngine.expand("{{isodate}}", c))
        assertEquals("00:00", MacroEngine.expand("{{time}}", c))
        assertEquals("Thursday", MacroEngine.expand("{{weekday}}", c))
        assertEquals("1970-01-01 00:00", MacroEngine.expand("{{datetime}}", c))
        assertEquals("1970/01/01", MacroEngine.expand("{{date::yyyy/MM/dd}}", c))
    }

    @Test fun randomPickRollAndOutlets() {
        val c = ctx(random = Random(1))
        val random = MacroEngine.expand("{{random::yes::no}}", ctx(random = Random(1)))
        assertEquals(random, MacroEngine.expand("{{random:yes,no}}", ctx(random = Random(1))))
        val pick = MacroEngine.expand("{{pick::yes::no}}", c)
        assert(pick == "yes" || pick == "no")
        assertEquals(pick, MacroEngine.expand("{{pick::yes::no}}", ctx()))
        assertEquals(MacroEngine.expand("{{pick::yes::no}}", ctx()), MacroEngine.expand("{{pick:yes,no}}", ctx()))
        val roll = MacroEngine.expand("{{roll::2d6+1}}", ctx(random = Random(1))).toIntOrNull()
        assert(roll != null && roll in 3..13)
        assertEquals("3", MacroEngine.expand("{{roll:1d1+2}}", c))
        assertEquals("Outcome", MacroEngine.expand("{{outlet::Main}}", c))
        assertEquals("", MacroEngine.expand("{{outlet::Missing}}", c))
    }

    @Test fun variablesPersistWithinContextAndNestedExpansion() {
        val vars = linkedMapOf<String, String>()
        val globals = linkedMapOf<String, String>()
        val c = ctx(vars, globals)
        assertEquals("", MacroEngine.expand("{{setvar::name::Alice}}", c))
        assertEquals("Alice", MacroEngine.expand("{{getvar::name}}", c))
        assertEquals("", MacroEngine.expand("{{setvar:other:{{char}}}}", c))
        assertEquals("Alice", MacroEngine.expand("{{getvar::other}}", c))
        assertEquals("", MacroEngine.expand("{{addvar::n::5}}", c))
        assertEquals("", MacroEngine.expand("{{incvar::n}}", c))
        assertEquals("6", MacroEngine.expand("{{getvar::n}}", c))
        assertEquals("", MacroEngine.expand("{{decvar::n}}", c))
        assertEquals("5", MacroEngine.expand("{{getvar::n}}", c))
        assertEquals("", MacroEngine.expand("{{setglobalvar::g::x}}", c))
        assertEquals("x", MacroEngine.expand("{{getglobalvar::g}}", c))
        assertEquals("fallback", MacroEngine.expand("{{getvar::missing::fallback}}", c))
        assertEquals("a\nb", MacroEngine.expand("a{{newline}}b", c))
        assertEquals("a", MacroEngine.expand("\n{{trim}}\na", c))
    }

    @Test fun readonlyCopyDoesNotMutateOriginalVariables() {
        val vars = linkedMapOf("x" to "1")
        val c = ctx(vars)
        val ro = c.copyForReadonly()
        MacroEngine.expand("{{setvar::x::2}}", ro)
        assertEquals("1", vars["x"])
        assertEquals("1", MacroEngine.expand("{{getvar::x}}", c))
    }

    @Test fun variableStoreCodec() {
        val raw = MacroVarStore.encode(mapOf("b" to "2", "a" to "1"))
        assertEquals(mapOf("a" to "1", "b" to "2"), MacroVarStore.decode(raw))
        assertEquals(emptyMap<String, String>(), MacroVarStore.decode("bad"))
        assertEquals(emptyMap<String, String>(), MacroVarStore.decode(null))
    }
}
