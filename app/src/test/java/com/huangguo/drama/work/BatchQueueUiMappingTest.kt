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
