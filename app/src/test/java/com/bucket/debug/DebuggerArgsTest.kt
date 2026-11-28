package com.bucket.debug

import com.bucket.data.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DebuggerArgsTest {
    @Test
    fun parsesQuotedArgsAndFlags() {
        val args = DebuggerArgs.parseArgs("""char.new "Mira Sol" --desc 'A tired detective' --empty""")
        assertEquals(listOf("char.new", "Mira Sol", "--desc", "A tired detective", "--empty"), args)
        val flags = DebuggerArgs.parseFlags(args.drop(1))
        assertEquals(listOf("Mira Sol"), flags.positional)
        assertEquals("A tired detective", flags.flags["desc"])
        assertEquals("", flags.flags["empty"])
    }

    @Test
    fun appliesSettingsWithValidation() {
        assertEquals("fontSizeBody", DebuggerArgs.resolveSettingKey("fontsizebody"))
        val okNum = DebuggerArgs.applySettingValue(AppSettings.DEFAULT, "fontSizeBody", "20").getOrThrow()
        assertEquals(20.0, okNum.fontSizeBody, 0.001)

        val light = DebuggerArgs.applySettingValue(AppSettings.DEFAULT, "themeMode", "light").getOrThrow()
        assertEquals("light", light.themeMode)
        assertEquals("#F5F5F5", light.bgPrimary)

        assertTrue(DebuggerArgs.applySettingValue(AppSettings.DEFAULT, "debugLogging", "maybe").isFailure)
        assertTrue(DebuggerArgs.applySettingValue(AppSettings.DEFAULT, "fontSizeBody", "abc").isFailure)
        assertTrue(DebuggerArgs.applySettingValue(AppSettings.DEFAULT, "textBoxMode", "bogus").isFailure)
    }
}
