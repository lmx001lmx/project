package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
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
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.components.DirectorDisclosureCard
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StoryboardBatchAndDirectorSection(
    project: DramaProject,
    episodes: List<Episode>,
    selectedEpisodeId: String,
    currentEp: Episode?,
    shots: List<StoryboardShot>,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    isBatchGenerating: Boolean,
    onBatchGenerate: (String) -> Unit,
    onStartCreateShot: (StoryboardShot) -> Unit,
    showInsertShotPanel: Boolean,
    onShowInsertShotPanelChange: (Boolean) -> Unit,
    newShotVisualPrompt: String,
    onNewShotVisualPromptChange: (String) -> Unit,
    newShotNarration: String,
    onNewShotNarrationChange: (String) -> Unit,
    newShotDialogue: String,
    onNewShotDialogueChange: (String) -> Unit,
    isInsertingShot: Boolean,
    onInsertStoryboardShot: (String, Int?, String, String, String) -> Unit,
    onRetryFailed: (String) -> Unit,
    productionCostEstimate: ProductionCostEstimate?,
    enableAutoLipSync: Boolean,
    isEstimatingCost: Boolean,
    onEstimateEpisodeCost: (String) -> Unit,
    isAutoProducingAll: Boolean,
    onAutoProduceAllEpisodes: () -> Unit,
    onAutoProduceEpisode: (String, Boolean) -> Unit,
    onEnqueueBackgroundProduction: (String) -> Unit,
    onToggleAutoLipSync: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val epProgress = episodeProgressById[selectedEpisodeId]
        val displayTotalShots = epProgress?.totalShots ?: shots.size
        MangoGradientButton(
            text = if (isBatchGenerating) "批量生成中..." else "一键生成本集 (${displayTotalShots}镜)",
            enabled = !isBatchGenerating && displayTotalShots > 0,
            onClick = { onBatchGenerate(selectedEpisodeId) },
            icon = {
                Icon(
                    imageVector = HuangguoIcons.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(17.dp)
                )
            },
            modifier = Modifier.weight(1f)
        )
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(HuangguoColors.SurfaceCard)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                .clickable {
                    val nextIndex = (shots.maxOfOrNull { it.shotIndex } ?: 0) + 1
                    onStartCreateShot(
                        StoryboardShot(
                            id = "shot_${UUID.randomUUID()}",
                            episodeId = selectedEpisodeId,
                            projectId = project.id,
                            shotIndex = nextIndex,
                            visualPrompt = "",
                            dialogue = "",
                            providerId = project.defaultProviderId
                        )
                    )
                }
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("加镜头", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    Spacer(modifier = Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChipButton(
            label = if (showInsertShotPanel) "收起新增分镜" else "+ 新增分镜",
            selected = showInsertShotPanel,
            enabled = !isInsertingShot
        ) {
            onShowInsertShotPanelChange(!showInsertShotPanel)
        }
        val failedShotCountInline = episodeProgressById[selectedEpisodeId]?.failedShots
            ?: shots.count { it.status == ShotStatus.FAILED }
        if (failedShotCountInline > 0) {
            ChipButton(
                label = if (isBatchGenerating) "重试中..." else "重试失败分镜 ($failedShotCountInline)",
                selected = true,
                enabled = !isBatchGenerating
            ) { onRetryFailed(selectedEpisodeId) }
        }
    }
    if (showInsertShotPanel) {
        Spacer(modifier = Modifier.height(8.dp))
        QuickInsertShotPanel(
            visualPrompt = newShotVisualPrompt,
            onVisualPromptChange = { onNewShotVisualPromptChange(it) },
            narration = newShotNarration,
            onNarrationChange = { onNewShotNarrationChange(it) },
            dialogue = newShotDialogue,
            onDialogueChange = { onNewShotDialogueChange(it) },
            isInsertingShot = isInsertingShot,
            onCancel = { onShowInsertShotPanelChange(false) },
            onConfirm = {
                val afterShot = shots.maxOfOrNull { it.shotIndex }
                val promptText = newShotVisualPrompt.trim().ifBlank { "16:9 电影级实拍中景镜头，自然光影" }
                val narrationText = newShotNarration.trim()
                val dialogueText = newShotDialogue.trim()
                onNewShotVisualPromptChange("")
                onNewShotNarrationChange("")
                onNewShotDialogueChange("")
                onShowInsertShotPanelChange(false)
                onInsertStoryboardShot(
                    selectedEpisodeId,
                    afterShot,
                    narrationText,
                    dialogueText,
                    promptText
                )
            }
        )
    }

    Spacer(modifier = Modifier.height(8.dp))
    if (currentEp != null && (shots.isNotEmpty() || productionCostEstimate != null)) {
        EpisodeCostEstimateCard(
            episodeId = currentEp.id,
            shots = shots,
            enableAutoLipSync = enableAutoLipSync,
            isEstimatingCost = isEstimatingCost,
            productionCostEstimate = productionCostEstimate,
            onEstimateEpisodeCost = onEstimateEpisodeCost
        )
        Spacer(modifier = Modifier.height(6.dp))
    }
    DirectorDisclosureCard(
        title = "自动制片与后台任务",
        summary = "自动对口型${if (enableAutoLipSync) "已开" else "已关"} · 本集制作、全剧连产与后台执行"
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .clickable(enabled = !isBatchGenerating && shots.isNotEmpty()) {
                        onAutoProduceEpisode(selectedEpisodeId, enableAutoLipSync)
                    }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isBatchGenerating) "全自动导演制片中..." else "自动制作本集 · 从配音到成片",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ChipButton(
                label = if (isAutoProducingAll) "全剧连产中..." else "全剧多集连产",
                selected = !isAutoProducingAll,
                enabled = !isBatchGenerating && !isAutoProducingAll && episodes.isNotEmpty()
            ) {
                onAutoProduceAllEpisodes()
            }
            ChipButton(
                label = "后台挂起制片",
                selected = false,
                enabled = currentEp != null
            ) {
                currentEp?.let { ep -> onEnqueueBackgroundProduction(ep.id) }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ChipButton(
                label = if (enableAutoLipSync) "自动对口型：开" else "自动对口型：关",
                selected = enableAutoLipSync,
                enabled = !isBatchGenerating
            ) { onToggleAutoLipSync() }
            if (enableAutoLipSync) {
                Text(
                    text = "自动为近景/特写台词镜触发口型同步",
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
