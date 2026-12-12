package com.huangguo.drama.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 方案 C「暖纸书卷」统一视觉色彩系统（对齐 Lg-android-shelz WarmPaperUi）。
 *
 * 保留既有字段名以维持全仓零破坏兼容，全面切换为低蓝光暖宣纸书卷视觉：
 * - 画布背景：暖米宣纸 #FBF8F3
 * - 卡片容器：纸白 #FFFFFF + 极细暖边框 #E8E1D5
 * - 主强调色：陶土棕 #C05A3B（高对比白字），主容器暖杏 #F6E4D4
 * - 辅助容器：暖沙 #EFE7DA / #E8DFCF
 * - 正文文字：深暖墨 #231F1B / 次级暖灰 #73685D
 */
object HuangguoColors {
    val ObsidianBg = Color(0xFFFBF8F3)
    val SurfaceDark = Color(0xFFFFFFFF)
    val SurfaceCard = Color(0xFFFFFFFF)
    val SurfaceElevated = Color(0xFFEFE7DA)
    val BorderSubtle = Color(0xFFE8E1D5)

    val MangoGold = Color(0xFFC05A3B)
    val MangoAmber = Color(0xFFA66316)
    val FlameOrange = Color(0xFFC47A12)
    val CrimsonHot = Color(0xFFB83B2E)
    val EmeraldDone = Color(0xFF2E7D6B)
    val SkyProcessing = Color(0xFF3F7D5A)

    val TextPrimary = Color(0xFF231F1B)
    val TextSecondary = Color(0xFF5B5147)
    val TextMuted = Color(0xFF73685D)

    // 暖纸语义柔底色
    val AccentSoftBg = Color(0xFFF6E4D4)
    val WarningSoftBg = Color(0xFFFBEBD3)
    val WarningInk = Color(0xFF94600A)
    val SuccessSoftBg = Color(0xFFE2F2EC)
    val InfoSoftBg = Color(0xFFEFE7DA)
    val ErrorSoftBg = Color(0xFFFAE2DF)
    val ErrorInk = Color(0xFFB83B2E)
    val InsetSurface = Color(0xFFF6F1E8)

    // 暖纸书卷扩展令牌（对齐 WarmPaperUi）
    val UserBubbleBg = Color(0xFFF6E4D4)
    val SandContainer = Color(0xFFEFE7DA)
    val SandHigh = Color(0xFFE8DFCF)
    val DecisionStroke = Color(0xFFF0C98A)
    val RunCardStart = Color(0xFFE2F2EC)
    val RunCardEnd = Color(0xFFCFE8DF)
    val RunCardInk = Color(0xFF163A31)

    val MangoGradient = Brush.linearGradient(
        colors = listOf(Color(0xFFC05A3B), Color(0xFFD47152))
    )
    val RunCardGradient = Brush.linearGradient(
        colors = listOf(RunCardStart, RunCardEnd)
    )
    val DarkScrimBottom = Brush.verticalGradient(
        colors = listOf(Color.Transparent, Color(0x88231F1B), Color(0xDD231F1B))
    )
}

private val HuangguoLightColorScheme = lightColorScheme(
    primary = HuangguoColors.MangoGold,
    onPrimary = Color.White,
    primaryContainer = HuangguoColors.AccentSoftBg,
    onPrimaryContainer = Color(0xFF4A1C0E),
    secondary = Color(0xFF6E6257),
    onSecondary = Color.White,
    secondaryContainer = HuangguoColors.SandContainer,
    onSecondaryContainer = HuangguoColors.TextPrimary,
    tertiary = HuangguoColors.MangoAmber,
    onTertiary = Color.White,
    tertiaryContainer = HuangguoColors.WarningSoftBg,
    onTertiaryContainer = Color(0xFF3D2400),
    background = HuangguoColors.ObsidianBg,
    onBackground = HuangguoColors.TextPrimary,
    surface = HuangguoColors.SurfaceCard,
    onSurface = HuangguoColors.TextPrimary,
    surfaceVariant = HuangguoColors.SurfaceElevated,
    onSurfaceVariant = HuangguoColors.TextMuted,
    outline = Color(0xFF9A8F82),
    outlineVariant = HuangguoColors.BorderSubtle,
    error = HuangguoColors.CrimsonHot,
    onError = Color.White,
    errorContainer = HuangguoColors.ErrorSoftBg,
    onErrorContainer = Color(0xFF4B120C)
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
