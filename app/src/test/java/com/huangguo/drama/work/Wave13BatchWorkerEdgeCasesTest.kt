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
    fun safeTimeoutYield_resetsTransientFailureCountAndDoesNotExhaustRetryBudget() = runTest {
        val tempDir: File = Files.createTempDirectory("wave13_timeout_retry_test").toFile()
        try {
            val store = WorkerCheckpointStore(tempDir)
            val workName = "auto_produce_project_50ch"
            val episodes = (1..50).map { "ep_$it" }

            // Seed checkpoint with a prior transient failure
            store.save(
                WorkerCheckpoint(
                    workName = workName,
                    mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                    projectId = "proj_50ch",
                    episodeIds = episodes,
                    completedEpisodeIds = listOf("ep_1"),
                    transientFailureCount = 1
                )
            )

            // SafeTimeoutYieldException must reset transientFailureCount to 0 even at high runAttemptCount
            val yieldResult = BatchGenerationWorker.executeAutoProduceProjectWork(
                projectId = "proj_50ch",
                episodeIds = episodes,
                runAttemptCount = 5,
                checkpointStore = store,
                workName = workName,
                producer = { _, _, _, _, _ ->
                    Result.failure(BatchGenerationWorker.SafeTimeoutYieldException())
                }
            )
            assertTrue(yieldResult is ListenableWorker.Result.Retry)
            assertEquals(0, store.load(workName)?.transientFailureCount)

            // Even with runAttemptCount = 6 (> MAX_RETRY_ATTEMPTS), transient failures use transientFailureCount
            val retry1 = BatchGenerationWorker.executeAutoProduceProjectWork(
                projectId = "proj_50ch",
                episodeIds = episodes,
                runAttemptCount = 6,
                checkpointStore = store,
                workName = workName,
                producer = { _, _, _, _, _ ->
                    Result.failure(SocketTimeoutException("transient read timeout #1"))
                }
            )
            assertTrue("First transient failure after safe-timeout yield must retry", retry1 is ListenableWorker.Result.Retry)
            assertEquals(1, store.load(workName)?.transientFailureCount)

            val retry2 = BatchGenerationWorker.executeAutoProduceProjectWork(
                projectId = "proj_50ch",
                episodeIds = episodes,
                runAttemptCount = 7,
                checkpointStore = store,
                workName = workName,
                producer = { _, _, _, _, _ ->
                    Result.failure(SocketTimeoutException("transient read timeout #2"))
                }
            )
            assertTrue("Second transient failure must retry (transientFailureCount 1 < MAX_RETRY_ATTEMPTS=2)", retry2 is ListenableWorker.Result.Retry)
            assertEquals(2, store.load(workName)?.transientFailureCount)

            val fail3 = BatchGenerationWorker.executeAutoProduceProjectWork(
                projectId = "proj_50ch",
                episodeIds = episodes,
                runAttemptCount = 8,
                checkpointStore = store,
                workName = workName,
                producer = { _, _, _, _, _ ->
                    Result.failure(SocketTimeoutException("transient read timeout #3"))
                }
            )
            assertTrue("Third consecutive transient failure without progress must fail", fail3 is ListenableWorker.Result.Failure)
            assertEquals(3, store.load(workName)?.transientFailureCount)

            // Another safe-timeout yield resets transientFailureCount back to 0
            val yieldAgain = BatchGenerationWorker.executeAutoProduceProjectWork(
                projectId = "proj_50ch",
                episodeIds = episodes,
                runAttemptCount = 9,
                checkpointStore = store,
                workName = workName,
                producer = { _, _, _, _, _ ->
                    Result.failure(BatchGenerationWorker.SafeTimeoutYieldException())
                }
            )
            assertTrue(yieldAgain is ListenableWorker.Result.Retry)
            assertEquals(0, store.load(workName)?.transientFailureCount)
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

    @Test
    fun manifestStore_replacePolicyDeletesStaleManifestsAndPruneOrphanedManifestsCleansOldFiles() {
        val tempDir: File = Files.createTempDirectory("wave13_manifest_cleanup_test").toFile()
        try {
            val manifestStore = WorkerPayloadManifestStore(tempDir)
            val idsA1 = (1..120).map { "ep_a1_$it" }
            val idsA2 = (1..120).map { "ep_a2_$it" }
            val idsA3 = (1..120).map { "ep_a3_$it" }
            val idsB = (1..120).map { "ep_b_$it" }

            val specA1 = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                projectId = "proj_A",
                episodeIds = idsA1
            )
            val specA2 = specA1.copy(episodeIds = idsA2)
            val specA3 = specA1.copy(episodeIds = idsA3)
            val specB = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                projectId = "proj_B",
                episodeIds = idsB
            )

            // Two KEEP calls for proj_A create two distinct manifests; proj_B creates its own
            val (_, pathA1) = BatchGenerationScheduler.buildInputDataAndManifestRef(
                spec = specA1,
                manifestStore = manifestStore,
                existingWorkPolicy = ExistingWorkPolicy.KEEP
            )
            val (_, pathA2) = BatchGenerationScheduler.buildInputDataAndManifestRef(
                spec = specA2,
                manifestStore = manifestStore,
                existingWorkPolicy = ExistingWorkPolicy.KEEP
            )
            val (_, pathB) = BatchGenerationScheduler.buildInputDataAndManifestRef(
                spec = specB,
                manifestStore = manifestStore,
                existingWorkPolicy = ExistingWorkPolicy.KEEP
            )
            assertNotNull(pathA1)
            assertNotNull(pathA2)
            assertNotNull(pathB)
            assertTrue(File(pathA1!!).isFile)
            assertTrue(File(pathA2!!).isFile)
            assertTrue(File(pathB!!).isFile)

            // REPLACE for proj_A deletes both stale proj_A manifests before writing the new one, leaving proj_B intact
            val (dataA3, pathA3) = BatchGenerationScheduler.buildInputDataAndManifestRef(
                spec = specA3,
                manifestStore = manifestStore,
                existingWorkPolicy = ExistingWorkPolicy.REPLACE
            )
            assertNotNull(pathA3)
            assertFalse("Stale manifest A1 must be deleted on REPLACE", File(pathA1).exists())
            assertFalse("Stale manifest A2 must be deleted on REPLACE", File(pathA2).exists())
            assertTrue("New manifest A3 must exist", File(pathA3!!).isFile)
            assertEquals(idsA3, BatchGenerationWorker.resolveEpisodeIds(dataA3, tempDir))
            assertTrue("Unrelated workName B manifest must remain untouched", File(pathB).isFile)

            // REPLACE with a small (non-offloaded) episode list for proj_A also cleans up A3
            val specASmall = specA1.copy(episodeIds = listOf("ep_small_1", "ep_small_2"))
            val (_, pathASmall) = BatchGenerationScheduler.buildInputDataAndManifestRef(
                spec = specASmall,
                manifestStore = manifestStore,
                existingWorkPolicy = ExistingWorkPolicy.REPLACE
            )
            assertNull(pathASmall)
            assertFalse("Stale manifest A3 must be deleted when REPLACE switches to inline data", File(pathA3).exists())
            assertTrue("Unrelated workName B manifest must still remain untouched", File(pathB).isFile)

            // pruneOrphanedManifests deletes manifests older than maxAgeMs while keeping fresh ones
            val staleFile = File(pathB)
            val nowMs = System.currentTimeMillis()
            val tenDaysAgoMs = nowMs - 10L * 24L * 60L * 60L * 1000L
            assertTrue(staleFile.setLastModified(tenDaysAgoMs))

            val freshFile = manifestStore.writeEpisodeIds("fresh_work", idsA1)
            assertTrue(freshFile.isFile)

            val pruned = manifestStore.pruneOrphanedManifests(
                maxAgeMs = 7L * 24L * 60L * 60L * 1000L,
                nowMs = nowMs
            )
            assertEquals(1, pruned)
            assertFalse("Aged orphan manifest should be pruned", staleFile.exists())
            assertTrue("Fresh manifest must not be pruned", freshFile.isFile)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
