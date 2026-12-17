package com.huangguo.drama.work

import androidx.work.ListenableWorker
import com.huangguo.drama.data.BatchCostLimit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BatchDeliveryRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun allSelectedChaptersAlreadyHaveShotsAndProduceZeroNewResults() = runTest {
        val store = WorkerCheckpointStore(temp.newFolder())
        val selected = listOf("one", "two")
        val result = BatchGenerationWorker.executeBatchAdaptChaptersWork(
            projectId = "p", episodeIds = selected, runAttemptCount = 0, checkpointStore = store,
            alreadyPopulated = selected.toSet(), validateCompletion = { true },
            adapter = { _, _, _ -> error("已有分镜的章节不能调用拆解") }
        ) as ListenableWorker.Result.Success
        assertEquals(0, result.outputData.getInt(BatchGenerationWorker.KEY_OK_COUNT, -1))
    }

    @Test
    fun losingAnEarlierChapterDuringWorkKeepsOnlyVerifiedProgress() = runTest {
        val store = WorkerCheckpointStore(temp.newFolder())
        val ids = listOf("first", "second")
        val present = mutableSetOf("first")
        store.save(WorkerCheckpoint("adapt", BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
            projectId = "p", episodeIds = ids, completedEpisodeIds = ids.take(1), progressPercent = 50))
        val result = BatchGenerationWorker.executeBatchAdaptChaptersWork(
            projectId = "p", episodeIds = ids, runAttemptCount = 0, checkpointStore = store, workName = "adapt",
            validateCompletion = { it in present }, adapter = { _, pending, _ ->
                present.remove("first")
                present += pending.single()
                Result.success(1)
            }
        )
        assertTrue(result is ListenableWorker.Result.Failure)
        val saved = checkNotNull(store.load("adapt"))
        assertEquals(listOf("second"), saved.completedEpisodeIds)
        assertEquals(50, saved.progressPercent)
        assertEquals(0, saved.currentIndex)
    }

    @Test
    fun resumeRechecksDoneAndDoesNotCountSkippedChaptersAsNewWork() = runTest {
        val store = WorkerCheckpointStore(temp.newFolder())
        val ids = listOf("valid", "lost", "already_present")
        val available = mutableSetOf("valid", "already_present")
        store.save(WorkerCheckpoint("adapt", BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
            projectId = "p", episodeIds = ids, completedEpisodeIds = ids.take(2), progressPercent = 66))
        val calls = mutableListOf<String>()
        val result = BatchGenerationWorker.executeBatchAdaptChaptersWork(
            projectId = "p", episodeIds = ids, runAttemptCount = 0, checkpointStore = store, workName = "adapt",
            validateCompletion = { it in available },
            adapter = { _, selected, _ ->
                val id = selected.single()
                calls += id
                if (id == "lost") assertEquals(33, store.load("adapt")?.progressPercent)
                Result.success(if (available.add(id)) 1 else 0)
            }
        ) as ListenableWorker.Result.Success
        assertEquals(ids.drop(1), calls)
        assertEquals(2, result.outputData.getInt(BatchGenerationWorker.KEY_OK_COUNT, -1))
        assertEquals(ids.take(2), store.load("adapt")?.completedEpisodeIds)
    }

}
