package com.watchparty.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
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
    val Mint = Color(0xFFD9F3E9)
    val LightBg = Color(0xFFF0F2F5)
    val LightCard = Color(0xFFFFFFFF)
    val LightLine = Color(0xFFE9EDEF)
    val Ink = Color(0xFF111B21)
    val Muted = Color(0xFF667781)
    val Hint = Color(0xFF8696A0)
    val OutLight = Color(0xFFD9FDD3)
    val DarkBg = Color(0xFF0B141A)
    val DarkHeader = Color(0xFF111B21)
    val DarkCard = Color(0xFF202C33)
    val DarkLine = Color(0xFF2A3942)
    val DarkText = Color(0xFFE9EDEF)
    val DarkMuted = Color(0xFF8696A0)
    val OutDark = Color(0xFF005C4B)
    val InDark = Color(0xFF202C33)
    val Sky = Color(0xFF53BDEB)
    val Amber = Color(0xFFF5A623)
    val Red = Color(0xFFEA0038)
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

@Composable
fun WatchPartyTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = AppTypography,
        content = content,
    )
}
