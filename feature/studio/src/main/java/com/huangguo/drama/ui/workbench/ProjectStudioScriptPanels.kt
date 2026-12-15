package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun BookProductionProgressCard(
    episodes: List<Episode>,
    exportedEpisodeCount: Int,
    bookProgress: Float,
    episodeProgressById: Map<String, EpisodeShotProgressRow>
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "全书进度：共 ${episodes.size} 章 · 已成片 $exportedEpisodeCount 章",
                color = HuangguoColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${(bookProgress * 100).toInt()}%",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
        LinearProgressIndicator(
            progress = { bookProgress },
            color = HuangguoColors.MangoGold,
            trackColor = HuangguoColors.SurfaceElevated,
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(99.dp))
        )
        if (episodeProgressById.isNotEmpty()) {
            val aggTotalShots = episodeProgressById.values.sumOf { it.totalShots }
            val aggCompletedShots = episodeProgressById.values.sumOf { it.completedShots }
            val aggFailedShots = episodeProgressById.values.sumOf { it.failedShots }
            if (aggTotalShots > 0) {
                val failPart = if (aggFailedShots > 0) " · 失败 $aggFailedShots" else ""
                Text(
                    text = "全书分镜聚合：已完成 $aggCompletedShots / $aggTotalShots 镜$failPart",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
internal fun BookBudgetAndReadinessCard(
    bookRemainingCost: ProductionCostEstimate?,
    projectActualCostCny: Double?,
    longFormReadinessItems: List<PreflightCheckItem>
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (projectActualCostCny != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "项目入账费用（含费率估算）",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = formatProductionCostCny(projectActualCostCny),
                    color = HuangguoColors.EmeraldDone,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        if (bookRemainingCost != null) {
            val formattedCost = formatProductionCostCny(bookRemainingCost.estimatedCostCny)
            val formattedDuration = formatEstimatedDuration(bookRemainingCost.estimatedDurationSeconds)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "全书剩余预估：剩 ${bookRemainingCost.episodeCount} 章 · ${bookRemainingCost.pendingVideoShots} 镜",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "预计 $formattedCost · 耗时 $formattedDuration",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            bookRemainingCost.breakdown.filter { it.startsWith("全书剩余进度") || it.startsWith("对口型渲染") }.forEach {
                Text(it, color = HuangguoColors.TextSecondary, fontSize = 11.sp)
            }
        }
        if (longFormReadinessItems.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                longFormReadinessItems.forEach { checkItem ->
                    val (dotColor, bgColor, textColor) = when (checkItem.status) {
                        PreflightStatus.READY -> Triple(
                            HuangguoColors.EmeraldDone,
                            HuangguoColors.SuccessSoftBg,
                            HuangguoColors.EmeraldDone
                        )
                        PreflightStatus.LOCAL_FALLBACK,
                        PreflightStatus.WARN -> Triple(
                            HuangguoColors.FlameOrange,
                            HuangguoColors.WarningSoftBg,
                            HuangguoColors.WarningInk
                        )
                        PreflightStatus.ERROR -> Triple(
                            HuangguoColors.CrimsonHot,
                            HuangguoColors.ErrorSoftBg,
                            HuangguoColors.ErrorInk
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(bgColor)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Text(
                            text = checkItem.stage,
                            color = textColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EpisodeBatchManagePanel(
    episodes: List<Episode>,
    unadaptedEpisodeIds: List<String>,
    selectedDeleteEpIds: Set<String>,
    onToggleSelectEpisode: (String) -> Unit,
    isBatchDeletingEpisodes: Boolean,
    faithfulTargetShots: Int,
    onEnqueueBackgroundBatchAdapt: ((episodeIds: List<String>, targetShotCount: Int) -> Unit)?,
    onBatchDeleteEpisodes: (List<String>) -> Unit,
    onClearSelection: () -> Unit
) {
    var pendingDelete by remember(selectedDeleteEpIds, isBatchDeletingEpisodes) {
        mutableStateOf<List<String>?>(null)
    }
    pendingDelete?.let { ids ->
        DestructiveActionDialog(
            title = "确认批量删除章节？",
            message = "将删除所选的 ${ids.size} 章及其分镜。此操作无法撤销。",
            onDismiss = { pendingDelete = null },
            onConfirm = {
                pendingDelete = null
                onClearSelection()
                onBatchDeleteEpisodes(ids)
            }
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "勾选要拆解或删除的章节（已选 ${selectedDeleteEpIds.size}/${episodes.size} 章）",
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            episodes.forEach { ep ->
                val checked = ep.id in selectedDeleteEpIds
                ChipButton(
                    label = if (checked) "✓ 第${ep.episodeNumber}章 ${ep.title}" else "第${ep.episodeNumber}章 ${ep.title}",
                    selected = checked,
                    enabled = !isBatchDeletingEpisodes
                ) {
                    onToggleSelectEpisode(ep.id)
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onEnqueueBackgroundBatchAdapt != null) {
                val ids = unadaptedEpisodeIds.filter { it in selectedDeleteEpIds }
                ChipButton(
                    label = "后台拆解未拆章节（${ids.size}）",
                    selected = ids.isNotEmpty(),
                    enabled = ids.isNotEmpty() && !isBatchDeletingEpisodes
                ) {
                    if (ids.isNotEmpty()) {
                        onClearSelection()
                        onEnqueueBackgroundBatchAdapt(ids, faithfulTargetShots)
                    }
                }
            }
            ChipButton(
                label = if (isBatchDeletingEpisodes) "删除中..." else "批量删除所选章节",
                selected = selectedDeleteEpIds.isNotEmpty(),
                enabled = selectedDeleteEpIds.isNotEmpty() && !isBatchDeletingEpisodes
            ) {
                pendingDelete = selectedDeleteEpIds.toList()
            }
        }
    }
}

@Composable
internal fun EpisodeListItemCard(
    epIndex: Int,
    ep: Episode,
    totalEpisodes: Int,
    onJumpToStoryboard: (String) -> Unit,
    onMoveEpisode: ((fromIndex: Int, toIndex: Int) -> Unit)?
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .clickable { onJumpToStoryboard(ep.id) }
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = ep.title,
                color = HuangguoColors.MangoGold,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (onMoveEpisode != null && totalEpisodes > 1) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(end = 8.dp)
                ) {
                    ChipButton(
                        label = "↑",
                        selected = false,
                        enabled = epIndex > 0
                    ) {
                        onMoveEpisode(epIndex, epIndex - 1)
                    }
                    ChipButton(
                        label = "↓",
                        selected = false,
                        enabled = epIndex < totalEpisodes - 1
                    ) {
                        onMoveEpisode(epIndex, epIndex + 1)
                    }
                }
            }
            Text(
                text = "去生成分镜 >",
                color = HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Text(text = ep.synopsis, color = HuangguoColors.TextSecondary, fontSize = 12.sp)
        if (ep.hookEnding.isNotBlank()) {
            Text(
                text = "卡点悬念：${ep.hookEnding}",
                color = HuangguoColors.WarningInk,
                fontSize = 11.sp
            )
        }
    }
}
