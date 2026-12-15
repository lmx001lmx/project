package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.PreflightReport
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun ProductionPreflightCard(
    report: PreflightReport?,
    isRunning: Boolean,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onRunCheck: () -> Unit
) {
    val borderColor = when {
        report == null -> HuangguoColors.BorderSubtle
        report.items.any { it.status == PreflightStatus.ERROR } -> HuangguoColors.CrimsonHot.copy(alpha = 0.65f)
        report.readyForCloudProduction -> HuangguoColors.EmeraldDone.copy(alpha = 0.65f)
        else -> HuangguoColors.MangoGold.copy(alpha = 0.55f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = HuangguoIcons.Speed,
                        contentDescription = null,
                        tint = HuangguoColors.MangoGold,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "全链路联调体检",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = if (report == null) {
                        "一键诊断编剧/生图/视频容灾/TTS/图床/对口型/提示词过审与跨集连续性"
                    } else {
                        "综合评分 ${report.overallScore}/100 · ${if (report.readyForCloudProduction) "云端出片就绪" else "本地演练/待修复"}"
                    },
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isRunning) "体检中..." else "一键全链路体检",
                color = if (isRunning) HuangguoColors.TextMuted else Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isRunning) HuangguoColors.SurfaceElevated else HuangguoColors.MangoGold)
                    .clickable(enabled = !isRunning) { onRunCheck() }
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            )
        }

        if (report != null) {
            val scoreColor = when {
                report.overallScore >= 85 && report.readyForCloudProduction -> HuangguoColors.EmeraldDone
                report.items.any { it.status == PreflightStatus.ERROR } -> HuangguoColors.CrimsonHot
                else -> HuangguoColors.MangoGold
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.SurfaceDark)
                    .clickable { onToggleExpand() }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "${report.overallScore}分",
                        color = scoreColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = report.summary,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isExpanded) "收起详情" else "展开详情",
                    color = HuangguoColors.SkyProcessing,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (isExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    report.items.forEach { item ->
                        PreflightCheckItemRow(item = item)
                    }
                }
            }
        }
    }
}

@Composable
private fun PreflightCheckItemRow(item: PreflightCheckItem) {
    val (badgeText, badgeColor, badgeBg) = when (item.status) {
        PreflightStatus.READY -> Triple("就绪", HuangguoColors.EmeraldDone, HuangguoColors.SuccessSoftBg)
        PreflightStatus.LOCAL_FALLBACK -> Triple("本地兜底", HuangguoColors.SkyProcessing, HuangguoColors.InfoSoftBg)
        PreflightStatus.WARN -> Triple("需注意", HuangguoColors.MangoGold, HuangguoColors.WarningSoftBg)
        PreflightStatus.ERROR -> Triple("错误", HuangguoColors.CrimsonHot, HuangguoColors.ErrorSoftBg)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.SurfaceDark)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${item.stage} · ${item.providerName}",
                color = HuangguoColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (item.latencyMs > 0L) {
                    Text(
                        text = "${item.latencyMs}ms",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp
                    )
                }
                Text(
                    text = badgeText,
                    color = badgeColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Text(
            text = item.detail,
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp
        )
        if (item.actionHint.isNotBlank()) {
            Text(
                text = "建议：${item.actionHint}",
                color = if (item.status == PreflightStatus.ERROR) HuangguoColors.CrimsonHot else HuangguoColors.MangoGold,
                fontSize = 10.sp
            )
        }
    }
}
