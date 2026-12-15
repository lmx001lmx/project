package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private val DisclosureCardSurface = Color(0xFFFFFFFF)
private val DisclosureCardBorder = Color(0xFFE2E8F0)
private val DisclosureAccentBlue = Color(0xFF2563EB)
private val DisclosureBadgeBg = Color(0xFFEFF6FF)


@Composable
internal fun AdvancedDirectorToolsDisclosureCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    currentEp: Episode?,
    selectedEpisodeId: String,
    shots: List<StoryboardShot>,
    filteredShots: List<StoryboardShot>,
    videoConfigs: List<VideoModelConfig>,
    projectVideoOverride: String = "",
    projectModelOverride: String = "",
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
                                    if (projectVideoOverride.isNotBlank()) {
                                        onStatusMessage("项目已指定 $projectVideoOverride，请先在项目模型路由中修改供应商")
                                        return@launch
                                    }
                                    onWave8BusyChange(true)
                                    try {
                                        val modelName = projectModelOverride.ifBlank {
                                            videoConfigs.firstOrNull { it.providerType.id == providerId }?.modelName.orEmpty()
                                        }
                                        wave8Actions.onBatchChangeProvider(selectedEpisodeId, ids, providerId, modelName)
                                            .onSuccess { n -> onStatusMessage("已更新 $n 个分镜的首选模型：$providerId · $modelName") }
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
