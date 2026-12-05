package org.opensource.turnback.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Accent = Color(0xFF10B981)
private val Alert = Color(0xFFDC2626)

private val Dark = darkColorScheme(
    primary = Accent,
    onPrimary = Color.Black,
    secondary = Color(0xFF60A5FA),
    secondaryContainer = Color(0xFF064E3B), // selected chips
    onSecondaryContainer = Color.White,
    error = Alert,
    background = Color.Black,
    surface = Color(0xFF111111),
    surfaceVariant = Color(0xFF1E1E1E),
    onBackground = Color.White,
    onSurface = Color.White,
)

private val Light = lightColorScheme(
    primary = Color(0xFF047857),
    onPrimary = Color.White,
    secondary = Color(0xFF2563EB),
    secondaryContainer = Color(0xFFD1FAE5), // selected chips
    onSecondaryContainer = Color(0xFF064E3B),
    error = Alert,
)

/** High-contrast theme: black (OLED) in dark mode, readable in sunlight in light mode. */
@Composable
fun TurnBackTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
