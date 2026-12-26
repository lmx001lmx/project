package com.huangguo.drama.work

import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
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
    fun sequentialResumeUsesChapterOrderWithoutChangingSavedSelection() = runTest {
        val dir = Files.createTempDirectory("serial-chapters").toFile()
        try {
            val store = WorkerCheckpointStore(dir)
            val ids = listOf("late", "early")
            store.update("serial") {
                WorkerCheckpoint("serial", BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
                    projectId = "p", episodeIds = ids)
            }
            val calls = mutableListOf<String>()
            val result = BatchGenerationWorker.executeBatchAdaptChaptersWork(
                projectId = "p", episodeIds = ids.reversed(), runAttemptCount = 0,
                checkpointStore = store, workName = "serial", maxConcurrency = 1
            ) { _, batch, _ ->
                calls += batch.single()
                assertEquals(ids, store.load("serial")?.episodeIds)
                Result.success(1)
            }
            assertTrue(result is ListenableWorker.Result.Success)
            assertEquals(ids.reversed(), calls)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun terminalFailureOverridesEarlierTransientErrorInConcurrentBatch() = runTest {
        val dir = Files.createTempDirectory("mixed-chapters").toFile()
        try {
            for (invalidated in listOf(false, true)) {
                val started = CompletableDeferred<Unit>()
                val result = BatchGenerationWorker.executeBatchAdaptChaptersWork(
                    projectId = "mixed", episodeIds = listOf("slow", "invalid"), runAttemptCount = 0,
                    checkpointStore = WorkerCheckpointStore(dir), workName = "mixed-$invalidated",
                    maxConcurrency = 2, validateCompletion = { !invalidated }
                ) { _, ids, _ ->
                    if (ids.single() == "slow") {
                        started.await()
                        Result.failure(SocketTimeoutException("timeout"))
                    } else {
                        started.complete(Unit)
                        delay(10)
                        if (invalidated) Result.success(1) else Result.failure(IllegalArgumentException("deleted"))
                    }
                }
                assertTrue(result is ListenableWorker.Result.Failure)
                assertEquals(BatchGenerationWorker.ERROR_CATEGORY_INVALID_INPUT,
                    (result as ListenableWorker.Result.Failure).outputData.getString(BatchGenerationWorker.KEY_ERROR_CATEGORY))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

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

}
