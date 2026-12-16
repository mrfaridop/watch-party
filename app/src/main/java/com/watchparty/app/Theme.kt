package com.watchparty.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * DuoCall-style palette: WhatsApp light home / chat, dark call-style room.
 * Keeping the same green accents and surface colours makes both apps feel
 * like one family without reusing DuoCall's HTML shell.
 */
object Wa {
    val Green = Color(0xFF00A884)
    val GreenDark = Color(0xFF008069)
    val GreenDeep = Color(0xFF075E54)
    val Mint = Color(0xFFE3F7F0)
    val LightBg = Color(0xFFF6F7F9)
    val LightCard = Color(0xFFFFFFFF)
    val LightField = Color(0xFFF1F3F6)
    val LightLine = Color(0xFFE6EBF0)
    val Ink = Color(0xFF101820)
    val Muted = Color(0xFF647480)
    val Hint = Color(0xFF8C9AA6)
    val OutLight = Color(0xFFD9FDD3)
    val DarkBg = Color(0xFF090E13)
    val DarkHeader = Color(0xFF10171E)
    val DarkCard = Color(0xFF1A232C)
    val DarkLine = Color(0xFF263340)
    val DarkText = Color(0xFFEDF1F5)
    val DarkMuted = Color(0xFF8A99A8)
    val OutDark = Color(0xFF005C4B)
    val InDark = Color(0xFF1A232C)
    val Sky = Color(0xFF53BDEB)
    val Amber = Color(0xFFF5A623)
    val Red = Color(0xFFE53950)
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
    primary = Wa.Green,
    onPrimary = Color.White,
    primaryContainer = Wa.Mint,
    onPrimaryContainer = Wa.GreenDark,
    secondary = Wa.GreenDark,
    onSecondary = Color.White,
    background = Wa.LightBg,
    onBackground = Wa.Ink,
    surface = Wa.LightCard,
    onSurface = Wa.Ink,
    surfaceVariant = Wa.LightLine,
    onSurfaceVariant = Wa.Muted,
    outline = Color(0xFFD8DEE3),
    error = Wa.Red,
)

private val DarkColors = darkColorScheme(
    primary = Wa.Green,
    onPrimary = Color(0xFF052E16),
    primaryContainer = Color(0xFF10371F),
    onPrimaryContainer = Color(0xFFB8F5CC),
    secondary = Wa.Sky,
    onSecondary = Color(0xFF03212E),
    background = Wa.DarkBg,
    onBackground = Wa.DarkText,
    surface = Wa.DarkHeader,
    onSurface = Wa.DarkText,
    surfaceVariant = Wa.DarkCard,
    onSurfaceVariant = Wa.DarkMuted,
    outline = Wa.DarkLine,
    error = Color(0xFFF15C6D),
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
    card = Color(0xFF0F171F),
    cardElevated = Wa.DarkCard,
    field = Color(0xFF141E26),
    line = Wa.DarkLine,
    ink = Wa.DarkText,
    muted = Wa.DarkMuted,
    hint = Color(0xFF6B7C8A),
    outBubble = Wa.OutDark,
    inBubble = Wa.InDark,
    outMeta = Color(0xFF8CD9BF),
    navBar = Color(0xFF0C1319),
    navIndicator = Color(0xFF103729),
    accent = Wa.Green,
    accentSoft = Color(0x2800A884),
    sky = Wa.Sky,
    danger = Color(0xFFFF7A8A),
    amber = Wa.Amber,
)

private val LightWpColors = WpColors(
    isDark = false,
    bg = Wa.LightBg,
    header = Wa.LightCard,
    card = Wa.LightCard,
    cardElevated = Color(0xFFFAFBFC),
    field = Wa.LightField,
    line = Wa.LightLine,
    ink = Wa.Ink,
    muted = Wa.Muted,
    hint = Wa.Hint,
    outBubble = Wa.OutLight,
    inBubble = Wa.LightCard,
    outMeta = Color(0xFF4F7A5E),
    navBar = Color(0xFFFFFFFF),
    navIndicator = Color(0xFFD8FDD2),
    accent = Wa.GreenDark,
    accentSoft = Wa.Mint,
    sky = Color(0xFF0284C7),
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
