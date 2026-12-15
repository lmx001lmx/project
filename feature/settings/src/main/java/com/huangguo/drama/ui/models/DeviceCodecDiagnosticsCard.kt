package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.media.DeviceCodecDiagnostics
import com.huangguo.drama.media.DeviceCodecReport
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
fun DeviceCodecDiagnosticsCard(
    report: DeviceCodecReport?,
    onRunProbe: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "设备硬件编解码体检",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "探测 H.264 / HEVC / AAC 硬编支持与安全合片上限",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
            Text(
                text = if (report == null) "检测本机编解码能力" else "重新检测",
                color = HuangguoColors.MangoGold,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable { onRunProbe() }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }

        if (report == null) {
            Text(
                text = "尚未检测本机编解码器，点击右侧按钮一键体检，自动给出 1080p/720p/540p 合片降级保护建议。",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            val hasAnyHardwareVideo = report.hasHardwareH264 || report.hasHardwareHevc
            val statusBg = if (hasAnyHardwareVideo) HuangguoColors.SuccessSoftBg else HuangguoColors.WarningSoftBg
            val statusInk = if (hasAnyHardwareVideo) HuangguoColors.EmeraldDone else HuangguoColors.WarningInk
            val statusLabel = if (hasAnyHardwareVideo) "硬编加速可用" else "软编降级兜底"

            val recommendation = remember(report) {
                DeviceCodecDiagnostics.recommendSafeExportSpec(
                    report = report,
                    requestedWidth = 1920,
                    requestedHeight = 1080,
                    requestedFps = 60
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = statusLabel,
                    color = statusInk,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(statusBg)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
                Text(
                    text = "最高安全上限 ${report.maxSafeWidth}x${report.maxSafeHeight}@${report.maxSafeFps}fps",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val h264Status = when {
                    report.hasHardwareH264 -> Triple("硬编支持 (${report.h264Encoders.size})", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
                    report.h264Encoders.isNotEmpty() -> Triple("仅软编 (${report.h264Encoders.size})", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
                    else -> Triple("不可用", HuangguoColors.ErrorSoftBg, HuangguoColors.ErrorInk)
                }
                val hevcStatus = when {
                    report.hasHardwareHevc -> Triple("硬编支持 (${report.hevcEncoders.size})", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
                    report.hevcEncoders.isNotEmpty() -> Triple("仅软编 (${report.hevcEncoders.size})", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
                    else -> Triple("不支持", HuangguoColors.SurfaceElevated, HuangguoColors.TextSecondary)
                }
                val hasHardwareAac = report.aacEncoders.any { it.isHardwareAccelerated }
                val aacStatus = when {
                    hasHardwareAac -> Triple("硬编支持 (${report.aacEncoders.size})", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
                    report.aacEncoders.isNotEmpty() -> Triple("软编可用 (${report.aacEncoders.size})", HuangguoColors.InfoSoftBg, HuangguoColors.SkyProcessing)
                    else -> Triple("未检测到", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
                }

                CodecCapabilityBadgeCell(
                    label = "H.264",
                    status = h264Status.first,
                    badgeBg = h264Status.second,
                    badgeInk = h264Status.third,
                    modifier = Modifier.weight(1f)
                )
                CodecCapabilityBadgeCell(
                    label = "HEVC",
                    status = hevcStatus.first,
                    badgeBg = hevcStatus.second,
                    badgeInk = hevcStatus.third,
                    modifier = Modifier.weight(1f)
                )
                CodecCapabilityBadgeCell(
                    label = "AAC",
                    status = aacStatus.first,
                    badgeBg = aacStatus.second,
                    badgeInk = aacStatus.third,
                    modifier = Modifier.weight(1f)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (recommendation.downgraded || !hasAnyHardwareVideo) HuangguoColors.WarningSoftBg else HuangguoColors.InsetSurface)
                    .border(
                        1.dp,
                        if (recommendation.downgraded || !hasAnyHardwareVideo) HuangguoColors.FlameOrange.copy(alpha = 0.35f) else HuangguoColors.BorderSubtle,
                        RoundedCornerShape(10.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val adviceTitle = when {
                    !hasAnyHardwareVideo -> "合片降级建议：仅检测到软件编码器，建议降级至 ${recommendation.recommendedWidth}x${recommendation.recommendedHeight}@${recommendation.recommendedFps}fps 导出"
                    recommendation.downgraded -> "合片降级建议：建议降级至 ${recommendation.recommendedWidth}x${recommendation.recommendedHeight}@${recommendation.recommendedFps}fps"
                    else -> "合片建议：支持 1920x1080@60fps 硬编直出，无需降级"
                }
                Text(
                    text = adviceTitle,
                    color = if (recommendation.downgraded || !hasAnyHardwareVideo) HuangguoColors.WarningInk else HuangguoColors.EmeraldDone,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = recommendation.reason,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 10.5.sp
                )
                Text(
                    text = report.summaryText,
                    color = HuangguoColors.TextMuted,
                    fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
private fun CodecCapabilityBadgeCell(
    label: String,
    status: String,
    badgeBg: Color,
    badgeInk: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            color = HuangguoColors.TextPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = status,
            color = badgeInk,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(badgeBg)
                .padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
