package com.watchparty.app

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Unified Style 2 ("Quiet iOS Glass") palette:
 * Deep charcoal-obsidian & cool frosted light surfaces paired with calm iOS Blue accents.
 */
object Wa {
    val Accent = Color(0xFF0A84FF)
    val AccentDeep = Color(0xFF005FC4)
    val AccentLight = Color(0xFF007AFF)
    val Green = Color(0xFF30D158)
    val GreenDark = Color(0xFF248A3D)
    val GreenDeep = Color(0xFF1A5E2B)
    val Mint = Color(0xFFE2EEFF)
    val LightBg = Color(0xFFEEF2F7)
    val LightCard = Color(0xD9FFFFFF)
    val LightField = Color(0xFFE3E9F1)
    val LightLine = Color(0x1C0F172A)
    val Ink = Color(0xFF0F172A)
    val Muted = Color(0xFF5B6574)
    val Hint = Color(0xFF8590A0)
    val OutLight = Color(0xFFDCEBFF)
    val DarkBg = Color(0xFF0D1015)
    val DarkHeader = Color(0xF0141820)
    val DarkCard = Color(0xFF161B23)
    val DarkLine = Color(0x1EFFFFFF)
    val DarkText = Color(0xFFF5F7FA)
    val DarkMuted = Color(0xFF8F98A6)
    val OutDark = Color(0xFF0A84FF)
    val InDark = Color(0xFF1A2029)
    val Sky = Color(0xFF64B5FF)
    val Amber = Color(0xFFFF9F0A)
    val Red = Color(0xFFFF453A)
}

val Jakarta = FontFamily(
    Font(R.font.jakarta_regular, FontWeight.Normal),
    Font(R.font.jakarta_medium, FontWeight.Medium),
    Font(R.font.jakarta_semibold, FontWeight.SemiBold),
    Font(R.font.jakarta_bold, FontWeight.Bold),
)

private val AppTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.Bold,
        fontSize = 30.sp, lineHeight = 38.sp, letterSpacing = (-0.4).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.Bold,
        fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.4).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.Bold,
        fontSize = 22.sp, lineHeight = 28.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp, lineHeight = 25.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp, lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp, lineHeight = 19.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp, lineHeight = 19.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp, lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.Medium,
        fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = Jakarta, fontWeight = FontWeight.Bold,
        fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.8.sp,
    ),
)

private val LightColors = lightColorScheme(
    primary = Wa.AccentLight,
    onPrimary = Color.White,
    primaryContainer = Wa.Mint,
    onPrimaryContainer = Wa.AccentDeep,
    secondary = Wa.Accent,
    onSecondary = Color.White,
    background = Wa.LightBg,
    onBackground = Wa.Ink,
    surface = Color.White,
    onSurface = Wa.Ink,
    surfaceVariant = Wa.LightField,
    onSurfaceVariant = Wa.Muted,
    outline = Color(0xFFD0D8E3),
    error = Wa.Red,
)

private val DarkColors = darkColorScheme(
    primary = Wa.Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF142A45),
    onPrimaryContainer = Color(0xFFD6E9FF),
    secondary = Wa.Sky,
    onSecondary = Color(0xFF061626),
    background = Wa.DarkBg,
    onBackground = Wa.DarkText,
    surface = Color(0xFF141820),
    onSurface = Wa.DarkText,
    surfaceVariant = Wa.DarkCard,
    onSurfaceVariant = Wa.DarkMuted,
    outline = Color(0xFF28303D),
    error = Wa.Red,
)

@Immutable
data class WpColors(
    val isDark: Boolean,
    val bg: Color,
    val header: Color,
    val card: Color,
    val cardElevated: Color,
    val field: Color,
    val line: Color,
    val ink: Color,
    val muted: Color,
    val hint: Color,
    val outBubble: Color,
    val inBubble: Color,
    val outMeta: Color,
    val navBar: Color,
    val navIndicator: Color,
    val accent: Color,
    val accentSoft: Color,
    val sky: Color,
    val danger: Color,
    val amber: Color,
)

private val DarkWpColors = WpColors(
    isDark = true,
    bg = Wa.DarkBg,
    header = Wa.DarkHeader,
    card = Color(0x14FFFFFF),
    cardElevated = Wa.DarkCard,
    field = Color(0x14FFFFFF),
    line = Wa.DarkLine,
    ink = Wa.DarkText,
    muted = Wa.DarkMuted,
    hint = Color(0xFF667080),
    outBubble = Wa.OutDark,
    inBubble = Wa.InDark,
    outMeta = Color(0xFFD6E9FF),
    navBar = Color(0xCC161A22),
    navIndicator = Color(0x280A84FF),
    accent = Wa.Accent,
    accentSoft = Color(0x240A84FF),
    sky = Wa.Sky,
    danger = Wa.Red,
    amber = Wa.Amber,
)

private val LightWpColors = WpColors(
    isDark = false,
    bg = Wa.LightBg,
    header = Color(0xFAFFFFFF),
    card = Wa.LightCard,
    cardElevated = Color(0xFFFFFFFF),
    field = Wa.LightField,
    line = Wa.LightLine,
    ink = Wa.Ink,
    muted = Wa.Muted,
    hint = Wa.Hint,
    outBubble = Wa.OutLight,
    inBubble = Color.White,
    outMeta = Color(0xFF2E5C94),
    navBar = Color(0xE6F8FAFD),
    navIndicator = Color(0x22007AFF),
    accent = Wa.AccentLight,
    accentSoft = Color(0x1F007AFF),
    sky = Wa.Accent,
    danger = Wa.Red,
    amber = Color(0xFFD97706),
)

val LocalWpColors = staticCompositionLocalOf { DarkWpColors }

val TabularNumStyle = TextStyle(fontFeatureSettings = "tnum")

object ThemeMode {
    const val SYSTEM = 0
    const val DARK = 1
    const val LIGHT = 2

    fun coerce(value: Int): Int = value.coerceIn(SYSTEM, LIGHT)
    @StringRes
    fun labelRes(mode: Int): Int = when (coerce(mode)) {
        LIGHT -> R.string.theme_light
        DARK -> R.string.theme_dark
        else -> R.string.theme_system
    }

    @Composable
    fun localizedLabel(mode: Int): String = stringResource(labelRes(mode))

    fun label(mode: Int): String = when (coerce(mode)) {
        LIGHT -> "Light"
        DARK -> "Dark"
        else -> "System"
    }
}

@Composable
fun WatchPartyTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    val wpColors = if (darkTheme) DarkWpColors else LightWpColors
    CompositionLocalProvider(LocalWpColors provides wpColors) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = AppTypography,
            content = content,
        )
    }
}
