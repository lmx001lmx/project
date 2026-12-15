package com.huangguo.drama.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun PipelineProgressCard(
    stages: List<PipelineStageItem>,
    completedCount: Int,
    activeStatusText: String
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "7 阶段总脑执行流水线",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = HuangguoColors.TextPrimary
                )
                Text(
                    text = "已完成 $completedCount / ${stages.size}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (completedCount == stages.size) {
                        HuangguoColors.EmeraldDone
                    } else {
                        HuangguoColors.MangoGold
                    }
                )
            }

            if (activeStatusText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "当前动态：$activeStatusText",
                        fontSize = 11.5.sp,
                        color = HuangguoColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                stages.forEachIndexed { index, stage ->
                    PipelineStageCapsule(stage = stage)
                    if (index < stages.lastIndex) {
                        Text(
                            text = "→",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (stage.status == PipelineStageStatus.DONE) {
                                HuangguoColors.EmeraldDone
                            } else {
                                HuangguoColors.TextMuted
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PipelineStageCapsule(stage: PipelineStageItem) {
    val (containerColor, borderColor, badgeBg, titleColor, statusLabel) = when (stage.status) {
        PipelineStageStatus.DONE -> StageVisualSpec(
            containerColor = HuangguoColors.SuccessSoftBg,
            borderColor = HuangguoColors.EmeraldDone.copy(alpha = 0.35f),
            badgeBg = HuangguoColors.EmeraldDone,
            titleColor = HuangguoColors.RunCardInk,
            statusLabel = "已完成"
        )
        PipelineStageStatus.RUNNING -> StageVisualSpec(
            containerColor = HuangguoColors.AccentSoftBg,
            borderColor = HuangguoColors.MangoGold.copy(alpha = 0.55f),
            badgeBg = HuangguoColors.MangoGold,
            titleColor = HuangguoColors.TextPrimary,
            statusLabel = "进行中"
        )
        PipelineStageStatus.WAITING_APPROVAL -> StageVisualSpec(
            containerColor = HuangguoColors.WarningSoftBg,
            borderColor = HuangguoColors.DecisionStroke,
            badgeBg = HuangguoColors.MangoAmber,
            titleColor = HuangguoColors.WarningInk,
            statusLabel = "待审批"
        )
        PipelineStageStatus.FAILED -> StageVisualSpec(
            containerColor = HuangguoColors.ErrorSoftBg,
            borderColor = HuangguoColors.CrimsonHot.copy(alpha = 0.45f),
            badgeBg = HuangguoColors.CrimsonHot,
            titleColor = HuangguoColors.ErrorInk,
            statusLabel = "需重试"
        )
        PipelineStageStatus.PENDING -> StageVisualSpec(
            containerColor = HuangguoColors.SandContainer,
            borderColor = HuangguoColors.BorderSubtle,
            badgeBg = HuangguoColors.SandHigh,
            titleColor = HuangguoColors.TextMuted,
            statusLabel = "待开始"
        )
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(containerColor)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(badgeBg),
            contentAlignment = Alignment.Center
        ) {
            if (stage.status == PipelineStageStatus.DONE) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(13.dp)
                )
            } else {
                Text(
                    text = stage.stepIndex.toString(),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (stage.status == PipelineStageStatus.PENDING) {
                        HuangguoColors.TextSecondary
                    } else {
                        Color.White
                    }
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = stage.title,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
                maxLines = 1
            )
            Text(
                text = stage.detail.ifBlank { statusLabel },
                fontSize = 10.5.sp,
                color = if (stage.status == PipelineStageStatus.PENDING) {
                    HuangguoColors.TextMuted
                } else {
                    HuangguoColors.TextSecondary
                },
                maxLines = 1
            )
        }
    }
}

private data class StageVisualSpec(
    val containerColor: Color,
    val borderColor: Color,
    val badgeBg: Color,
    val titleColor: Color,
    val statusLabel: String
)
