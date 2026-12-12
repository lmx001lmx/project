package com.huangguo.drama.work

import androidx.work.ListenableWorker
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.EpisodeBatchItemResult
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import com.huangguo.drama.ui.queue.BatchCheckpointUiItem
import com.huangguo.drama.ui.queue.QueueTaskItem
import com.huangguo.drama.ui.queue.extractActiveRunningWorkNames
import com.huangguo.drama.ui.queue.isResumableCheckpoint
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files

class Wave9QueueCheckpointAndRetryTest {
    @Test
    fun batchReportsWithTerminalErrorsDoNotRetryPaidWork() = runTest {
        for ((message, category) in listOf(
            "HTTP 401" to BatchGenerationWorker.ERROR_CATEGORY_AUTH,
            "HTTP 402" to BatchGenerationWorker.ERROR_CATEGORY_QUOTA,
            "预算已超限" to BatchGenerationWorker.ERROR_CATEGORY_BUDGET
        )) {
            val result = BatchGenerationWorker.executeAutoProduceProjectWork("project", runAttemptCount = 0) { _, _, _, _, _ ->
                Result.success(MultiEpisodeProductionReport(1, 0, 1, 0, 1,
                    listOf(EpisodeBatchItemResult("ep", false, errorMessage = message))))
            }
            assertTrue(result is ListenableWorker.Result.Failure)
            assertEquals(category, (result as ListenableWorker.Result.Failure).outputData
                .getString(BatchGenerationWorker.KEY_ERROR_CATEGORY))
        }
    }


    @Test
    fun classifyWorkerError_marksAuthQuotaBudgetAndInvalidInputAsNonRetryable() {
        val (cat401, retry401) = BatchGenerationWorker.classifyWorkerError(
            RuntimeException("HTTP 401 Unauthorized: invalid api key")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_AUTH, cat401)
        assertFalse(retry401)

        val (cat402, retry402) = BatchGenerationWorker.classifyWorkerError(
            RuntimeException("HTTP 402 Payment Required: insufficient balance")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_QUOTA, cat402)
        assertFalse(retry402)

        val (cat403, retry403) = BatchGenerationWorker.classifyWorkerError(
            RuntimeException("Request failed with status 403 Forbidden")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_AUTH, cat403)
        assertFalse(retry403)

        val (catBudget, retryBudget) = BatchGenerationWorker.classifyWorkerError(
            BudgetExceededException("预算已超限")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_BUDGET, catBudget)
        assertFalse(retryBudget)

        val (catInvalid, retryInvalid) = BatchGenerationWorker.classifyWorkerError(
            IllegalArgumentException("episodeIds 不能为空")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_INVALID_INPUT, catInvalid)
        assertFalse(retryInvalid)
    }

    @Test
    fun classifyWorkerError_marksRateLimitServerTimeoutAndNetworkAsRetryable() {
        val (cat429, retry429) = BatchGenerationWorker.classifyWorkerError(
            RuntimeException("HTTP 429 Too Many Requests")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_RATE_LIMIT, cat429)
        assertTrue(retry429)

        val (cat503, retry503) = BatchGenerationWorker.classifyWorkerError(
            RuntimeException("HTTP 503 Service Unavailable")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_SERVER, cat503)
        assertTrue(retry503)

        val (catTimeout, retryTimeout) = BatchGenerationWorker.classifyWorkerError(
            SocketTimeoutException("Read timed out")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_TIMEOUT, catTimeout)
        assertTrue(retryTimeout)

        val (catNet, retryNet) = BatchGenerationWorker.classifyWorkerError(
            UnknownHostException("api.example.com")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_NETWORK, catNet)
        assertTrue(retryNet)

        val (catIo, retryIo) = BatchGenerationWorker.classifyWorkerError(
            IOException("Connection reset by peer")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_NETWORK, catIo)
        assertTrue(retryIo)
    }

    @Test
    fun backgroundJobSpec_targetShotCountRoundTripsThroughTagsAndDefaultsToEight() {
        val defaultSpec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
            projectId = "proj_default"
        )
        assertEquals(8, defaultSpec.targetShotCount)

        val customSpec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
            projectId = "proj_custom",
            episodeIds = listOf("ep1", "ep2", "ep3"),
            targetShotCount = 14
        )
        val tags = customSpec.toTags()
        assertTrue(tags.contains("${BackgroundJobSpec.TAG_PREFIX_TARGET_SHOT_COUNT}14"))

        val restored = BackgroundJobSpec.fromTags(tags)
        assertNotNull(restored)
        assertEquals(BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS, restored!!.mode)
        assertEquals("proj_custom", restored.projectId)
        assertEquals(listOf("ep1", "ep2", "ep3"), restored.episodeIds)
        assertEquals(14, restored.targetShotCount)

        // Legacy tags without targetShotCount fall back to 8
        val legacyTags = tags.filterNot { it.startsWith(BackgroundJobSpec.TAG_PREFIX_TARGET_SHOT_COUNT) }
        val restoredLegacy = BackgroundJobSpec.fromTags(legacyTags)
        assertNotNull(restoredLegacy)
        assertEquals(8, restoredLegacy!!.targetShotCount)

        // WorkerCheckpoint preserves targetShotCount when converted back to BackgroundJobSpec
        val cp = WorkerCheckpoint(
            workName = customSpec.workName,
            mode = customSpec.mode,
            projectId = customSpec.projectId,
            episodeIds = customSpec.episodeIds,
            targetShotCount = 12
        )
        assertEquals(12, cp.toJobSpec().targetShotCount)
    }

    @Test
    fun executeBatchAdaptChaptersWork_savesIncrementalCheckpointsAndResumesCleanly() = runTest {
        val tempDir: File = Files.createTempDirectory("wave9_cp_test").toFile()
        try {
            val store = WorkerCheckpointStore(tempDir)
            val workName = "batch_adapt_proj_inc"
            val episodes = listOf("ep1", "ep2", "ep3")
            val executedFirstRun = mutableListOf<String>()
            var simulatedNowMs = 1_000L

            // After ep1 completes, advance clock past safeTimeoutMs so ep2 triggers timeout checkpoint
            val firstResult = BatchGenerationWorker.executeBatchAdaptChaptersWork(
                projectId = "proj_inc",
                episodeIds = episodes,
                runAttemptCount = 0,
                startedAtMs = 1_000L,
                nowProvider = { simulatedNowMs },
                safeTimeoutMs = 5_000L,
                checkpointStore = store,
                workName = workName,
                targetShotCount = 10,
                adapter = { _, epIds, _ ->
                    val ep = epIds.single()
                    executedFirstRun += ep
                    if (ep == "ep1") {
                        simulatedNowMs = 10_000L
                    }
                    Result.success(1)
                }
            )
            assertTrue(firstResult is ListenableWorker.Result.Retry)
            val savedCp = store.load(workName)
            assertNotNull(savedCp)
            assertEquals(listOf("ep1"), savedCp!!.completedEpisodeIds)
            assertEquals(listOf("ep2", "ep3"), savedCp.remainingEpisodeIds())
            assertEquals(BatchGenerationWorker.STAGE_TIMEOUT_CHECKPOINT, savedCp.lastStage)
            assertEquals(10, savedCp.targetShotCount)
            assertEquals(listOf("ep1"), executedFirstRun)

            // Resume run should skip ep1 and only process ep2 and ep3
            val executedSecondRun = mutableListOf<String>()
            val secondResult = BatchGenerationWorker.executeBatchAdaptChaptersWork(
                projectId = "proj_inc",
                episodeIds = episodes,
                runAttemptCount = 1,
                startedAtMs = 20_000L,
                nowProvider = { 21_000L },
                safeTimeoutMs = 60_000L,
                checkpointStore = store,
                workName = workName,
                targetShotCount = 10,
                adapter = { _, epIds, _ ->
                    executedSecondRun += epIds.single()
                    Result.success(1)
                }
            )
            assertTrue(secondResult is ListenableWorker.Result.Success)
            assertEquals(listOf("ep2", "ep3"), executedSecondRun)
            assertEquals(
                3,
                (secondResult as ListenableWorker.Result.Success).outputData
                    .getInt(BatchGenerationWorker.KEY_OK_COUNT, -1)
            )
            assertEquals(listOf("ep1", "ep2", "ep3"), store.load(workName)?.completedEpisodeIds)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun executeBatchAdaptChaptersWork_failsImmediatelyOnNonRetryableErrorWithCategory() = runTest {
        val nonRetryableResult = BatchGenerationWorker.executeBatchAdaptChaptersWork(
            projectId = "proj_auth_fail",
            episodeIds = listOf("ep1"),
            runAttemptCount = 0,
            adapter = { _, _, _ -> Result.failure(RuntimeException("HTTP 401 Unauthorized")) }
        )
        assertTrue(nonRetryableResult is ListenableWorker.Result.Failure)
        val out = (nonRetryableResult as ListenableWorker.Result.Failure).outputData
        assertEquals(
            BatchGenerationWorker.ERROR_CATEGORY_AUTH,
            out.getString(BatchGenerationWorker.KEY_ERROR_CATEGORY)
        )
        assertEquals(
            "HTTP 401 Unauthorized",
            out.getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        )

        val retryableResult = BatchGenerationWorker.executeBatchAdaptChaptersWork(
            projectId = "proj_net_fail",
            episodeIds = listOf("ep1"),
            runAttemptCount = 0,
            adapter = { _, _, _ -> Result.failure(SocketTimeoutException("timeout")) }
        )
        assertTrue(retryableResult is ListenableWorker.Result.Retry)
    }

    @Test
    fun queueTaskItem_workNameDeduplicationAndCheckpointFiltering() {
        val runningWithWorkName = QueueTaskItem(
            id = "uuid-0001",
            title = "全书后台多章连制",
            stateLabel = "运行中",
            progressPercent = 40,
            isRunning = true,
            workName = "auto_produce_project_p1"
        )
        val duplicateWorkNameRunning = QueueTaskItem(
            id = "uuid-0002",
            title = "全书后台多章连制 (副本)",
            stateLabel = "运行中",
            progressPercent = 40,
            isRunning = true,
            workName = "auto_produce_project_p1"
        )
        val runningBlankWorkName = QueueTaskItem(
            id = "batch_adapt_p2",
            title = "后台批量改编",
            stateLabel = "运行中",
            progressPercent = 25,
            isRunning = true
        )
        val failedTask = QueueTaskItem(
            id = "uuid-0003",
            title = "失败任务",
            stateLabel = "失败",
            progressPercent = 10,
            isRunning = false,
            workName = "auto_produce_project_p3",
            errorCategory = BatchGenerationWorker.ERROR_CATEGORY_AUTH,
            errorMessage = "HTTP 401 Unauthorized"
        )

        assertEquals("", runningBlankWorkName.workName)
        assertEquals("", runningBlankWorkName.errorMessage)
        assertEquals("", runningBlankWorkName.errorCategory)

        val activeNames = extractActiveRunningWorkNames(
            listOf(runningWithWorkName, duplicateWorkNameRunning, runningBlankWorkName, failedTask)
        )
        assertEquals(setOf("auto_produce_project_p1", "batch_adapt_p2"), activeNames)

        val cpRunningByWorkName = BatchCheckpointUiItem(
            workName = "auto_produce_project_p1",
            mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
            completedCount = 1,
            totalCount = 4,
            progressPercent = 25,
            paused = true
        )
        val cpRunningByFallbackId = BatchCheckpointUiItem(
            workName = "batch_adapt_p2",
            mode = BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
            completedCount = 1,
            totalCount = 4,
            progressPercent = 25,
            paused = true
        )
        val cpIdle = BatchCheckpointUiItem(
            workName = "auto_produce_project_p3",
            mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
            completedCount = 1,
            totalCount = 4,
            progressPercent = 25,
            paused = true
        )

        assertFalse(isResumableCheckpoint(cpRunningByWorkName, activeNames))
        assertFalse(isResumableCheckpoint(cpRunningByFallbackId, activeNames))
        assertTrue(isResumableCheckpoint(cpIdle, activeNames))
    }
}
