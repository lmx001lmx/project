package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors

private val NARRATOR_VOICE_PRESETS = listOf(
    "zh_male_calm" to "沉稳男声",
    "zh_female_warm" to "温润女声",
    "zh_male_magnetic" to "磁性解说",
    "zh_female_dramatic" to "悬疑女声"
)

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
                onPreviewNarratorVoice(
                    buildNarratorPreviewSample(currentEp, project.logline),
                    project.narratorVoiceId
                )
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
