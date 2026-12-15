package com.huangguo.drama.ui.workbench

import com.huangguo.drama.runCatchingCancellable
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.data.TakeCleanupReport
import com.huangguo.drama.data.TakeStorageCleaner
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun SourceNovelPreviewCard(
    sourceNovelText: String,
    expanded: Boolean,
    onToggleExpanded: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpanded),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "原著原文对照（${sourceNovelText.length}字）",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (expanded) "收起原文" else "展开对照",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (expanded) {
            Text(
                text = sourceNovelText,
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(10.dp)
            )
        }
    }
}

@Composable
internal fun QuickInsertShotPanel(
    visualPrompt: String,
    onVisualPromptChange: (String) -> Unit,
    narration: String,
    onNarrationChange: (String) -> Unit,
    dialogue: String,
    onDialogueChange: (String) -> Unit,
    isInsertingShot: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "快速新增分镜（追加至本集末尾）",
            color = HuangguoColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
        OutlinedTextField(
            value = visualPrompt,
            onValueChange = onVisualPromptChange,
            label = { Text("画面提示词 (Visual Prompt)") },
            minLines = 2,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = narration,
            onValueChange = onNarrationChange,
            label = { Text("旁白 (选填)") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = dialogue,
            onValueChange = onDialogueChange,
            label = { Text("角色对白 (选填)") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                enabled = !isInsertingShot,
                onClick = onCancel
            ) {
                Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            }
            Spacer(modifier = Modifier.width(6.dp))
            ChipButton(
                label = if (isInsertingShot) "新增中..." else "确认新增分镜",
                selected = true,
                enabled = !isInsertingShot,
                onClick = onConfirm
            )
        }
    }
}

@Composable
internal fun EpisodeCostEstimateCard(
    episodeId: String,
    shots: List<StoryboardShot>,
    enableAutoLipSync: Boolean,
    isEstimatingCost: Boolean,
    productionCostEstimate: ProductionCostEstimate?,
    onEstimateEpisodeCost: (episodeId: String) -> Unit
) {
    val duration = remember(shots) { shots.sumOf { it.durationSeconds.coerceAtLeast(0) } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "预算预估：${shots.size}镜 / ${duration}s · ${if (enableAutoLipSync) "含对口型" else "不含对口型"}",
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (productionCostEstimate == null) {
                    Text(
                        text = "按当前模型和剩余制作任务核算费用",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            ChipButton(
                label = if (isEstimatingCost) "预估中..." else "预估出片成本",
                selected = productionCostEstimate != null,
                enabled = !isEstimatingCost
            ) {
                onEstimateEpisodeCost(episodeId)
            }
        }
        if (productionCostEstimate != null) {
            val formattedCost = formatProductionCostCny(productionCostEstimate.estimatedCostCny)
            val formattedDuration = formatEstimatedDuration(productionCostEstimate.estimatedDurationSeconds)
            Text(
                text = "${productionCostEstimate.providerLabel} · 预估费用 $formattedCost · 预计耗时 $formattedDuration",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            val lipSyncSuffix = if (productionCostEstimate.estimatedLipSyncShots > 0) {
                " · 对口型 ${productionCostEstimate.estimatedLipSyncShots} 镜"
            } else {
                ""
            }
            Text(
                text = "待生成 ${productionCostEstimate.pendingVideoShots}/${productionCostEstimate.shotCount} 镜 (${productionCostEstimate.totalVideoSeconds}s) · 生图 ${productionCostEstimate.estimatedImageCalls} 次 · 配音 ${productionCostEstimate.estimatedTtsChars} 字$lipSyncSuffix",
                color = HuangguoColors.TextSecondary,
                fontSize = 10.sp
            )
            productionCostEstimate.breakdown.forEach { detailLine ->
                Text(
                    text = "• $detailLine",
                    color = HuangguoColors.TextMuted,
                    fontSize = 10.sp
                )
            }
        }
    }
}


@Composable
internal fun StoryboardAbCompareDialogHost(
    targetShot: StoryboardShot,
    candidates: List<TakeCandidateInfo>,
    onCandidatesUpdated: (List<TakeCandidateInfo>) -> Unit,
    onDismiss: () -> Unit,
    onLoadShotTakes: (suspend (shotId: String) -> List<TakeCandidateInfo>)?,
    onSelectFinalTake: (suspend (shotId: String, takeId: String) -> Result<Unit>)?,
    onCleanupObsoleteTakes: (suspend (shotId: String, keepTakeId: String) -> Result<TakeCleanupReport>)?,
    onStatusMessage: (String) -> Unit,
    scope: CoroutineScope
) {
    ShotTakeComparisonDialog(
        shotTitle = "镜 #${targetShot.shotIndex}",
        candidates = candidates,
        onDismiss = onDismiss,
        onSelectFinalTake = { takeId ->
            val selector = onSelectFinalTake
            if (selector == null) {
                onStatusMessage("当前环境暂未接入定稿 Take 切换服务")
            } else {
                scope.launch {
                    try {
                        selector(targetShot.id, takeId).fold(
                            onSuccess = {
                                onStatusMessage("已将所选 Take 设为镜 #${targetShot.shotIndex} 定稿")
                                onLoadShotTakes?.let { loader ->
                                    onCandidatesUpdated(runCatchingCancellable { loader(targetShot.id) }.getOrElse { candidates })
                                }
                            },
                            onFailure = { err ->
                                onStatusMessage("设置定稿失败：${err.message ?: "未知错误"}")
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onStatusMessage("设置定稿失败：${e.message ?: "未知错误"}")
                    }
                }
            }
        },
        onCleanupObsoleteTakes = { keepTakeId ->
            val cleaner = onCleanupObsoleteTakes
            if (cleaner == null) {
                onStatusMessage("当前环境暂未接入废弃 Take 清理服务")
            } else {
                scope.launch {
                    try {
                        cleaner(targetShot.id, keepTakeId).fold(
                            onSuccess = { report ->
                                val freed = TakeStorageCleaner.formatMegabytes(report.reclaimedBytes)
                                onStatusMessage("已清理 ${report.deletedCount} 个废弃 Take，释放 $freed")
                                onLoadShotTakes?.let { loader ->
                                    onCandidatesUpdated(runCatchingCancellable { loader(targetShot.id) }.getOrElse { candidates })
                                }
                            },
                            onFailure = { err ->
                                onStatusMessage("清理废弃 Take 失败：${err.message ?: "未知错误"}")
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onStatusMessage("清理废弃 Take 失败：${e.message ?: "未知错误"}")
                    }
                }
            }
        }
    )
}
