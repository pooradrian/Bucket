package com.bucket.ui

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

fun formatRelativeTime(timestamp: Long, now: Long = System.currentTimeMillis(), locale: Locale = Locale.getDefault()): String {
    val minutes = Math.floorDiv(now - timestamp, 60_000L)
    if (minutes < 1) return "now"
    if (minutes < 60) return "${minutes}m ago"
    val hours = minutes / 60
    if (hours < 24) return "${hours}h ago"
    val days = hours / 24
    if (days < 7) return "${days}d ago"
    val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
    val year = cal.get(Calendar.YEAR)
    cal.timeInMillis = now
    val pattern = if (year == cal.get(Calendar.YEAR)) "MMM d" else "MMM d, yyyy"
    return SimpleDateFormat(pattern, locale).format(Date(timestamp))
}
