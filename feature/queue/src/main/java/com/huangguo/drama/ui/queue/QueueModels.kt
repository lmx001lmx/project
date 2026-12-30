package com.huangguo.drama.ui.queue

import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.work.BatchGenerationWorker
import com.huangguo.drama.work.WorkerCheckpoint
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
    val workName: String = "",
    val errorMessage: String = "",
    val errorCategory: String = "",
    val projectId: String = "",
    val episodeId: String = "",
    val isCancelled: Boolean = false,
    val isPaused: Boolean = false,
    val isSucceeded: Boolean = false,
    val isFailed: Boolean = false,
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
    val failedEpisodeMessages: Map<String, String> = emptyMap(),
    val pauseReason: String = "",
    val canTopUpBudget: Boolean = false,
)

typealias BatchCheckpointSummary = BatchCheckpointUiItem

private fun WorkerCheckpoint.displayStage(): String {
    if (!paused) return lastStage
    val legacyBudgetPause = when (pauseReason) {
        WorkerCheckpoint.PAUSE_REASON_BATCH_BUDGET, WorkerCheckpoint.PAUSE_REASON_HARD_BUDGET, "" ->
            (pauseReason == WorkerCheckpoint.PAUSE_REASON_BATCH_BUDGET && lastStage.isBlank()) ||
                lastStage.contains("预算熔断") || lastStage.contains("批次预算上限") ||
                lastStage.contains("已触达预算上限") || lastStage.contains("批次预算不足") ||
                lastStage.contains("请检查项目或月度预算及费用记录后恢复")
        else -> false
    }
    return if (legacyBudgetPause) "任务已暂停，可从断点继续，费用仅作统计" else lastStage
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
        lastStage = displayStage(),
        paused = paused,
        updatedAtMs = updatedAtMs,
        accumulatedCostCny = accumulatedCostCny,
        failedEpisodeMessages = failedEpisodeMessages,
        pauseReason = pauseReason,
        canTopUpBudget = requiresBudgetRefill(),
    )
}

fun formatWorkModeLabel(workMode: String, fallback: String = "后台批处理"): String {
    return when (workMode.trim().lowercase(Locale.ROOT)) {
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

@Suppress("UNUSED_PARAMETER")
fun shouldShowRetryAllFailedButton(
    failedTaskCount: Int,
    failedLogCount: Int,
    hasRetryAllCallback: Boolean
): Boolean = failedTaskCount > 0 && hasRetryAllCallback

internal fun pausedCheckpointWorkNames(checkpoints: List<BatchCheckpointUiItem>): Set<String> {
    return checkpoints
        .asSequence()
        .filter { it.paused }
        .map { it.workName.trim() }
        .filter { it.isNotEmpty() }
        .toSet()
}

internal fun isQueueTaskPaused(task: QueueTaskItem): Boolean {
    if (task.isRunning) return false
    val label = task.stateLabel.trim()
    return task.isPaused ||
        label.contains("暂停") ||
        label.contains("paused", ignoreCase = true)
}

internal fun queueTaskMatchesPausedCheckpoint(
    task: QueueTaskItem,
    pausedWorkNames: Set<String>
): Boolean {
    if (pausedWorkNames.isEmpty()) return false
    val workName = task.workName.trim()
    return (workName.isNotEmpty() && workName in pausedWorkNames) ||
        task.id in pausedWorkNames
}

internal fun isQueueTaskPausedWithCheckpoint(
    task: QueueTaskItem,
    pausedWorkNames: Set<String>
): Boolean = !task.isRunning &&
    (isQueueTaskPaused(task) || queueTaskMatchesPausedCheckpoint(task, pausedWorkNames))

internal fun isQueueTaskSucceeded(task: QueueTaskItem): Boolean {
    if (task.isRunning || isQueueTaskFailed(task)) return false
    if (task.isPaused || isQueueTaskPaused(task)) return false
    val label = task.stateLabel.trim()
    return task.isSucceeded ||
        label.contains("完成") ||
        label.contains("成功") ||
        label.contains("succeed", ignoreCase = true) ||
        label.contains("complete", ignoreCase = true)
}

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

fun resolveQueueTaskModeLabel(workMode: String, title: String = ""): String? {
    return when (workMode.trim().lowercase(Locale.ROOT)) {
        BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS -> "后台批量改编"
        BatchGenerationWorker.MODE_BATCH_COMIC -> "后台批量漫画"
        else -> when (val label = title.substringBefore('·').trim()) {
            "后台批量改编", "后台批量漫画" -> label
            else -> null
        }
    }
}

internal fun isQueueTaskFailed(task: QueueTaskItem): Boolean = task.isFailed && !task.isRunning

/** Only terminal WorkManager records, never a resumable pause or a billing log. */
fun QueueTaskItem.canRemoveHistory() = !isRunning && !isQueueTaskPaused(this) &&
    (isFailed || isCancelled || isSucceeded)

fun QueueTaskItem.failureGroup(): String = when (errorCategory.ifBlank {
    BatchGenerationWorker.classifyWorkerError(IllegalStateException(errorMessage)).first
}) {
    BatchGenerationWorker.ERROR_CATEGORY_NETWORK -> "网络"
    BatchGenerationWorker.ERROR_CATEGORY_TIMEOUT -> "超时"
    BatchGenerationWorker.ERROR_CATEGORY_SERVER -> "服务端"
    BatchGenerationWorker.ERROR_CATEGORY_RATE_LIMIT -> "限流"
    BatchGenerationWorker.ERROR_CATEGORY_AUTH -> "鉴权"
    BatchGenerationWorker.ERROR_CATEGORY_QUOTA -> "额度"
    BatchGenerationWorker.ERROR_CATEGORY_BUDGET -> "预算"
    BatchGenerationWorker.ERROR_CATEGORY_MODERATION -> "审核拒图"
    BatchGenerationWorker.ERROR_CATEGORY_INVALID_INPUT -> "输入参数"
    else -> "其他"
}
