package dev.skyfall.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ivory = Color(0xFFF6F1E8)
private val IvoryDeep = Color(0xFFE7E0D4)
private val CardLight = Color(0xFFFBF7F1)
private val Ink = Color(0xFF2C2622)
private val InkSoft = Color(0xFF6E655C)
private val Terracotta = Color(0xFFC4654A)
private val TerracottaDeep = Color(0xFF8C4030)
private val Blush = Color(0xFFF3DDD4)
private val BlushInk = Color(0xFF5C2E22)
private val Line = Color(0xFFE4D9CC)

private val Night = Color(0xFF1C1916)
private val NightCard = Color(0xFF2A2521)
private val NightRaised = Color(0xFF332D28)
private val Cream = Color(0xFFF3EBE3)
private val CreamSoft = Color(0xFFC4B8AC)
private val Coral = Color(0xFFE2947E)
private val CoralInk = Color(0xFF3D1E16)
private val NightBlush = Color(0xFF5C3328)
private val NightBlushInk = Color(0xFFF8E4DC)
private val NightLine = Color(0xFF4A433C)

private val LightColors = lightColorScheme(
    primary = Terracotta,
    onPrimary = Color(0xFFFFF8F5),
    primaryContainer = Blush,
    onPrimaryContainer = BlushInk,
    secondary = TerracottaDeep,
    onSecondary = Color(0xFFFFF8F5),
    background = Ivory,
    onBackground = Ink,
    surface = CardLight,
    onSurface = Ink,
    surfaceVariant = IvoryDeep,
    onSurfaceVariant = InkSoft,
    surfaceContainer = IvoryDeep,
    surfaceContainerLow = CardLight,
    outline = Line,
    outlineVariant = Color(0xFFEDE4D8),
    error = Color(0xFFA33B32),
    onError = Color(0xFFFFF8F5),
)

private val DarkColors = darkColorScheme(
    primary = Coral,
    onPrimary = CoralInk,
    primaryContainer = NightBlush,
    onPrimaryContainer = NightBlushInk,
    secondary = Coral,
    onSecondary = CoralInk,
    background = Night,
    onBackground = Cream,
    surface = NightCard,
    onSurface = Cream,
    surfaceVariant = NightRaised,
    onSurfaceVariant = CreamSoft,
    surfaceContainer = NightRaised,
    surfaceContainerLow = NightCard,
    outline = NightLine,
    outlineVariant = Color(0xFF3A342E),
    error = Color(0xFFF0A8A0),
    onError = Color(0xFF3B1212),
)

private val Sans = FontFamily.SansSerif

private val SkyType = Typography(
    headlineMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.4).sp),
    headlineSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.2.sp),
)

private val SkyShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun SkyfallTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = SkyType,
        shapes = SkyShapes,
        content = content,
    )
}
