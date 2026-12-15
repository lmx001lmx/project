package com.huangguo.drama.ui.queue

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.huangguo.drama.runCatchingCancellable
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.ui.workbench.DestructiveActionDialog
import com.huangguo.drama.work.BatchGenerationWorker
import com.huangguo.drama.work.WorkerCheckpoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

typealias ModelCallLog = TaskLogEntry

data class QueueTaskItem(
    val id: String,
    val title: String,
    val stateLabel: String,
    val progressPercent: Int,
    val isRunning: Boolean,
    val workMode: String = "",
    val waitingReason: String = "",
    val canRunNow: Boolean = false,
    val workName: String = "",
    val errorMessage: String = "",
    val errorCategory: String = "",
    val lipSyncWarning: String = ""
)

data class BatchCheckpointUiItem(
    val workName: String,
    val mode: String,
    val title: String = "",
    val projectId: String = "",
    val episodeId: String = "",
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val progressPercent: Int = 0,
    val lastStage: String = "",
    val paused: Boolean = true,
    val updatedAtMs: Long = 0L,
    val accumulatedCostCny: Double = 0.0,
    val budgetOverride: Double? = null,
    val failedEpisodeMessages: Map<String, String> = emptyMap(),
    val pauseReason: String = "",
    val canTopUpBudget: Boolean = false,
    val previousComicCapCny: Double = 0.0
)

typealias BatchCheckpointSummary = BatchCheckpointUiItem

internal fun BatchCheckpointUiItem.withResumeBudget(input: String): BatchCheckpointUiItem? {
    val amount = input.toDoubleOrNull()?.takeIf { it.isFinite() && it > maxOf(accumulatedCostCny, previousComicCapCny) } ?: return null
    return copy(budgetOverride = amount)
}

fun WorkerCheckpoint.toBatchCheckpointUiItem(title: String = ""): BatchCheckpointUiItem {
    val comic = mode == BatchGenerationWorker.MODE_BATCH_COMIC
    val total = if (comic) comicChapterCount.coerceAtLeast(0) else episodeIds.size.coerceAtLeast(if (episodeId.isNotBlank()) 1 else 0)
    val completed = if (comic && total > 0) currentIndex.coerceIn(0, total) else if (total > 0) {
        completedEpisodeIds.size.coerceIn(0, total)
    } else {
        completedEpisodeIds.size.coerceAtLeast(0)
    }
    return BatchCheckpointUiItem(
        workName = workName,
        mode = mode,
        title = title.trim().ifEmpty { workName },
        projectId = projectId,
        episodeId = episodeId,
        completedCount = completed,
        totalCount = total,
        progressPercent = progressPercent.coerceIn(0, 100),
        lastStage = lastStage,
        paused = paused,
        updatedAtMs = updatedAtMs,
        accumulatedCostCny = accumulatedCostCny,
        failedEpisodeMessages = failedEpisodeMessages,
        pauseReason = pauseReason,
        canTopUpBudget = requiresBudgetRefill(),
        previousComicCapCny = if (mode == BatchGenerationWorker.MODE_BATCH_COMIC) maxBudgetCny else 0.0
    )
}

fun formatWorkModeLabel(workMode: String, fallback: String = "后台批处理"): String {
    return when (workMode.trim().lowercase(Locale.ROOT)) {
        BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT -> "全书后台多章连制"
        BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE -> "单章全自动出片"
        BatchGenerationWorker.MODE_SHOTS_ONLY -> "批量分镜生成"
        BatchGenerationWorker.MODE_ASSEMBLE_EPISODE -> "后台单集成片"
        BatchGenerationWorker.MODE_MERGE_LONG_FILM -> "后台长片合集"
        BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS -> "后台批量改编"
        BatchGenerationWorker.MODE_BATCH_COMIC -> "后台批量漫画"
        else -> fallback.trim().ifEmpty { "后台批处理" }
    }
}

fun computeCheckpointProgressFraction(
    completedCount: Int,
    totalCount: Int,
    progressPercent: Int = 0
): Float {
    val clampedPercentFraction = (progressPercent.coerceIn(0, 100) / 100f)
    if (totalCount > 0) {
        val safeCompleted = completedCount.coerceIn(0, totalCount)
        if (safeCompleted > 0 || progressPercent <= 0) {
            return (safeCompleted.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
        }
        return clampedPercentFraction
    }
    return clampedPercentFraction
}

fun computeCheckpointProgressFraction(checkpoint: BatchCheckpointUiItem): Float {
    return computeCheckpointProgressFraction(
        completedCount = checkpoint.completedCount,
        totalCount = checkpoint.totalCount,
        progressPercent = checkpoint.progressPercent
    )
}

fun extractActiveRunningWorkNames(tasks: List<QueueTaskItem>): Set<String> {
    return tasks
        .asSequence()
        .filter { it.isRunning }
        .map { it.workName.ifBlank { it.id }.trim() }
        .filter { it.isNotEmpty() }
        .toSet()
}

internal fun shouldShowRetryAllFailedButton(
    failedTaskCount: Int,
    failedLogCount: Int,
    hasRetryAllCallback: Boolean
): Boolean = (failedTaskCount > 0 || failedLogCount > 0) && hasRetryAllCallback

fun isResumableCheckpoint(
    checkpoint: BatchCheckpointUiItem,
    activeRunningWorkNames: Set<String> = emptySet()
): Boolean {
    val cleanName = checkpoint.workName.trim()
    if (cleanName.isEmpty() || checkpoint.mode.isBlank()) return false
    if (cleanName in activeRunningWorkNames) return false
    if (checkpoint.lastStage.trim().equals(BatchGenerationWorker.STAGE_COMPLETED, ignoreCase = true)) {
        return false
    }
    return if (checkpoint.totalCount > 0) {
        checkpoint.completedCount.coerceAtLeast(0) < checkpoint.totalCount
    } else {
        checkpoint.progressPercent.coerceIn(0, 100) < 100
    }
}

private data class QueueModeBadgeStyle(
    val accentColor: Color,
    val softBg: Color
)

private fun resolveQueueModeBadgeStyle(workMode: String, modeLabel: String = ""): QueueModeBadgeStyle {
    return when (workMode.trim().lowercase(Locale.ROOT)) {
        BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT -> QueueModeBadgeStyle(
            accentColor = HuangguoColors.MangoGold,
            softBg = HuangguoColors.AccentSoftBg
        )
        BatchGenerationWorker.MODE_ASSEMBLE_EPISODE -> QueueModeBadgeStyle(
            accentColor = HuangguoColors.EmeraldDone,
            softBg = HuangguoColors.SuccessSoftBg
        )
        BatchGenerationWorker.MODE_MERGE_LONG_FILM -> QueueModeBadgeStyle(
            accentColor = HuangguoColors.MangoAmber,
            softBg = HuangguoColors.AccentSoftBg
        )
        BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS -> QueueModeBadgeStyle(
            accentColor = HuangguoColors.FlameOrange,
            softBg = HuangguoColors.WarningSoftBg
        )
        BatchGenerationWorker.MODE_BATCH_COMIC -> QueueModeBadgeStyle(
            accentColor = HuangguoColors.MangoAmber,
            softBg = HuangguoColors.AccentSoftBg
        )
        else -> when (modeLabel) {
            "全书后台多章连制" -> QueueModeBadgeStyle(HuangguoColors.MangoGold, HuangguoColors.AccentSoftBg)
            "后台单集成片" -> QueueModeBadgeStyle(HuangguoColors.EmeraldDone, HuangguoColors.SuccessSoftBg)
            "后台长片合集" -> QueueModeBadgeStyle(HuangguoColors.MangoAmber, HuangguoColors.AccentSoftBg)
            "后台批量改编" -> QueueModeBadgeStyle(HuangguoColors.FlameOrange, HuangguoColors.WarningSoftBg)
            "后台批量漫画" -> QueueModeBadgeStyle(HuangguoColors.MangoAmber, HuangguoColors.AccentSoftBg)
            else -> QueueModeBadgeStyle(HuangguoColors.SkyProcessing, HuangguoColors.InfoSoftBg)
        }
    }
}

internal fun resolveQueueTaskModeLabel(workMode: String, title: String = ""): String? {
    val normalized = workMode.trim().lowercase(Locale.ROOT)
    return when {
        normalized == BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT ||
            title.contains("全书后台多章连制") -> "全书后台多章连制"
        normalized == BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE -> "单章全自动出片"
        normalized == BatchGenerationWorker.MODE_SHOTS_ONLY -> "批量分镜生成"
        normalized == BatchGenerationWorker.MODE_ASSEMBLE_EPISODE ||
            title.contains("后台单集成片") -> "后台单集成片"
        normalized == BatchGenerationWorker.MODE_MERGE_LONG_FILM ||
            title.contains("后台长片合集") -> "后台长片合集"
        normalized == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS ||
            title.contains("后台批量改编") -> "后台批量改编"
        normalized == BatchGenerationWorker.MODE_BATCH_COMIC ||
            title.contains("后台批量漫画") -> "后台批量漫画"
        else -> null
    }
}

internal fun isQueueTaskFailed(task: QueueTaskItem): Boolean {
    if (task.isRunning) return false
    val label = task.stateLabel.trim()
    return label.contains("失败") ||
        label.contains("错误") ||
        label.contains("异常") ||
        label.contains("fail", ignoreCase = true) ||
        label.contains("error", ignoreCase = true)
}

internal fun queueTaskProgressColor(task: QueueTaskItem): Color = when {
    task.isRunning -> HuangguoColors.MangoGold
    isQueueTaskFailed(task) -> HuangguoColors.CrimsonHot
    task.stateLabel.contains("取消") || task.stateLabel.contains("cancel", ignoreCase = true) -> HuangguoColors.TextMuted
    else -> HuangguoColors.EmeraldDone
}

private enum class QueueTaskFilter(
    val label: String,
    val testTag: String
) {
    ALL("全部", "queue_filter_all"),
    RUNNING("进行中", "queue_filter_running"),
    FAILED("失败", "queue_filter_failed")
}

private enum class QueueLogFilter(val label: String) {
    ALL("全部"),
    SUCCESS("成功"),
    FAILED("失败")
}

@Composable
fun GenerationQueueScreen(
    activeTasks: List<QueueTaskItem>,
    taskLogs: List<ModelCallLog>,
    projects: List<DramaProject>,
    onCancelTask: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onGoToModelHub: () -> Unit,
    onGoToWorkbench: () -> Unit,
    onPruneCompletedWork: (() -> Unit)? = null,
    onCancelAllWork: (() -> Unit)? = null,
    onRunNowTask: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    onRetryAllFailed: (() -> Unit)? = null,
    onExportCostLedgerCsv: (suspend () -> String)? = null,
    pausedCheckpoints: List<BatchCheckpointUiItem> = emptyList(),
    onPauseActiveBatch: (String) -> Unit = {},
    onResumeCheckpoint: (BatchCheckpointUiItem) -> Unit = {},
    onDiscardCheckpoint: (String) -> Unit = {},
    onRetryTask: ((String) -> Unit)? = null,
    onBackToStudio: (() -> Unit)? = null
) {
    var selectedTaskFilter by remember { mutableStateOf(QueueTaskFilter.ALL) }
    var selectedFilter by remember { mutableStateOf(QueueLogFilter.ALL) }
    var queueNotice by remember { mutableStateOf<String?>(null) }
    var budgetCheckpoint by remember { mutableStateOf<BatchCheckpointUiItem?>(null) }
    var budgetInput by remember { mutableStateOf("") }
    var confirmCancelAll by remember(onCancelAllWork != null) { mutableStateOf(false) }
    if (confirmCancelAll && onCancelAllWork != null) {
        DestructiveActionDialog(
            title = "确认取消全部后台生成任务？",
            message = "所有项目中正在执行和排队等待的生成任务都将被取消。",
            confirmLabel = "确认全部取消",
            dismissLabel = "保留任务",
            onDismiss = { confirmCancelAll = false },
            onConfirm = {
                confirmCancelAll = false
                onCancelAllWork()
                queueNotice = null
            }
        )
    }
    var csvExportNotice by remember { mutableStateOf<String?>(null) }
    var exportingCsv by remember { mutableStateOf(false) }
    val exportScope = rememberCoroutineScope()
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    val runningCount = remember(activeTasks) { activeTasks.count { it.isRunning } }
    val activeRunningWorkNames = remember(activeTasks) {
        extractActiveRunningWorkNames(activeTasks)
    }
    val resumableCheckpoints = remember(pausedCheckpoints, activeRunningWorkNames) {
        pausedCheckpoints.filter { isResumableCheckpoint(it, activeRunningWorkNames) }
    }
    val failedTaskCount = remember(activeTasks) { activeTasks.count { isQueueTaskFailed(it) } }
    val successCount = remember(taskLogs) { taskLogs.count { it.success } }
    val failedCount = remember(taskLogs) { taskLogs.count { !it.success } }
    val filteredTasks = remember(activeTasks, selectedTaskFilter) {
        when (selectedTaskFilter) {
            QueueTaskFilter.ALL -> activeTasks
            QueueTaskFilter.RUNNING -> activeTasks.filter { it.isRunning }
            QueueTaskFilter.FAILED -> activeTasks.filter { isQueueTaskFailed(it) }
        }
    }

    val filteredLogs = remember(taskLogs, selectedFilter) {
        when (selectedFilter) {
            QueueLogFilter.ALL -> taskLogs
            QueueLogFilter.SUCCESS -> taskLogs.filter { it.success }
            QueueLogFilter.FAILED -> taskLogs.filter { !it.success }
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(HuangguoColors.ObsidianBg),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header & Quick Navigation
        item(key = "queue_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (onBackToStudio != null) {
                    TextButton(onClick = onBackToStudio) { Text("返回项目") }
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "全局生成队列",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "后台批量出片监控 · 全链路模型调用日志与排障",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                }

                // 3-Column KPI Grid
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QueueKpiCard(
                        label = "进行中",
                        count = runningCount,
                        accentColor = HuangguoColors.SkyProcessing,
                        modifier = Modifier.weight(1f)
                    )
                    QueueKpiCard(
                        label = "成功调用",
                        count = successCount,
                        accentColor = HuangguoColors.EmeraldDone,
                        modifier = Modifier.weight(1f)
                    )
                    QueueKpiCard(
                        label = "失败调用",
                        count = failedCount,
                        accentColor = HuangguoColors.CrimsonHot,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Quick Shortcut Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .clickable { onGoToModelHub() }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = HuangguoIcons.Speed,
                            contentDescription = null,
                            tint = HuangguoColors.MangoGold,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "前往模型体检",
                            color = HuangguoColors.MangoGold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                            .clickable { onGoToWorkbench() }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = HuangguoIcons.MovieCreation,
                            contentDescription = null,
                            tint = HuangguoColors.TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "返回工作台",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Queue Operations Bar (Prune Completed & Cancel All)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InfoSoftBg)
                            .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .clickable {
                                val prune = onPruneCompletedWork
                                if (prune != null) {
                                    prune()
                                    queueNotice = null
                                } else {
                                    queueNotice = "当前环境暂未接入队列清理服务"
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "清理已完成",
                            color = HuangguoColors.SkyProcessing,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.ErrorSoftBg)
                            .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .clickable {
                                if (onCancelAllWork != null) {
                                    confirmCancelAll = true
                                } else {
                                    queueNotice = "当前环境暂未接入全部取消服务"
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "全部取消",
                            color = HuangguoColors.CrimsonHot,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                val showRetryAllFailed = shouldShowRetryAllFailedButton(
                    failedTaskCount = failedTaskCount,
                    failedLogCount = failedCount,
                    hasRetryAllCallback = onRetryAllFailed != null
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (showRetryAllFailed) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .testTag("queue_retry_all_failed_btn")
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .clickable {
                                    val retryAll = onRetryAllFailed
                                    if (retryAll != null) {
                                        retryAll()
                                        queueNotice = null
                                    } else {
                                        queueNotice = "当前环境暂未接入失败任务重跑服务"
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "重跑全部失败项",
                                color = HuangguoColors.FlameOrange,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .testTag("queue_export_cost_csv_btn")
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .clickable(enabled = !exportingCsv) {
                                if (exportingCsv) return@clickable
                                val exportCsv = onExportCostLedgerCsv
                                if (exportCsv != null) {
                                    exportingCsv = true
                                    csvExportNotice = "正在导出花费账本…"
                                    exportScope.launch {
                                        try {
                                            csvExportNotice = runCatchingCancellable { exportCsv() }.fold(
                                                { it.ifBlank { "花费账本 CSV 已导出" } },
                                                { "导出失败，请检查存储空间和写入权限后重试" }
                                            )
                                        } finally {
                                            exportingCsv = false
                                        }
                                    }
                                } else {
                                    csvExportNotice = "当前环境暂未接入真实花费 CSV 导出服务"
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "导出真实花费 CSV",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                if (!csvExportNotice.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("queue_export_cost_csv_notice")
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InfoSoftBg)
                            .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = csvExportNotice.orEmpty(),
                            color = HuangguoColors.SkyProcessing,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "关闭",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            modifier = Modifier.clickable { csvExportNotice = null }
                        )
                    }
                }

                if (!queueNotice.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = queueNotice.orEmpty(),
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "关闭",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            modifier = Modifier.clickable { queueNotice = null }
                        )
                    }
                }
            }
        }

        // Running Background Tasks Section
        item(key = "active_tasks_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = HuangguoIcons.AutoAwesome,
                            contentDescription = null,
                            tint = HuangguoColors.SkyProcessing,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "后台出片任务 (${filteredTasks.size})",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = if (runningCount > 0) "$runningCount 项执行中" else "当前空闲",
                        color = if (runningCount > 0) HuangguoColors.SkyProcessing else HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QueueTaskFilter.entries.forEach { filter ->
                        val selected = selectedTaskFilter == filter
                        val count = when (filter) {
                            QueueTaskFilter.ALL -> activeTasks.size
                            QueueTaskFilter.RUNNING -> runningCount
                            QueueTaskFilter.FAILED -> failedTaskCount
                        }
                        Text(
                            text = "${filter.label} ($count)",
                            color = if (selected) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .testTag(filter.testTag)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) HuangguoColors.SkyProcessing else HuangguoColors.SurfaceCard)
                                .border(
                                    1.dp,
                                    if (selected) HuangguoColors.SkyProcessing else HuangguoColors.BorderSubtle,
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { selectedTaskFilter = filter }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }

        if (filteredTasks.isEmpty()) {
            item(key = "empty_active_tasks") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = if (activeTasks.isEmpty()) "暂无正在运行的后台出片任务" else "当前筛选下暂无后台出片任务",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "进入任意项目分镜导演台，点击「后台批量出片」或「全书后台多章连制」即可在此实时监控进度与取消任务。",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
            }
        } else {
            items(filteredTasks, key = { "task_${it.id}" }) { task ->
                val clamped = task.progressPercent.coerceIn(0, 100)
                val modeLabel = resolveQueueTaskModeLabel(task.workMode, task.title)
                val modeStyle = resolveQueueModeBadgeStyle(task.workMode, modeLabel.orEmpty())
                val isFailedTask = isQueueTaskFailed(task)
                val progressColor = queueTaskProgressColor(task)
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
                                if (task.lipSyncWarning.isNotBlank()) {
                                    Text(task.lipSyncWarning, color = HuangguoColors.MangoGold, fontSize = 11.sp,
                                        modifier = Modifier.testTag("queue_lip_sync_warning_${task.id}"))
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
                                if (task.canRunNow && onRunNowTask != null) {
                                    Text(
                                        text = "忽略充电限制立即运行",
                                        color = HuangguoColors.MangoGold,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(HuangguoColors.AccentSoftBg)
                                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                                            .clickable { onRunNowTask(task.id) }
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                }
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
                        } else if (isFailedTask && onRetryTask != null) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "重试任务",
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
        }

        // Resumable Background Checkpoints Section
        if (resumableCheckpoints.isNotEmpty()) {
            item(key = "resumable_checkpoints_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = HuangguoIcons.History,
                            contentDescription = null,
                            tint = HuangguoColors.FlameOrange,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "可续传后台断点 (${resumableCheckpoints.size})",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "支持断点续跑",
                        color = HuangguoColors.FlameOrange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            items(resumableCheckpoints, key = { "checkpoint_${it.workName}" }) { checkpoint ->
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
                                .clickable {
                                    if (checkpoint.canTopUpBudget) {
                                        budgetCheckpoint = checkpoint
                                        budgetInput = ""
                                    } else onResumeCheckpoint(checkpoint)
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (checkpoint.canTopUpBudget) "输入新预算" else "继续执行",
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
        }

        // Quick Project Jump Bar
        if (projects.isNotEmpty()) {
            item(key = "quick_projects") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "快速进入项目导演台 (${projects.size})",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(projects, key = { "proj_${it.id}" }) { proj ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                    .clickable { onOpenProject(proj.id) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = HuangguoIcons.MovieCreation,
                                    contentDescription = null,
                                    tint = HuangguoColors.MangoGold,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = proj.title,
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // Model Call Logs Section + Filter Tabs
        item(key = "logs_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = HuangguoIcons.Terminal,
                            contentDescription = null,
                            tint = HuangguoColors.MangoGold,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "模型调用日志 (${filteredLogs.size})",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        QueueLogFilter.entries.forEach { filter ->
                            val selected = selectedFilter == filter
                            Text(
                                text = filter.label,
                                color = if (selected) Color.White else HuangguoColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                    .border(
                                        1.dp,
                                        if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable { selectedFilter = filter }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }
        }

        if (filteredLogs.isEmpty()) {
            item(key = "empty_logs") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = when (selectedFilter) {
                            QueueLogFilter.ALL -> "暂无模型调用日志"
                            QueueLogFilter.SUCCESS -> "暂无成功调用记录"
                            QueueLogFilter.FAILED -> "暂无失败调用记录"
                        },
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp
                    )
                }
            }
        } else {
            items(filteredLogs, key = { "log_${it.id}" }) { log ->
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
                            text = "${fmt.format(Date(log.timestamp))} · HTTP ${log.httpCode}",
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
        }
    }

    budgetCheckpoint?.let { checkpoint ->
        val resumeItem = checkpoint.withResumeBudget(budgetInput)
        AlertDialog(
            onDismissRequest = { budgetCheckpoint = null },
            title = { Text("提高任务预算") },
            text = {
                Column {
                    val minimum = maxOf(checkpoint.accumulatedCostCny, checkpoint.previousComicCapCny)
                    Text("已累计支出 ¥${String.format(Locale.US, "%.2f", checkpoint.accumulatedCostCny)}，请输入高于 ¥${String.format(Locale.US, "%.2f", minimum)} 的累计预算上限。")
                    OutlinedTextField(
                        value = budgetInput,
                        onValueChange = { budgetInput = it },
                        isError = budgetInput.isNotBlank() && resumeItem == null,
                        label = { Text("新预算（元）") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = resumeItem != null, onClick = {
                    if (resumeItem != null) {
                        onResumeCheckpoint(resumeItem)
                        budgetCheckpoint = null
                    }
                }) { Text("恢复任务") }
            },
            dismissButton = { TextButton(onClick = { budgetCheckpoint = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun QueueKpiCard(
    label: String,
    count: Int,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = count.toString(),
            color = accentColor,
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold
        )
        Text(
            text = label,
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
