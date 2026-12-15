package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.huangguo.drama.domain.ProducerBlockerItem
import com.huangguo.drama.domain.ProducerBlockerSeverity
import com.huangguo.drama.domain.ProductionFunnelMetrics
import com.huangguo.drama.domain.ProjectBudgetBurndown
import com.huangguo.drama.domain.ProjectProducerDashboardReport
import com.huangguo.drama.domain.ProjectQualityRiskSummary
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale
import kotlin.math.roundToInt

private val StudioCanvasBg = Color(0xFFF4F6F9)
private val StudioCardBg = Color(0xFFFFFFFF)
private val StudioCardBorder = Color(0xFFE2E8F0)
private val StudioPrimaryBlue = Color(0xFF2563EB)

/**
 * 制片人项目总览仪表盘弹窗（Clean Light Studio 风格）。
 *
 * 展示 6 阶段生产漏斗、预算燃尽与完工估算（EAC）、质量风控摘要以及可点击直达对应 Tab/章节/分镜的阻断清单。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProjectProducerDashboardSheet(
    report: ProjectProducerDashboardReport?,
    isLoading: Boolean = false,
    errorMessage: String? = null,
    onRefresh: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onJumpToTarget: (targetTab: Int, episodeId: String?, shotId: String?) -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 720.dp)
                .border(1.dp, StudioCardBorder, RoundedCornerShape(20.dp)),
            shape = RoundedCornerShape(20.dp),
            color = StudioCanvasBg,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "制片人项目总览",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val subtitle = report?.projectTitle?.takeIf { it.isNotBlank() }
                            ?: "生产进度 · 预算燃尽 · 质量风控"
                        Text(
                            text = subtitle,
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (onRefresh != null) {
                            IconButton(
                                onClick = onRefresh,
                                enabled = !isLoading
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "刷新总览",
                                    tint = StudioPrimaryBlue,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭",
                                tint = HuangguoColors.TextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                when {
                    isLoading && report == null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = StudioPrimaryBlue,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(28.dp)
                                )
                                Text(
                                    text = "正在聚合全项目生产指标...",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }

                    !errorMessage.isNullOrBlank() && report == null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(StudioCardBg)
                                .border(1.dp, StudioCardBorder, RoundedCornerShape(14.dp))
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "加载制片人总览失败",
                                color = HuangguoColors.ErrorInk,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = errorMessage,
                                color = HuangguoColors.TextSecondary,
                                fontSize = 12.sp
                            )
                            if (onRefresh != null) {
                                TextButton(onClick = onRefresh) {
                                    Text("重新加载", color = StudioPrimaryBlue)
                                }
                            }
                        }
                    }

                    report != null -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false),
                            contentPadding = PaddingValues(bottom = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item(key = "overview_strip") {
                                ProducerOverviewKpiRow(report = report)
                            }
                            item(key = "funnel_card") {
                                ProductionFunnelCard(funnel = report.funnel)
                            }
                            item(key = "budget_card") {
                                BudgetBurndownCard(budget = report.budget)
                            }
                            item(key = "quality_risk_card") {
                                QualityRiskSummaryCard(risk = report.qualityRisk)
                            }
                            item(key = "blockers_header") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "阻断与待办清单",
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "阻断 ${report.blockerCount} · 预警 ${report.warningCount} · 建议 ${report.infoCount}",
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                            if (report.blockers.isEmpty()) {
                                item(key = "blockers_empty") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(HuangguoColors.SuccessSoftBg)
                                            .border(
                                                1.dp,
                                                HuangguoColors.EmeraldDone.copy(alpha = 0.25f),
                                                RoundedCornerShape(14.dp)
                                            )
                                            .padding(14.dp)
                                    ) {
                                        Text(
                                            text = "当前项目无明显阻断项，生产管线状态健康。",
                                            color = HuangguoColors.EmeraldDone,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            } else {
                                items(report.blockers, key = { it.id }) { blocker ->
                                    ProducerBlockerRow(
                                        item = blocker,
                                        onClick = {
                                            onJumpToTarget(
                                                blocker.targetTab,
                                                blocker.episodeId,
                                                blocker.shotId
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProducerOverviewKpiRow(report: ProjectProducerDashboardReport) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        DashboardKpiTile(
            label = "综合进度",
            value = "${(report.funnel.overallProgressRatio * 100f).roundToInt()}%",
            accentColor = StudioPrimaryBlue,
            modifier = Modifier.weight(1f)
        )
        DashboardKpiTile(
            label = "预计总计",
            value = "¥${formatDashboardCny(report.budget.projectedTotalCny)}",
            accentColor = if (report.budget.isOverBudgetProjected || report.budget.isCapExceeded) {
                HuangguoColors.CrimsonHot
            } else {
                HuangguoColors.TextPrimary
            },
            modifier = Modifier.weight(1f)
        )
        DashboardKpiTile(
            label = "阻断 / 预警",
            value = "${report.blockerCount} / ${report.warningCount}",
            accentColor = when {
                report.blockerCount > 0 -> HuangguoColors.CrimsonHot
                report.warningCount > 0 -> HuangguoColors.FlameOrange
                else -> HuangguoColors.EmeraldDone
            },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun DashboardKpiTile(
    label: String,
    value: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(StudioCardBg)
            .border(1.dp, StudioCardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = label,
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp
        )
        Text(
            text = value,
            color = accentColor,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ProductionFunnelCard(funnel: ProductionFunnelMetrics) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(StudioCardBg)
            .border(1.dp, StudioCardBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "6 阶段生产漏斗",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            if (funnel.failedVideoShots > 0) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.ErrorSoftBg)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = "失败镜头 ${funnel.failedVideoShots}",
                        color = HuangguoColors.ErrorInk,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        FunnelStageProgressRow(
            label = "1. 剧本拆镜",
            done = funnel.scriptAdaptedEpisodes,
            total = funnel.totalEpisodes,
            ratio = funnel.scriptAdaptationRatio
        )
        FunnelStageProgressRow(
            label = "2. 角色定妆",
            done = funnel.readyCharacters,
            total = funnel.totalCharacters,
            ratio = funnel.characterReadyRatio
        )
        FunnelStageProgressRow(
            label = "3. 视频成片",
            done = funnel.completedVideoShots,
            total = funnel.totalShots,
            ratio = funnel.videoCompletionRatio
        )
        FunnelStageProgressRow(
            label = "4. 语音配音",
            done = funnel.voicedShots,
            total = funnel.speechShots,
            ratio = funnel.voiceCompletionRatio
        )
        FunnelStageProgressRow(
            label = "5. 口型同步",
            done = funnel.lipSyncedShots,
            total = funnel.eligibleLipSyncShots,
            ratio = funnel.lipSyncCompletionRatio
        )
        FunnelStageProgressRow(
            label = "6. 成片交付",
            done = funnel.exportedEpisodes,
            total = funnel.totalEpisodes,
            ratio = funnel.exportCompletionRatio
        )
    }
}

@Composable
private fun FunnelStageProgressRow(
    label: String,
    done: Int,
    total: Int,
    ratio: Float
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                color = HuangguoColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "$done / $total (${(ratio * 100f).roundToInt()}%)",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        LinearProgressIndicator(
            progress = { ratio.coerceIn(0f, 1f) },
            color = if (ratio >= 0.999f && total > 0) HuangguoColors.EmeraldDone else StudioPrimaryBlue,
            trackColor = StudioCanvasBg,
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(4.dp))
        )
    }
}

@Composable
private fun BudgetBurndownCard(budget: ProjectBudgetBurndown) {
    val barColor = when {
        budget.isCapExceeded || budget.isOverBudgetProjected -> HuangguoColors.CrimsonHot
        budget.hasBudgetCap && budget.burnRatio * 100f >= budget.warningThresholdPercent -> HuangguoColors.FlameOrange
        else -> StudioPrimaryBlue
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(StudioCardBg)
            .border(1.dp, StudioCardBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "预算燃尽与完工估算 (EAC)",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (budget.hasBudgetCap) {
                    "上限 ¥${formatDashboardCny(budget.projectBudgetCapCny)}"
                } else {
                    "未设置项目上限"
                },
                color = HuangguoColors.TextSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            BudgetMetricColumn(label = "实际已花", value = "¥${formatDashboardCny(budget.actualSpentCny)}")
            BudgetMetricColumn(label = "剩余预估", value = "¥${formatDashboardCny(budget.remainingEstimatedCny)}")
            BudgetMetricColumn(label = "预计总计", value = "¥${formatDashboardCny(budget.projectedTotalCny)}")
        }

        if (budget.hasBudgetCap) {
            LinearProgressIndicator(
                progress = { budget.burnRatio.coerceIn(0f, 1f) },
                color = barColor,
                trackColor = StudioCanvasBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(7.dp)
                    .clip(RoundedCornerShape(4.dp))
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "当前消耗 ${(budget.burnRatio * 100f).roundToInt()}% · 预警线 ${budget.warningThresholdPercent}%",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp
                )
                if (budget.projectedOverrunCny > 0.0) {
                    Text(
                        text = "预计超支 ¥${formatDashboardCny(budget.projectedOverrunCny)}",
                        color = HuangguoColors.ErrorInk,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (budget.rejectedCount > 0) {
            Text(
                text = "云端拒审/被拒提交记录：${budget.rejectedCount} 次（不计入成功扣费，建议核查提示词风控）",
                color = HuangguoColors.WarningInk,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun BudgetMetricColumn(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp
        )
        Text(
            text = value,
            color = HuangguoColors.TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QualityRiskSummaryCard(risk: ProjectQualityRiskSummary) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(StudioCardBg)
            .border(1.dp, StudioCardBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "质量与过审风险摘要",
            color = HuangguoColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RiskBadgePill(
                label = "高危提示词 ${risk.highRiskPromptCount}",
                bg = if (risk.highRiskPromptCount > 0) HuangguoColors.ErrorSoftBg else HuangguoColors.SuccessSoftBg,
                fg = if (risk.highRiskPromptCount > 0) HuangguoColors.ErrorInk else HuangguoColors.EmeraldDone
            )
            RiskBadgePill(
                label = "中危提示词 ${risk.mediumRiskPromptCount}",
                bg = if (risk.mediumRiskPromptCount > 0) HuangguoColors.WarningSoftBg else StudioCanvasBg,
                fg = if (risk.mediumRiskPromptCount > 0) HuangguoColors.WarningInk else HuangguoColors.TextSecondary
            )
            RiskBadgePill(
                label = "节奏均分 ${risk.averagePacingScore}",
                bg = if (risk.averagePacingScore in 1 until 65) HuangguoColors.WarningSoftBg else HuangguoColors.AccentSoftBg,
                fg = if (risk.averagePacingScore in 1 until 65) HuangguoColors.WarningInk else StudioPrimaryBlue
            )
            RiskBadgePill(
                label = "低节奏章节 ${risk.lowPacingEpisodeIds.size}",
                bg = if (risk.lowPacingEpisodeIds.isNotEmpty()) HuangguoColors.WarningSoftBg else StudioCanvasBg,
                fg = if (risk.lowPacingEpisodeIds.isNotEmpty()) HuangguoColors.WarningInk else HuangguoColors.TextSecondary
            )
            RiskBadgePill(
                label = "待处理批注 ${risk.openReviewNoteCount}",
                bg = if (risk.openReviewNoteCount > 0) HuangguoColors.WarningSoftBg else HuangguoColors.SuccessSoftBg,
                fg = if (risk.openReviewNoteCount > 0) HuangguoColors.WarningInk else HuangguoColors.EmeraldDone
            )
        }
    }
}

@Composable
private fun RiskBadgePill(
    label: String,
    bg: Color,
    fg: Color
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ProducerBlockerRow(
    item: ProducerBlockerItem,
    onClick: () -> Unit
) {
    val (badgeBg, badgeFg, borderColor) = when (item.severity) {
        ProducerBlockerSeverity.BLOCKER -> Triple(
            HuangguoColors.ErrorSoftBg,
            HuangguoColors.ErrorInk,
            HuangguoColors.CrimsonHot.copy(alpha = 0.30f)
        )
        ProducerBlockerSeverity.WARNING -> Triple(
            HuangguoColors.WarningSoftBg,
            HuangguoColors.WarningInk,
            HuangguoColors.FlameOrange.copy(alpha = 0.28f)
        )
        ProducerBlockerSeverity.INFO -> Triple(
            HuangguoColors.AccentSoftBg,
            StudioPrimaryBlue,
            StudioCardBorder
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(StudioCardBg)
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = item.severity.label,
                        color = badgeFg,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = producerTargetTabLabel(item.targetTab),
                    color = HuangguoColors.TextMuted,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Text(
                text = item.title,
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.detail,
                color = HuangguoColors.TextSecondary,
                fontSize = 11.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(2.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(StudioPrimaryBlue)
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 7.dp)
        ) {
            Text(
                text = item.actionLabel,
                color = Color.White,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

private fun producerTargetTabLabel(targetTab: Int): String = when (targetTab) {
    0 -> "剧本"
    1 -> "资产"
    2 -> "分镜"
    3 -> "合成"
    else -> "工作台"
}

private fun formatDashboardCny(value: Double): String =
    String.format(Locale.US, "%.2f", value)
