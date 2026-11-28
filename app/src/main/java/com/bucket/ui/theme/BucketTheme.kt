package com.bucket.ui.theme

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bucket.data.settings.AppSettings
import com.bucket.data.settings.CssColor

@Immutable
data class BucketColors(
    val bgPrimary: Color,
    val bgSecondary: Color,
    val bgPill: Color,
    val borderPrimary: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val userBubbleBg: Color,
    val danger: Color,
    val isDark: Boolean,
)

@Immutable
data class BucketDimens(
    val cardRadius: Dp,
    val pillRadius: Dp,
    val bubbleRadius: Dp,
    val inputRadius: Dp,
    val sideBtnSize: Dp,
    val sendBtnSize: Dp,
    val bottomBarPad: Dp,
    val bubbleMaxWidthFraction: Float,
    val fontBody: TextUnit,
    val fontHeader: TextUnit,
    val fontTab: TextUnit,
    val bodyLineHeight: TextUnit,
)

fun AppSettings.toColors(): BucketColors {
    val defaults = if (themeMode == "light") LIGHT_FALLBACK else AppSettings.DEFAULT
    fun c(value: String, fallback: String) = Color(CssColor.parse(value) ?: CssColor.parse(fallback)!!)
    return BucketColors(
        bgPrimary = c(bgPrimary, defaults.bgPrimary),
        bgSecondary = c(bgSecondary, defaults.bgSecondary),
        bgPill = c(bgPill, defaults.bgPill),
        borderPrimary = c(borderPrimary, defaults.borderPrimary),
        textPrimary = c(textPrimary, defaults.textPrimary),
        textSecondary = c(textSecondary, defaults.textSecondary),
        textMuted = c(textMuted, defaults.textMuted),
        accent = c(accentColor, defaults.accentColor),
        userBubbleBg = c(userBubbleBg, defaults.userBubbleBg),
        danger = c(dangerColor, defaults.dangerColor),
        isDark = themeMode != "light",
    )
}

fun AppSettings.toDimens() = BucketDimens(
    cardRadius = cardRadius.dp,
    pillRadius = pillRadius.dp,
    bubbleRadius = bubbleRadius.dp,
    inputRadius = inputRadius.dp,
    sideBtnSize = sideBtnSize.dp,
    sendBtnSize = sendBtnSize.dp,
    bottomBarPad = bottomBarPad.dp,
    bubbleMaxWidthFraction = (bubbleMaxWidth.coerceIn(10.0, 100.0) / 100.0).toFloat(),
    fontBody = fontSizeBody.sp,
    fontHeader = fontSizeHeader.sp,
    fontTab = fontSizeTab.sp,
    bodyLineHeight = Math.round(fontSizeBody * 4 / 3).toInt().sp,
)

private val LIGHT_FALLBACK = AppSettings(
    bgPrimary = "#F5F5F5", bgSecondary = "#FFFFFF", bgPill = "#E8E8E8", borderPrimary = "#D0D0D0",
    textPrimary = "#111111", textSecondary = "#555555", textMuted = "#999999", accentColor = "#333333",
    userBubbleBg = "#DCF8C6",
)

val LocalBucketColors = staticCompositionLocalOf { AppSettings.DEFAULT.toColors() }
val LocalBucketDimens = staticCompositionLocalOf { AppSettings.DEFAULT.toDimens() }
val LocalAppSettings = staticCompositionLocalOf { AppSettings.DEFAULT }

object Bucket {
    val colors: BucketColors @Composable get() = LocalBucketColors.current
    val dimens: BucketDimens @Composable get() = LocalBucketDimens.current
    val settings: AppSettings @Composable get() = LocalAppSettings.current
}

@Composable
fun BucketTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val colors = remember(settings) { settings.toColors() }
    val dimens = remember(settings) { settings.toDimens() }
    val scheme = if (colors.isDark) {
        darkColorScheme(
            primary = colors.accent, onPrimary = colors.bgPrimary, background = colors.bgPrimary,
            onBackground = colors.textPrimary, surface = colors.bgPrimary, onSurface = colors.textPrimary,
            surfaceVariant = colors.bgSecondary, onSurfaceVariant = colors.textSecondary,
            outline = colors.borderPrimary, error = colors.danger,
        )
    } else {
        lightColorScheme(
            primary = colors.accent, onPrimary = colors.bgPrimary, background = colors.bgPrimary,
            onBackground = colors.textPrimary, surface = colors.bgPrimary, onSurface = colors.textPrimary,
            surfaceVariant = colors.bgSecondary, onSurfaceVariant = colors.textSecondary,
            outline = colors.borderPrimary, error = colors.danger,
        )
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalBucketColors provides colors,
            LocalBucketDimens provides dimens,
            LocalAppSettings provides settings,
            LocalTextSelectionColors provides TextSelectionColors(colors.accent, colors.accent.copy(alpha = 0.3f)),
            content = content,
        )
    }
}
