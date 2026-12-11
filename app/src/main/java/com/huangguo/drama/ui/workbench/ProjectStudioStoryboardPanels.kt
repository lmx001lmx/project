package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.huangguo.drama.data.BatchReplaceFieldScope
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.data.TakeCleanupReport
import com.huangguo.drama.data.TakeStorageCleaner
import com.huangguo.drama.data.remote.AutoEpisodeDirector
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val DisclosureCardSurface = Color(0xFFFFFFFF)
private val DisclosureCardBorder = Color(0xFFE2E8F0)
private val DisclosureAccentBlue = Color(0xFF2563EB)
private val DisclosureBadgeBg = Color(0xFFEFF6FF)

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
    defaultProviderId: String,
    enableAutoLipSync: Boolean,
    isEstimatingCost: Boolean,
    productionCostEstimate: ProductionCostEstimate?,
    onEstimateEpisodeCost: (episodeId: String) -> Unit
) {
    val defaultProvider = remember(defaultProviderId) {
        VideoProviderType.entries.firstOrNull { it.id == defaultProviderId }
            ?: VideoProviderType.LOCAL_DEMO
    }
    val costEstimate = remember(shots, defaultProviderId, enableAutoLipSync) {
        AutoEpisodeDirector.estimateEpisodeCost(
            shots = shots,
            videoProvider = defaultProvider,
            enableLipSync = enableAutoLipSync
        )
    }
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
                    text = "预算预估：${costEstimate.shotCount}镜 / ${costEstimate.totalDurationSeconds}s · 约 ¥${String.format(Locale.US, "%.2f", costEstimate.estimatedCostCny)} · 预计 ${costEstimate.estimatedMinutes} 分钟",
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (productionCostEstimate == null && costEstimate.breakdown.isNotBlank()) {
                    Text(
                        text = costEstimate.breakdown,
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
internal fun AdvancedDirectorToolsDisclosureCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    currentEp: Episode?,
    selectedEpisodeId: String,
    shots: List<StoryboardShot>,
    filteredShots: List<StoryboardShot>,
    videoConfigs: List<VideoModelConfig>,
    lockedShotIds: Set<String>,
    selectedPresetShotId: String?,
    canUndo: Boolean,
    canRedo: Boolean,
    undoCount: Int,
    redoCount: Int,
    nextUndoLabel: String,
    nextRedoLabel: String?,
    onUndoShotEdit: () -> Unit,
    onRedoShotEdit: () -> Unit,
    wave8MultiSelectMode: Boolean,
    onToggleWave8MultiSelectMode: (Boolean) -> Unit,
    wave8Selection: Wave8StoryboardSelectionState,
    onWave8SelectionChange: (Wave8StoryboardSelectionState) -> Unit,
    wave8Busy: Boolean,
    onWave8BusyChange: (Boolean) -> Unit,
    wave8Actions: StudioWave8Actions,
    onEnqueueBackgroundBatch: (String) -> Unit,
    continuityStates: List<ContinuityStateUiItem>,
    continuityWarningsCount: Int,
    continuityWarningSummary: String,
    isExtractingContinuity: Boolean,
    onAddContinuityState: (ContinuityCategoryUi, String, String) -> Unit,
    onDeleteContinuityState: (String) -> Unit,
    onAutoExtractContinuity: () -> Unit,
    promptPresets: List<PromptPresetUiItem>,
    onApplyPresetToShot: (shotId: String, preset: PromptPresetUiItem) -> Unit,
    onApplyPresetToEpisode: (preset: PromptPresetUiItem) -> Unit,
    onSaveCustomPresetFromShot: (name: String, category: String, promptSnippet: String) -> Unit,
    onDeleteCustomPreset: ((presetId: String) -> Unit)?,
    promptLintSummary: String,
    promptRiskyShotCount: Int,
    promptHighRiskCount: Int,
    pacingScore: Int?,
    pacingSummary: String,
    onRunPromptLint: () -> Unit,
    onAutoSanitizePrompts: () -> Unit,
    onAnalyzePacing: () -> Unit,
    onAutoOptimizePacing: () -> Unit,
    onStatusMessage: (String) -> Unit,
    scope: CoroutineScope
) {
    val hiddenToolsCount = remember(currentEp, selectedEpisodeId, shots.isNotEmpty()) {
        var count = 0
        if (currentEp != null) count += 4 // Undo/Redo, Continuity, Prompt Presets, Safety & Pacing
        if (shots.isNotEmpty()) count += 1 // Batch multi-select management
        if (selectedEpisodeId.isNotBlank()) count += 1 // WorkManager background queue
        count
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(DisclosureCardSurface)
            .border(1.dp, DisclosureCardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpanded),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "高级导演工具",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(DisclosureBadgeBg)
                        .border(1.dp, DisclosureAccentBlue.copy(alpha = 0.25f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "$hiddenToolsCount 项工具",
                        color = DisclosureAccentBlue,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (expanded) "收起" else "展开",
                    color = DisclosureAccentBlue,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起高级导演工具" else "展开高级导演工具",
                    tint = DisclosureAccentBlue,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (!expanded) {
            Text(
                text = "撤销重做 · 批量多选 · 后台持久化队列 · 连贯性追踪 · 提示词预设 · 风控体检",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            HorizontalDivider(color = DisclosureCardBorder, thickness = 1.dp)

            if (currentEp != null) {
                StoryboardUndoRedoBar(
                    canUndo = canUndo,
                    canRedo = canRedo,
                    undoCount = undoCount,
                    redoCount = redoCount,
                    nextUndoLabel = nextUndoLabel,
                    nextRedoLabel = nextRedoLabel,
                    onUndo = onUndoShotEdit,
                    onRedo = onRedoShotEdit
                )
            }

            if (shots.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChipButton(
                            label = if (wave8MultiSelectMode) "退出批量多选" else "批量多选管理",
                            selected = wave8MultiSelectMode
                        ) {
                            val nextMode = !wave8MultiSelectMode
                            onToggleWave8MultiSelectMode(nextMode)
                            onWave8SelectionChange(
                                if (nextMode) {
                                    wave8Selection.enterSelectionMode()
                                } else {
                                    wave8Selection.exitSelectionMode()
                                }
                            )
                        }
                        if (wave8MultiSelectMode) {
                            Text(
                                text = "已选 ${wave8Selection.selectionCount}/${shots.size} 镜",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                    }
                    if (wave8MultiSelectMode) {
                        Wave8StoryboardBatchBar(
                            selectionState = wave8Selection,
                            allShotIds = filteredShots.map { it.id },
                            onSelectAll = {
                                onWave8SelectionChange(wave8Selection.selectAll(filteredShots.map { it.id }))
                            },
                            onClearSelection = {
                                onWave8SelectionChange(wave8Selection.clear())
                            },
                            onBatchLock = { ids, locked ->
                                scope.launch {
                                    onWave8BusyChange(true)
                                    try {
                                        wave8Actions.onBatchLockShots(ids, locked)
                                            .onSuccess { n ->
                                                onStatusMessage(if (locked) "已批量锁定 $n 个分镜" else "已批量解锁 $n 个分镜")
                                            }
                                            .onFailure {
                                                onStatusMessage("批量锁定失败：${it.message ?: "未知错误"}")
                                            }
                                    } finally {
                                        onWave8BusyChange(false)
                                    }
                                }
                            },
                            onBatchChangeProvider = { ids, providerId ->
                                scope.launch {
                                    onWave8BusyChange(true)
                                    try {
                                        val modelName = videoConfigs
                                            .firstOrNull { it.providerType.id == providerId }
                                            ?.modelName
                                            .orEmpty()
                                        wave8Actions.onBatchChangeProvider(selectedEpisodeId, ids, providerId, modelName)
                                            .onSuccess { n -> onStatusMessage("已将 $n 个分镜切换至 $providerId") }
                                            .onFailure { onStatusMessage("批量切换厂商失败：${it.message ?: "未知错误"}") }
                                    } finally {
                                        onWave8BusyChange(false)
                                    }
                                }
                            },
                            onBatchChangeDuration = { ids, durationSec ->
                                scope.launch {
                                    onWave8BusyChange(true)
                                    try {
                                        wave8Actions.onBatchChangeDuration(selectedEpisodeId, ids, durationSec)
                                            .onSuccess { n -> onStatusMessage("已将 $n 个分镜时长设为 ${durationSec}s") }
                                            .onFailure { onStatusMessage("批量改时长失败：${it.message ?: "未知错误"}") }
                                    } finally {
                                        onWave8BusyChange(false)
                                    }
                                }
                            },
                            onBatchDelete = { ids ->
                                scope.launch {
                                    onWave8BusyChange(true)
                                    try {
                                        wave8Actions.onBatchDeleteShots(selectedEpisodeId, ids)
                                            .onSuccess { n ->
                                                onWave8SelectionChange(wave8Selection.clear())
                                                onStatusMessage("已批量删除 $n 个分镜")
                                            }
                                            .onFailure { onStatusMessage("批量删除失败：${it.message ?: "未知错误"}") }
                                    } finally {
                                        onWave8BusyChange(false)
                                    }
                                }
                            },
                            lockedShotIds = lockedShotIds,
                            isBusy = wave8Busy,
                            onExitSelectionMode = {
                                onToggleWave8MultiSelectMode(false)
                                onWave8SelectionChange(wave8Selection.exitSelectionMode())
                            }
                        )
                    }
                }
            }

            if (selectedEpisodeId.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (shots.isNotEmpty()) HuangguoColors.InfoSoftBg else HuangguoColors.SurfaceElevated)
                        .clickable(enabled = shots.isNotEmpty()) { onEnqueueBackgroundBatch(selectedEpisodeId) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "后台持久化队列出片 (WorkManager · 切后台/锁屏不中断)",
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (currentEp != null) {
                ContinuityTrackerPanel(
                    currentEpisodeIndex = currentEp.episodeNumber,
                    activeStates = continuityStates,
                    warningCount = continuityWarningsCount,
                    warningSummary = continuityWarningSummary,
                    isExtracting = isExtractingContinuity,
                    initiallyExpanded = false,
                    onAddState = onAddContinuityState,
                    onDeleteState = onDeleteContinuityState,
                    onAutoExtractFromChapter = onAutoExtractContinuity
                )

                val targetPresetShot = shots.firstOrNull { it.id == selectedPresetShotId } ?: shots.firstOrNull()
                val unlockedCount = shots.count { it.id !in lockedShotIds }
                PromptPresetLibraryPanel(
                    presets = promptPresets,
                    selectedShotLabel = targetPresetShot?.let { "镜 #${it.shotIndex}" },
                    unlockedShotCount = unlockedCount,
                    initiallyExpanded = false,
                    onApplyToSelectedShot = { preset ->
                        if (targetPresetShot != null) {
                            onApplyPresetToShot(targetPresetShot.id, preset)
                        } else {
                            onStatusMessage("当前集暂无可套用的分镜")
                        }
                    },
                    onApplyToUnlockedShots = { preset ->
                        onApplyPresetToEpisode(preset)
                    },
                    onSaveCustomPreset = { name, category, promptSnippet ->
                        onSaveCustomPresetFromShot(name, category, promptSnippet)
                    },
                    onDeleteCustomPreset = onDeleteCustomPreset
                )

                PromptSafetyAndPacingPanel(
                    riskyShotCount = promptRiskyShotCount,
                    highRiskCount = promptHighRiskCount,
                    lintSummary = promptLintSummary,
                    pacingScore = pacingScore,
                    pacingSummary = pacingSummary,
                    initiallyExpanded = false,
                    onRunPromptLint = onRunPromptLint,
                    onAutoSanitizePrompts = onAutoSanitizePrompts,
                    onAnalyzePacing = onAnalyzePacing,
                    onAutoOptimizePacing = onAutoOptimizePacing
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
                                    onCandidatesUpdated(runCatching { loader(targetShot.id) }.getOrElse { candidates })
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
                                    onCandidatesUpdated(runCatching { loader(targetShot.id) }.getOrElse { candidates })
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

@Composable
internal fun EpisodeSnapshotsPanel(
    selectedEpisodeId: String,
    episodeSnapshots: List<EpisodeSnapshot>,
    snapshotLabelDraft: String,
    onSnapshotLabelDraftChange: (String) -> Unit,
    isSavingSnapshot: Boolean,
    isRestoringSnapshot: Boolean,
    onSaveSnapshot: (label: String) -> Unit,
    onRestoreSnapshot: (snapshotId: String) -> Unit,
    onDeleteSnapshot: (snapshotId: String) -> Unit
) {
    val snapDateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "分镜历史快照（最多保留 5 条）",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            ChipButton(
                label = if (isSavingSnapshot) "保存中..." else "保存当前快照",
                selected = true,
                enabled = !isSavingSnapshot && selectedEpisodeId.isNotBlank()
            ) {
                val lbl = snapshotLabelDraft.trim().ifBlank {
                    "快照 ${snapDateFmt.format(Date())}"
                }
                onSnapshotLabelDraftChange("")
                onSaveSnapshot(lbl)
            }
        }
        OutlinedTextField(
            value = snapshotLabelDraft,
            onValueChange = onSnapshotLabelDraftChange,
            label = { Text("快照备注（选填）") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        if (episodeSnapshots.isEmpty()) {
            Text(
                text = "暂无历史快照，点击「保存当前快照」留存当前分镜版本",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            episodeSnapshots.take(5).forEach { snap ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = snap.label.ifBlank { "版本快照" },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${snapDateFmt.format(Date(snap.createdAt))} · ${snap.shotCount}镜 · ${snap.totalDurationSeconds}s",
                            color = HuangguoColors.TextMuted,
                            fontSize = 10.5.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ChipButton(
                            label = if (isRestoringSnapshot) "回滚中..." else "一键回滚",
                            selected = true,
                            enabled = !isRestoringSnapshot
                        ) {
                            onRestoreSnapshot(snap.id)
                        }
                        ChipButton(
                            label = "删除",
                            selected = false,
                            enabled = !isRestoringSnapshot
                        ) {
                            onDeleteSnapshot(snap.id)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BatchReplacePanel(
    selectedEpisodeId: String,
    batchFindText: String,
    onBatchFindTextChange: (String) -> Unit,
    batchReplaceText: String,
    onBatchReplaceTextChange: (String) -> Unit,
    batchReplaceScope: BatchReplaceFieldScope,
    onBatchReplaceScopeChange: (BatchReplaceFieldScope) -> Unit,
    batchReplaceWholeBook: Boolean,
    onBatchReplaceWholeBookChange: (Boolean) -> Unit,
    isBatchReplacing: Boolean,
    batchReplacePreview: BatchReplacePreview?,
    onPreviewBatchReplace: (episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope) -> Unit,
    onApplyBatchReplace: (episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "分镜文本批量查找替换",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ChipButton(
                    label = "本集",
                    selected = !batchReplaceWholeBook
                ) { onBatchReplaceWholeBookChange(false) }
                ChipButton(
                    label = "全书",
                    selected = batchReplaceWholeBook
                ) { onBatchReplaceWholeBookChange(true) }
            }
        }
        OutlinedTextField(
            value = batchFindText,
            onValueChange = onBatchFindTextChange,
            label = { Text("查找词") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = batchReplaceText,
            onValueChange = onBatchReplaceTextChange,
            label = { Text("替换为") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BatchReplaceFieldScope.entries.forEach { scopeOption ->
                ChipButton(
                    label = scopeOption.label,
                    selected = batchReplaceScope == scopeOption
                ) {
                    onBatchReplaceScopeChange(scopeOption)
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChipButton(
                label = if (isBatchReplacing) "处理中..." else "预览命中",
                selected = false,
                enabled = !isBatchReplacing && batchFindText.isNotEmpty()
            ) {
                val targetEpId = if (batchReplaceWholeBook) null else selectedEpisodeId.takeIf { it.isNotBlank() }
                onPreviewBatchReplace(targetEpId, batchFindText, batchReplaceText, batchReplaceScope)
            }
            ChipButton(
                label = if (isBatchReplacing) "替换中..." else "执行替换",
                selected = true,
                enabled = !isBatchReplacing && batchFindText.isNotEmpty()
            ) {
                val targetEpId = if (batchReplaceWholeBook) null else selectedEpisodeId.takeIf { it.isNotBlank() }
                onApplyBatchReplace(targetEpId, batchFindText, batchReplaceText, batchReplaceScope)
            }
        }
        batchReplacePreview?.let { preview ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "命中 ${preview.matchedShotCount} 镜（共 ${preview.totalOccurrences} 处）· 跳过已锁定 ${preview.skippedLockedShotCount} 镜",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                preview.samplePreviews.take(3).forEach { sample ->
                    Text(
                        text = "• $sample",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
