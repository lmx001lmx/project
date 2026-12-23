package com.huangguo.drama.ui.queue

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.work.BatchGenerationWorker
import java.util.Locale

private data class QueueModeBadgeStyle(
    val accentColor: Color,
    val softBg: Color
)

private fun resolveQueueModeBadgeStyle(workMode: String, modeLabel: String = ""): QueueModeBadgeStyle {
    return when (workMode.trim().lowercase(Locale.ROOT)) {
        BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS -> QueueModeBadgeStyle(
            accentColor = HuangguoColors.FlameOrange,
            softBg = HuangguoColors.WarningSoftBg
        )
        BatchGenerationWorker.MODE_BATCH_COMIC -> QueueModeBadgeStyle(
            accentColor = HuangguoColors.MangoAmber,
            softBg = HuangguoColors.AccentSoftBg
        )
        else -> when (modeLabel) {
            "后台批量改编" -> QueueModeBadgeStyle(HuangguoColors.FlameOrange, HuangguoColors.WarningSoftBg)
            "后台批量漫画" -> QueueModeBadgeStyle(HuangguoColors.MangoAmber, HuangguoColors.AccentSoftBg)
            else -> QueueModeBadgeStyle(HuangguoColors.SkyProcessing, HuangguoColors.InfoSoftBg)
        }
    }
}

internal fun queueTaskProgressColor(
    task: QueueTaskItem,
    pausedWorkNames: Set<String> = emptySet()
): Color = when {
    task.isRunning -> HuangguoColors.MangoGold
    isQueueTaskFailed(task) -> HuangguoColors.CrimsonHot
    isQueueTaskPausedWithCheckpoint(task, pausedWorkNames) -> HuangguoColors.FlameOrange
    task.isCancelled -> HuangguoColors.TextMuted
    else -> HuangguoColors.EmeraldDone
}

@Composable
internal fun QueueActiveTaskCard(
    task: QueueTaskItem,
    onPauseActiveBatch: (String) -> Unit,
    onCancelTask: (String) -> Unit,
    onRetryTask: ((String) -> Unit)?,
    onRemoveHistory: ((String) -> Unit)?,
    onOpenProject: (String) -> Unit,
    pausedWorkNames: Set<String> = emptySet()
) {
    val clamped = task.progressPercent.coerceIn(0, 100)
    val modeLabel = resolveQueueTaskModeLabel(task.workMode, task.title)
    val modeStyle = resolveQueueModeBadgeStyle(task.workMode, modeLabel.orEmpty())
    val isFailedTask = isQueueTaskFailed(task)
    val isPausedTask = isQueueTaskPausedWithCheckpoint(task, pausedWorkNames)
    val progressColor = queueTaskProgressColor(task, pausedWorkNames)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(
                1.dp,
                when {
                    isFailedTask -> HuangguoColors.CrimsonHot.copy(alpha = 0.5f)
                    isPausedTask -> HuangguoColors.FlameOrange.copy(alpha = 0.5f)
                    task.isRunning -> modeStyle.accentColor.copy(alpha = 0.5f)
                    else -> HuangguoColors.BorderSubtle
                },
                RoundedCornerShape(14.dp)
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (task.isRunning) modeStyle.accentColor else progressColor)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (modeLabel != null) {
                        Text(
                            text = modeLabel,
                            color = modeStyle.accentColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(modeStyle.softBg)
                                .border(
                                    1.dp,
                                    modeStyle.accentColor.copy(alpha = 0.35f),
                                    RoundedCornerShape(6.dp)
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = task.title,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${task.stateLabel} · $clamped%",
                        color = if (task.isRunning) HuangguoColors.SkyProcessing else HuangguoColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    if (task.waitingReason.isNotBlank()) {
                        Text(
                            text = "阻塞原因：${task.waitingReason}",
                            color = HuangguoColors.FlameOrange,
                            fontSize = 10.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isFailedTask && task.errorCategory.isNotBlank()) {
                        Text(
                            text = "错误分类：${task.errorCategory}",
                            color = HuangguoColors.CrimsonHot,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .testTag("queue_error_category_${task.id}")
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.ErrorSoftBg)
                                .border(
                                    1.dp,
                                    HuangguoColors.CrimsonHot.copy(alpha = 0.35f),
                                    RoundedCornerShape(6.dp)
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    if (isFailedTask && task.errorMessage.isNotBlank()) {
                        Text(
                            text = task.errorMessage,
                            color = HuangguoColors.CrimsonHot,
                            fontSize = 10.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("queue_error_message_${task.id}")
                        )
                    }
                }
            }

            if (task.isRunning) {
                Spacer(modifier = Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "暂停并保存断点",
                        color = HuangguoColors.WarningInk,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .testTag("queue_pause_batch_${task.id}")
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.WarningSoftBg)
                            .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                            .clickable {
                                onPauseActiveBatch(task.workName.ifBlank { task.id })
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "取消",
                        color = HuangguoColors.CrimsonHot,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.ErrorSoftBg)
                            .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                            .clickable { onCancelTask(task.id) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            } else if (isPausedTask && onRetryTask != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "继续执行",
                    color = HuangguoColors.FlameOrange,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .testTag("queue_retry_task_${task.id}")
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.WarningSoftBg)
                        .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .clickable {
                            onRetryTask(task.id)
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            } else if ((isFailedTask || task.isCancelled) && onRetryTask != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (task.isCancelled) "重新入队" else "重试任务",
                    color = HuangguoColors.FlameOrange,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .testTag("queue_retry_task_${task.id}")
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.WarningSoftBg)
                        .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .clickable {
                            onRetryTask(task.id)
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (task.projectId.isNotBlank()) {
                Text("打开项目", modifier = Modifier.clickable { onOpenProject(task.projectId) }.padding(vertical = 8.dp))
            }
            if (onRemoveHistory != null && task.canRemoveHistory()) {
                Text("移除本条历史", modifier = Modifier.testTag("queue_remove_${task.id}")
                    .clickable { onRemoveHistory(task.id) }.padding(vertical = 8.dp))
            }
        }
        LinearProgressIndicator(
            progress = { clamped / 100f },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = progressColor,
            trackColor = HuangguoColors.SurfaceElevated
        )
    }
}

@Composable
internal fun QueueCheckpointCard(
    checkpoint: BatchCheckpointUiItem,
    onResumeCheckpoint: (BatchCheckpointUiItem) -> Unit,
    onDiscardCheckpoint: (String) -> Unit,
    onOpenProject: (String) -> Unit,
) {
    val modeLabel = formatWorkModeLabel(checkpoint.mode)
    val modeStyle = resolveQueueModeBadgeStyle(checkpoint.mode, modeLabel)
    val progressFraction = computeCheckpointProgressFraction(checkpoint)
    val progressPercent = (progressFraction * 100f).toInt().coerceIn(0, 100)
    val progressSummary = if (checkpoint.totalCount > 0) {
        "已完成 ${checkpoint.completedCount.coerceIn(0, checkpoint.totalCount)}/${checkpoint.totalCount} · $progressPercent%"
    } else {
        "当前进度 $progressPercent%"
    }
    val displayTitle = checkpoint.title.trim().ifEmpty { checkpoint.workName }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .testTag("queue_checkpoint_card_${checkpoint.workName}")
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = modeLabel,
                    color = modeStyle.accentColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(modeStyle.softBg)
                        .border(1.dp, modeStyle.accentColor.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
                Text(
                    text = if (checkpoint.paused) "已暂停" else "已中断",
                    color = HuangguoColors.WarningInk,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.WarningSoftBg)
                        .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Text(
                text = progressSummary,
                color = HuangguoColors.FlameOrange,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = displayTitle,
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (displayTitle != checkpoint.workName) {
                Text(
                    text = checkpoint.workName,
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (checkpoint.lastStage.isNotBlank()) {
                Text(
                    text = checkpoint.lastStage,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = "累计费用 ¥${String.format(java.util.Locale.US, "%.2f", checkpoint.accumulatedCostCny.coerceAtLeast(0.0))}",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
            if (checkpoint.projectId.isNotBlank()) {
                Text(
                    text = "打开项目",
                    color = HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable { onOpenProject(checkpoint.projectId) }.padding(vertical = 4.dp)
                )
            }
            checkpoint.failedEpisodeMessages.forEach { (id, reason) ->
                Text("$id：$reason", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
            }
        }

        LinearProgressIndicator(
            progress = { progressFraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = HuangguoColors.FlameOrange,
            trackColor = HuangguoColors.SurfaceElevated
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .testTag("queue_resume_checkpoint_${checkpoint.workName}")
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .clickable { onResumeCheckpoint(checkpoint)
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "继续执行",
                    color = HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .testTag("queue_discard_checkpoint_${checkpoint.workName}")
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.ErrorSoftBg)
                    .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                    .clickable {
                        onDiscardCheckpoint(checkpoint.workName)
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "丢弃断点",
                    color = HuangguoColors.CrimsonHot,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
internal fun QueueCallLogCard(
    log: ModelCallLog,
    formattedTime: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(
                1.dp,
                if (log.success) HuangguoColors.BorderSubtle else HuangguoColors.CrimsonHot.copy(alpha = 0.45f),
                RoundedCornerShape(12.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "[${log.action}] ${log.providerName}",
                color = if (log.success) HuangguoColors.EmeraldDone else HuangguoColors.CrimsonHot,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "$formattedTime · HTTP ${log.httpCode}",
                color = HuangguoColors.TextMuted,
                fontSize = 10.sp
            )
        }
        Text(
            text = log.message,
            color = HuangguoColors.TextPrimary,
            fontSize = 12.sp
        )
        if (log.rawSnippet.isNotBlank()) {
            Text(
                text = log.rawSnippet,
                color = HuangguoColors.TextMuted,
                fontSize = 10.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
