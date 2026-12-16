package com.huangguo.drama.work

import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import com.huangguo.drama.data.remote.AutoProductionSummary
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import java.nio.file.Files

class Wave13BatchWorkerEdgeCasesTest {








    @Test
    fun workerCheckpoint_legacyJsonWithoutTransientFailureCount_defaultsToZero() {
        val legacyJson = """
            {
              "workName": "auto_produce_project_legacy",
              "mode": "auto_produce_project",
              "projectId": "proj_legacy",
              "episodeIds": ["ep1", "ep2"],
              "completedEpisodeIds": ["ep1"],
              "currentIndex": 1,
              "progressPercent": 50,
              "lastStage": "已完成 1/2 章",
              "paused": false
            }
        """.trimIndent()

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val decoded = json.decodeFromString<WorkerCheckpoint>(legacyJson)
        assertEquals("auto_produce_project_legacy", decoded.workName)
        assertEquals(listOf("ep1"), decoded.completedEpisodeIds)
        assertEquals(0, decoded.transientFailureCount)
    }


    @Test
    fun allFailedMultiEpisodeBatch_preservesFailureCountAndStopsRetrying() = runTest {
        val tempDir: File = Files.createTempDirectory("wave13_all_failed_test").toFile()
        try {
            val store = WorkerCheckpointStore(tempDir)
            val workName = "auto_produce_project_all_failed"
            val episodeIds = listOf("ep_1", "ep_2", "ep_3")
            val attempted = mutableListOf<String>()

            suspend fun runOnce(attempt: Int) = BatchGenerationWorker.runAutoProduceProjectWithCheckpoint(
                projectId = "proj_all_failed",
                episodeIds = episodeIds,
                runAttemptCount = attempt,
                checkpointStore = store,
                workName = workName,
                produceEpisode = { epId, _, _, _ ->
                    attempted += epId
                    Result.failure(SocketTimeoutException("transient failure for $epId"))
                }
            )

            // 整批全部失败：章节级断点不得清零失败计数
            val first = runOnce(0)
            assertTrue("第一次全失败应允许重试", first is ListenableWorker.Result.Retry)
            assertEquals(1, store.load(workName)?.transientFailureCount)
            assertEquals(
                "逐章失败原因应保存在断点中，便于恢复后定位",
                "transient failure for ep_1",
                store.load(workName)?.failedEpisodeMessages?.get("ep_1")
            )

            val second = runOnce(1)
            assertTrue("第二次全失败仍应重试", second is ListenableWorker.Result.Retry)
            assertEquals(2, store.load(workName)?.transientFailureCount)

            val third = runOnce(2)
            assertTrue(
                "全失败批次必须在重试上限后停止，不能无限重跑并重复调用供应商",
                third is ListenableWorker.Result.Failure
            )
            assertEquals(3, store.load(workName)?.transientFailureCount)
            assertTrue("每章都应被实际尝试过", attempted.containsAll(episodeIds))
        } finally {
            tempDir.deleteRecursively()
        }
    }


    @Test
    fun batchAdaptChapters_safeTimeoutYieldAndProgressResetTransientFailureCount() = runTest {
        val tempDir: File = Files.createTempDirectory("wave13_adapt_retry_test").toFile()
        try {
            val store = WorkerCheckpointStore(tempDir)
            val workName = "batch_adapt_50ch"
            val episodes = listOf("ep1", "ep2", "ep3")

            // 1. Safe-timeout yield at runAttemptCount = 4 saves checkpoint with transientFailureCount = 0
            val timeoutRes = BatchGenerationWorker.executeBatchAdaptChaptersWork(
                projectId = "proj_adapt",
                episodeIds = episodes,
                runAttemptCount = 4,
                startedAtMs = 1_000L,
                nowProvider = { 10_000L },
                safeTimeoutMs = 5_000L,
                checkpointStore = store,
                workName = workName,
                adapter = { _, _, _ -> Result.success(1) }
            )
            assertTrue(timeoutRes is ListenableWorker.Result.Retry)
            assertEquals(0, store.load(workName)?.transientFailureCount)

            // 2. Transient network failure at runAttemptCount = 5 must still retry
            val transientRes = BatchGenerationWorker.executeBatchAdaptChaptersWork(
                projectId = "proj_adapt",
                episodeIds = episodes,
                runAttemptCount = 5,
                startedAtMs = 20_000L,
                nowProvider = { 21_000L },
                safeTimeoutMs = 60_000L,
                checkpointStore = store,
                workName = workName,
                adapter = { _, _, _ -> Result.failure(SocketTimeoutException("network blip")) }
            )
            assertTrue(transientRes is ListenableWorker.Result.Retry)
            assertEquals(1, store.load(workName)?.transientFailureCount)

            // 3. Progress advances on ep1, then ep2 fails transiently -> count was reset to 0 after ep1!
            var ep2FailedOnce = false
            val progressThenBlip = BatchGenerationWorker.executeBatchAdaptChaptersWork(
                projectId = "proj_adapt",
                episodeIds = episodes,
                runAttemptCount = 6,
                startedAtMs = 30_000L,
                nowProvider = { 31_000L },
                safeTimeoutMs = 60_000L,
                checkpointStore = store,
                workName = workName,
                adapter = { _, epIds, _ ->
                    val ep = epIds.single()
                    if (ep == "ep2" && !ep2FailedOnce) {
                        ep2FailedOnce = true
                        Result.failure(SocketTimeoutException("ep2 transient timeout"))
                    } else {
                        Result.success(1)
                    }
                }
            )
            assertTrue(progressThenBlip is ListenableWorker.Result.Retry)
            assertEquals(listOf("ep1"), store.load(workName)?.completedEpisodeIds)
            assertEquals(1, store.load(workName)?.transientFailureCount)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun budgetCapPause_marksCheckpointPausedReturnsPausedStageAndPreservesCheckpointAndManifest() = runTest {
        val tempDir: File = Files.createTempDirectory("wave13_budget_pause_test").toFile()
        try {
            val checkpointsDir = File(tempDir, "checkpoints")
            val manifestsDir = File(tempDir, "manifests")
            val checkpointStore = WorkerCheckpointStore(checkpointsDir)
            val manifestStore = WorkerPayloadManifestStore(manifestsDir)

            val episodeIds = (1..120).map { idx -> "ep_${idx.toString().padStart(3, '0')}" }
            val workName = "auto_produce_project_budget_cap"
            val manifestFile = manifestStore.writeEpisodeIds(workName, episodeIds)
            assertTrue(manifestFile.isFile)

            val executedFirstRun = mutableListOf<String>()
            // Each episode has 10 shots => 10 * 1.50 = 15.0 CNY; cap at 15.0 pauses right after ep_001
            val result = BatchGenerationWorker.runAutoProduceProjectWithCheckpoint(
                projectId = "proj_budget",
                episodeIds = episodeIds,
                maxBudgetCny = 15.0,
                runAttemptCount = 0,
                checkpointStore = checkpointStore,
                workName = workName,
                manifestPath = manifestFile.absolutePath,
                produceEpisode = { epId, _, _, _ ->
                    executedFirstRun += epId
                    Result.success(
                        AutoProductionSummary(
                            totalShots = 10,
                            audioGenerated = 10,
                            keyframesReady = 10,
                            videosSucceeded = 10,
                            videosFailed = 0,
                            exportedVideoPath = "/tmp/$epId.mp4"
                        )
                    )
                }
            )

            assertTrue("Budget pause should return Result.Success", result is ListenableWorker.Result.Success)
            val out = (result as ListenableWorker.Result.Success).outputData
            assertEquals(BatchGenerationWorker.STAGE_PAUSED, out.getString(BatchGenerationWorker.KEY_STAGE))
            assertEquals(BatchGenerationWorker.ERROR_CATEGORY_BUDGET, out.getString(BatchGenerationWorker.KEY_ERROR_CATEGORY))
            val statusMessage = out.getString(BatchGenerationWorker.KEY_STATUS_MESSAGE).orEmpty()
            assertTrue("Status message should explain budget pause: $statusMessage", statusMessage.contains("预算熔断上限"))
            assertEquals(listOf("ep_001"), executedFirstRun)

            // Checkpoint must be preserved with paused = true and completedEpisodeIds = [ep_001]
            val savedCp = checkpointStore.load(workName)
            assertNotNull("Checkpoint must be preserved after budget-cap pause", savedCp)
            assertTrue("Checkpoint paused flag must be true", savedCp!!.paused)
            assertEquals(listOf("ep_001"), savedCp.completedEpisodeIds)
            assertTrue(savedCp.lastStage.contains("预算熔断上限"))
            assertFalse("deleteIfNotPaused must preserve budget-paused checkpoint", checkpointStore.deleteIfNotPaused(workName))

            // Offloaded manifest must still exist and resolve all 120 episodes for later resume
            assertTrue("Offloaded manifest must be preserved after budget-cap pause", manifestFile.isFile)
            assertEquals(episodeIds, manifestStore.readEpisodeIds(manifestFile.absolutePath))
        } finally {
            tempDir.deleteRecursively()
        }
    }

}
