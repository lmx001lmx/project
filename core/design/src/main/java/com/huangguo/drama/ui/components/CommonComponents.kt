package com.huangguo.drama.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
fun MangoGradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null
) {
    val bgBrush = if (enabled) {
        HuangguoColors.MangoGradient
    } else {
        Brush.linearGradient(listOf(HuangguoColors.SurfaceElevated, HuangguoColors.SurfaceElevated))
    }
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bgBrush)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            icon()
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = if (enabled) Color.White else HuangguoColors.TextMuted,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun ShotStatusBadge(status: ShotStatus, progressPercent: Int) {
    val clampedProgress = progressPercent.coerceIn(0, 100)
    val (bg, fg, label) = when (status) {
        ShotStatus.DRAFT -> Triple(HuangguoColors.SurfaceElevated, HuangguoColors.TextSecondary, "待生成")
        ShotStatus.QUEUED -> Triple(HuangguoColors.InfoSoftBg, HuangguoColors.SkyProcessing, "排队中")
        ShotStatus.SUBMITTING -> Triple(HuangguoColors.InfoSoftBg, HuangguoColors.SkyProcessing, "提交任务")
        ShotStatus.POLLING -> Triple(HuangguoColors.InfoSoftBg, HuangguoColors.SkyProcessing, "绘图中 ${clampedProgress}%")
        ShotStatus.DOWNLOADING -> Triple(HuangguoColors.AccentSoftBg, HuangguoColors.MangoGold, "下载画稿")
        ShotStatus.COMPLETED -> Triple(HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone, "已出图")
        ShotStatus.FAILED -> Triple(HuangguoColors.ErrorSoftBg, HuangguoColors.ErrorInk, "失败")
    }
    Text(
        text = label,
        color = fg,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}
