package com.huangguo.drama.work

import androidx.work.ListenableWorker
import com.huangguo.drama.data.BatchCostLimit
import com.huangguo.drama.data.remote.AutoProductionSummary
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
    fun completedDeliveriesWithOptionalLipSyncFailuresWarnWithoutRetry() = runTest {
        val delivered = AutoProductionSummary(1, 1, 1, 1, 0, "done.mp4", lipSyncFailures = mapOf(1 to "x".repeat(12000)))
        val single = BatchGenerationWorker.executeAutoProduceWork("one", enableLipSync = true, runAttemptCount = 0,
            producer = { _, _, _, _ -> Result.success(delivered) }) as ListenableWorker.Result.Success
        val project = BatchGenerationWorker.runAutoProduceProjectWithCheckpoint(
            projectId = "p", episodeIds = listOf("one"), checkpointStore = WorkerCheckpointStore(temp.newFolder()),
            workName = "auto", enableLipSync = true, produceEpisode = { _, _, lipSync, _ ->
                assertTrue(lipSync)
                Result.success(delivered)
            }) as ListenableWorker.Result.Success
        for (result in listOf(single, project)) {
            assertEquals(BatchGenerationWorker.STAGE_COMPLETED, result.outputData.getString(BatchGenerationWorker.KEY_STAGE))
            val warning = result.outputData.getString(BatchGenerationWorker.KEY_LIP_SYNC_WARNING).orEmpty()
            assertTrue(warning.contains("对口型") && warning.contains("第1镜") && warning.length < 100)
        }
    }

    @Test
    fun projectLimitDuringLipSyncStopsTheBatchWithoutRequiringAHigherBatchCap() = runTest {
        val store = WorkerCheckpointStore(temp.newFolder())
        val calls = mutableListOf<String>()
        val blocked = AutoProductionSummary(1, 1, 1, 0, 1, null, budgetPauseReason = "本月可用额度不足")
        val result = BatchGenerationWorker.runAutoProduceProjectWithCheckpoint(
            projectId = "p", episodeIds = listOf("one", "two"), checkpointStore = store,
            workName = "auto", enableLipSync = true, maxBudgetCny = 100.0,
            produceEpisode = { id, _, _, _ -> calls += id; Result.success(blocked) }
        ) as ListenableWorker.Result.Success
        assertEquals(listOf("one"), calls)
        assertEquals(BatchGenerationWorker.STAGE_PAUSED, result.outputData.getString(BatchGenerationWorker.KEY_STAGE))
        val saved = checkNotNull(store.load("auto"))
        assertTrue(saved.paused && saved.completedEpisodeIds.isEmpty() && !saved.lastStage.contains("预算熔断"))
        assertEquals(blocked.budgetPauseReason, saved.failedEpisodeMessages["one"])
    }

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

    @Test
    fun expiredExportIsRebuiltAtTheCapAndNextPaidCallPausesWithProgress() = runTest {
        val store = WorkerCheckpointStore(temp.newFolder())
        val ids = listOf("valid", "assemble", "paid")
        store.save(WorkerCheckpoint("auto", BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT, projectId = "p",
            episodeIds = ids, completedEpisodeIds = ids.take(2), accumulatedCostCny = 2.0, progressPercent = 66))
        val valid = mutableSetOf("valid")
        val calls = mutableListOf<String>()
        val result = BatchGenerationWorker.runAutoProduceProjectWithCheckpoint(
            projectId = "p", episodeIds = ids, checkpointStore = store, workName = "auto", maxBudgetCny = 2.0,
            perRequestBudgetGuard = true, readBatchCostCny = { 2.0 }, validateCompletion = { it in valid },
            estimateEpisodeCostCny = { _, _ -> error("免费步骤不应触发整集预估") },
            produceEpisode = { id, _, _, _ ->
                calls += id
                val limit = checkNotNull(currentCoroutineContext()[BatchCostLimit])
                if (id == "paid") {
                    limit.paused = true
                    Result.failure(IllegalStateException("已达上限"))
                } else {
                    valid += id
                    Result.success(AutoProductionSummary(1, 0, 0, 1, 0, "$id.mp4"))
                }
            }
        ) as ListenableWorker.Result.Success
        assertEquals(ids.drop(1), calls)
        assertEquals(BatchGenerationWorker.STAGE_PAUSED, result.outputData.getString(BatchGenerationWorker.KEY_STAGE))
        val saved = checkNotNull(store.load("auto"))
        assertEquals(ids.take(2), saved.completedEpisodeIds)
        assertEquals(2.0, saved.accumulatedCostCny, 0.0)
        assertTrue(saved.paused)
    }
}
