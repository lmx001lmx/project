package com.huangguo.drama.work

import com.huangguo.drama.ui.queue.formatWorkModeLabel
import com.huangguo.drama.ui.queue.isResumableCheckpoint
import com.huangguo.drama.ui.queue.resolveQueueTaskModeLabel
import com.huangguo.drama.ui.queue.toBatchCheckpointUiItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchQueueUiMappingTest {

    @Test
    fun legacyPausedComicResumesWithoutRefillAndShowsSubepisodeProgress() {
        val cp = WorkerCheckpoint("batch_comic_book", BatchGenerationWorker.MODE_BATCH_COMIC, projectId = "book",
            comicChapterCount = 6, currentIndex = 2, paused = true, maxBudgetCny = 3.0, accumulatedCostCny = 2.0,
            lastStage = "已触达漫画批次预算上限")
        val item = cp.toBatchCheckpointUiItem()
        assertFalse(item.canTopUpBudget)
        assertTrue(isResumableCheckpoint(item))
        assertEquals(2, item.completedCount)
        assertEquals(6, item.totalCount)
        assertEquals(2.0, item.accumulatedCostCny, 0.0)
        assertEquals("任务已暂停，可从断点继续，费用仅作统计", item.lastStage)
        val batch = cp.copy(lastStage = "", pauseReason = WorkerCheckpoint.PAUSE_REASON_BATCH_BUDGET)
        assertFalse(batch.requiresBudgetRefill())
        assertEquals(item.lastStage, batch.toBatchCheckpointUiItem().lastStage)
        val hard = cp.copy(pauseReason = WorkerCheckpoint.PAUSE_REASON_HARD_BUDGET)
        assertEquals(item.lastStage, hard.toBatchCheckpointUiItem().lastStage)
        assertEquals("账本异常", hard.copy(lastStage = "账本异常").toBatchCheckpointUiItem().lastStage)
        assertFalse(isResumableCheckpoint(batch.copy(lastStage = BatchGenerationWorker.STAGE_COMPLETED).toBatchCheckpointUiItem()))
        assertEquals(cp.lastStage, cp.copy(paused = false).toBatchCheckpointUiItem().lastStage)
        for (reason in listOf(WorkerCheckpoint.PAUSE_REASON_MANUAL, WorkerCheckpoint.PAUSE_REASON_TIMEOUT,
            WorkerCheckpoint.PAUSE_REASON_PRODUCTION_GUARD, WorkerCheckpoint.PAUSE_REASON_COMIC_CHECKPOINT)) {
            val otherPause = cp.copy(pauseReason = reason).toBatchCheckpointUiItem()
            assertFalse(otherPause.canTopUpBudget)
            assertEquals(cp.lastStage, otherPause.lastStage)
        }
    }

    @Test
    fun batchComicMode_roundTripsThroughTagsAndMapsQueueLabels() {
        assertEquals("后台批量漫画", formatWorkModeLabel(BatchGenerationWorker.MODE_BATCH_COMIC))
        assertEquals("后台批量漫画", resolveQueueTaskModeLabel(BatchGenerationWorker.MODE_BATCH_COMIC))
        assertEquals("后台批量漫画", resolveQueueTaskModeLabel("", "后台批量漫画 · 后台批量改编指南"))
        assertEquals("后台批量改编", resolveQueueTaskModeLabel(BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS, "后台批量漫画"))
        assertNull(resolveQueueTaskModeLabel("", "后台任务 · 后台批量漫画指南"))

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
