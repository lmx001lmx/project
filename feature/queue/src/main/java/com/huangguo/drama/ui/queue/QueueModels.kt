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

fun BatchCheckpointUiItem.withResumeBudget(input: String): BatchCheckpointUiItem? {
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

fun shouldShowRetryAllFailedButton(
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

fun resolveQueueTaskModeLabel(workMode: String, title: String = ""): String? {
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
