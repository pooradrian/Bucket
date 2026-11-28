package com.bucket.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsTest {
    @Test fun missingOrBrokenJsonGivesDefaults() {
        assertEquals(AppSettings.DEFAULT, AppSettings.parse(null))
        assertEquals(AppSettings.DEFAULT, AppSettings.parse("not json"))
        assertEquals(AppSettings.DEFAULT, AppSettings.parse("[1,2]"))
        assertTrue(AppSettings.parse(null).showCharacterIcons)
    }

    @Test fun rnQuirkFlagsDefaultFalseWhenSavedWithoutThem() {
        val s = AppSettings.parse("{}")
        assertFalse(s.showCharacterIcons)
        assertTrue(s.showThinking)
        assertTrue(s.showContextUsage)
    }

    @Test fun numbersClampAndAcceptStrings() {
        val s = AppSettings.parse("""{"fontSizeBody":"30","cardRadius":500,"sideBtnSize":0,"bubbleMaxWidth":"abc","pillRadius":""}""")
        assertEquals(30.0, s.fontSizeBody, 0.0)
        assertEquals(60.0, s.cardRadius, 0.0)
        assertEquals(24.0, s.sideBtnSize, 0.0)
        assertEquals(72.0, s.bubbleMaxWidth, 0.0) // NaN -> default
        assertEquals(0.0, s.pillRadius, 0.0) // Number('') === 0
    }

    @Test fun booleansAcceptTheStringTrueOnly() {
        val s = AppSettings.parse("""{"showCharacterIcons":"true","forceItalic":"false","showThinking":"no","debugLogging":true}""")
        assertTrue(s.showCharacterIcons)
        assertFalse(s.forceItalic)
        assertFalse(s.showThinking)
        assertTrue(s.debugLogging)
    }

    @Test fun enumsFallBack() {
        val s = AppSettings.parse("""{"themeMode":"light","showGroupCharNames":"weird","notificationMode":"sound","textBoxMode":"scroll"}""")
        assertEquals("light", s.themeMode)
        assertEquals("both", s.showGroupCharNames)
        assertEquals("sound", s.notificationMode)
        assertEquals("scroll", s.textBoxMode)
    }

    @Test fun colorsPassThroughAndIgnoreNonStrings() {
        val s = AppSettings.parse("""{"bgPrimary":"#123456","accentColor":7}""")
        assertEquals("#123456", s.bgPrimary)
        assertEquals("#FFFFFF", s.accentColor)
    }

    @Test fun cssColors() {
        assertEquals(0xff112233L, CssColor.parse("#112233"))
        assertEquals(0xffffffffL, CssColor.parse("#FFF"))
        assertEquals(0x80112233L, CssColor.parse("#11223380"))
        assertEquals(0xff0a141eL, CssColor.parse("rgb(10, 20, 30)"))
        assertEquals(0x7f0a141eL, CssColor.parse("rgba(10,20,30,0.5)"))
        assertEquals(0xff000000L, CssColor.parse("Black"))
        assertNull(CssColor.parse("#12345"))
        assertNull(CssColor.parse("chartreuse-ish"))
    }
}
