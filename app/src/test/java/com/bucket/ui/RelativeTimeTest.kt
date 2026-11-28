package com.bucket.ui

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class RelativeTimeTest {
    @Test fun matchesOneX() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val now = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 15, 12, 0, 0) }.timeInMillis
        val min = 60_000L
        assertEquals("now", formatRelativeTime(now - 59_999, now, Locale.US))
        assertEquals("now", formatRelativeTime(now + 5 * min, now, Locale.US))
        assertEquals("1m ago", formatRelativeTime(now - min, now, Locale.US))
        assertEquals("59m ago", formatRelativeTime(now - 59 * min, now, Locale.US))
        assertEquals("23h ago", formatRelativeTime(now - (24 * 60 - 1) * min, now, Locale.US))
        assertEquals("6d ago", formatRelativeTime(now - 6 * 24 * 60 * min, now, Locale.US))
        assertEquals("Nov 8", formatRelativeTime(now - 7 * 24 * 60 * min, now, Locale.US))
        assertEquals("Dec 30, 2025", formatRelativeTime(now - 320L * 24 * 60 * min, now, Locale.US))
    }
}
