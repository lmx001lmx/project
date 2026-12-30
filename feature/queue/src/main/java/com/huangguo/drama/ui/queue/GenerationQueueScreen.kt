package com.huangguo.drama.ui.queue

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.ui.workbench.DestructiveActionDialog
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class QueueTaskFilter(
    val label: String,
    val testTag: String
) {
    ALL("全部", "queue_filter_all"),
    RUNNING("进行中", "queue_filter_running"),
    PAUSED("已暂停", "queue_filter_paused"),
    SUCCEEDED("已完成", "queue_filter_succeeded"),
    FAILED("失败", "queue_filter_failed"),
    CANCELLED("已取消", "queue_filter_cancelled")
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
    modifier: Modifier = Modifier,
    onRetryAllFailed: (() -> Unit)? = null,
    onRetryAllFailedWithFallback: (() -> Unit)? = null,
    onExportCostLedgerCsv: (suspend () -> String)? = null,
    pausedCheckpoints: List<BatchCheckpointUiItem> = emptyList(),
    onPauseActiveBatch: (String) -> Unit = {},
    onResumeCheckpoint: (BatchCheckpointUiItem) -> Unit = {},
    onDiscardCheckpoint: (String) -> Unit = {},
    onRetryTask: ((String) -> Unit)? = null,
    onBackToStudio: (() -> Unit)? = null,
    onRemoveHistory: ((String) -> Unit)? = null,
    onRetryGroup: ((Set<String>) -> Unit)? = null
) {
    var retryGroup by remember { mutableStateOf<Pair<String, Set<String>>?>(null) }
    retryGroup?.let { (reason, ids) ->
        DestructiveActionDialog(
            title = "重试${reason}失败任务？",
            message = "将重新提交 ${ids.size} 条任务，可能产生模型费用。请先处理鉴权、额度或参数问题。",
            confirmLabel = "确认重试", dismissLabel = "取消", onDismiss = { retryGroup = null },
            onConfirm = { retryGroup = null; onRetryGroup?.invoke(ids) }
        )
    }
    var selectedTaskFilter by remember { mutableStateOf(QueueTaskFilter.ALL) }
    var selectedFilter by remember { mutableStateOf(QueueLogFilter.ALL) }
    var queueNotice by remember { mutableStateOf<String?>(null) }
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
    val pausedWorkNames = remember(pausedCheckpoints) { pausedCheckpointWorkNames(pausedCheckpoints) }
    val pausedTaskCount = remember(activeTasks, pausedWorkNames) {
        activeTasks.count { isQueueTaskPausedWithCheckpoint(it, pausedWorkNames) }
    }
    val succeededTaskCount = remember(activeTasks, pausedWorkNames) {
        activeTasks.count { isQueueTaskSucceeded(it) && !queueTaskMatchesPausedCheckpoint(it, pausedWorkNames) }
    }
    val cancelledTaskCount = remember(activeTasks) { activeTasks.count { it.isCancelled } }
    val successCount = remember(taskLogs) { taskLogs.count { it.success } }
    val failedCount = remember(taskLogs) { taskLogs.count { !it.success } }
    val filteredTasks = remember(activeTasks, selectedTaskFilter, pausedWorkNames) {
        when (selectedTaskFilter) {
            QueueTaskFilter.ALL -> activeTasks
            QueueTaskFilter.RUNNING -> activeTasks.filter { it.isRunning }
            QueueTaskFilter.PAUSED -> activeTasks.filter { isQueueTaskPausedWithCheckpoint(it, pausedWorkNames) }
            QueueTaskFilter.SUCCEEDED -> activeTasks.filter {
                isQueueTaskSucceeded(it) && !queueTaskMatchesPausedCheckpoint(it, pausedWorkNames)
            }
            QueueTaskFilter.FAILED -> activeTasks.filter { isQueueTaskFailed(it) }
            QueueTaskFilter.CANCELLED -> activeTasks.filter { it.isCancelled }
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
                        text = "后台批量漫改监控 · 全链路模型调用日志与排障",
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
                            imageVector = HuangguoIcons.Tune,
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

                if (onRetryGroup != null && failedTaskCount > 0) {
                    val groups = remember(activeTasks, pausedWorkNames) {
                        activeTasks.filter { isQueueTaskFailed(it) && !isQueueTaskPausedWithCheckpoint(it, pausedWorkNames) }
                            .groupBy { it.failureGroup() }
                    }
                    groups.forEach { (reason, tasks) ->
                        Text("重试 · $reason (${tasks.size})", color = HuangguoColors.MangoGold,
                            modifier = Modifier.clickable { retryGroup = reason to tasks.mapTo(mutableSetOf()) { it.id } }
                                .padding(vertical = 8.dp))
                    }
                }
                val showRetryAllFailed = shouldShowRetryAllFailedButton(
                    failedTaskCount = failedTaskCount,
                    failedLogCount = failedCount,
                    hasRetryAllCallback = onRetryAllFailed != null
                )
                val hasOnlyHistoricalFailureLogs = failedTaskCount == 0 && failedCount > 0
                if (showRetryAllFailed || hasOnlyHistoricalFailureLogs) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (showRetryAllFailed && onRetryAllFailedWithFallback != null) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("queue_retry_failed_fallback_btn")
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                    .clickable {
                                        onRetryAllFailedWithFallback()
                                        queueNotice = null
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "用备用模型重绘失败格",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (showRetryAllFailed) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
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
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else if (hasOnlyHistoricalFailureLogs) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("queue_view_failed_logs_btn")
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(HuangguoColors.WarningSoftBg)
                                    .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                    .clickable {
                                        selectedFilter = QueueLogFilter.FAILED
                                        queueNotice = "已筛选失败调用日志（$failedCount 条），向下查看原因"
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "查看失败日志",
                                    color = HuangguoColors.WarningInk,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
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
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (hasOnlyHistoricalFailureLogs) {
                    Text(
                        text = "当前没有失败的后台任务可重跑：$failedCount 条失败记录是历史调用日志，无法直接重放。" +
                            "请打开对应项目重新提交，或在下方「失败」日志中查看原因。",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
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
                            text = "后台生成任务 (${filteredTasks.size})",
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QueueTaskFilter.entries.forEach { filter ->
                        val selected = selectedTaskFilter == filter
                        val count = when (filter) {
                            QueueTaskFilter.ALL -> activeTasks.size
                            QueueTaskFilter.RUNNING -> runningCount
                            QueueTaskFilter.PAUSED -> pausedTaskCount
                            QueueTaskFilter.SUCCEEDED -> succeededTaskCount
                            QueueTaskFilter.FAILED -> failedTaskCount
                            QueueTaskFilter.CANCELLED -> cancelledTaskCount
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

        if (filteredTasks.isEmpty() && !(selectedTaskFilter == QueueTaskFilter.PAUSED && resumableCheckpoints.isNotEmpty())) {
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
                        text = if (activeTasks.isEmpty()) "暂无正在运行的后台生成任务" else "当前筛选下暂无后台生成任务",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (activeTasks.isEmpty()) {
                            "创建漫画时，在「执行位置」选择「后台队列」。提交后可在这里查看进度、暂停或取消任务。"
                        } else {
                            "切换到「全部」查看其他任务。"
                        },
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
            }
        } else {
            items(filteredTasks, key = { "task_${it.id}" }) { task ->
                QueueActiveTaskCard(
                    task = task,
                    onPauseActiveBatch = onPauseActiveBatch,
                    onCancelTask = onCancelTask,
                    onRetryTask = onRetryTask,
                    onRemoveHistory = onRemoveHistory.takeUnless { isQueueTaskPausedWithCheckpoint(task, pausedWorkNames) },
                    onOpenProject = onOpenProject,
                    pausedWorkNames = pausedWorkNames
                )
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
                QueueCheckpointCard(
                    checkpoint = checkpoint,
                    onResumeCheckpoint = onResumeCheckpoint,
                    onDiscardCheckpoint = onDiscardCheckpoint,
                    onOpenProject = onOpenProject,
                )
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
                                    imageVector = HuangguoIcons.Bookmark,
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
                QueueCallLogCard(
                    log = log,
                    formattedTime = fmt.format(Date(log.timestamp))
                )
            }
        }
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
