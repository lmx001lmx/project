package com.huangguo.drama.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 清爽浅色 / 冷灰极简工作台色彩系统。
 * 保留既有字段名以维持全仓零破坏兼容，视觉全面切换为 Apple / Linear 浅色工作室风格：
 * - 画布背景：冷灰白 #F4F6F9
 * - 卡片容器：纯白 #FFFFFF + 细冷灰描边 #E2E8F0
 * - 主强调色：工作室钴蓝 #2563EB（高对比白字）
 */
object HuangguoColors {
    val ObsidianBg = Color(0xFFF4F6F9)
    val SurfaceDark = Color(0xFFFFFFFF)
    val SurfaceCard = Color(0xFFFFFFFF)
    val SurfaceElevated = Color(0xFFEEF2F6)
    val BorderSubtle = Color(0xFFE2E8F0)

    val MangoGold = Color(0xFF2563EB)
    val MangoAmber = Color(0xFF4F46E5)
    val FlameOrange = Color(0xFFD97706)
    val CrimsonHot = Color(0xFFE11D48)
    val EmeraldDone = Color(0xFF059669)
    val SkyProcessing = Color(0xFF0284C7)

    val TextPrimary = Color(0xFF0F172A)
    val TextSecondary = Color(0xFF475569)
    val TextMuted = Color(0xFF64748B)

    // 浅色语义柔底色
    val AccentSoftBg = Color(0xFFEFF6FF)
    val WarningSoftBg = Color(0xFFFEF3C7)
    val WarningInk = Color(0xFF92400E)
    val SuccessSoftBg = Color(0xFFD1FAE5)
    val InfoSoftBg = Color(0xFFE0F2FE)
    val ErrorSoftBg = Color(0xFFFFE4E6)
    val ErrorInk = Color(0xFFBE123C)
    val InsetSurface = Color(0xFFF8FAFC)

    val MangoGradient = Brush.linearGradient(
        colors = listOf(Color(0xFF2563EB), Color(0xFF3B82F6))
    )
    val DarkScrimBottom = Brush.verticalGradient(
        colors = listOf(Color.Transparent, Color(0x880F172A), Color(0xDD0F172A))
    )
}

private val HuangguoLightColorScheme = lightColorScheme(
    primary = HuangguoColors.MangoGold,
    onPrimary = Color.White,
    secondary = HuangguoColors.MangoAmber,
    onSecondary = Color.White,
    tertiary = HuangguoColors.SkyProcessing,
    onTertiary = Color.White,
    background = HuangguoColors.ObsidianBg,
    onBackground = HuangguoColors.TextPrimary,
    surface = HuangguoColors.SurfaceCard,
    onSurface = HuangguoColors.TextPrimary,
    surfaceVariant = HuangguoColors.SurfaceElevated,
    onSurfaceVariant = HuangguoColors.TextSecondary,
    outline = HuangguoColors.BorderSubtle,
    error = HuangguoColors.CrimsonHot,
    onError = Color.White
)

private val HuangguoTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
        color = HuangguoColors.TextPrimary
    ),
    titleLarge = TextStyle(
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp,
        color = HuangguoColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        color = HuangguoColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontSize = 13.5.sp,
        lineHeight = 20.sp,
        color = HuangguoColors.TextSecondary
    ),
    labelMedium = TextStyle(
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Medium,
        color = HuangguoColors.TextSecondary
    )
)

enum class StudioWindowClass {
    COMPACT,
    MEDIUM,
    EXPANDED
}

fun resolveStudioWindowClass(widthDp: Int): StudioWindowClass = when {
    widthDp >= 840 -> StudioWindowClass.EXPANDED
    widthDp >= 600 -> StudioWindowClass.MEDIUM
    else -> StudioWindowClass.COMPACT
}

val LocalStudioWindowClass = staticCompositionLocalOf { StudioWindowClass.COMPACT }

@Composable
fun HuangguoTheme(content: @Composable () -> Unit) {
    val windowClass = resolveStudioWindowClass(LocalConfiguration.current.screenWidthDp)
    CompositionLocalProvider(LocalStudioWindowClass provides windowClass) {
        MaterialTheme(
            colorScheme = HuangguoLightColorScheme,
            typography = HuangguoTypography,
            content = content
        )
    }
}
