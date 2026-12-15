package com.huangguo.drama.ui.queue

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.work.WorkInfo
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.exportActualCostLedgerCsv
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.workbench.discardWorkerCheckpoint
import com.huangguo.drama.ui.workbench.loadCurrentWorkerCheckpointUiItems
import com.huangguo.drama.work.BatchGenerationScheduler
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun QueueRoute(
    repository: DramaRepository,
    queue: QueueState,
    projects: List<DramaProject>,
    taskLogs: List<TaskLogEntry>,
    onBackToStudio: (() -> Unit)?,
    onOpenProject: (String) -> Unit,
    onGoToModelHub: () -> Unit,
    onGoToWorkbench: () -> Unit
) {
    val context = LocalContext.current
    val batchWorkInfos = queue.work
    val scope = queue.scope
    val backgroundPolicy = queue.backgroundPolicy
    var backgroundNotice by queue.notices
    val workStatesKey = remember(batchWorkInfos) { batchWorkInfos.map { it.id to it.state } }
    var checkpointItems by remember { mutableStateOf<List<BatchCheckpointUiItem>>(emptyList()) }
    LaunchedEffect(context, workStatesKey) {
        checkpointItems = withContext(Dispatchers.IO) {
            runCatchingCancellable { loadCurrentWorkerCheckpointUiItems(context) }.getOrElse { emptyList() }
        }
    }
    fun requeue(tasks: List<WorkInfo>) {
        scope.launch {
            val results = withContext(Dispatchers.IO) {
                tasks.map { task ->
                    runCatchingCancellable {
                        BatchGenerationScheduler.requeue(context, task, backgroundPolicy)
                    }
                }
            }
            val count = results.count { it.isSuccess }
            val failure = results.firstNotNullOfOrNull { it.exceptionOrNull()?.message }
            backgroundNotice = when {
                tasks.isEmpty() -> "未找到可重新入队的任务"
                count < tasks.size -> "已重新入队 $count 个任务，${tasks.size - count} 个未入队。${failure.orEmpty()}"
                else -> "已重新入队 $count 个任务，网络限制仍然生效"
            }
        }
    }
    GenerationQueueScreen(
        activeTasks = queue.tasks,
        onBackToStudio = onBackToStudio,
        taskLogs = taskLogs,
        projects = projects,
        onCancelTask = { taskId ->
            scope.launch {
                val result = runCatchingCancellable {
                    val task = batchWorkInfos.firstOrNull { it.id.toString() == taskId }
                    task != null && BatchGenerationScheduler.cancel(context, task)
                }
                backgroundNotice = result.fold(
                    { if (it) "后台任务已取消" else "任务状态已变化，请刷新队列" },
                    { "取消失败：${it.message.orEmpty()}" }
                )
            }
        },
        onOpenProject = onOpenProject,
        onGoToModelHub = onGoToModelHub,
        onGoToWorkbench = onGoToWorkbench,
        onPruneCompletedWork = {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatchingCancellable { repository.pruneCompletedGenerationWork() }
                }
                backgroundNotice = if (result.isSuccess) "已完成队列清理" else
                    "队列清理失败：${result.exceptionOrNull()?.message ?: "未知错误"}"
            }
        },
        onCancelAllWork = {
            scope.launch {
                backgroundNotice = runCatchingCancellable { repository.cancelAllGenerationWork() }.fold(
                    { "已取消 $it 个后台任务" }, { it.message ?: "取消后台任务失败" }
                )
            }
        },
        onRetryAllFailed = {
            requeue(batchWorkInfos.filter { it.state == WorkInfo.State.FAILED })
        },
        onExportCostLedgerCsv = {
            withContext(Dispatchers.IO) {
                val ledgerFile = File(context.filesDir, "actual_cost_ledger.jsonl")
                val outCsv = File(context.filesDir, "exports/cost_ledger_${System.currentTimeMillis()}.csv")
                repository.exportActualCostLedgerCsv(ledgerFile, outCsv).absolutePath
            }
        },
        onRunNowTask = { taskId ->
            requeue(batchWorkInfos.filter { it.id.toString() == taskId && it.state == WorkInfo.State.ENQUEUED })
        },
        onRetryTask = { taskId ->
            requeue(batchWorkInfos.filter { it.id.toString() == taskId && it.state == WorkInfo.State.FAILED })
        },
        pausedCheckpoints = checkpointItems,
        onPauseActiveBatch = { targetKey -> queue.pauseBatch(targetKey) { checkpointItems = it } },
        onResumeCheckpoint = { item ->
            scope.launch {
                val resumeResult = withContext(Dispatchers.IO) {
                    val workName = runCatchingCancellable {
                        BatchGenerationScheduler.resumeWork(
                            context = context,
                            workName = item.workName,
                            policy = backgroundPolicy,
                            maxBudgetCnyOverride = item.budgetOverride
                        )
                    }
                    workName to runCatchingCancellable { loadCurrentWorkerCheckpointUiItems(context) }.getOrNull()
                }
                resumeResult.second?.let { checkpointItems = it }
                backgroundNotice = when {
                    resumeResult.first.isFailure -> {
                        "恢复任务时出错：${resumeResult.first.exceptionOrNull()?.message ?: "未知错误"}"
                    }
                    resumeResult.first.getOrNull() == null -> {
                        "任务未恢复：预算已用完或断点不存在，请提高该任务预算后再恢复"
                    }
                    else -> {
                        "已从断点恢复后台任务：${resumeResult.first.getOrNull()}"
                    }
                }
            }
        },
        onDiscardCheckpoint = { workName ->
            val hasActiveWork = batchWorkInfos.any { info ->
                !info.state.isFinished &&
                    (resolveWorkNameFromWorkInfo(info) == workName || info.tags.contains(workName))
            }
            if (hasActiveWork) {
                backgroundNotice = "任务仍在运行，不能清理它的断点或章节清单：$workName"
            } else {
                scope.launch {
                    val updated = withContext(Dispatchers.IO) {
                        runCatchingCancellable {
                            discardWorkerCheckpoint(context, workName)
                            loadCurrentWorkerCheckpointUiItems(context)
                        }
                    }
                    updated.onSuccess { checkpointItems = it }
                    backgroundNotice = if (updated.isSuccess) "已丢弃后台断点：$workName" else
                        "断点清理失败：${updated.exceptionOrNull()?.message ?: "未知错误"}"
                }
            }
        }
    )
}
