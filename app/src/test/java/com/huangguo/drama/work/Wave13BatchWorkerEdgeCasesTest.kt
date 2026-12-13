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
    fun onlyTheEnqueuedCheckpointCanBeResumedAndALaterPauseWins() {
        val root = Files.createTempDirectory("resume_version").toFile()
        try {
            val store = WorkerCheckpointStore(root)
            val name = "auto_produce_project_p"
            store.save(WorkerCheckpoint(name, BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                projectId = "p", episodeIds = listOf("a", "b"), completedEpisodeIds = listOf("a"),
                paused = true, maxBudgetCny = 4.0, accumulatedCostCny = 4.0, lastStage = "预算熔断"))
            val original = checkNotNull(store.load(name))
            assertNull(store.confirmResume(name, original.updatedAtMs - 1, 8.0))
            assertEquals(original, store.load(name))
            val resumed = checkNotNull(store.confirmResume(name, original.updatedAtMs, 8.0))
            assertFalse(resumed.paused)
            assertEquals(8.0, resumed.maxBudgetCny, 0.0)
            assertEquals(listOf("b"), resumed.remainingEpisodeIds())
            val paused = checkNotNull(store.markPaused(name))
            assertNull(store.confirmResume(name, original.updatedAtMs, 8.0))
            assertEquals(paused, store.load(name))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun onlyTheOwningRequestCanContinueOrCleanUpACheckpoint() {
        val root = Files.createTempDirectory("request_owner").toFile()
        try {
            val scheduler = WorkerCheckpointStore(root)
            val first = WorkerCheckpointStore(root, workerId = "first")
            val next = WorkerCheckpointStore(root, workerId = "next")
            val name = "auto_produce_project_p"
            val start = checkNotNull(first.update(name) {
                WorkerCheckpoint(name, BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT, projectId = "p", paused = true)
            })
            val resumed = checkNotNull(next.confirmResume(name, start.updatedAtMs, 7.0))
            assertEquals(resumed, scheduler.confirmResume(name, start.updatedAtMs, 7.0, "next"))
            val progress = next.update(name) { it!!.copy(progressPercent = 25) }
            assertEquals(progress, next.confirmResume(name, start.updatedAtMs, 7.0))
            assertNull(first.confirmResume(name, start.updatedAtMs, 7.0))
            assertNull(next.confirmResume(name, start.updatedAtMs, 9.0))
            assertTrue(runCatching { first.update(name) { it!!.copy(progressPercent = 90) } }.isFailure)
            assertFalse(first.deleteIfNotPaused(name))
            assertEquals(progress, scheduler.load(name))
            val paused = scheduler.markPaused(name)
            assertNull(next.confirmResume(name, start.updatedAtMs, 7.0))
            assertFalse(next.deleteIfNotPaused(name))
            assertEquals(paused, scheduler.load(name))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun atBudgetCapResumeAndAssemblyCompleteBeforeTheNextPaidChapterPauses() = runTest {
        val root = Files.createTempDirectory("batch_resume_free").toFile()
        try {
            val store = WorkerCheckpointStore(root)
            val name = "auto_produce_project_free"
            val ids = listOf("done", "poll", "assemble", "paid")
            store.save(WorkerCheckpoint(name, BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                projectId = "p", episodeIds = ids, completedEpisodeIds = listOf("done"), accumulatedCostCny = 4.0))
            val executed = mutableListOf<String>()
            val result = BatchGenerationWorker.runAutoProduceProjectWithCheckpoint(
                projectId = "p", episodeIds = ids, maxBudgetCny = 4.0, checkpointStore = store, workName = name,
                readBatchCostCny = { 4.0 },
                estimateEpisodeCostCny = { id, _ -> if (id == "paid") 0.01 else 0.0 },
                produceEpisode = { id, _, _, _ ->
                    executed += id
                    Result.success(AutoProductionSummary(totalShots = 1, audioGenerated = 0, keyframesReady = 0,
                        videosSucceeded = 1, videosFailed = 0, exportedVideoPath = "/tmp/$id.mp4"))
                }
            ) as ListenableWorker.Result.Success
            assertEquals(BatchGenerationWorker.STAGE_PAUSED, result.outputData.getString(BatchGenerationWorker.KEY_STAGE))
            assertEquals(listOf("poll", "assemble"), executed)
            val saved = checkNotNull(store.load(name))
            assertEquals(ids.take(3), saved.completedEpisodeIds)
            assertEquals(4.0, saved.accumulatedCostCny, 0.0)
            assertTrue(saved.paused)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun migratedCheckpointKeepsItsOriginalBalanceAcrossRepeatedInterruptions() = runTest {
        val root = Files.createTempDirectory("batch_cost_migration").toFile()
        try {
            val store = WorkerCheckpointStore(root)
            val name = "auto_produce_project_legacy"
            val ids = listOf("done", "partial")
            store.save(WorkerCheckpoint(name, BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                projectId = "legacy", episodeIds = ids, completedEpisodeIds = listOf("done"), accumulatedCostCny = 4.0))
            var ledger = 0.0
            val calls = mutableListOf<String>()
            suspend fun attempt() = BatchGenerationWorker.runAutoProduceProjectWithCheckpoint(
                projectId = "legacy", episodeIds = ids, maxBudgetCny = 6.0, checkpointStore = store, workName = name,
                readBatchCostCny = { assertEquals("batch:$name", it); ledger },
                produceEpisode = { id, _, _, _ ->
                    calls += id
                    ledger += 1.0
                    throw kotlinx.coroutines.CancellationException("interrupted after settlement")
                }
            )
            repeat(2) {
                assertTrue(runCatching { attempt() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
                assertEquals(4.0, store.load(name)!!.carriedCostCny!!, 0.0)
            }
            val result = attempt() as ListenableWorker.Result.Success
            assertEquals(BatchGenerationWorker.STAGE_PAUSED, result.outputData.getString(BatchGenerationWorker.KEY_STAGE))
            assertEquals(listOf("partial", "partial"), calls)
            assertEquals(6.0, store.load(name)!!.accumulatedCostCny, 0.0)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun missingCorruptOrUnrelatedManifestCannotRestoreAsWholeProject() {
        val root = Files.createTempDirectory("batch_scope").toFile()
        try {
            val spec = BackgroundJobSpec(BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT, projectId = "p",
                batchId = "a".repeat(32), episodeIds = listOf("first", "last"))
            val other = spec.copy(batchId = "b".repeat(32))
            val file = WorkerPayloadManifestStore(root).writeEpisodeIds(other.workName, listOf("other"))
            val tags = spec.toTags(file.absolutePath)
            assertNull(BackgroundJobSpec.fromTags(tags))
            file.writeText("{")
            assertNull(BackgroundJobSpec.fromTags(tags))
            assertTrue(file.delete())
            assertNull(BackgroundJobSpec.fromTags(tags))
            assertNull(BackgroundJobSpec.fromTags(tags.filterNot { it.startsWith(BackgroundJobSpec.TAG_PREFIX_EPISODES_MANIFEST) }))
            assertNull(BackgroundJobSpec.fromTags(spec.toTags() + "${BackgroundJobSpec.TAG_PREFIX_BUDGET}NaN"))
            val store = WorkerCheckpointStore(root)
            val wrongBatch = store.save(WorkerCheckpoint(spec.workName, spec.mode, projectId = "p"))
            wrongBatch.writeText(wrongBatch.readText().replace(spec.workName, other.workName))
            assertNull(store.load(spec.workName))
            assertTrue(runCatching { store.update(spec.workName) { WorkerCheckpoint(spec.workName, spec.mode) } }.isFailure)
            assertTrue(wrongBatch.readText().contains(other.workName))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun failedBatchRestartsOnlyItsOriginalSelectionAndRejectsRewrittenManifest() = runTest {
        val root = Files.createTempDirectory("batch_restart").toFile()
        try {
            val available = (1..120).map { "ep_$it" }
            val selected = available.take(101)
            val spec = BackgroundJobSpec(BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT, projectId = "p",
                batchId = "a".repeat(32), episodeIds = selected)
            val manifestStore = WorkerPayloadManifestStore(File(root, "manifests"))
            val (data, manifest) = BatchGenerationScheduler.buildInputDataAndManifestRef(spec, manifestStore = manifestStore)
            val file = File(checkNotNull(manifest))
            val tags = spec.toTags(manifest)
            val checkpoints = File(root, "checkpoints")
            val failedId = selected[1]
            val calls = mutableListOf<String>()
            suspend fun execute(fail: Boolean): ListenableWorker.Result {
                val restored = checkNotNull(BackgroundJobSpec.fromTags(tags))
                val store = WorkerCheckpointStore(checkpoints)
                val ids = BatchGenerationWorker.resolveEpisodeIds(data)
                assertEquals(restored.episodeIds, ids)
                val scope = BatchGenerationWorker.resolveProjectScope("p", spec.mode, ids, store.load(spec.workName)) { available }
                return BatchGenerationWorker.runAutoProduceProjectWithCheckpoint(
                    projectId = "p", episodeIds = checkNotNull(scope), runAttemptCount = 0, checkpointStore = store,
                    workName = spec.workName, manifestPath = manifest, produceEpisode = { id, _, _, _ ->
                        calls += id
                        val partial = fail && id == failedId
                        Result.success(AutoProductionSummary(2, 0, 2, if (partial) 1 else 2,
                            if (partial) 1 else 0, "/tmp/$id.mp4"))
                    })
            }
            assertTrue(execute(true) is ListenableWorker.Result.Failure)
            assertEquals(selected, calls)
            val original = file.readText()
            file.writeText(original.replace("\"ep_1\"", "\"ep_120\""))
            assertNull(BackgroundJobSpec.fromTags(tags))
            assertFalse(BackgroundJobSpec.matchesScope(tags, BatchGenerationWorker.resolveEpisodeIds(data)))
            file.writeText(original)
            calls.clear()
            assertTrue(execute(false) is ListenableWorker.Result.Success)
            assertEquals(listOf(failedId), calls)
            assertFalse(file.exists())
            assertNull(BackgroundJobSpec.fromTags(tags))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun projectScopeNeverWidensWhenAnEpisodeIsMissingOrTheProjectReadFails() = runTest {
        for (mode in listOf(BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
            BatchGenerationWorker.MODE_MERGE_LONG_FILM, BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS)) {
            val saved = WorkerCheckpoint("work", mode, projectId = "p", episodeIds = listOf("A", "B"))
            val available = listOf("A", "B", "C")
            assertEquals(saved.episodeIds, BatchGenerationWorker.resolveProjectScope("p", mode, emptyList(), saved) { available })
            assertNull(BatchGenerationWorker.resolveProjectScope("p", mode, listOf("A", "C"), saved) { available })
            assertNull(BatchGenerationWorker.resolveProjectScope("p", mode, emptyList(), saved) { listOf("B", "C") })
            assertNull(BatchGenerationWorker.resolveProjectScope("p", mode, emptyList(), null) { emptyList() })
            val failure = runCatching {
                BatchGenerationWorker.resolveProjectScope("p", mode, listOf("B"), saved) { error("读取失败") }
            }
            assertEquals("读取失败", failure.exceptionOrNull()?.message)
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
    fun safeTimeoutYield_preservesTransientFailureCountAndStillExhaustsRetryBudget() = runTest {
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

            // 安全超时只是让出执行权，不是有效进展：失败计数必须保留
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
            assertEquals(1, store.load(workName)?.transientFailureCount)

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
            assertEquals(2, store.load(workName)?.transientFailureCount)

            val fail2 = BatchGenerationWorker.executeAutoProduceProjectWork(
                projectId = "proj_50ch",
                episodeIds = episodes,
                runAttemptCount = 7,
                checkpointStore = store,
                workName = workName,
                producer = { _, _, _, _, _ ->
                    Result.failure(SocketTimeoutException("transient read timeout #2"))
                }
            )
            assertTrue(
                "累计失败达到上限后必须停止重试（previous=2 不小于 MAX_RETRY_ATTEMPTS=2）",
                fail2 is ListenableWorker.Result.Failure
            )
            assertEquals(3, store.load(workName)?.transientFailureCount)

            // 再次让出仍不得清零失败计数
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
            assertEquals(3, store.load(workName)?.transientFailureCount)
        } finally {
            tempDir.deleteRecursively()
        }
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
    fun episodeWithRealProgress_resetsTransientFailureCount() = runTest {
        val tempDir: File = Files.createTempDirectory("wave13_progress_reset_test").toFile()
        try {
            val store = WorkerCheckpointStore(tempDir)
            val workName = "auto_produce_project_progress"
            val episodeIds = listOf("ep_1", "ep_2")

            store.save(
                WorkerCheckpoint(
                    workName = workName,
                    mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                    projectId = "proj_progress",
                    episodeIds = episodeIds,
                    transientFailureCount = 2
                )
            )

            val result = BatchGenerationWorker.runAutoProduceProjectWithCheckpoint(
                projectId = "proj_progress",
                episodeIds = episodeIds,
                runAttemptCount = 5,
                checkpointStore = store,
                workName = workName,
                produceEpisode = { epId, _, _, _ ->
                    Result.success(
                        AutoProductionSummary(
                            totalShots = 2,
                            audioGenerated = 2,
                            keyframesReady = 2,
                            videosSucceeded = 2,
                            videosFailed = 0,
                            exportedVideoPath = "/tmp/$epId.mp4"
                        )
                    )
                }
            )

            assertTrue(result is ListenableWorker.Result.Success)
            // 有真实进展（导出成片）时失败计数才允许清零；成功收尾时断点会被删除
            val saved = store.load(workName)
            assertTrue("成功收尾后断点应被删除或计数为 0", saved == null || saved.transientFailureCount == 0)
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
