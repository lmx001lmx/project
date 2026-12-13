package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.ProjectStyleControls
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File

private val ScriptDisclosureCardBg = Color(0xFFFFFFFF)
private val ScriptDisclosureBorder = Color(0xFFE2E8F0)
private val ScriptDisclosureAccent = Color(0xFF2563EB)
private val ScriptDisclosureAccentSoft = Color(0xFFEFF6FF)

private val NARRATOR_VOICE_PRESETS = listOf(
    "zh_male_calm" to "沉稳男声",
    "zh_female_warm" to "温润女声",
    "zh_male_magnetic" to "磁性解说",
    "zh_female_dramatic" to "悬疑女声"
)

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
internal fun NovelImportAndSettingsCard(
    project: DramaProject,
    episodes: List<Episode>,
    unadaptedEpisodeIds: List<String>,
    currentEp: Episode?,
    activeAspectRatio: VideoAspectRatio,
    isGenerating: Boolean,
    isImportingNovel: Boolean,
    isImportingNovelFile: Boolean,
    isCopyingNovelFile: Boolean,
    isReadingMarkdownFile: Boolean,
    isAdaptingFaithfully: Boolean,
    isBatchAdaptingFaithfully: Boolean,
    faithfulTargetShots: Int,
    onFaithfulTargetShotsChange: (Int) -> Unit,
    maxBudgetCny: Double,
    onMaxBudgetCnyChange: (Double) -> Unit,
    onLaunchNovelFilePicker: () -> Unit,
    onLaunchMarkdownFilePicker: () -> Unit,
    onUpdateProjectSettings: (aspectRatio: String, narratorVoiceId: String, storyBibleNotes: String) -> Unit,
    onStatusMessage: (String) -> Unit,
    onPreviewNarratorVoice: (sampleText: String, voiceId: String) -> Unit,
    onAdaptChapterFaithfully: (episodeId: String, targetShotCount: Int) -> Unit,
    onBatchAdaptChaptersFaithfully: (targetShotCount: Int) -> Unit,
    onEnqueueBackgroundBatchAdapt: ((episodeIds: List<String>, targetShotCount: Int) -> Unit)?,
    onImportStoryboardMarkdown: ((String) -> Unit)?,
    onEnqueueAutoProduceProject: (maxBudgetCny: Double) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "整本小说导入 (.txt / .md / .docx / .epub)",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "自动识别章节结构，保留原著文本用于对照出片",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ChipButton(
                label = if (isImportingNovelFile || isCopyingNovelFile) "导入中..." else "导入小说文件",
                selected = true,
                enabled = !isImportingNovelFile && !isCopyingNovelFile && !isImportingNovel
            ) {
                onLaunchNovelFilePicker()
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "全书画幅",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            VideoAspectRatio.entries.forEach { ratio ->
                ChipButton(
                    label = ratio.displayName,
                    selected = activeAspectRatio == ratio
                ) {
                    onUpdateProjectSettings(ratio.ratio, project.narratorVoiceId, project.storyBibleNotes)
                    onStatusMessage("已切换全书画幅：${ratio.displayName}")
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "旁白音色",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            NARRATOR_VOICE_PRESETS.forEach { (voiceId, label) ->
                ChipButton(
                    label = label,
                    selected = project.narratorVoiceId == voiceId
                ) {
                    onUpdateProjectSettings(project.aspectRatio, voiceId, project.storyBibleNotes)
                    onStatusMessage("已切换旁白讲述人音色：$label")
                }
            }
            ChipButton(
                label = "试听旁白",
                selected = false
            ) {
                val rawSample = currentEp?.sourceNovelText
                    ?.trim()
                    ?.split('。', '！', '？', '\n')
                    ?.firstOrNull { it.isNotBlank() }
                    ?.trim()
                    ?.take(60)
                    .orEmpty()
                    .ifBlank {
                        currentEp?.synopsis?.trim().orEmpty()
                            .ifBlank { project.logline.trim() }
                            .ifBlank { "夜幕低垂，属于这段故事的序章就此拉开。" }
                    }
                onPreviewNarratorVoice(rawSample, project.narratorVoiceId)
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "原著忠实拆镜",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            listOf(8, 12, 20).forEach { targetCount ->
                ChipButton(
                    label = "${targetCount}镜",
                    selected = faithfulTargetShots == targetCount,
                    enabled = !isAdaptingFaithfully && !isBatchAdaptingFaithfully
                ) {
                    onFaithfulTargetShotsChange(targetCount)
                }
            }
            ChipButton(
                label = if (isAdaptingFaithfully) "忠实拆解中..." else "按原著忠实拆解本章",
                selected = true,
                enabled = currentEp != null && !isAdaptingFaithfully && !isBatchAdaptingFaithfully && !isGenerating && !isImportingNovel && !isImportingNovelFile
            ) {
                currentEp?.let { ep ->
                    onAdaptChapterFaithfully(ep.id, faithfulTargetShots)
                }
            }
            OutlinedButton(
                onClick = { onBatchAdaptChaptersFaithfully(faithfulTargetShots) },
                enabled = unadaptedEpisodeIds.isNotEmpty() && !isBatchAdaptingFaithfully && !isAdaptingFaithfully && !isGenerating && !isImportingNovel && !isImportingNovelFile,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (unadaptedEpisodeIds.isNotEmpty() && !isBatchAdaptingFaithfully && !isAdaptingFaithfully) {
                        HuangguoColors.MangoGold
                    } else {
                        HuangguoColors.BorderSubtle
                    }
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Color.White,
                    contentColor = HuangguoColors.MangoGold,
                    disabledContainerColor = HuangguoColors.SurfaceElevated,
                    disabledContentColor = HuangguoColors.TextMuted
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(28.dp)
            ) {
                Text(
                    text = if (isBatchAdaptingFaithfully) "批量拆解中..." else "批量拆解未拆章节",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (onEnqueueBackgroundBatchAdapt != null) {
                ChipButton(
                    label = "后台拆解未拆章节（${unadaptedEpisodeIds.size}）",
                    selected = false,
                    enabled = unadaptedEpisodeIds.isNotEmpty() && !isBatchAdaptingFaithfully && !isAdaptingFaithfully &&
                        !isGenerating && !isImportingNovel && !isImportingNovelFile
                ) {
                    if (unadaptedEpisodeIds.isNotEmpty()) onEnqueueBackgroundBatchAdapt(unadaptedEpisodeIds, faithfulTargetShots)
                }
            }
            if (onImportStoryboardMarkdown != null) {
                ChipButton(
                    label = if (isReadingMarkdownFile) "读取脚本中..." else "回导分镜脚本 (.md)",
                    selected = false,
                    enabled = !isReadingMarkdownFile
                ) {
                    onLaunchMarkdownFilePicker()
                }
            }
            ChipButton(
                label = "后台多章连制",
                selected = false,
                enabled = episodes.isNotEmpty()
            ) {
                onEnqueueAutoProduceProject(maxBudgetCny)
            }
            Text(
                text = "预算熔断",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            listOf(
                "不限" to 0.0,
                "¥50" to 50.0,
                "¥200" to 200.0,
                "¥500" to 500.0,
                "¥1000" to 1000.0,
                "¥2000" to 2000.0
            ).forEach { (budgetLabel, budgetValue) ->
                ChipButton(
                    label = budgetLabel,
                    selected = maxBudgetCny == budgetValue
                ) {
                    onMaxBudgetCnyChange(budgetValue)
                }
            }
        }
    }
}

@Composable
internal fun LongNovelSplitSubPanel(
    longNovelText: String,
    onLongNovelTextChange: (String) -> Unit,
    splitEpisodeCount: Int,
    onSplitEpisodeCountChange: (Int) -> Unit,
    isImportingNovel: Boolean,
    onImportNovelSplit: (novelText: String, episodeCount: Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceDark)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = longNovelText,
            onValueChange = onLongNovelTextChange,
            label = { Text("粘贴小说或长剧本正文") },
            minLines = 4,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("拆分集数：${splitEpisodeCount}集", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(2, 3, 5).forEach { count ->
                    ChipButton(
                        label = "${count}集",
                        selected = splitEpisodeCount == count,
                        enabled = !isImportingNovel
                    ) { onSplitEpisodeCountChange(count) }
                }
            }
        }
        MangoGradientButton(
            text = if (isImportingNovel) "正在拆分为多集..." else "一键拆分为多集",
            enabled = !isImportingNovel && longNovelText.isNotBlank(),
            onClick = { onImportNovelSplit(longNovelText, splitEpisodeCount) },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChapterNovelSourceAndFidelityCard(
    currentEp: Episode,
    episodes: List<Episode>,
    isEditingNovelSource: Boolean,
    onToggleEditNovelSource: () -> Unit,
    editChapterTitle: String,
    onEditChapterTitleChange: (String) -> Unit,
    editChapterNovelText: String,
    onEditChapterNovelTextChange: (String) -> Unit,
    isUpdatingNovelSource: Boolean,
    onCancelEditNovelSource: () -> Unit,
    onSaveNovelSource: () -> Unit,
    isSplittingEpisode: Boolean,
    isMergingEpisodeWithNext: Boolean,
    onSplitEpisodeInHalf: (episodeId: String) -> Unit,
    onMergeEpisodeWithNext: (episodeId: String) -> Unit,
    isAnalyzingFidelity: Boolean,
    fidelityReport: NovelFidelityReport?,
    onAnalyzeNovelFidelity: (episodeId: String) -> Unit,
    showMissingDialoguesPreview: Boolean,
    onToggleMissingDialoguesPreview: () -> Unit,
    onAutoBindMissingCharacters: (() -> Unit)?,
    onRepairMissingDialogues: (() -> Unit)?,
    showStoryMemoryEditor: Boolean,
    onToggleStoryMemoryEditor: () -> Unit,
    storyMemoryDraft: String,
    onStoryMemoryDraftChange: (String) -> Unit,
    isUpdatingStoryMemory: Boolean,
    onSaveStoryMemory: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "本章原著对照",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${currentEp.title} · ${currentEp.sourceNovelText.length}字",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ChipButton(
                label = if (isEditingNovelSource) "收起编辑" else "编辑原著",
                selected = isEditingNovelSource,
                enabled = !isUpdatingNovelSource
            ) {
                onToggleEditNovelSource()
            }
        }
        if (isEditingNovelSource) {
            OutlinedTextField(
                value = editChapterTitle,
                onValueChange = onEditChapterTitleChange,
                label = { Text("章节标题") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = editChapterNovelText,
                onValueChange = onEditChapterNovelTextChange,
                label = { Text("本章原著正文") },
                minLines = 3,
                maxLines = 6,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    enabled = !isUpdatingNovelSource,
                    onClick = onCancelEditNovelSource
                ) {
                    Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.width(6.dp))
                ChipButton(
                    label = if (isUpdatingNovelSource) "保存中..." else "保存原著",
                    selected = true,
                    enabled = !isUpdatingNovelSource && editChapterTitle.isNotBlank()
                ) {
                    onSaveNovelSource()
                }
            }
        } else {
            Text(
                text = currentEp.sourceNovelText.ifBlank { "暂未录入本章原著正文，点击「编辑原著」补充或校对" },
                color = if (currentEp.sourceNovelText.isNotBlank()) HuangguoColors.TextSecondary else HuangguoColors.TextMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(10.dp)
            )
        }
        val currentEpIndex = episodes.indexOfFirst { it.id == currentEp.id }
        val hasNextEpisode = currentEpIndex >= 0 && currentEpIndex < episodes.lastIndex
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ChipButton(
                label = if (isSplittingEpisode) "拆章中..." else "对半拆章",
                selected = false,
                enabled = !isSplittingEpisode && !isMergingEpisodeWithNext && !isUpdatingNovelSource
            ) {
                onSplitEpisodeInHalf(currentEp.id)
            }
            ChipButton(
                label = if (isMergingEpisodeWithNext) "合并中..." else "与下章合并",
                selected = false,
                enabled = hasNextEpisode && !isMergingEpisodeWithNext && !isSplittingEpisode && !isUpdatingNovelSource
            ) {
                onMergeEpisodeWithNext(currentEp.id)
            }
            ChipButton(
                label = if (isAnalyzingFidelity) "核对中..." else "原著忠实度核对",
                selected = fidelityReport != null,
                enabled = !isAnalyzingFidelity
            ) {
                onAnalyzeNovelFidelity(currentEp.id)
            }
            ChipButton(
                label = if (showStoryMemoryEditor) "收起跨章记忆" else "跨章连贯记忆",
                selected = showStoryMemoryEditor || currentEp.storyMemorySummary.isNotBlank()
            ) {
                onToggleStoryMemoryEditor()
            }
        }
        if (fidelityReport != null) {
            FidelityDiagnosticReportPanel(
                fidelityReport = fidelityReport,
                showMissingDialoguesPreview = showMissingDialoguesPreview,
                onToggleMissingDialoguesPreview = onToggleMissingDialoguesPreview,
                onAutoBindMissingCharacters = onAutoBindMissingCharacters,
                onRepairMissingDialogues = onRepairMissingDialogues
            )
        }
        if (showStoryMemoryEditor) {
            ChapterStoryMemoryEditorPanel(
                storyMemoryDraft = storyMemoryDraft,
                onStoryMemoryDraftChange = onStoryMemoryDraftChange,
                isUpdatingStoryMemory = isUpdatingStoryMemory,
                onSaveStoryMemory = onSaveStoryMemory
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FidelityDiagnosticReportPanel(
    fidelityReport: NovelFidelityReport,
    showMissingDialoguesPreview: Boolean,
    onToggleMissingDialoguesPreview: () -> Unit,
    onAutoBindMissingCharacters: (() -> Unit)?,
    onRepairMissingDialogues: (() -> Unit)?
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "原著忠实度：对白覆盖率 ${fidelityReport.dialogueCoveragePercent}%",
                color = HuangguoColors.MangoGold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "总时长 ${fidelityReport.estimatedTotalDurationSec}s · ${fidelityReport.shotCount}镜",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
        }
        if (fidelityReport.missingCharacterNames.isNotEmpty()) {
            Text(
                text = "漏绑角色：${fidelityReport.missingCharacterNames.joinToString("、")}",
                color = HuangguoColors.WarningInk,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        } else {
            Text(
                text = "角色绑定完整，无漏绑人物",
                color = HuangguoColors.EmeraldDone,
                fontSize = 11.sp
            )
        }
        if (fidelityReport.summary.isNotBlank()) {
            Text(
                text = fidelityReport.summary,
                color = HuangguoColors.TextPrimary,
                fontSize = 11.sp
            )
        }
        fidelityReport.suggestions.forEach { tip ->
            Text(
                text = "• $tip",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
        }
        if (fidelityReport.missingDialogues.isNotEmpty()) {
            MissingDialoguesPreviewBox(
                missingDialogues = fidelityReport.missingDialogues,
                expanded = showMissingDialoguesPreview,
                onToggle = onToggleMissingDialoguesPreview
            )
        }
        if (onAutoBindMissingCharacters != null || onRepairMissingDialogues != null) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (onAutoBindMissingCharacters != null) {
                    ChipButton(
                        label = "一键补绑角色（免费）",
                        selected = fidelityReport.missingCharacterNames.isNotEmpty() || fidelityReport.missingCharacterIds.isNotEmpty(),
                        enabled = true
                    ) {
                        onAutoBindMissingCharacters()
                    }
                }
                if (onRepairMissingDialogues != null) {
                    ChipButton(
                        label = "AI 补齐遗漏对白",
                        selected = fidelityReport.missingDialogues.isNotEmpty(),
                        enabled = true
                    ) {
                        onRepairMissingDialogues()
                    }
                }
            }
        }
    }
}

@Composable
internal fun MissingDialoguesPreviewBox(
    missingDialogues: List<String>,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val missingCount = missingDialogues.size
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "遗漏对白预览（共 $missingCount 条）",
                color = HuangguoColors.WarningInk,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = if (expanded) "收起 ▲" else "展开 ▼",
                color = HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (expanded) {
            missingDialogues.take(5).forEachIndexed { idx, line ->
                Text(
                    text = "${idx + 1}. $line",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (missingCount > 5) {
                Text(
                    text = "… 另有 ${missingCount - 5} 条遗漏对白",
                    color = HuangguoColors.TextMuted,
                    fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
internal fun ChapterStoryMemoryEditorPanel(
    storyMemoryDraft: String,
    onStoryMemoryDraftChange: (String) -> Unit,
    isUpdatingStoryMemory: Boolean,
    onSaveStoryMemory: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "跨章连贯记忆摘要（用于下一章续写与人物状态承接）",
            color = HuangguoColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
        OutlinedTextField(
            value = storyMemoryDraft,
            onValueChange = onStoryMemoryDraftChange,
            label = { Text("本章核心剧情与人物状态记忆") },
            minLines = 2,
            maxLines = 5,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            ChipButton(
                label = if (isUpdatingStoryMemory) "保存记忆中..." else "保存跨章记忆",
                selected = true,
                enabled = !isUpdatingStoryMemory
            ) {
                onSaveStoryMemory()
            }
        }
    }
}

@Composable
internal fun AdvancedScriptToolsDisclosureHeader(
    expanded: Boolean,
    glossaryRuleCount: Int,
    templateCount: Int,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ScriptDisclosureCardBg)
            .border(
                width = 1.dp,
                color = if (expanded) ScriptDisclosureAccent.copy(alpha = 0.35f) else ScriptDisclosureBorder,
                shape = RoundedCornerShape(16.dp)
            )
            .clickable { onToggle() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(ScriptDisclosureAccent)
                )
                Text(
                    text = "高级剧本与卷轴工具",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "词典 $glossaryRuleCount 条 · 模板 $templateCount 套 · 有声书切镜 · 情绪板锚定",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(99.dp))
                .background(if (expanded) ScriptDisclosureAccentSoft else ScriptDisclosureCardBg)
                .border(1.dp, ScriptDisclosureAccent.copy(alpha = 0.4f), RoundedCornerShape(99.dp))
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Text(
                text = if (expanded) "收起工具" else "展开工具",
                color = ScriptDisclosureAccent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
internal fun ProjectGlossaryConfigCard(
    projectGlossary: ProjectGlossaryConfig?,
    showGlossaryCard: Boolean,
    onToggleGlossaryCard: () -> Unit,
    pronunciationDraft: String,
    onPronunciationDraftChange: (String) -> Unit,
    negativePromptDraft: String,
    onNegativePromptDraftChange: (String) -> Unit,
    introVideoPathDraft: String,
    onIntroVideoPathDraftChange: (String) -> Unit,
    outroVideoPathDraft: String,
    onOutroVideoPathDraftChange: (String) -> Unit,
    isSavingGlossary: Boolean,
    onSaveProjectGlossary: (ProjectGlossaryConfig) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ScriptDisclosureCardBg)
            .border(
                1.dp,
                if (showGlossaryCard) ScriptDisclosureAccent.copy(alpha = 0.45f) else ScriptDisclosureBorder,
                RoundedCornerShape(16.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleGlossaryCard() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "读音词典 & 全局负向词",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                val ruleCount = projectGlossary?.pronunciationMap?.size ?: 0
                Text(
                    text = "多音字纠偏（已配 $ruleCount 条）· 全局负向词 · 统一片头片尾",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ChipButton(
                label = if (showGlossaryCard) "收起配置" else "展开配置",
                selected = showGlossaryCard
            ) {
                onToggleGlossaryCard()
            }
        }
        if (showGlossaryCard) {
            OutlinedTextField(
                value = pronunciationDraft,
                onValueChange = onPronunciationDraftChange,
                label = { Text("读音词典（每行 词=读音，如 重楼=崇楼）") },
                minLines = 2,
                maxLines = 5,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = negativePromptDraft,
                onValueChange = onNegativePromptDraftChange,
                label = { Text("全局负向词 (Negative Prompt)") },
                minLines = 2,
                maxLines = 4,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = introVideoPathDraft,
                onValueChange = onIntroVideoPathDraftChange,
                label = { Text("统一片头视频路径 (选填)") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = outroVideoPathDraft,
                onValueChange = onOutroVideoPathDraftChange,
                label = { Text("统一片尾视频路径 (选填)") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                ChipButton(
                    label = if (isSavingGlossary) "保存中..." else "保存词典与负向词",
                    selected = true,
                    enabled = !isSavingGlossary
                ) {
                    val parsedMap = linkedMapOf<String, String>()
                    pronunciationDraft.lineSequence().forEach { rawLine ->
                        val line = rawLine.trim()
                        val sepIdx = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf('＝')
                        if (sepIdx > 0 && sepIdx < line.lastIndex) {
                            val key = line.substring(0, sepIdx).trim()
                            val value = line.substring(sepIdx + 1).trim()
                            if (key.isNotEmpty() && value.isNotEmpty()) {
                                parsedMap[key] = value
                            }
                        }
                    }
                    onSaveProjectGlossary(
                        ProjectGlossaryConfig(
                            pronunciationMap = parsedMap,
                            customNegativePrompt = negativePromptDraft.trim(),
                            introVideoPath = introVideoPathDraft.trim(),
                            outroVideoPath = outroVideoPathDraft.trim()
                        )
                    )
                }
            }
        }
    }
}

@Composable
internal fun AudioFirstChapterSplitCard(
    showAudioFirstPanel: Boolean,
    onToggleAudioFirstPanel: () -> Unit,
    audioFirstTitle: String,
    onAudioFirstTitleChange: (String) -> Unit,
    audioFirstFile: File?,
    audioFirstFileName: String,
    onPickAudioFirstFile: () -> Unit,
    onClearAudioFirstFile: () -> Unit,
    audioFirstSubtitleText: String,
    onAudioFirstSubtitleTextChange: (String) -> Unit,
    isCopyingAudioFirst: Boolean,
    isImportingAudioFirst: Boolean,
    onSubmitAudioFirst: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ScriptDisclosureCardBg)
            .border(
                1.dp,
                if (showAudioFirstPanel) ScriptDisclosureAccent.copy(alpha = 0.45f) else ScriptDisclosureBorder,
                RoundedCornerShape(16.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleAudioFirstPanel() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "有声书自动切镜 (Audio-First)",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "选取音频或粘贴 SRT/LRC 字幕，自动按停顿与节奏切镜建章",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (showAudioFirstPanel) "收起" else "展开",
                color = ScriptDisclosureAccent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
        if (showAudioFirstPanel) {
            OutlinedTextField(
                value = audioFirstTitle,
                onValueChange = onAudioFirstTitleChange,
                label = { Text("章节标题（可选）") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ChipButton(
                    label = if (isCopyingAudioFirst) "读取音频中..." else "选取本地音频",
                    selected = audioFirstFile != null,
                    enabled = !isCopyingAudioFirst && !isImportingAudioFirst
                ) {
                    onPickAudioFirstFile()
                }
                Text(
                    text = if (audioFirstFileName.isNotBlank()) "已选：$audioFirstFileName" else "未选择音频（可仅粘贴字幕）",
                    color = if (audioFirstFileName.isNotBlank()) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (audioFirstFile != null) {
                    Text(
                        text = "清除",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        modifier = Modifier.clickable(enabled = !isImportingAudioFirst && !isCopyingAudioFirst) { onClearAudioFirstFile() }
                    )
                }
            }
            OutlinedTextField(
                value = audioFirstSubtitleText,
                onValueChange = onAudioFirstSubtitleTextChange,
                label = { Text("SRT/LRC 字幕粘贴（可选，留空按 WAV 静音能量自动切镜）") },
                minLines = 3,
                maxLines = 6,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            MangoGradientButton(
                text = if (isImportingAudioFirst) "切镜建章中..." else "开始切镜建章",
                enabled = !isImportingAudioFirst && !isCopyingAudioFirst && (audioFirstFile != null || audioFirstSubtitleText.isNotBlank()),
                onClick = onSubmitAudioFirst,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
internal fun ProjectStyleControlsCard(
    styleControls: ProjectStyleControls,
    showStyleControlsCard: Boolean,
    onToggleStyleControlsCard: () -> Unit,
    moodboardUrlDraft: String,
    onMoodboardUrlDraftChange: (String) -> Unit,
    moodboardLocalPathDraft: String,
    onMoodboardLocalPathDraftChange: (String) -> Unit,
    globalSeedDraft: String,
    onGlobalSeedDraftChange: (String) -> Unit,
    isSavingStyleControls: Boolean,
    onClearDrafts: () -> Unit,
    onSaveStyleControls: (moodboardLocalPath: String, moodboardUrl: String, globalSeed: Long?) -> Unit,
    onStatusMessage: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ScriptDisclosureCardBg)
            .border(
                1.dp,
                if (showStyleControlsCard) ScriptDisclosureAccent.copy(alpha = 0.45f) else ScriptDisclosureBorder,
                RoundedCornerShape(16.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleStyleControlsCard() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "风格情绪板 & 全局种子",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                val seedLabel = styleControls.globalSeed?.toString() ?: "随机"
                val moodLabel = if (styleControls.moodboardUrl.isNotBlank() || styleControls.moodboardLocalPath.isNotBlank()) "已配置情绪板" else "未配置情绪板"
                Text(
                    text = "$moodLabel · 全局 Seed：$seedLabel",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ChipButton(
                label = if (showStyleControlsCard) "收起" else "展开",
                selected = showStyleControlsCard
            ) {
                onToggleStyleControlsCard()
            }
        }
        if (showStyleControlsCard) {
            OutlinedTextField(
                value = moodboardUrlDraft,
                onValueChange = onMoodboardUrlDraftChange,
                label = { Text("风格情绪板图片 URL (选填)") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = moodboardLocalPathDraft,
                onValueChange = onMoodboardLocalPathDraftChange,
                label = { Text("风格情绪板本地路径 (选填)") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = globalSeedDraft,
                onValueChange = onGlobalSeedDraftChange,
                label = { Text("全局数字 Seed（留空表示随机）") },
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
                    enabled = !isSavingStyleControls,
                    onClick = onClearDrafts
                ) {
                    Text("清空", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.width(6.dp))
                ChipButton(
                    label = if (isSavingStyleControls) "保存中..." else "保存风格锚定",
                    selected = true,
                    enabled = !isSavingStyleControls
                ) {
                    val trimmedSeed = globalSeedDraft.trim()
                    val parsedSeed = if (trimmedSeed.isEmpty()) {
                        null
                    } else {
                        trimmedSeed.toLongOrNull()
                    }
                    if (trimmedSeed.isNotEmpty() && parsedSeed == null) {
                        onStatusMessage("全局 Seed 必须为纯数字，或留空表示随机")
                    } else {
                        onSaveStyleControls(
                            moodboardLocalPathDraft.trim(),
                            moodboardUrlDraft.trim(),
                            parsedSeed
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ProjectStyleTemplateEntryCard(
    availableTemplates: List<Pair<String, String>>,
    isApplyingStyleTemplate: Boolean,
    isExportingStyleTemplate: Boolean,
    onOpenTemplateDialog: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ScriptDisclosureCardBg)
            .border(1.dp, ScriptDisclosureBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = "项目风格模板库",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (availableTemplates.isNotEmpty()) {
                    "共 ${availableTemplates.size} 套内置/自定义模板，可一键套用或导出当前项目配置"
                } else {
                    "一键套用风格模板或将当前项目配置导出为复用模板"
                },
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        ChipButton(
            label = when {
                isApplyingStyleTemplate -> "套用中..."
                isExportingStyleTemplate -> "导出中..."
                else -> "项目风格模板库"
            },
            selected = true,
            enabled = !isApplyingStyleTemplate && !isExportingStyleTemplate
        ) {
            onOpenTemplateDialog()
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

internal enum class ChapterFidelityFilter(val label: String) {
    ALL("全部章节"),
    LOW_FIDELITY("低忠实度(<85%)"),
    PENDING_ADAPT("待拆解")
}

internal fun filterEpisodesByFidelity(
    episodes: List<Episode>,
    filter: ChapterFidelityFilter,
    fidelityReportsByEpisode: Map<String, NovelFidelityReport>,
    episodeProgressById: Map<String, EpisodeShotProgressRow>
): List<Episode> = when (filter) {
    ChapterFidelityFilter.ALL -> episodes
    ChapterFidelityFilter.LOW_FIDELITY -> episodes.filter { ep ->
        val report = fidelityReportsByEpisode[ep.id]
        report != null && report.dialogueCoveragePercent < 85
    }
    ChapterFidelityFilter.PENDING_ADAPT -> episodes.filter { ep ->
        (episodeProgressById[ep.id]?.totalShots ?: 0) == 0
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChapterFidelityFilterBar(
    episodes: List<Episode>,
    selectedFilter: ChapterFidelityFilter,
    onSelectFilter: (ChapterFidelityFilter) -> Unit,
    fidelityReportsByEpisode: Map<String, NovelFidelityReport>,
    episodeProgressById: Map<String, EpisodeShotProgressRow>
) {
    val lowFidelityCount = episodes.count { ep ->
        val report = fidelityReportsByEpisode[ep.id]
        report != null && report.dialogueCoveragePercent < 85
    }
    val pendingAdaptCount = episodes.count { ep ->
        (episodeProgressById[ep.id]?.totalShots ?: 0) == 0
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "全书忠实度筛选",
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ChapterFidelityFilter.entries.forEach { filter ->
                val count = when (filter) {
                    ChapterFidelityFilter.ALL -> episodes.size
                    ChapterFidelityFilter.LOW_FIDELITY -> lowFidelityCount
                    ChapterFidelityFilter.PENDING_ADAPT -> pendingAdaptCount
                }
                ChipButton(
                    label = "${filter.label} ($count)",
                    selected = selectedFilter == filter
                ) {
                    onSelectFilter(filter)
                }
            }
        }
    }
}

@Composable
internal fun OriginalNovelQuickToggleButton(
    charCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(HuangguoColors.MangoGold)
            .border(1.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "对照原著全文",
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "${charCount}字",
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun OriginalNovelTextDialog(
    episode: Episode,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        titleContentColor = HuangguoColors.TextPrimary,
        textContentColor = HuangguoColors.TextSecondary,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "原著章节正文对照",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${episode.title} · ${episode.sourceNovelText.length}字",
                    color = HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = episode.sourceNovelText.ifBlank { "本章暂未录入原著正文" },
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭对照", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
            }
        }
    )
}
