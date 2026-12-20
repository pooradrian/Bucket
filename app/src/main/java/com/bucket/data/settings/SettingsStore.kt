package com.bucket.data.settings

import com.bucket.data.db.KvDao
import com.bucket.data.db.KvEntity
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

data class ThemePreset(
    val bgPrimary: String,
    val bgSecondary: String,
    val bgPill: String,
    val borderPrimary: String,
    val textPrimary: String,
    val textSecondary: String,
    val textMuted: String,
    val accentColor: String,
    val userBubbleBg: String,
    val dynamicIcon: Boolean,
)

val DARK_THEME_PRESET = ThemePreset(
    bgPrimary = "#000000",
    bgSecondary = "#111111",
    bgPill = "#111111",
    borderPrimary = "#333333",
    textPrimary = "#FFFFFF",
    textSecondary = "#AAAAAA",
    textMuted = "#888888",
    accentColor = "#FFFFFF",
    userBubbleBg = "#1a1a1a",
    dynamicIcon = false,
)

val LIGHT_THEME_PRESET = ThemePreset(
    bgPrimary = "#F5F5F5",
    bgSecondary = "#FFFFFF",
    bgPill = "#E8E8E8",
    borderPrimary = "#D0D0D0",
    textPrimary = "#111111",
    textSecondary = "#555555",
    textMuted = "#999999",
    accentColor = "#333333",
    userBubbleBg = "#DCF8C6",
    dynamicIcon = false,
)

fun themePreset(mode: String): ThemePreset =
    if (mode == "light") LIGHT_THEME_PRESET else DARK_THEME_PRESET

fun AppSettings.withPreset(mode: String): AppSettings {
    val p = themePreset(mode)
    return copy(
        themeMode = if (mode == "light") "light" else "dark",
        bgPrimary = p.bgPrimary,
        bgSecondary = p.bgSecondary,
        bgPill = p.bgPill,
        borderPrimary = p.borderPrimary,
        textPrimary = p.textPrimary,
        textSecondary = p.textSecondary,
        textMuted = p.textMuted,
        accentColor = p.accentColor,
        userBubbleBg = p.userBubbleBg,
        dynamicIcon = p.dynamicIcon,
    )
}

/** Merges updated fields into the existing `kv_store['settings']` JSON so unknown keys survive. */
class SettingsStore(
    private val kv: KvDao,
    private val onLog: (String, Map<String, Any?>) -> Unit = { _, _ -> },
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun load(): AppSettings = AppSettings.parse(kv.get(SETTINGS_KEY))

    suspend fun save(settings: AppSettings) {
        val current = kv.get(SETTINGS_KEY)
            ?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            ?: JsonObject(emptyMap())
        val merged = LinkedHashMap<String, JsonElement>(current)
        merged["bgPrimary"] = JsonPrimitive(settings.bgPrimary)
        merged["bgSecondary"] = JsonPrimitive(settings.bgSecondary)
        merged["bgPill"] = JsonPrimitive(settings.bgPill)
        merged["borderPrimary"] = JsonPrimitive(settings.borderPrimary)
        merged["textPrimary"] = JsonPrimitive(settings.textPrimary)
        merged["textSecondary"] = JsonPrimitive(settings.textSecondary)
        merged["textMuted"] = JsonPrimitive(settings.textMuted)
        merged["accentColor"] = JsonPrimitive(settings.accentColor)
        merged["userBubbleBg"] = JsonPrimitive(settings.userBubbleBg)
        merged["dangerColor"] = JsonPrimitive(settings.dangerColor)
        merged["cardRadius"] = numPrimitive(settings.cardRadius)
        merged["pillRadius"] = numPrimitive(settings.pillRadius)
        merged["bubbleRadius"] = numPrimitive(settings.bubbleRadius)
        merged["bubbleMaxWidth"] = numPrimitive(settings.bubbleMaxWidth)
        merged["fontSizeBody"] = numPrimitive(settings.fontSizeBody)
        merged["fontSizeHeader"] = numPrimitive(settings.fontSizeHeader)
        merged["fontSizeTab"] = numPrimitive(settings.fontSizeTab)
        merged["bottomBarPad"] = numPrimitive(settings.bottomBarPad)
        merged["sideBtnSize"] = numPrimitive(settings.sideBtnSize)
        merged["inputRadius"] = numPrimitive(settings.inputRadius)
        merged["sendBtnSize"] = numPrimitive(settings.sendBtnSize)
        merged["carouselAnimMs"] = numPrimitive(settings.carouselAnimMs)
        merged["showCharacterIcons"] = JsonPrimitive(settings.showCharacterIcons)
        merged["showGroupCharNames"] = JsonPrimitive(settings.showGroupCharNames)
        merged["showThinking"] = JsonPrimitive(settings.showThinking)
        merged["showRag"] = JsonPrimitive(settings.showRag)
        merged["showContextUsage"] = JsonPrimitive(settings.showContextUsage)
        merged["showContextPercent"] = JsonPrimitive(settings.showContextPercent)
        merged["dynamicIcon"] = JsonPrimitive(settings.dynamicIcon)
        merged["forceItalic"] = JsonPrimitive(settings.forceItalic)
        merged["themeMode"] = JsonPrimitive(settings.themeMode)
        merged["material3Theme"] = JsonPrimitive(settings.material3Theme)
        merged["debugLogging"] = JsonPrimitive(settings.debugLogging)
        merged["notificationMode"] = JsonPrimitive(settings.notificationMode)
        merged["notificationSound"] = JsonPrimitive(settings.notificationSound)
        merged["messageEditMode"] = JsonPrimitive(settings.messageEditMode)
        merged["textBoxMode"] = JsonPrimitive(settings.textBoxMode)
        kv.put(KvEntity(SETTINGS_KEY, JsonObject(merged).toString()))
        onLog("settings_changed", mapOf("changedKeys" to 1))
    }

    private fun numPrimitive(v: Double): JsonPrimitive =
        if (v == Math.floor(v) && Math.abs(v) < 1e15) JsonPrimitive(v.toLong()) else JsonPrimitive(v)

    companion object {
        const val SETTINGS_KEY = "settings"
    }
}

data class SharedTheme(val v: Int, val name: String?, val preset: ThemePreset)

@OptIn(ExperimentalEncodingApi::class)
object ThemeShare {
    private const val THEME_URL_SCHEME = "bucket://theme?t="
    private const val THEME_VERSION = 1
    private val json = Json { ignoreUnknownKeys = true }

    fun encodeUrl(settings: AppSettings, name: String? = null): String {
        val payload = buildJsonObject {
            put("v", THEME_VERSION)
            if (!name.isNullOrEmpty()) put("name", name)
            putJsonObject("preset") {
                put("bgPrimary", settings.bgPrimary)
                put("bgSecondary", settings.bgSecondary)
                put("bgPill", settings.bgPill)
                put("borderPrimary", settings.borderPrimary)
                put("textPrimary", settings.textPrimary)
                put("textSecondary", settings.textSecondary)
                put("textMuted", settings.textMuted)
                put("accentColor", settings.accentColor)
                put("userBubbleBg", settings.userBubbleBg)
                put("dynamicIcon", settings.dynamicIcon)
            }
        }.toString()
        val b64 = Base64.UrlSafe.encode(payload.toByteArray(Charsets.UTF_8)).trimEnd('=')
        return THEME_URL_SCHEME + b64
    }

    fun decodeUrl(url: String): SharedTheme? {
        val trimmed = url.trim()
        val idx = trimmed.indexOf(THEME_URL_SCHEME)
        if (idx == -1) return null
        var payload = trimmed.substring(idx + THEME_URL_SCHEME.length)
        val ws = payload.indexOfFirst { it.isWhitespace() }
        if (ws != -1) payload = payload.substring(0, ws)
        if (payload.isEmpty()) return null
        return runCatching {
            val padded = payload + "=".repeat((4 - payload.length % 4) % 4)
            val decoded = Base64.UrlSafe.decode(padded).toString(Charsets.UTF_8)
            val obj = json.parseToJsonElement(decoded) as? JsonObject ?: return@runCatching null
            val v = (obj["v"] as? JsonPrimitive)?.doubleOrNull?.toInt() ?: return@runCatching null
            val nameEl = obj["name"]
            if (nameEl != null && (nameEl !is JsonPrimitive || !nameEl.isString)) return@runCatching null
            val p = obj["preset"] as? JsonObject ?: return@runCatching null
            fun s(k: String): String? = (p[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val dyn = (p["dynamicIcon"] as? JsonPrimitive)?.booleanOrNull ?: return@runCatching null
            SharedTheme(
                v = v,
                name = nameEl?.content,
                preset = ThemePreset(
                    bgPrimary = s("bgPrimary") ?: return@runCatching null,
                    bgSecondary = s("bgSecondary") ?: return@runCatching null,
                    bgPill = s("bgPill") ?: return@runCatching null,
                    borderPrimary = s("borderPrimary") ?: return@runCatching null,
                    textPrimary = s("textPrimary") ?: return@runCatching null,
                    textSecondary = s("textSecondary") ?: return@runCatching null,
                    textMuted = s("textMuted") ?: return@runCatching null,
                    accentColor = s("accentColor") ?: return@runCatching null,
                    userBubbleBg = s("userBubbleBg") ?: return@runCatching null,
                    dynamicIcon = dyn,
                ),
            )
        }.getOrNull()
    }

    fun apply(settings: AppSettings, theme: SharedTheme): AppSettings = settings.copy(
        bgPrimary = theme.preset.bgPrimary,
        bgSecondary = theme.preset.bgSecondary,
        bgPill = theme.preset.bgPill,
        borderPrimary = theme.preset.borderPrimary,
        textPrimary = theme.preset.textPrimary,
        textSecondary = theme.preset.textSecondary,
        textMuted = theme.preset.textMuted,
        accentColor = theme.preset.accentColor,
        userBubbleBg = theme.preset.userBubbleBg,
        dynamicIcon = theme.preset.dynamicIcon,
    )
}
