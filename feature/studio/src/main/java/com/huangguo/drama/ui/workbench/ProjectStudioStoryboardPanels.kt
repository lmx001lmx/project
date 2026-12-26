package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.huangguo.drama.data.remote.NovelSourcePassage
import com.huangguo.drama.domain.DialogueStatus
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.NovelQuotes
import com.huangguo.drama.domain.model.CharacterAsset
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun SourceNovelPreviewCard(
    sourceNovelText: String,
    shots: List<StoryboardShot>,
    characters: List<CharacterAsset>,
    onAppend: ((NovelSourcePassage) -> Unit)?,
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
        val repeats = remember(shots) { NovelSourcePassage.repeatedVisuals(shots) }
        if (repeats.isNotEmpty()) {
            val numbers = repeats.joinToString("、", limit = 5) { shots[it].shotIndex.toString() }
            Text("第 $numbers 镜画面描述与前镜相同，请核对是否有意重复", color = HuangguoColors.WarningInk, fontSize = 12.sp)
        }
        if (expanded) {
            val unclosed = remember(sourceNovelText) { NovelQuotes.scan(sourceNovelText).unclosedStart }
            if (unclosed != null) {
                Text("原文第 ${unclosed + 1} 字符起的引号未闭合，请核对对白归属", color = HuangguoColors.WarningInk, fontSize = 12.sp)
            }
            val verified = remember(sourceNovelText, shots) {
                NovelSourcePassage.verifiedRanges(sourceNovelText, shots)
            }
            val parts = verified ?: remember(sourceNovelText) { NovelSourcePassage.segments(sourceNovelText) }
            val checks = remember(sourceNovelText, shots, characters) {
                NovelFidelityChecker.checkDialogues(sourceNovelText, shots, characters)
            }
            val missingNarration = remember(parts, shots, verified) {
                if (verified != null) emptySet() else NovelSourcePassage.unmatchedNarration(parts, shots)
            }
            var showAll by remember(sourceNovelText) { mutableStateOf(false) }
            var page by remember(sourceNovelText, parts.size) { mutableIntStateOf(0) }
            val part = parts.getOrNull(page) ?: return@Column
            val issues = checks.filter { it.start in part.start until part.endExclusive }
            Text(if (verified != null) "逐字核对通过 · 第 ${shots[page].shotIndex} 镜 / ${parts.size} 镜"
                else "未能逐镜核对，可能已改编或缺段 · 原文 ${page + 1} / ${parts.size}",
                color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            Text("原文位置 ${part.start + 1}–${part.endExclusive}", color = HuangguoColors.TextMuted, fontSize = 11.sp)
            Text(
                text = if (showAll) sourceNovelText else part.text,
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
            if (verified != null) {
                Text("画面 · ${shots[page].visualPrompt}", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            }
            if (issues.any { it.status == DialogueStatus.WRONG_SPEAKER }) {
                Text("说话人与分镜角色可能不符，请核对", color = HuangguoColors.WarningInk, fontSize = 12.sp)
            } else if (part.dialogue.isNotEmpty() && (issues.isEmpty() || issues.any { it.speakerId == null })) {
                Text("说话人待核对", color = HuangguoColors.TextMuted, fontSize = 12.sp)
            }
            if (page in missingNarration) {
                Text("未找到这一段的完整旁白，请核对是否省略或改写", color = HuangguoColors.WarningInk, fontSize = 12.sp)
            }
            if (issues.any { it.status == DialogueStatus.OUT_OF_ORDER }) {
                Text("这段对白的顺序可能有误", color = HuangguoColors.WarningInk, fontSize = 12.sp)
            }
            if (issues.any { it.status == DialogueStatus.MISSING || it.status == DialogueStatus.NARRATED }) {
                Text("分镜对白中可能漏了这段台词", color = HuangguoColors.WarningInk, fontSize = 12.sp)
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ChipButton("上一段", selected = false, enabled = page > 0) { page-- }
                ChipButton("下一段", selected = false, enabled = page < parts.lastIndex) { page++ }
                val nextSpeech = checks.firstOrNull { it.start >= part.endExclusive && it.status != DialogueStatus.MATCHED }
                val nextIndex = (page + 1..parts.lastIndex).firstOrNull { i ->
                    i in missingNarration || (verified != null && i in repeats) || (nextSpeech != null && nextSpeech.start < parts[i].endExclusive)
                }
                if (nextIndex != null) {
                    ChipButton("下一处疑点", selected = false) { page = nextIndex }
                }
                ChipButton("查看全文", selected = showAll) { showAll = !showAll }
                if (!showAll && verified == null && onAppend != null) {
                    ChipButton("用此段补到章末", selected = false) { onAppend(part) }
                }
            }
        }
    }
}

@Composable
internal fun EpisodeCostEstimateCard(
    episodeId: String,
    shots: List<StoryboardShot>,
    isEstimatingCost: Boolean,
    productionCostEstimate: ProductionCostEstimate?,
    onEstimateEpisodeCost: (episodeId: String) -> Unit
) {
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
                    text = "${shots.size} 格漫画分镜的费用预估",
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
                label = if (isEstimatingCost) "预估中..." else "预估绘制费用",
                selected = productionCostEstimate != null,
                enabled = !isEstimatingCost
            ) {
                onEstimateEpisodeCost(episodeId)
            }
        }
        if (productionCostEstimate != null) {
            val formattedCost = formatProductionCostCny(productionCostEstimate.totalCostCny)
            val formattedDuration = formatEstimatedDuration(productionCostEstimate.estimatedSeconds)
            Text(
                text = "AI 漫画绘制 · 预估费用 $formattedCost · 预计耗时 $formattedDuration",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "待生成 ${productionCostEstimate.pendingPanelShots}/${productionCostEstimate.totalShots} 格 · 生图 ${productionCostEstimate.estimatedImageCalls} 次",
                color = HuangguoColors.TextSecondary,
                fontSize = 10.sp
            )
            if (productionCostEstimate.summary.isNotBlank()) {
                Text(
                    text = "• ${productionCostEstimate.summary}",
                    color = HuangguoColors.TextMuted,
                    fontSize = 10.sp
                )
            }
        }
    }
}
