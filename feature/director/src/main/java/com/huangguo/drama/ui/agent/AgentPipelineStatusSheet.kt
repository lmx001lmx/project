package com.huangguo.drama.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentSessionState
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.theme.HuangguoColors

/**
 * 暖纸书卷风格的 Agent 总脑执行流水线与实时并发监控面板。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentPipelineStatusSheet(
    sessionState: AgentSessionState,
    activeProject: DramaProject?,
    episodes: List<Episode>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    onDismiss: () -> Unit,
    onPauseRun: () -> Unit,
    onOpenBible: () -> Unit,
    onOpenQueue: (() -> Unit)? = null,
    onOpenProjectStudio: (() -> Unit)? = null,
    onInspectTool: (com.huangguo.drama.agent.AgentToolInvocation) -> Unit,
    onTriggerQualityCheck: (() -> Unit)? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val allInvocations = remember(sessionState.messages) {
        sessionState.messages.flatMap { it.toolInvocations }
    }
    val pipelineStages = remember(
        allInvocations,
        episodes,
        characters,
        scenes,
        sessionState.isRunning,
    ) {
        buildPipelineStages(
            invocations = allInvocations,
            episodes = episodes,
            characters = characters,
            scenes = scenes,
            isSessionRunning = sessionState.isRunning,
        )
    }
    val toolSummary = remember(allInvocations) {
        summarizeToolInvocations(allInvocations)
    }
    val recentInvocations = remember(allInvocations) {
        selectRecentInvocations(allInvocations)
    }
    val completedStagesCount = remember(pipelineStages) {
        pipelineStages.count { it.status == PipelineStageStatus.DONE }
    }
    val projectDisplayName = remember(activeProject, sessionState.projectTitle) {
        activeProject?.title?.trim().orEmpty()
            .ifBlank { sessionState.projectTitle.trim() }
            .ifBlank { "当前创作会话" }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = HuangguoColors.ObsidianBg,
        dragHandle = { BottomSheetDefaults.DragHandle(color = HuangguoColors.BorderSubtle) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SheetHeaderRow(
                projectTitle = projectDisplayName,
                episodesCount = episodes.size,
                charactersCount = characters.size,
                scenesCount = scenes.size,
                isRunning = sessionState.isRunning,
                hasPendingApproval = sessionState.pendingApproval != null,
                onDismiss = onDismiss
            )

            val pendingApproval = sessionState.pendingApproval
            if (pendingApproval != null) {
                PendingApprovalBanner(
                    title = pendingApproval.title,
                    description = pendingApproval.description
                )
            }

            PipelineProgressCard(
                stages = pipelineStages,
                completedCount = completedStagesCount,
                activeStatusText = if (sessionState.isRunning) sessionState.activeStatusText else ""
            )

            ToolConcurrencyMonitorSection(
                summary = toolSummary,
                recentInvocations = recentInvocations,
                onInspectTool = onInspectTool
            )

            BudgetCostCard(
                spentCny = sessionState.spentCny,
                policy = sessionState.approvalPolicy
            )

            QuickActionsSection(
                isRunning = sessionState.isRunning,
                onTriggerQualityCheck = onTriggerQualityCheck,
                onPauseRun = onPauseRun,
                onOpenBible = onOpenBible,
                onOpenQueue = onOpenQueue,
                onOpenProjectStudio = onOpenProjectStudio,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun SheetHeaderRow(
    projectTitle: String,
    episodesCount: Int,
    charactersCount: Int,
    scenesCount: Int,
    isRunning: Boolean,
    hasPendingApproval: Boolean,
    onDismiss: () -> Unit
) {
    val (badgeLabel, badgeBg, badgeFg) = when {
        hasPendingApproval -> Triple("待审批", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
        isRunning -> Triple("执行中", HuangguoColors.AccentSoftBg, HuangguoColors.MangoGold)
        else -> Triple("待命", HuangguoColors.SandContainer, HuangguoColors.TextMuted)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "总脑流水线与并发监控",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = HuangguoColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(badgeBg)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = badgeLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeFg
                    )
                }
            }
            Text(
                text = "$projectTitle · $episodesCount 章 · $charactersCount 角色 · $scenesCount 场景",
                fontSize = 12.sp,
                color = HuangguoColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onDismiss) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "关闭面板",
                tint = HuangguoColors.TextSecondary
            )
        }
    }
}

@Composable
private fun PendingApprovalBanner(
    title: String,
    description: String
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = HuangguoColors.WarningSoftBg,
        border = BorderStroke(1.dp, HuangguoColors.DecisionStroke)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = HuangguoColors.WarningInk,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(16.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title.ifBlank { "当前有待确认的审批节点" },
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = HuangguoColors.WarningInk
                )
                if (description.isNotBlank()) {
                    Text(
                        text = description,
                        fontSize = 11.5.sp,
                        color = HuangguoColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
