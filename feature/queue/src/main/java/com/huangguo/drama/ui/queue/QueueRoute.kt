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
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.workbench.discardWorkerCheckpoint
import com.huangguo.drama.ui.workbench.loadCurrentWorkerCheckpointUiItems
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.BackgroundJobSpec
import com.huangguo.drama.work.BatchGenerationWorker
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
    val pendingRetryIds = remember { mutableSetOf<String>() }
    val pendingResumes = remember { mutableSetOf<String>() }
    var resolvingFallbackRetry by remember { mutableStateOf(false) }
    LaunchedEffect(context, workStatesKey) {
        checkpointItems = withContext(Dispatchers.IO) {
            runCatchingCancellable { loadCurrentWorkerCheckpointUiItems(context) }.getOrElse { emptyList() }
        }
    }
    // A paused batch must continue from its checkpoint: requeueing it fails the paused guard.
    fun retryTasks(tasks: List<WorkInfo>, emptyNotice: String, preferFallbackModel: Boolean = false) {
        val eligibleTasks = tasks.filter { it.id.toString() !in pendingRetryIds }
        if (eligibleTasks.isEmpty()) {
            if (tasks.isEmpty()) backgroundNotice = emptyNotice
            return
        }
        val claimedIds = eligibleTasks.map { it.id.toString() }
        pendingRetryIds.addAll(claimedIds)
        val snapshotCheckpoints = checkpointItems
        scope.launch {
            try {
            val outcomes = withContext(Dispatchers.IO) {
                val freshCheckpoints = runCatchingCancellable {
                    loadCurrentWorkerCheckpointUiItems(context)
                }.getOrElse { snapshotCheckpoints }
                eligibleTasks.map { task ->
                    val workName = resolveWorkNameFromWorkInfo(task)
                    val resumeFromCheckpoint = workName.isNotBlank() && freshCheckpoints.any {
                        it.workName == workName && it.paused && isResumableCheckpoint(it)
                    }
                    resumeFromCheckpoint to runCatchingCancellable {
                        if (resumeFromCheckpoint) {
                            BatchGenerationScheduler.resumeWork(
                                context = context,
                                workName = workName,
                                policy = backgroundPolicy,
                                preferFallbackModel = preferFallbackModel
                            ) ?: error("断点已变化或无法恢复，请刷新队列后重试")
                        } else {
                            if (task.state == WorkInfo.State.SUCCEEDED) {
                                error("任务已暂停，需从断点恢复；断点已变化或无法恢复，请刷新队列后重试")
                            }
                            BatchGenerationScheduler.requeue(context, task, backgroundPolicy, preferFallbackModel = preferFallbackModel)
                        }
                    }
                }
            }
            withContext(Dispatchers.IO) {
                runCatchingCancellable { loadCurrentWorkerCheckpointUiItems(context) }.getOrNull()
            }?.let { checkpointItems = it }
            val handled = outcomes.count { it.second.isSuccess }
            val resumed = outcomes.count { it.first && it.second.isSuccess }
            val failure = outcomes.firstNotNullOfOrNull { it.second.exceptionOrNull()?.message }.orEmpty()
            backgroundNotice = if (handled == outcomes.size) {
                when {
                    resumed == outcomes.size -> "已从断点恢复 $resumed 个后台任务"
                    resumed > 0 -> "已从断点恢复 $resumed 个、重新入队 ${handled - resumed} 个任务"
                    else -> "已重新入队 $handled 个任务"
                }
            } else {
                "已处理 $handled 个任务（其中 $resumed 个从断点恢复），${outcomes.size - handled} 个未处理。$failure"
            }
            } finally {
                pendingRetryIds.removeAll(claimedIds.toSet())
            }
        }
    }
    GenerationQueueScreen(
        activeTasks = queue.tasks,
        onBackToStudio = onBackToStudio,
        taskLogs = taskLogs,
        projects = projects,
        onCancelTask = queue::cancelTask,
        onRemoveHistory = queue.removeHistory,
        onRetryGroup = { ids ->
            retryTasks(batchWorkInfos.filter { it.state == WorkInfo.State.FAILED && it.id.toString() in ids },
                "任务状态已变化，请刷新队列")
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
            val failedLogCount = taskLogs.count { !it.success }
            retryTasks(
                tasks = batchWorkInfos.filter { it.state == WorkInfo.State.FAILED },
                emptyNotice = if (failedLogCount > 0) {
                    "当前没有可重跑的后台任务：$failedLogCount 条失败记录属于历史调用日志，无法直接重跑。" +
                        "请打开对应项目重新提交，或在「失败」日志中查看原因。"
                } else {
                    "未找到可重新入队的任务"
                }
            )
        },
        onRetryAllFailedWithFallback = {
            if (!resolvingFallbackRetry) {
                resolvingFallbackRetry = true
                scope.launch {
                    try {
                        val failedTasks = batchWorkInfos.filter { it.state == WorkInfo.State.FAILED }
                        val firstProjectId = failedTasks.firstNotNullOfOrNull { info ->
                            BackgroundJobSpec.fromTags(info.tags)?.projectId?.takeIf(String::isNotBlank)
                                ?: info.progress.getString(BatchGenerationWorker.KEY_PROJECT_ID)?.takeIf(String::isNotBlank)
                                ?: info.outputData.getString(BatchGenerationWorker.KEY_PROJECT_ID)?.takeIf(String::isNotBlank)
                        }.orEmpty()
                        val fallbackResult = withContext(Dispatchers.IO) {
                            runCatchingCancellable {
                                val baseImg = repository.resolveImageConfigForProject(firstProjectId)
                                repository.resolveFallbackImageConfig(baseImg)
                            }
                        }
                        fallbackResult.onFailure { err ->
                            backgroundNotice = "读取绘图兜底配置失败：${err.message ?: "未知错误"}"
                        }.onSuccess { fallbackCfg ->
                            if (fallbackCfg == null) {
                                backgroundNotice = "尚未配置绘图兜底模型，请先在「模型与密钥 -> 绘图兜底」绑定备用模型"
                            } else {
                                retryTasks(
                                    tasks = failedTasks,
                                    emptyNotice = "未找到可切换至兜底模型（${fallbackCfg.modelName}）重新入队的失败任务",
                                    preferFallbackModel = true
                                )
                            }
                        }
                    } finally {
                        resolvingFallbackRetry = false
                    }
                }
            }
        },
        onExportCostLedgerCsv = {
            withContext(Dispatchers.IO) {
                repository.exportActualCostLedgerCsv().getOrThrow().absolutePath
            }
        },
        onRetryTask = { taskId ->
            val pausedCheckpointNames = checkpointItems
                .asSequence()
                .filter { it.paused }
                .map { it.workName.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
            retryTasks(
                tasks = batchWorkInfos.filter { info ->
                    if (info.id.toString() != taskId) return@filter false
                    when (info.state) {
                        WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> true
                        WorkInfo.State.SUCCEEDED -> {
                            val stage = info.outputData.getString(BatchGenerationWorker.KEY_STAGE)
                                ?: info.progress.getString(BatchGenerationWorker.KEY_STAGE).orEmpty()
                            stage == BatchGenerationWorker.STAGE_PAUSED ||
                                resolveWorkNameFromWorkInfo(info).let { it.isNotBlank() && it in pausedCheckpointNames }
                        }
                        else -> false
                    }
                },
                emptyNotice = "任务状态已变化，请刷新队列"
            )
        },
        pausedCheckpoints = checkpointItems,
        onPauseActiveBatch = { targetKey -> queue.pauseBatch(targetKey) { checkpointItems = it } },
        onResumeCheckpoint = resume@{ item ->
            if (!pendingResumes.add(item.workName)) return@resume
            scope.launch {
                try {
                    val resumeResult = withContext(Dispatchers.IO) {
                        val workName = runCatchingCancellable {
                            BatchGenerationScheduler.resumeWork(
                                context = context,
                                workName = item.workName,
                                policy = backgroundPolicy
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
                            "任务未恢复，请检查断点是否存在或已被替换"
                        }
                        else -> {
                            "已从断点恢复后台任务：${resumeResult.first.getOrNull()}"
                        }
                    }
                } finally {
                    pendingResumes.remove(item.workName)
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
