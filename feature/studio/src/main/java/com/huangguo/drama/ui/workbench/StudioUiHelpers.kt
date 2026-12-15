package com.huangguo.drama.ui.workbench

import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

@Composable
internal fun studioFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = HuangguoColors.MangoGold,
    unfocusedBorderColor = HuangguoColors.BorderSubtle,
    focusedContainerColor = Color.White,
    unfocusedContainerColor = HuangguoColors.InsetSurface,
    focusedLabelColor = HuangguoColors.MangoGold,
    unfocusedLabelColor = HuangguoColors.TextSecondary,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    cursorColor = HuangguoColors.MangoGold
)

private val SUPPORTED_BGM_EXTENSIONS = setOf("mp3", "wav", "m4a", "aac", "ogg", "flac")

/**
 * 解析本地配乐的目标扩展名：优先使用文件显示名，其次回退到 MIME 子类型。
 */
internal fun resolveBgmExtension(displayName: String?, mimeType: String?): String {
    val fromName = displayName
        ?.substringAfterLast('.', "")
        ?.trim()
        ?.lowercase(Locale.US)
        ?.takeIf { it in SUPPORTED_BGM_EXTENSIONS }
    if (fromName != null) return fromName

    return when (mimeType?.substringAfter('/', "")?.trim()?.lowercase(Locale.US).orEmpty()) {
        "mpeg", "mp3" -> "mp3"
        "wav", "wave", "x-wav" -> "wav"
        "mp4", "m4a", "x-m4a", "aac" -> "m4a"
        "ogg", "vorbis" -> "ogg"
        "flac", "x-flac" -> "flac"
        else -> "audio"
    }
}

internal fun formatProductionCostCny(costCny: Double): String =
    if (costCny <= 0.0) "免费演练 ¥0.00" else String.format(Locale.US, "¥%.2f", costCny)

internal fun formatEstimatedDuration(seconds: Int): String {
    val safeSec = seconds.coerceAtLeast(0)
    val mins = safeSec / 60
    val remSec = safeSec % 60
    return when {
        mins > 0 && remSec > 0 -> "${mins}分${remSec}秒"
        mins > 0 -> "${mins}分钟"
        else -> "${safeSec}秒"
    }
}
