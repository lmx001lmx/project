package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.theme.HuangguoColors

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
                    text = "${formatEpisodeDisplayTitle(currentEp.episodeNumber, currentEp.title)} · ${currentEp.sourceNovelText.length}字",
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
                text = "共 ${fidelityReport.shotCount} 格分镜",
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
