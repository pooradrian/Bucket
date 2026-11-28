package com.bucket.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsStoreTest {
    @Test fun themeShareRoundTripAndApply() {
        val custom = AppSettings.DEFAULT.withPreset("light").copy(accentColor = "#ff0088")
        val url = ThemeShare.encodeUrl(custom, "Minty")
        assertTrue(url.startsWith("bucket://theme?t="))

        val decoded = ThemeShare.decodeUrl("  Check this theme:\n$url\nEnjoy! ")
        assertNotNull(decoded)
        assertEquals(1, decoded!!.v)
        assertEquals("Minty", decoded.name)
        assertEquals("#ff0088", decoded.preset.accentColor)
        assertFalse(decoded.preset.dynamicIcon)

        val applied = ThemeShare.apply(AppSettings.DEFAULT, decoded)
        assertEquals(custom.bgPrimary, applied.bgPrimary)
        assertEquals("#ff0088", applied.accentColor)
        assertEquals(AppSettings.DEFAULT.fontSizeBody, applied.fontSizeBody, 0.0)
    }

    @Test fun themeShareRejectsInvalidUrls() {
        assertNull(ThemeShare.decodeUrl("https://example.com"))
        assertNull(ThemeShare.decodeUrl("bucket://theme?t="))
        assertNull(ThemeShare.decodeUrl("bucket://theme?t=!!!"))
        assertNull(ThemeShare.decodeUrl("bucket://theme?t=e30"))
    }
}
