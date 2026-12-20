package com.bucket.data.settings

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

data class AppSettings(
    val bgPrimary: String = "#000000",
    val bgSecondary: String = "#111111",
    val bgPill: String = "#111111",
    val borderPrimary: String = "#333333",
    val textPrimary: String = "#FFFFFF",
    val textSecondary: String = "#AAAAAA",
    val textMuted: String = "#888888",
    val accentColor: String = "#FFFFFF",
    val userBubbleBg: String = "#1a1a1a",
    val dynamicIcon: Boolean = false,
    val dangerColor: String = "#cc3333",
    val cardRadius: Double = 12.0,
    val pillRadius: Double = 50.0,
    val bubbleRadius: Double = 16.0,
    val bubbleMaxWidth: Double = 72.0,
    val fontSizeBody: Double = 15.0,
    val fontSizeHeader: Double = 17.0,
    val fontSizeTab: Double = 15.0,
    val bottomBarPad: Double = 0.0,
    val sideBtnSize: Double = 44.0,
    val inputRadius: Double = 12.0,
    val sendBtnSize: Double = 38.0,
    val carouselAnimMs: Double = 1000.0,
    val showCharacterIcons: Boolean = true,
    val showGroupCharNames: String = "both",
    val showThinking: Boolean = true,
    val showRag: Boolean = true,
    val showContextUsage: Boolean = true,
    val showContextPercent: Boolean = true,
    val forceItalic: Boolean = false,
    val themeMode: String = "dark",
    val material3Theme: Boolean = false,
    val debugLogging: Boolean = false,
    val notificationMode: String = "off",
    val notificationSound: String = "",
    val messageEditMode: String = "carousel",
    val textBoxMode: String = "stretch",
) {
    companion object {
        val DEFAULT = AppSettings()

        val RANGES: Map<String, ClosedFloatingPointRange<Double>> = mapOf(
            "cardRadius" to 0.0..60.0,
            "pillRadius" to 0.0..100.0,
            "bubbleRadius" to 0.0..60.0,
            "inputRadius" to 0.0..60.0,
            "bubbleMaxWidth" to 10.0..100.0,
            "fontSizeBody" to 8.0..40.0,
            "fontSizeHeader" to 8.0..48.0,
            "fontSizeTab" to 8.0..40.0,
            "bottomBarPad" to 0.0..200.0,
            "sideBtnSize" to 24.0..96.0,
            "sendBtnSize" to 24.0..96.0,
            "carouselAnimMs" to 0.0..5000.0,
        )

        private val json = Json { ignoreUnknownKeys = true }

        fun parse(raw: String?): AppSettings {
            if (raw.isNullOrBlank()) return DEFAULT
            val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return DEFAULT
            return parse(obj)
        }

        fun parse(saved: JsonObject): AppSettings {
            val d = DEFAULT
            fun num(key: String, def: Double): Double {
                val el = saved[key] ?: return def
                val n = numberOf(el) ?: return def
                val r = RANGES.getValue(key)
                return n.coerceIn(r.start, r.endInclusive)
            }
            fun flag(key: String, absentDefault: Boolean): Boolean {
                val el = saved[key] ?: return absentDefault
                return isTrue(el)
            }
            fun str(key: String, def: String): String =
                (saved[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: def
            fun oneOf(key: String, allowed: Set<String>, def: String): String =
                str(key, def).takeIf { it in allowed } ?: def

            return AppSettings(
                bgPrimary = str("bgPrimary", d.bgPrimary),
                bgSecondary = str("bgSecondary", d.bgSecondary),
                bgPill = str("bgPill", d.bgPill),
                borderPrimary = str("borderPrimary", d.borderPrimary),
                textPrimary = str("textPrimary", d.textPrimary),
                textSecondary = str("textSecondary", d.textSecondary),
                textMuted = str("textMuted", d.textMuted),
                accentColor = str("accentColor", d.accentColor),
                userBubbleBg = str("userBubbleBg", d.userBubbleBg),
                dangerColor = str("dangerColor", d.dangerColor),
                // 1.x quirk: false unless explicitly true, even though the default is true.
                showCharacterIcons = flag("showCharacterIcons", absentDefault = false),
                forceItalic = flag("forceItalic", absentDefault = false),
                dynamicIcon = flag("dynamicIcon", absentDefault = false),
                material3Theme = flag("material3Theme", absentDefault = false),
                debugLogging = flag("debugLogging", absentDefault = false),
                showThinking = flag("showThinking", d.showThinking),
                showRag = flag("showRag", d.showRag),
                showContextUsage = flag("showContextUsage", d.showContextUsage),
                showContextPercent = flag("showContextPercent", d.showContextPercent),
                cardRadius = num("cardRadius", d.cardRadius),
                pillRadius = num("pillRadius", d.pillRadius),
                bubbleRadius = num("bubbleRadius", d.bubbleRadius),
                bubbleMaxWidth = num("bubbleMaxWidth", d.bubbleMaxWidth),
                fontSizeBody = num("fontSizeBody", d.fontSizeBody),
                fontSizeHeader = num("fontSizeHeader", d.fontSizeHeader),
                fontSizeTab = num("fontSizeTab", d.fontSizeTab),
                bottomBarPad = num("bottomBarPad", d.bottomBarPad),
                sideBtnSize = num("sideBtnSize", d.sideBtnSize),
                inputRadius = num("inputRadius", d.inputRadius),
                sendBtnSize = num("sendBtnSize", d.sendBtnSize),
                carouselAnimMs = num("carouselAnimMs", d.carouselAnimMs),
                showGroupCharNames = oneOf("showGroupCharNames", setOf("avatar", "both", "name"), "both"),
                notificationMode = oneOf("notificationMode", setOf("vibrate", "sound", "both"), "off"),
                notificationSound = str("notificationSound", ""),
                messageEditMode = oneOf("messageEditMode", setOf("inline"), "carousel"),
                textBoxMode = oneOf("textBoxMode", setOf("scroll"), "stretch"),
                themeMode = oneOf("themeMode", setOf("light"), "dark"),
            )
        }

        /** JS `Number(x)` for the shapes settings actually hold: numbers, numeric strings, booleans. */
        private fun numberOf(el: JsonElement): Double? {
            val p = el as? JsonPrimitive ?: return null
            if (!p.isString) {
                p.booleanOrNull?.let { return if (it) 1.0 else 0.0 }
                return p.doubleOrNull?.takeIf { it.isFinite() }
            }
            val s = p.content.trim()
            if (s.isEmpty()) return 0.0 // Number('') === 0
            return s.toDoubleOrNull()?.takeIf { it.isFinite() }
        }

        private fun isTrue(el: JsonElement): Boolean {
            val p = el as? JsonPrimitive ?: return false
            return if (p.isString) p.content == "true" else p.booleanOrNull == true
        }
    }
}

object CssColor {
    fun parse(input: String): Long? {
        val s = input.trim().lowercase()
        if (s.startsWith("#")) {
            val h = s.substring(1)
            if (!h.all { it.isDigit() || it in 'a'..'f' }) return null
            fun ch(c: Char) = Character.digit(c, 16).toLong()
            return when (h.length) {
                3 -> argb(0xff, ch(h[0]) * 17, ch(h[1]) * 17, ch(h[2]) * 17)
                4 -> argb(ch(h[3]) * 17, ch(h[0]) * 17, ch(h[1]) * 17, ch(h[2]) * 17)
                6 -> 0xff000000L or h.toLong(16)
                8 -> { val v = h.toLong(16); ((v and 0xff) shl 24) or (v ushr 8) } // CSS #rrggbbaa
                else -> null
            }
        }
        Regex("""rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)\s*(?:,\s*([\d.]+)\s*)?\)""").matchEntire(s)?.let { m ->
            val (r, g, b) = m.destructured
            val a = m.groupValues[4].takeIf { it.isNotEmpty() }?.toDoubleOrNull() ?: 1.0
            return argb(
                (a.coerceIn(0.0, 1.0) * 255).toLong(),
                r.toDouble().toLong().coerceIn(0, 255),
                g.toDouble().toLong().coerceIn(0, 255),
                b.toDouble().toLong().coerceIn(0, 255),
            )
        }
        return NAMED[s]
    }

    private fun argb(a: Long, r: Long, g: Long, b: Long) = (a shl 24) or (r shl 16) or (g shl 8) or b

    private val NAMED = mapOf(
        "black" to 0xff000000L, "white" to 0xffffffffL, "red" to 0xffff0000L, "green" to 0xff008000L,
        "blue" to 0xff0000ffL, "gray" to 0xff808080L, "grey" to 0xff808080L, "transparent" to 0x00000000L,
    )
}
