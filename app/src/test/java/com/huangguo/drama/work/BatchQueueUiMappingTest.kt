package com.huangguo.drama.work

import com.huangguo.drama.ui.queue.BatchCheckpointSummary
import com.huangguo.drama.ui.queue.BatchCheckpointUiItem
import com.huangguo.drama.ui.queue.computeCheckpointProgressFraction
import com.huangguo.drama.ui.queue.formatWorkModeLabel
import com.huangguo.drama.ui.queue.isResumableCheckpoint
import com.huangguo.drama.ui.queue.resolveQueueTaskModeLabel
import com.huangguo.drama.ui.queue.toBatchCheckpointUiItem
import com.huangguo.drama.ui.queue.withResumeBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchQueueUiMappingTest {

    @Test
    fun formatWorkModeLabel_mapsAllSixWorkModesAndFallback() {
        assertEquals(
            "全书后台多章连制",
            formatWorkModeLabel(BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT)
        )
        assertEquals(
            "单章全自动出片",
            formatWorkModeLabel(BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE)
        )
        assertEquals(
            "批量分镜生成",
            formatWorkModeLabel(BatchGenerationWorker.MODE_SHOTS_ONLY)
        )
        assertEquals(
            "后台单集成片",
            formatWorkModeLabel(BatchGenerationWorker.MODE_ASSEMBLE_EPISODE)
        )
        assertEquals(
            "后台长片合集",
            formatWorkModeLabel(BatchGenerationWorker.MODE_MERGE_LONG_FILM)
        )
        assertEquals(
            "后台批量改编",
            formatWorkModeLabel(BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS)
        )

        // Trimming and case-insensitivity
        assertEquals("后台单集成片", formatWorkModeLabel("  ASSEMBLE_EPISODE  "))
        assertEquals("后台长片合集", formatWorkModeLabel("Merge_Long_Film"))
        assertEquals("后台批量改编", formatWorkModeLabel("  batch_adapt_chapters "))

        // Unknown / blank fallback
        assertEquals("后台批处理", formatWorkModeLabel("unknown_mode"))
        assertEquals("自定义任务", formatWorkModeLabel("", fallback = "自定义任务"))
        assertEquals("后台批处理", formatWorkModeLabel("", fallback = "   "))
    }

    @Test
    fun resolveQueueTaskModeLabel_recognizesNewBackgroundModesAndTitles() {
        assertEquals(
            "后台单集成片",
            resolveQueueTaskModeLabel(BatchGenerationWorker.MODE_ASSEMBLE_EPISODE)
        )
        assertEquals(
            "后台长片合集",
            resolveQueueTaskModeLabel(BatchGenerationWorker.MODE_MERGE_LONG_FILM)
        )
        assertEquals(
            "后台批量改编",
            resolveQueueTaskModeLabel(BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS)
        )
        assertEquals(
            "后台长片合集",
            resolveQueueTaskModeLabel("", title = "项目A · 后台长片合集")
        )
        assertNull(resolveQueueTaskModeLabel("unrecognized", title = "普通任务"))
    }

    @Test
    fun computeCheckpointProgressFraction_handlesCountsPercentAndClamping() {
        assertEquals(0.4f, computeCheckpointProgressFraction(completedCount = 2, totalCount = 5), 0.0001f)
        assertEquals(1.0f, computeCheckpointProgressFraction(completedCount = 5, totalCount = 5), 0.0001f)
        assertEquals(1.0f, computeCheckpointProgressFraction(completedCount = 8, totalCount = 5), 0.0001f)
        assertEquals(0.0f, computeCheckpointProgressFraction(completedCount = -3, totalCount = 5), 0.0001f)

        // Zero completed items but partial progressPercent available
        assertEquals(
            0.35f,
            computeCheckpointProgressFraction(completedCount = 0, totalCount = 4, progressPercent = 35),
            0.0001f
        )

        // Total unknown (0) falls back to clamped progressPercent
        assertEquals(0.62f, computeCheckpointProgressFraction(completedCount = 0, totalCount = 0, progressPercent = 62), 0.0001f)
        assertEquals(1.0f, computeCheckpointProgressFraction(completedCount = 0, totalCount = 0, progressPercent = 140), 0.0001f)
        assertEquals(0.0f, computeCheckpointProgressFraction(completedCount = 0, totalCount = 0, progressPercent = -10), 0.0001f)

        // UI model overload
        val summary: BatchCheckpointSummary = BatchCheckpointUiItem(
            workName = "merge_long_film_proj_1",
            mode = BatchGenerationWorker.MODE_MERGE_LONG_FILM,
            completedCount = 3,
            totalCount = 6,
            progressPercent = 10
        )
        assertEquals(0.5f, computeCheckpointProgressFraction(summary), 0.0001f)
    }

    @Test
    fun isResumableCheckpoint_evaluatesPausedInterruptedRunningAndCompletedStates() {
        val pausedCheckpoint = BatchCheckpointUiItem(
            workName = "adapt_proj_1",
            mode = BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
            completedCount = 2,
            totalCount = 10,
            progressPercent = 20,
            lastStage = "已手动暂停并保存断点",
            paused = true
        )
        assertTrue(isResumableCheckpoint(pausedCheckpoint))
        assertFalse(isResumableCheckpoint(pausedCheckpoint, activeRunningWorkNames = setOf("adapt_proj_1")))

        // Interrupted (not explicitly paused, e.g. timeout or process death) is still resumable if not running
        val interruptedCheckpoint = pausedCheckpoint.copy(
            paused = false,
            lastStage = BatchGenerationWorker.STAGE_TIMEOUT_CHECKPOINT
        )
        assertTrue(isResumableCheckpoint(interruptedCheckpoint))

        // Completed by item count
        val completedByCount = pausedCheckpoint.copy(completedCount = 10, totalCount = 10, progressPercent = 100)
        assertFalse(isResumableCheckpoint(completedByCount))

        // Completed by stage
        val completedByStage = pausedCheckpoint.copy(lastStage = BatchGenerationWorker.STAGE_COMPLETED)
        assertFalse(isResumableCheckpoint(completedByStage))

        // Completed by percent when totalCount == 0
        val completedSingle = BatchCheckpointUiItem(
            workName = "assemble_ep_1",
            mode = BatchGenerationWorker.MODE_ASSEMBLE_EPISODE,
            completedCount = 0,
            totalCount = 0,
            progressPercent = 100,
            paused = true
        )
        assertFalse(isResumableCheckpoint(completedSingle))
        assertTrue(isResumableCheckpoint(completedSingle.copy(progressPercent = 65)))

        // Invalid identifiers
        assertFalse(isResumableCheckpoint(pausedCheckpoint.copy(workName = "   ")))
        assertFalse(isResumableCheckpoint(pausedCheckpoint.copy(mode = "")))
    }

    @Test
    fun workerCheckpoint_toBatchCheckpointUiItem_mapsFieldsCleanly() {
        val workerCheckpoint = WorkerCheckpoint(
            workName = "auto_project_p1",
            mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
            projectId = "p1",
            episodeIds = listOf("e1", "e2", "e3", "e4"),
            completedEpisodeIds = listOf("e1", "e2"),
            progressPercent = 50,
            lastStage = "已完成第 2 章",
            paused = true,
            updatedAtMs = 1733800000000L
        )

        val uiItem = workerCheckpoint.toBatchCheckpointUiItem(title = "霸总短剧第一季")
        assertEquals("auto_project_p1", uiItem.workName)
        assertEquals(BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT, uiItem.mode)
        assertEquals("霸总短剧第一季", uiItem.title)
        assertEquals("p1", uiItem.projectId)
        assertEquals(2, uiItem.completedCount)
        assertEquals(4, uiItem.totalCount)
        assertEquals(50, uiItem.progressPercent)
        assertEquals("已完成第 2 章", uiItem.lastStage)
        assertTrue(uiItem.paused)
        assertEquals(1733800000000L, uiItem.updatedAtMs)
        assertEquals(0.5f, computeCheckpointProgressFraction(uiItem), 0.0001f)
        assertTrue(isResumableCheckpoint(uiItem))
    }

    @Test
    fun comicRefillUsesTheHigherOfLiveSpendAndPreviousCapAndShowsSubepisodeProgress() {
        val cp = WorkerCheckpoint("batch_comic_book", BatchGenerationWorker.MODE_BATCH_COMIC, projectId = "book",
            comicChapterCount = 6, currentIndex = 2, paused = true, maxBudgetCny = 3.0, accumulatedCostCny = 2.0,
            lastStage = "已触达漫画批次预算上限")
        val item = cp.toBatchCheckpointUiItem()
        assertTrue(item.canTopUpBudget)
        assertEquals(2, item.completedCount)
        assertEquals(6, item.totalCount)
        for (invalid in listOf("", "Infinity", "NaN", "-1", "2.9", "3")) assertNull(item.withResumeBudget(invalid))
        val live = item.copy(accumulatedCostCny = 4.5)
        assertNull(live.withResumeBudget("4.5"))
        assertEquals(4.6, checkNotNull(live.withResumeBudget("4.6")?.budgetOverride), 0.0)
        for (reason in listOf(WorkerCheckpoint.PAUSE_REASON_MANUAL, WorkerCheckpoint.PAUSE_REASON_TIMEOUT,
            WorkerCheckpoint.PAUSE_REASON_HARD_BUDGET)) {
            assertFalse(cp.copy(pauseReason = reason).toBatchCheckpointUiItem().canTopUpBudget)
        }
        assertTrue(cp.copy(lastStage = "", pauseReason = WorkerCheckpoint.PAUSE_REASON_BATCH_BUDGET).requiresBudgetRefill())
    }

    @Test
    fun batchComicMode_roundTripsThroughTagsAndMapsQueueLabels() {
        assertEquals("后台批量漫画", formatWorkModeLabel(BatchGenerationWorker.MODE_BATCH_COMIC))
        assertEquals("后台批量漫画", resolveQueueTaskModeLabel(BatchGenerationWorker.MODE_BATCH_COMIC))

        val spec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_BATCH_COMIC,
            projectId = "proj_comic_bg",
            comicManifestPath = "/data/user/0/com.huangguo.drama/files/comic_batches/batch.json"
        )
        assertEquals("batch_comic_proj_comic_bg", spec.uniqueWorkName)
        val restored = BackgroundJobSpec.fromTags(spec.toTags())
        assertEquals(spec, restored)
    }
}
