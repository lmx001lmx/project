package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScriptAiOutlineCard(
    visualStyle: String,
    isGenerating: Boolean,
    isContinuingNext: Boolean,
    isAdaptingFaithfully: Boolean,
    isBatchAdaptingFaithfully: Boolean,
    isImportingNovel: Boolean,
    premise: String,
    onPremiseChange: (String) -> Unit,
    isNovelMode: Boolean,
    onNovelModeChange: (Boolean) -> Unit,
    showNovelSplitPanel: Boolean,
    onToggleNovelSplitPanel: () -> Unit,
    longNovelText: String,
    onLongNovelTextChange: (String) -> Unit,
    splitEpisodeCount: Int,
    onSplitEpisodeCountChange: (Int) -> Unit,
    epCount: Int,
    onEpCountChange: (Int) -> Unit,
    shotsPerEp: Int,
    onShotsPerEpChange: (Int) -> Unit,
    faithfulTargetShots: Int,
    hasCurrentNovelSource: Boolean,
    hasAnyNovelSource: Boolean,
    currentEpisodeId: String?,
    onApplyLiveActionPreset: () -> Unit,
    onImportNovelSplit: (String, Int) -> Unit,
    onAdaptChapterFaithfully: (String, Int) -> Unit,
    onBatchAdaptChaptersFaithfully: (Int) -> Unit,
    onGenerate: (String, Int, Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "AI 剧本大纲与自动分镜拆解",
            color = HuangguoColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "当前画风：$visualStyle",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            ChipButton(
                label = "切换真人影视画风",
                selected = visualStyle.contains("ARRI"),
                enabled = !isGenerating && !isContinuingNext
            ) {
                onApplyLiveActionPreset()
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ChipButton(
                label = "一句话创意",
                selected = !isNovelMode
            ) { onNovelModeChange(false) }
            ChipButton(
                label = "网文/小说章节拆解",
                selected = isNovelMode
            ) { onNovelModeChange(true) }
            ChipButton(
                label = "导入长小说拆集",
                selected = showNovelSplitPanel,
                enabled = !isImportingNovel
            ) { onToggleNovelSplitPanel() }
        }
        if (showNovelSplitPanel) {
            LongNovelSplitSubPanel(
                longNovelText = longNovelText,
                onLongNovelTextChange = onLongNovelTextChange,
                splitEpisodeCount = splitEpisodeCount,
                onSplitEpisodeCountChange = onSplitEpisodeCountChange,
                isImportingNovel = isImportingNovel,
                onImportNovelSplit = onImportNovelSplit
            )
        }
        if (isNovelMode || hasCurrentNovelSource) {
            Text(
                text = "原著忠实模式：已检测到原著章节正文，将严格按原著提取角色库、场景库并逐段忠实拆解为影视分镜。",
                color = HuangguoColors.WarningInk,
                fontSize = 11.sp
            )
        }
        OutlinedTextField(
            value = premise,
            onValueChange = onPremiseChange,
            label = {
                Text(
                    if (isNovelMode || hasCurrentNovelSource) {
                        "粘贴小说章节正文（按原著忠实拆解为 16:9 影视分镜）"
                    } else {
                        "输入故事梗概 / 章节核心剧情"
                    }
                )
            },
            minLines = if (isNovelMode) 6 else 3,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        if (!hasCurrentNovelSource && !hasAnyNovelSource) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("生成集数：$epCount 集", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1, 2, 3, 4).forEach { n ->
                        ChipButton(label = "${n}集", selected = epCount == n) { onEpCountChange(n) }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("每集分镜：$shotsPerEp 镜", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(3, 4, 5, 6).forEach { n ->
                        ChipButton(label = "${n}镜", selected = shotsPerEp == n) { onShotsPerEpChange(n) }
                    }
                }
            }
        }
        MangoGradientButton(
            text = if (isGenerating || isAdaptingFaithfully || isBatchAdaptingFaithfully) {
                "正在按原著拆解分镜..."
            } else {
                "按原著忠实拆解分镜"
            },
            enabled = !isGenerating && !isAdaptingFaithfully && !isBatchAdaptingFaithfully,
            onClick = {
                when {
                    hasCurrentNovelSource -> {
                        currentEpisodeId?.let { onAdaptChapterFaithfully(it, faithfulTargetShots) }
                    }
                    hasAnyNovelSource -> {
                        onBatchAdaptChaptersFaithfully(faithfulTargetShots)
                    }
                    else -> {
                        onGenerate(premise, epCount, shotsPerEp)
                    }
                }
            },
            icon = {
                Icon(
                    imageVector = HuangguoIcons.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}
