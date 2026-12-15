package com.huangguo.drama.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentSessionState
import com.huangguo.drama.agent.AgentToolInvocation
import com.huangguo.drama.agent.RepositoryNovelToolExecutor
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale
import kotlin.math.roundToInt

private const val MAX_DISCRETE_SLOTS = 24
private const val IDLE_PLACEHOLDER_SLOTS = 8

private enum class PipelineStageStatus {
    DONE,
    RUNNING,
    WAITING_APPROVAL,
    FAILED,
    PENDING
}

private data class PipelineStageItem(
    val stepIndex: Int,
    val title: String,
    val detail: String,
    val status: PipelineStageStatus
)

private data class ToolStatusSummary(
    val total: Int,
    val succeeded: Int,
    val running: Int,
    val waitingApproval: Int,
    val failed: Int,
    val pending: Int,
    val orderedSlots: List<ToolCallStatus>
)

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
    onOpenLegacyStudio: (() -> Unit)? = null,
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
        sessionState.latestPreviewVideoPath
    ) {
        buildPipelineStages(
            invocations = allInvocations,
            episodes = episodes,
            characters = characters,
            scenes = scenes,
            isSessionRunning = sessionState.isRunning,
            latestPreviewVideoPath = sessionState.latestPreviewVideoPath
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
                recentInvocations = recentInvocations
            )

            BudgetCostCard(
                spentCny = sessionState.spentCny,
                budgetCapCny = sessionState.approvalPolicy.sanitized().budgetCapCny,
                pauseOnBudgetLimit = sessionState.approvalPolicy.pauseOnBudgetLimit
            )

            QuickActionsSection(
                isRunning = sessionState.isRunning,
                onTriggerQualityCheck = onTriggerQualityCheck,
                onPauseRun = onPauseRun,
                onOpenBible = onOpenBible,
                onOpenQueue = onOpenQueue,
                onOpenLegacyStudio = onOpenLegacyStudio,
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
                text = "$projectTitle · $episodesCount 集 · $charactersCount 角色 · $scenesCount 场景",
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

@Composable
private fun PipelineProgressCard(
    stages: List<PipelineStageItem>,
    completedCount: Int,
    activeStatusText: String
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "7 阶段总脑执行流水线",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = HuangguoColors.TextPrimary
                )
                Text(
                    text = "已完成 $completedCount / ${stages.size}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (completedCount == stages.size) {
                        HuangguoColors.EmeraldDone
                    } else {
                        HuangguoColors.MangoGold
                    }
                )
            }

            if (activeStatusText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "当前动态：$activeStatusText",
                        fontSize = 11.5.sp,
                        color = HuangguoColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                stages.forEachIndexed { index, stage ->
                    PipelineStageCapsule(stage = stage)
                    if (index < stages.lastIndex) {
                        Text(
                            text = "→",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (stage.status == PipelineStageStatus.DONE) {
                                HuangguoColors.EmeraldDone
                            } else {
                                HuangguoColors.TextMuted
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PipelineStageCapsule(stage: PipelineStageItem) {
    val (containerColor, borderColor, badgeBg, titleColor, statusLabel) = when (stage.status) {
        PipelineStageStatus.DONE -> StageVisualSpec(
            containerColor = HuangguoColors.SuccessSoftBg,
            borderColor = HuangguoColors.EmeraldDone.copy(alpha = 0.35f),
            badgeBg = HuangguoColors.EmeraldDone,
            titleColor = HuangguoColors.RunCardInk,
            statusLabel = "已完成"
        )
        PipelineStageStatus.RUNNING -> StageVisualSpec(
            containerColor = HuangguoColors.AccentSoftBg,
            borderColor = HuangguoColors.MangoGold.copy(alpha = 0.55f),
            badgeBg = HuangguoColors.MangoGold,
            titleColor = HuangguoColors.TextPrimary,
            statusLabel = "进行中"
        )
        PipelineStageStatus.WAITING_APPROVAL -> StageVisualSpec(
            containerColor = HuangguoColors.WarningSoftBg,
            borderColor = HuangguoColors.DecisionStroke,
            badgeBg = HuangguoColors.MangoAmber,
            titleColor = HuangguoColors.WarningInk,
            statusLabel = "待审批"
        )
        PipelineStageStatus.FAILED -> StageVisualSpec(
            containerColor = HuangguoColors.ErrorSoftBg,
            borderColor = HuangguoColors.CrimsonHot.copy(alpha = 0.45f),
            badgeBg = HuangguoColors.CrimsonHot,
            titleColor = HuangguoColors.ErrorInk,
            statusLabel = "需重试"
        )
        PipelineStageStatus.PENDING -> StageVisualSpec(
            containerColor = HuangguoColors.SandContainer,
            borderColor = HuangguoColors.BorderSubtle,
            badgeBg = HuangguoColors.SandHigh,
            titleColor = HuangguoColors.TextMuted,
            statusLabel = "待开始"
        )
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(containerColor)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(badgeBg),
            contentAlignment = Alignment.Center
        ) {
            if (stage.status == PipelineStageStatus.DONE) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(13.dp)
                )
            } else {
                Text(
                    text = stage.stepIndex.toString(),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (stage.status == PipelineStageStatus.PENDING) {
                        HuangguoColors.TextSecondary
                    } else {
                        Color.White
                    }
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = stage.title,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
                maxLines = 1
            )
            Text(
                text = stage.detail.ifBlank { statusLabel },
                fontSize = 10.5.sp,
                color = if (stage.status == PipelineStageStatus.PENDING) {
                    HuangguoColors.TextMuted
                } else {
                    HuangguoColors.TextSecondary
                },
                maxLines = 1
            )
        }
    }
}

private data class StageVisualSpec(
    val containerColor: Color,
    val borderColor: Color,
    val badgeBg: Color,
    val titleColor: Color,
    val statusLabel: String
)

@Composable
private fun ToolConcurrencyMonitorSection(
    summary: ToolStatusSummary,
    recentInvocations: List<AgentToolInvocation>
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ToolStatTile(
                modifier = Modifier.weight(1f),
                label = "成功",
                value = summary.succeeded,
                valueColor = HuangguoColors.EmeraldDone
            )
            ToolStatTile(
                modifier = Modifier.weight(1f),
                label = "运行中",
                value = summary.running,
                valueColor = HuangguoColors.MangoGold
            )
            ToolStatTile(
                modifier = Modifier.weight(1f),
                label = "待审批",
                value = summary.waitingApproval,
                valueColor = HuangguoColors.MangoAmber
            )
            ToolStatTile(
                modifier = Modifier.weight(1f),
                label = "失败",
                value = summary.failed,
                valueColor = HuangguoColors.CrimsonHot
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = HuangguoColors.SurfaceCard,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "多槽位并发与活跃工具条",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = HuangguoColors.TextPrimary
                    )
                    Text(
                        text = if (summary.total == 0) {
                            "空闲"
                        } else {
                            "共 ${summary.total} 次调用"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = HuangguoColors.TextMuted
                    )
                }

                AgentToolConcurrencyBar(
                    summary = summary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(14.dp)
                )

                ConcurrencyLegendRow()

                if (recentInvocations.isEmpty()) {
                    Text(
                        text = "尚未产生总脑工具调用，发起小说解析或分镜制作后将在此实时显示槽位状态。",
                        fontSize = 11.5.sp,
                        color = HuangguoColors.TextMuted
                    )
                } else {
                    HorizontalDivider(color = HuangguoColors.BorderSubtle)
                    Text(
                        text = "近期工具调用",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = HuangguoColors.TextSecondary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        recentInvocations.forEach { invocation ->
                            ToolInvocationRow(invocation = invocation)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolStatTile(
    modifier: Modifier = Modifier,
    label: String,
    value: Int,
    valueColor: Color
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = value.toString(),
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                color = valueColor
            )
            Text(
                text = label,
                fontSize = 11.sp,
                color = HuangguoColors.TextMuted
            )
        }
    }
}

/**
 * 对齐参考实现 ConcurrencyBar 的分段色块条：
 * 调用数 <= MAX_DISCRETE_SLOTS 时绘制独立圆角槽格，超出时自动切换为按比例连续分段条。
 */
@Composable
private fun AgentToolConcurrencyBar(
    summary: ToolStatusSummary,
    modifier: Modifier = Modifier
) {
    val barDesc = "工具调用状态：成功 ${summary.succeeded}，运行中 ${summary.running}，待审批 ${summary.waitingApproval}，失败 ${summary.failed}"
    Canvas(
        modifier = modifier.semantics {
            contentDescription = barDesc
        }
    ) {
        val width = size.width
        val height = size.height
        if (width <= 0f || height <= 0f) return@Canvas

        if (summary.total <= 0) {
            val gap = 4.dp.toPx()
            val slotW = (width - gap * (IDLE_PLACEHOLDER_SLOTS - 1)) / IDLE_PLACEHOLDER_SLOTS
            val radius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            if (slotW > 0f) {
                for (i in 0 until IDLE_PLACEHOLDER_SLOTS) {
                    drawRoundRect(
                        color = HuangguoColors.SandContainer,
                        topLeft = Offset(i * (slotW + gap), 0f),
                        size = Size(slotW, height),
                        cornerRadius = radius
                    )
                }
            }
            return@Canvas
        }

        if (summary.total <= MAX_DISCRETE_SLOTS) {
            val gap = 3.dp.toPx()
            val slotW = (width - gap * (summary.total - 1)) / summary.total
            val radius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            if (slotW > 0f) {
                summary.orderedSlots.forEachIndexed { index, status ->
                    drawRoundRect(
                        color = toolStatusColor(status),
                        topLeft = Offset(index * (slotW + gap), 0f),
                        size = Size(slotW, height),
                        cornerRadius = radius
                    )
                }
                return@Canvas
            }
        }

        // 超出离散槽位上限：按比例连续分段绘制
        val fullRadius = CornerRadius(height / 2f, height / 2f)
        drawRoundRect(
            color = HuangguoColors.SandContainer,
            topLeft = Offset.Zero,
            size = Size(width, height),
            cornerRadius = fullRadius
        )
        val totalF = summary.total.toFloat()
        val segments = listOf(
            summary.succeeded to HuangguoColors.EmeraldDone,
            summary.running to HuangguoColors.MangoGold,
            summary.waitingApproval to HuangguoColors.MangoAmber,
            summary.failed to HuangguoColors.CrimsonHot,
            summary.pending to HuangguoColors.SandHigh
        )
        var cursorX = 0f
        segments.forEach { (count, color) ->
            if (count > 0) {
                val segW = (width * (count / totalF)).coerceAtMost(width - cursorX)
                if (segW > 0f) {
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(cursorX, 0f),
                        size = Size(segW, height),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    cursorX += segW
                }
            }
        }
    }
}

@Composable
private fun ConcurrencyLegendRow() {
    val items = listOf(
        "成功" to HuangguoColors.EmeraldDone,
        "运行中" to HuangguoColors.MangoGold,
        "待审批" to HuangguoColors.MangoAmber,
        "失败" to HuangguoColors.CrimsonHot
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items.forEach { (label, color) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(color)
                )
                Text(
                    text = label,
                    fontSize = 11.sp,
                    color = HuangguoColors.TextMuted
                )
            }
        }
    }
}

@Composable
private fun ToolInvocationRow(invocation: AgentToolInvocation) {
    val (pillText, pillBg, pillFg) = when (invocation.status) {
        ToolCallStatus.SUCCEEDED -> Triple("成功", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
        ToolCallStatus.RUNNING -> Triple("运行中", HuangguoColors.AccentSoftBg, HuangguoColors.MangoGold)
        ToolCallStatus.WAITING_APPROVAL -> Triple("待审批", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
        ToolCallStatus.FAILED -> Triple("失败", HuangguoColors.ErrorSoftBg, HuangguoColors.ErrorInk)
        ToolCallStatus.PENDING -> Triple("排队中", HuangguoColors.SandContainer, HuangguoColors.TextMuted)
    }
    val detailParts = buildList {
        if (invocation.summary.isNotBlank()) add(invocation.summary.trim())
        if (invocation.costDeltaCny > 0.0) {
            add(String.format(Locale.US, "¥%.2f", invocation.costDeltaCny))
        }
        if (invocation.finishedAtMs > invocation.startedAtMs && invocation.startedAtMs > 0L) {
            val sec = ((invocation.finishedAtMs - invocation.startedAtMs) / 1000L).coerceAtLeast(1L)
            add("${sec}s")
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(toolStatusColor(invocation.status))
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = invocation.displayTitle.ifBlank { invocation.toolName },
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = HuangguoColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (detailParts.isNotEmpty()) {
                Text(
                    text = detailParts.joinToString(" · "),
                    fontSize = 11.sp,
                    color = HuangguoColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(pillBg)
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = pillText,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = pillFg
            )
        }
    }
}

@Composable
private fun BudgetCostCard(
    spentCny: Double,
    budgetCapCny: Double,
    pauseOnBudgetLimit: Boolean
) {
    val safeSpent = if (spentCny.isNaN() || spentCny < 0.0) 0.0 else spentCny
    val hasCap = budgetCapCny > 0.0
    val ratio = if (hasCap) (safeSpent / budgetCapCny).toFloat().coerceIn(0f, 1f) else 0f
    val percentInt = if (hasCap) ((safeSpent / budgetCapCny) * 100.0).roundToInt().coerceAtLeast(0) else 0
    val (barColor, statusText, statusBg, statusFg) = when {
        !hasCap -> BudgetVisualSpec(
            barColor = HuangguoColors.EmeraldDone,
            statusText = "不限额",
            statusBg = HuangguoColors.SandContainer,
            statusFg = HuangguoColors.TextSecondary
        )
        safeSpent >= budgetCapCny -> BudgetVisualSpec(
            barColor = HuangguoColors.CrimsonHot,
            statusText = "已达上限",
            statusBg = HuangguoColors.ErrorSoftBg,
            statusFg = HuangguoColors.ErrorInk
        )
        ratio >= 0.75f -> BudgetVisualSpec(
            barColor = HuangguoColors.MangoAmber,
            statusText = "接近上限",
            statusBg = HuangguoColors.WarningSoftBg,
            statusFg = HuangguoColors.WarningInk
        )
        else -> BudgetVisualSpec(
            barColor = HuangguoColors.EmeraldDone,
            statusText = "预算充裕",
            statusBg = HuangguoColors.SuccessSoftBg,
            statusFg = HuangguoColors.EmeraldDone
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "预算与成本监控",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = HuangguoColors.TextPrimary
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(statusBg)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = statusText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = statusFg
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = String.format(Locale.US, "¥%.2f", safeSpent),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = HuangguoColors.TextPrimary
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (hasCap) {
                            "/ 项目累计上限 ${String.format(Locale.US, "¥%.2f", budgetCapCny)}"
                        } else {
                            "/ 未设主动阈值（每次收费确认）"
                        },
                        fontSize = 12.sp,
                        color = HuangguoColors.TextMuted,
                        modifier = Modifier.padding(bottom = 2.dp)
                    )
                }
                if (hasCap) {
                    Text(
                        text = "$percentInt%",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = barColor
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(9.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(HuangguoColors.SandContainer)
            ) {
                if (ratio > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(ratio)
                            .height(9.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(barColor)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val remainingText = if (hasCap) {
                    val remaining = (budgetCapCny - safeSpent).coerceAtLeast(0.0)
                    "剩余额度 ${String.format(Locale.US, "¥%.2f", remaining)}"
                } else {
                    "本会话累计估算费用"
                }
                Text(
                    text = remainingText,
                    fontSize = 11.5.sp,
                    color = HuangguoColors.TextMuted
                )
                Text(
                    text = if (pauseOnBudgetLimit) "项目累计超阈值暂停：已开启" else "项目累计超阈值暂停：未开启（硬熔断仍独立生效）",
                    fontSize = 11.5.sp,
                    color = HuangguoColors.TextMuted
                )
            }
        }
    }
}

private data class BudgetVisualSpec(
    val barColor: Color,
    val statusText: String,
    val statusBg: Color,
    val statusFg: Color
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickActionsSection(
    isRunning: Boolean,
    onTriggerQualityCheck: (() -> Unit)?,
    onPauseRun: () -> Unit,
    onOpenBible: () -> Unit,
    onOpenQueue: (() -> Unit)?,
    onOpenLegacyStudio: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "快捷行动",
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = HuangguoColors.TextMuted
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (onTriggerQualityCheck != null) {
                WarmCapsuleActionButton(
                    label = "一键质检当前进度",
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White,
                    borderColor = HuangguoColors.MangoGold,
                    onClick = {
                        onDismiss()
                        onTriggerQualityCheck()
                    }
                )
            }
            if (isRunning) {
                WarmCapsuleActionButton(
                    label = "暂停运行",
                    containerColor = HuangguoColors.ErrorSoftBg,
                    contentColor = HuangguoColors.ErrorInk,
                    borderColor = HuangguoColors.CrimsonHot.copy(alpha = 0.4f),
                    onClick = onPauseRun
                )
            }
            WarmCapsuleActionButton(
                label = "打开设定集",
                containerColor = HuangguoColors.SandContainer,
                contentColor = HuangguoColors.TextPrimary,
                borderColor = HuangguoColors.BorderSubtle,
                onClick = {
                    onDismiss()
                    onOpenBible()
                }
            )
            if (onOpenQueue != null) {
                WarmCapsuleActionButton(
                    label = "进入生成队列",
                    containerColor = HuangguoColors.SurfaceCard,
                    contentColor = HuangguoColors.TextPrimary,
                    borderColor = HuangguoColors.BorderSubtle,
                    onClick = {
                        onDismiss()
                        onOpenQueue()
                    }
                )
            }
            if (onOpenLegacyStudio != null) {
                WarmCapsuleActionButton(
                    label = "传统工作室",
                    containerColor = HuangguoColors.SurfaceCard,
                    contentColor = HuangguoColors.TextSecondary,
                    borderColor = HuangguoColors.BorderSubtle,
                    onClick = {
                        onDismiss()
                        onOpenLegacyStudio()
                    }
                )
            }
        }
    }
}

@Composable
private fun WarmCapsuleActionButton(
    label: String,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(containerColor)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1
        )
    }
}

private fun toolStatusColor(status: ToolCallStatus): Color = when (status) {
    ToolCallStatus.SUCCEEDED -> HuangguoColors.EmeraldDone
    ToolCallStatus.RUNNING -> HuangguoColors.MangoGold
    ToolCallStatus.WAITING_APPROVAL -> HuangguoColors.MangoAmber
    ToolCallStatus.FAILED -> HuangguoColors.CrimsonHot
    ToolCallStatus.PENDING -> HuangguoColors.SandHigh
}

private fun summarizeToolInvocations(invocations: List<AgentToolInvocation>): ToolStatusSummary {
    var succeeded = 0
    var running = 0
    var waitingApproval = 0
    var failed = 0
    var pending = 0
    invocations.forEach { inv ->
        when (inv.status) {
            ToolCallStatus.SUCCEEDED -> succeeded += 1
            ToolCallStatus.RUNNING -> running += 1
            ToolCallStatus.WAITING_APPROVAL -> waitingApproval += 1
            ToolCallStatus.FAILED -> failed += 1
            ToolCallStatus.PENDING -> pending += 1
        }
    }
    val ordered = buildList(invocations.size) {
        repeat(succeeded) { add(ToolCallStatus.SUCCEEDED) }
        repeat(running) { add(ToolCallStatus.RUNNING) }
        repeat(waitingApproval) { add(ToolCallStatus.WAITING_APPROVAL) }
        repeat(failed) { add(ToolCallStatus.FAILED) }
        repeat(pending) { add(ToolCallStatus.PENDING) }
    }
    return ToolStatusSummary(
        total = invocations.size,
        succeeded = succeeded,
        running = running,
        waitingApproval = waitingApproval,
        failed = failed,
        pending = pending,
        orderedSlots = ordered
    )
}

private fun selectRecentInvocations(
    invocations: List<AgentToolInvocation>,
    limit: Int = 5
): List<AgentToolInvocation> {
    if (invocations.isEmpty()) return emptyList()
    val prioritized = invocations.sortedWith(
        compareBy<AgentToolInvocation> {
            when (it.status) {
                ToolCallStatus.RUNNING -> 0
                ToolCallStatus.WAITING_APPROVAL -> 1
                ToolCallStatus.PENDING -> 2
                ToolCallStatus.FAILED -> 3
                ToolCallStatus.SUCCEEDED -> 4
            }
        }.thenByDescending { it.startedAtMs }
    )
    return prioritized.take(limit)
}

private fun buildPipelineStages(
    invocations: List<AgentToolInvocation>,
    episodes: List<Episode>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    isSessionRunning: Boolean,
    latestPreviewVideoPath: String?
): List<PipelineStageItem> {
    val portraitReadyCount = characters.count { it.referenceImageUrl.isNotBlank() }
    val sceneImageReadyCount = scenes.count {
        it.localImagePath.isNotBlank() || it.referenceImageUrl.isNotBlank()
    }
    val exportedEpisodeCount = episodes.count { it.exportedVideoPath.isNotBlank() }
    val hasExportedVideo = exportedEpisodeCount > 0 || !latestPreviewVideoPath.isNullOrBlank()

    val parseStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == RepositoryNovelToolExecutor.TOOL_IMPORT_NOVEL_TEXT ||
                it.toolName == RepositoryNovelToolExecutor.TOOL_READ_CHAPTER_SOURCE ||
                it.toolName == RepositoryNovelToolExecutor.TOOL_BUILD_STORY_BIBLE
        },
        assetCompleted = episodes.isNotEmpty() || characters.isNotEmpty() || scenes.isNotEmpty(),
        isSessionRunning = isSessionRunning
    )
    val portraitStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == RepositoryNovelToolExecutor.TOOL_GENERATE_CHARACTER_PORTRAITS ||
                it.toolName == RepositoryNovelToolExecutor.TOOL_GENERATE_CHAPTER_KEYFRAMES
        },
        assetCompleted = portraitReadyCount > 0 || sceneImageReadyCount > 0,
        isSessionRunning = isSessionRunning
    )
    val inspectStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == RepositoryNovelToolExecutor.TOOL_INSPECT_VISUAL_CONSISTENCY ||
                it.toolName == RepositoryNovelToolExecutor.TOOL_CHECK_AND_REPAIR_FIDELITY
        },
        assetCompleted = false,
        isSessionRunning = isSessionRunning
    )
    val storyboardStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == RepositoryNovelToolExecutor.TOOL_ADAPT_CHAPTER_STORYBOARD
        },
        assetCompleted = hasExportedVideo,
        isSessionRunning = isSessionRunning
    )
    val videoStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == RepositoryNovelToolExecutor.TOOL_GENERATE_CHAPTER_VIDEOS
        },
        assetCompleted = hasExportedVideo,
        isSessionRunning = isSessionRunning
    )
    val voiceStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == RepositoryNovelToolExecutor.TOOL_GENERATE_CHAPTER_VOICEOVER
        },
        assetCompleted = hasExportedVideo,
        isSessionRunning = isSessionRunning
    )
    val composeStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == RepositoryNovelToolExecutor.TOOL_COMPOSE_CHAPTER_VIDEO ||
                it.toolName == RepositoryNovelToolExecutor.TOOL_MERGE_LONG_FILM
        },
        assetCompleted = hasExportedVideo,
        isSessionRunning = isSessionRunning
    )

    return listOf(
        PipelineStageItem(
            stepIndex = 1,
            title = "小说解析",
            detail = if (episodes.isNotEmpty()) "${episodes.size} 集已解析" else stageFallbackLabel(parseStatus),
            status = parseStatus
        ),
        PipelineStageItem(
            stepIndex = 2,
            title = "角色定妆(生图)",
            detail = if (characters.isNotEmpty()) {
                "$portraitReadyCount/${characters.size} 角色定妆"
            } else {
                stageFallbackLabel(portraitStatus)
            },
            status = portraitStatus
        ),
        PipelineStageItem(
            stepIndex = 3,
            title = "视觉检查",
            detail = stageFallbackLabel(inspectStatus),
            status = inspectStatus
        ),
        PipelineStageItem(
            stepIndex = 4,
            title = "分镜改编",
            detail = stageFallbackLabel(storyboardStatus),
            status = storyboardStatus
        ),
        PipelineStageItem(
            stepIndex = 5,
            title = "视频渲染",
            detail = stageFallbackLabel(videoStatus),
            status = videoStatus
        ),
        PipelineStageItem(
            stepIndex = 6,
            title = "情感配音",
            detail = stageFallbackLabel(voiceStatus),
            status = voiceStatus
        ),
        PipelineStageItem(
            stepIndex = 7,
            title = "合成成片",
            detail = if (exportedEpisodeCount > 0) {
                "$exportedEpisodeCount 集已成片"
            } else {
                stageFallbackLabel(composeStatus)
            },
            status = composeStatus
        )
    )
}

private fun resolveStageStatus(
    matching: List<AgentToolInvocation>,
    assetCompleted: Boolean,
    isSessionRunning: Boolean
): PipelineStageStatus {
    if (matching.any { it.status == ToolCallStatus.RUNNING }) {
        return PipelineStageStatus.RUNNING
    }
    if (matching.any { it.status == ToolCallStatus.WAITING_APPROVAL }) {
        return PipelineStageStatus.WAITING_APPROVAL
    }
    if (isSessionRunning && matching.any { it.status == ToolCallStatus.PENDING }) {
        return PipelineStageStatus.RUNNING
    }
    val latest = matching.maxByOrNull { it.startedAtMs }
    if (latest != null && latest.status == ToolCallStatus.FAILED) {
        return PipelineStageStatus.FAILED
    }
    if (matching.any { it.status == ToolCallStatus.SUCCEEDED } || assetCompleted) {
        return PipelineStageStatus.DONE
    }
    return PipelineStageStatus.PENDING
}

private fun stageFallbackLabel(status: PipelineStageStatus): String = when (status) {
    PipelineStageStatus.DONE -> "已完成"
    PipelineStageStatus.RUNNING -> "进行中"
    PipelineStageStatus.WAITING_APPROVAL -> "待审批"
    PipelineStageStatus.FAILED -> "需重试"
    PipelineStageStatus.PENDING -> "待开始"
}
