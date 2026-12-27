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
    outlineShots: String,
    onOutlineShotsChange: (String) -> Unit,
    pastedShots: String,
    onPastedShotsChange: (String) -> Unit,
    onImportNovelSplit: (String, Int, Int) -> Unit,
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
        val busy = isGenerating || isAdaptingFaithfully || isBatchAdaptingFaithfully || isImportingNovel || isContinuingNext
        val importTarget = parseShotTarget(pastedShots, allowAuto = true)
        if (showNovelSplitPanel || isNovelMode) {
            ShotTargetField(pastedShots, onPastedShotsChange, !busy, "粘贴正文每章目标分镜数", allowAuto = true)
        }
        if (showNovelSplitPanel) {
            LongNovelSplitSubPanel(
                longNovelText = longNovelText,
                onLongNovelTextChange = onLongNovelTextChange,
                splitEpisodeCount = splitEpisodeCount,
                onSplitEpisodeCountChange = onSplitEpisodeCountChange,
                isImportingNovel = busy,
                targetShots = importTarget,
                onImportNovelSplit = onImportNovelSplit
            )
        }
        if (isNovelMode) {
            Text(
                text = "粘贴的正文将另存为新章节。重拆已保存的原文请使用上方的本章拆解。",
                color = HuangguoColors.WarningInk,
                fontSize = 11.sp
            )
        }
        OutlinedTextField(
            value = premise,
            onValueChange = onPremiseChange,
            label = {
                Text(
                    if (isNovelMode) {
                        "粘贴小说章节正文，按项目画幅生成漫画分镜"
                    } else {
                        "输入故事梗概 / 章节核心剧情"
                    }
                )
            },
            minLines = if (isNovelMode) 6 else 3,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        if (!isNovelMode) {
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
            ShotTargetField(outlineShots, onOutlineShotsChange, !busy, "创意剧本每集目标分镜数", presets = listOf(3, 4, 5, 6))
        }
        val target = if (isNovelMode) importTarget else parseShotTarget(outlineShots)
        MangoGradientButton(
            text = when {
                busy -> "正在处理章节..."
                isNovelMode -> "按粘贴正文新建并拆解一章"
                else -> "AI 生成剧本与分镜"
            },
            enabled = !busy && target != null && (!isNovelMode || premise.isNotBlank()),
            onClick = {
                target?.let {
                    if (isNovelMode) onImportNovelSplit(premise.trim(), 1, it)
                    else onGenerate(premise, epCount, it)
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
