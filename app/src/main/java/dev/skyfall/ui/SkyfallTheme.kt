package dev.skyfall.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Ink = Color(0xFF1C1B19)
private val Paper = Color(0xFFF7F6F3)
private val Teal = Color(0xFF0F6E6B)
private val Clay = Color(0xFF8C4A32)

private val scheme = lightColorScheme(
    primary = Teal,
    onPrimary = Paper,
    secondary = Clay,
    onSecondary = Paper,
    background = Paper,
    onBackground = Ink,
    surface = Color.White,
    onSurface = Ink,
    surfaceVariant = Color(0xFFE7E2D8),
    onSurfaceVariant = Color(0xFF5C574E),
    error = Color(0xFF9C2F2F),
)

@Composable
fun SkyfallTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
