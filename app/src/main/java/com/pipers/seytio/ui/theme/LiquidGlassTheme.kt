package com.pipers.seytio.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object SeytioColors {
    val Canvas = Color(0xFF090B0F)
    val GlassFill = Color(0xB8181D27)
    val GlassFillElevated = Color(0xD9202634)
    val GlassBorder = Color(0x24FFFFFF)
    val GlassSpecular = Color(0x38FFFFFF)
    val TextPrimary = Color(0xFFF5F7FA)
    val TextSecondary = Color(0xFF9BA5B4)
    val AccentBlue = Color(0xFF0A84FF)
    val AccentIce = Color(0xFF38BDF8)
    val FemaleRose = Color(0xFFF472B6)
    val MaleSky = Color(0xFF60A5FA)
    val MultiAmber = Color(0xFFFBBF24)
    val ReadyEmerald = Color(0xFF34D399)
}

private val LiquidDarkScheme = darkColorScheme(
    primary = SeytioColors.AccentBlue,
    onPrimary = Color.White,
    secondary = SeytioColors.AccentIce,
    background = SeytioColors.Canvas,
    surface = SeytioColors.GlassFill,
    onBackground = SeytioColors.TextPrimary,
    onSurface = SeytioColors.TextPrimary,
    surfaceVariant = SeytioColors.GlassFillElevated,
    onSurfaceVariant = SeytioColors.TextSecondary,
    outline = SeytioColors.GlassBorder
)

private val SeytioTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    )
)

@Composable
fun LiquidGlassTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LiquidDarkScheme,
        typography = SeytioTypography,
        content = content
    )
}
