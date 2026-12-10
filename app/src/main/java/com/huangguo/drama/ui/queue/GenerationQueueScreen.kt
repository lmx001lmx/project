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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.huangguo.drama.work.BatchGenerationWorker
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
    val canRunNow: Boolean = false
)

internal fun resolveQueueTaskModeLabel(workMode: String, title: String = ""): String? {
    val normalized = workMode.trim()
    return when {
        normalized == BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT ||
            title.contains("全书后台多章连制") -> "全书后台多章连制"
        normalized == BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE -> "单章全自动出片"
        normalized == BatchGenerationWorker.MODE_SHOTS_ONLY -> "批量分镜生成"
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
    onExportCostLedgerCsv: (() -> String)? = null
) {
    var selectedTaskFilter by remember { mutableStateOf(QueueTaskFilter.ALL) }
    var selectedFilter by remember { mutableStateOf(QueueLogFilter.ALL) }
    var queueNotice by remember { mutableStateOf<String?>(null) }
    var csvExportNotice by remember { mutableStateOf<String?>(null) }
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    val runningCount = remember(activeTasks) { activeTasks.count { it.isRunning } }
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
                                    queueNotice = "已清理已完成任务记录"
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
                                val cancelAll = onCancelAllWork
                                if (cancelAll != null) {
                                    cancelAll()
                                    queueNotice = "已取消全部后台生成任务"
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

                val showRetryAllFailed = failedTaskCount > 0 || failedCount > 0 || onRetryAllFailed != null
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
                                        queueNotice = "已重新入队全部失败任务"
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
                            .clickable {
                                val exportCsv = onExportCostLedgerCsv
                                csvExportNotice = if (exportCsv != null) {
                                    exportCsv().ifBlank { "花费账本 CSV 已导出" }
                                } else {
                                    "当前环境暂未接入真实花费 CSV 导出服务"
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
                val isProjectBatchMode = task.workMode.trim() == BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT ||
                    modeLabel == "全书后台多章连制"
                val isFailedTask = isQueueTaskFailed(task)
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
                                isProjectBatchMode && task.isRunning -> HuangguoColors.MangoGold.copy(alpha = 0.5f)
                                task.isRunning -> HuangguoColors.SkyProcessing.copy(alpha = 0.5f)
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
                                    .background(
                                        when {
                                            isFailedTask -> HuangguoColors.CrimsonHot
                                            isProjectBatchMode && task.isRunning -> HuangguoColors.MangoGold
                                            task.isRunning -> HuangguoColors.SkyProcessing
                                            else -> HuangguoColors.EmeraldDone
                                        }
                                    )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                if (modeLabel != null) {
                                    Text(
                                        text = modeLabel,
                                        color = if (isProjectBatchMode) HuangguoColors.MangoGold else HuangguoColors.SkyProcessing,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (isProjectBatchMode) HuangguoColors.AccentSoftBg else HuangguoColors.InfoSoftBg)
                                            .border(
                                                1.dp,
                                                if (isProjectBatchMode) {
                                                    HuangguoColors.MangoGold.copy(alpha = 0.35f)
                                                } else {
                                                    HuangguoColors.SkyProcessing.copy(alpha = 0.3f)
                                                },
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
                        }
                    }

                    LinearProgressIndicator(
                        progress = { clamped / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = if (task.isRunning) HuangguoColors.MangoGold else HuangguoColors.EmeraldDone,
                        trackColor = HuangguoColors.SurfaceElevated
                    )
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
