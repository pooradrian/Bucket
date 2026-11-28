package com.bucket.debug

import com.bucket.data.settings.AppSettings
import com.bucket.data.settings.withPreset
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class ParsedFlags(val positional: List<String>, val flags: Map<String, String>)

object DebuggerArgs {
    fun parseArgs(input: String): List<String> {
        val args = mutableListOf<String>()
        val current = StringBuilder()
        var inQuote = false
        var quoteChar = '\u0000'
        for (ch in input) {
            if (inQuote) {
                if (ch == quoteChar) inQuote = false else current.append(ch)
            } else if (ch == '"' || ch == '\'') {
                inQuote = true
                quoteChar = ch
            } else if (ch == ' ') {
                if (current.isNotEmpty()) {
                    args += current.toString()
                    current.setLength(0)
                }
            } else {
                current.append(ch)
            }
        }
        if (current.isNotEmpty()) args += current.toString()
        return args
    }

    fun parseFlags(args: List<String>): ParsedFlags {
        val positional = mutableListOf<String>()
        val flags = LinkedHashMap<String, String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            if (a.startsWith("--") && a.length > 2) {
                val next = args.getOrNull(i + 1)
                if (next != null && !next.startsWith("--")) {
                    flags[a.drop(2).lowercase()] = next
                    i += 2
                    continue
                } else {
                    flags[a.drop(2).lowercase()] = ""
                }
            } else {
                positional += a
            }
            i++
        }
        return ParsedFlags(positional, flags)
    }

    val SETTING_KEYS: List<String> = listOf(
        "themeMode",
        "bgPrimary", "bgSecondary", "bgPill", "borderPrimary",
        "textPrimary", "textSecondary", "textMuted", "accentColor", "userBubbleBg", "dangerColor",
        "cardRadius", "pillRadius", "bubbleRadius", "inputRadius", "bubbleMaxWidth",
        "fontSizeBody", "fontSizeHeader", "fontSizeTab", "bottomBarPad", "sideBtnSize", "sendBtnSize", "carouselAnimMs",
        "showCharacterIcons", "showGroupCharNames", "showThinking", "showRag",
        "showContextUsage", "showContextPercent", "dynamicIcon", "forceItalic",
        "debugLogging", "notificationMode", "notificationSound", "messageEditMode", "textBoxMode",
    )

    fun resolveSettingKey(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val lower = raw.lowercase()
        return SETTING_KEYS.firstOrNull { it.lowercase() == lower }
    }

    fun settingValue(s: AppSettings, key: String): Any = when (key) {
        "themeMode" -> s.themeMode
        "bgPrimary" -> s.bgPrimary
        "bgSecondary" -> s.bgSecondary
        "bgPill" -> s.bgPill
        "borderPrimary" -> s.borderPrimary
        "textPrimary" -> s.textPrimary
        "textSecondary" -> s.textSecondary
        "textMuted" -> s.textMuted
        "accentColor" -> s.accentColor
        "userBubbleBg" -> s.userBubbleBg
        "dangerColor" -> s.dangerColor
        "cardRadius" -> s.cardRadius
        "pillRadius" -> s.pillRadius
        "bubbleRadius" -> s.bubbleRadius
        "inputRadius" -> s.inputRadius
        "bubbleMaxWidth" -> s.bubbleMaxWidth
        "fontSizeBody" -> s.fontSizeBody
        "fontSizeHeader" -> s.fontSizeHeader
        "fontSizeTab" -> s.fontSizeTab
        "bottomBarPad" -> s.bottomBarPad
        "sideBtnSize" -> s.sideBtnSize
        "sendBtnSize" -> s.sendBtnSize
        "carouselAnimMs" -> s.carouselAnimMs
        "showCharacterIcons" -> s.showCharacterIcons
        "showGroupCharNames" -> s.showGroupCharNames
        "showThinking" -> s.showThinking
        "showRag" -> s.showRag
        "showContextUsage" -> s.showContextUsage
        "showContextPercent" -> s.showContextPercent
        "dynamicIcon" -> s.dynamicIcon
        "forceItalic" -> s.forceItalic
        "debugLogging" -> s.debugLogging
        "notificationMode" -> s.notificationMode
        "notificationSound" -> s.notificationSound
        "messageEditMode" -> s.messageEditMode
        "textBoxMode" -> s.textBoxMode
        else -> ""
    }

    fun applySettingValue(current: AppSettings, key: String, value: String): Result<AppSettings> {
        val defaults = AppSettings.DEFAULT.withPreset(current.themeMode)
        if (key == "themeMode") {
            val mode = if (value.lowercase() == "default") "dark" else value
            if (mode != "dark" && mode != "light") return Result.failure(IllegalArgumentException("themeMode takes dark or light"))
            return Result.success(current.withPreset(mode))
        }
        val prev = settingValue(current, key)
        val raw = if (value.lowercase() == "default") settingValue(defaults, key).toString() else value
        if (prev is Boolean && raw != "true" && raw != "false") {
            return Result.failure(IllegalArgumentException("$key takes true or false"))
        }
        if (prev is Number) {
            val parsed = raw.trim().toDoubleOrNull()
            if (raw.isBlank() || parsed == null || !parsed.isFinite()) {
                return Result.failure(IllegalArgumentException("$key takes a number"))
            }
        }
        val obj = settingsToJson(current).toMutableMap()
        obj[key] = when (prev) {
            is Boolean -> JsonPrimitive(raw == "true")
            is Number -> JsonPrimitive(raw.toDouble())
            else -> JsonPrimitive(raw)
        }
        val next = AppSettings.parse(JsonObject(obj))
        if (prev is String && settingValue(next, key).toString() != raw) {
            return Result.failure(IllegalArgumentException("invalid value for $key: $value"))
        }
        return Result.success(next)
    }

    private fun settingsToJson(s: AppSettings): JsonObject = buildJsonObject {
        for (k in SETTING_KEYS) {
            when (val v = settingValue(s, k)) {
                is Boolean -> put(k, v)
                is Number -> put(k, v.toDouble())
                else -> put(k, v.toString())
            }
        }
    }
}
