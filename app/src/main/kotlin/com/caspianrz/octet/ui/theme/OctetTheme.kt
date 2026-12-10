package com.caspianrz.octet.ui.theme

import androidx.compose.material3.MaterialTheme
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

private val Night = Color(0xFF101010)
private val NightText = Color(0xFFEEEEEE)
private val NightSecondary = Color(0xFF999999)
private val NightDivider = Color(0xFF303030)
private val Day = Color(0xFFF6F5F1)
private val DayText = Color(0xFF151515)
private val DaySecondary = Color(0xFF666666)
private val DayDivider = Color(0xFFDDDDDD)

private val Dark = darkColorScheme(
    primary = NightText, onPrimary = Night,
    background = Night, onBackground = NightText,
    surface = Night, onSurface = NightText,
    surfaceVariant = Night, onSurfaceVariant = NightSecondary,
    surfaceTint = Color.Transparent, outline = NightSecondary, outlineVariant = NightDivider,
    secondary = NightSecondary, secondaryContainer = NightDivider, onSecondaryContainer = NightText,
    error = NightText,
)

private val Light = lightColorScheme(
    primary = DayText, onPrimary = Day,
    background = Day, onBackground = DayText,
    surface = Day, onSurface = DayText,
    surfaceVariant = Day, onSurfaceVariant = DaySecondary,
    surfaceTint = Color.Transparent, outline = DaySecondary, outlineVariant = DayDivider,
    secondary = DaySecondary, secondaryContainer = DayDivider, onSecondaryContainer = DayText,
    error = DayText,
)

private val Type = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontSize = 32.sp, lineHeight = 40.sp,
        fontWeight = FontWeight.Medium,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontSize = 18.sp, lineHeight = 25.sp,
        fontWeight = FontWeight.Medium,
    ),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 13.sp, lineHeight = 19.sp),
)

val ScreenPadding = 24.dp
val TouchTarget = 48.dp
val ProgressHeight = 2.dp

@Composable
fun OctetTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = Type, content = content)
}
