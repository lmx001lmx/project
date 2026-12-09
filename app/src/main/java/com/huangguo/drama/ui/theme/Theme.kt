package com.huangguo.drama.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object HuangguoColors {
    val ObsidianBg = Color(0xFF0A0B0F)
    val SurfaceDark = Color(0xFF13161E)
    val SurfaceCard = Color(0xFF1B1F2B)
    val SurfaceElevated = Color(0xFF232838)
    val BorderSubtle = Color(0xFF2B3144)

    val MangoGold = Color(0xFFFFB800)
    val MangoAmber = Color(0xFFFF8800)
    val FlameOrange = Color(0xFFEA580C)
    val CrimsonHot = Color(0xFFFF3D5A)
    val EmeraldDone = Color(0xFF10B981)
    val SkyProcessing = Color(0xFF38BDF8)

    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFFA0A8B8)
    val TextMuted = Color(0xFF64748B)

    val MangoGradient = Brush.linearGradient(
        colors = listOf(Color(0xFFFFC933), Color(0xFFFF7A00), Color(0xFFEA580C))
    )
    val DarkScrimBottom = Brush.verticalGradient(
        colors = listOf(Color.Transparent, Color(0xAA0A0B0F), Color(0xF20A0B0F))
    )
}

private val HuangguoDarkColorScheme = darkColorScheme(
    primary = HuangguoColors.MangoGold,
    onPrimary = Color(0xFF1A1200),
    secondary = HuangguoColors.FlameOrange,
    onSecondary = Color.White,
    tertiary = HuangguoColors.SkyProcessing,
    background = HuangguoColors.ObsidianBg,
    onBackground = HuangguoColors.TextPrimary,
    surface = HuangguoColors.SurfaceDark,
    onSurface = HuangguoColors.TextPrimary,
    surfaceVariant = HuangguoColors.SurfaceCard,
    onSurfaceVariant = HuangguoColors.TextSecondary,
    outline = HuangguoColors.BorderSubtle,
    error = HuangguoColors.CrimsonHot,
    onError = Color.White
)

private val HuangguoTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp,
        color = HuangguoColors.TextPrimary
    ),
    titleLarge = TextStyle(
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        color = HuangguoColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        color = HuangguoColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontSize = 13.sp,
        lineHeight = 19.sp,
        color = HuangguoColors.TextSecondary
    ),
    labelMedium = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        color = HuangguoColors.TextSecondary
    )
)

@Composable
fun HuangguoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = HuangguoDarkColorScheme,
        typography = HuangguoTypography,
        content = content
    )
}
