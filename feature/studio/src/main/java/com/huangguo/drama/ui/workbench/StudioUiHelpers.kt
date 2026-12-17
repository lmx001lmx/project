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
