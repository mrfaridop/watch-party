package com.watchparty.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Colors = darkColorScheme(
    primary = Color(0xFF25D366),
    onPrimary = Color(0xFF052E16),
    primaryContainer = Color(0xFF10371F),
    onPrimaryContainer = Color(0xFFB8F5CC),
    secondary = Color(0xFF53BDEB),
    onSecondary = Color(0xFF03212E),
    background = Color(0xFF0B141A),
    onBackground = Color(0xFFE9EDEF),
    surface = Color(0xFF111B21),
    onSurface = Color(0xFFE9EDEF),
    surfaceVariant = Color(0xFF1F2C34),
    onSurfaceVariant = Color(0xFF8696A0),
    outline = Color(0xFF2A3942),
    error = Color(0xFFF15C6D),
)

@Composable
fun WatchPartyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
