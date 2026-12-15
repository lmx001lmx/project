package com.huangguo.drama.work

import androidx.work.Data
import androidx.work.workDataOf
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.comic.comicRouteDigest
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.comic.ComicBatchChapterInput
import com.huangguo.drama.comic.ComicBatchCoordinator
import com.huangguo.drama.comic.ComicBatchJobMetadata
import com.huangguo.drama.data.EpisodeAssemblyOptions
import com.huangguo.drama.data.EpisodeFinishingOptions
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkConfig
import com.huangguo.drama.media.WatermarkCorner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class Wave12BatchWorkerReliabilityTest {

    @Test
    fun comicTimeoutBeforeAdmissionRetainsAgentLimitsAcrossRestart() {
        val dir = Files.createTempDirectory("comic_timeout_auth").toFile()
        try {
            val queued = BackgroundJobSpec(BatchGenerationWorker.MODE_BATCH_COMIC, projectId = "book",
                batchId = "a".repeat(32), comicManifestPath = File(dir, "book.json").path,
                comicRouteDigest = "b".repeat(64), comicAuthOpCapCny = 2.0, comicAuthProjectCapCny = 10.0)
            val worker = WorkerCheckpointStore(dir, workerId = "request")
            checkNotNull(worker.pauseComicOnTimeout(queued.workName, queued, -1L))
            val resumed = checkNotNull(WorkerCheckpointStore(dir).load(queued.workName)).toJobSpec()
            assertEquals(queued.comicAuthOpCapCny, resumed.comicAuthOpCapCny)
            assertEquals(queued.comicAuthProjectCapCny, resumed.comicAuthProjectCapCny)
            assertEquals(queued.comicRouteDigest, resumed.comicRouteDigest)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectedComicRefillDoesNotPersistACapOrConsumeThePause() {
        val dir = Files.createTempDirectory("comic_refill").toFile()
        try {
            val initial = ComicBatchJobMetadata(projectId = "book", maxBudgetCny = 2.0,
                chapters = listOf(ComicBatchChapterInput(1, "雨", "长街夜雨。")))
            val file = ComicBatchCoordinator.prepareManifestAt(File(dir, "book.json"), initial)
            ComicBatchCoordinator.prepareManifestAt(file, initial.copy(maxBudgetCny = 2.5))
            val saved = checkNotNull(ComicBatchCoordinator.readJobPayload(file))
            assertEquals(2.0, saved.maxBudgetCny, 0.0)
            val store = WorkerCheckpointStore(File(dir, "queue"))
            store.save(WorkerCheckpoint("batch_comic_book", BatchGenerationWorker.MODE_BATCH_COMIC, projectId = "book",
                maxBudgetCny = 2.0, accumulatedCostCny = 1.5, comicManifestPath = file.path, paused = true,
                pauseReason = WorkerCheckpoint.PAUSE_REASON_BATCH_BUDGET))
            val paused = checkNotNull(store.comicCheckpoint(file, saved))
            val before = file.readText()
            fun admit(cap: Double) = ComicBatchCoordinator.admitBudget(file, saved, cap, 1.0, 1.5) {
                paused.requireComicResumeBudget(cap, it)
            }
            for (cap in listOf(0.0, 2.0, 2.5, Double.NaN, Double.POSITIVE_INFINITY)) {
                assertTrue(runCatching { admit(cap) }.isFailure)
                assertEquals(before, file.readText())
                assertEquals(paused, store.load(paused.workName))
            }
            val worker = WorkerCheckpointStore(File(dir, "queue"), workerId = "request")
            val digest = "a".repeat(64)
            val queued = paused.toJobSpec().copy(maxBudgetCny = 3.0, comicRouteDigest = digest)
            assertEquals(paused, worker.pauseComicOnTimeout(paused.workName, queued, paused.updatedAtMs))
            assertEquals(paused, store.load(paused.workName))
            fun resume(version: Long, route: String) = worker.admitComicWork(file, saved, paused.workName,
                version, 3.0, 0.0, digest, route)
            assertNull(store.confirmResume(paused.workName, paused.updatedAtMs, 3.0, "request"))
            assertTrue(runCatching { resume(paused.updatedAtMs, "b".repeat(64)) }.isFailure)
            assertTrue(runCatching { resume(paused.updatedAtMs - 1, digest) }.isFailure)
            fun approve(amount: Double?, project: Double? = null, route: String = digest) =
                worker.admitComicWork(file, saved, paused.workName, paused.updatedAtMs,
                    3.0, 0.0, route, digest, authOpCap = amount, authProjCap = project, approvedByUser = true)
            for (amount in listOf(null, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
                assertTrue(runCatching { approve(amount) }.exceptionOrNull() is IllegalArgumentException)
            }
            assertTrue(runCatching { approve(1.0, project = 10.0) }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { approve(1.0, route = "") }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(before, file.readText())
            assertEquals(paused, store.load(paused.workName))
            val (accepted, carry) = resume(paused.updatedAtMs, digest)
            assertEquals(1.5, carry, 0.0)
            assertEquals(accepted, ComicBatchCoordinator.readJobPayload(file))
            assertTrue(runCatching { admit(4.0) }.isFailure)
            val resumed = checkNotNull(store.load(paused.workName))
            assertEquals("a".repeat(64), resumed.toJobSpec().comicRouteDigest)
            assertFalse(resumed.paused)
            val recovered = checkNotNull(BackgroundJobSpec.fromTags(resumed.toJobSpec().toTags()))
            assertEquals(paused.workName, recovered.workName)
            assertEquals(saved.batchId, recovered.ledgerId)
            val replacement = WorkerCheckpointStore(File(dir, "queue"), workerId = "replacement")
            assertNull(replacement.pauseComicOnTimeout(resumed.workName, queued, paused.updatedAtMs))
            assertTrue(runCatching { worker.admitComicWork(file, accepted.copy(batchId = "0".repeat(32)),
                resumed.workName, resumed.updatedAtMs, 4.0, 0.0, digest, digest) }.isFailure)
            assertEquals(resumed, store.load(resumed.workName))
            val laterPause = checkNotNull(store.markPaused(resumed.workName))
            assertTrue(runCatching { worker.admitComicWork(file, accepted, resumed.workName,
                paused.updatedAtMs, 3.0, 0.0, digest, digest) }.isFailure)
            assertEquals(laterPause, store.load(resumed.workName))
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun retryAfterManifestWriteKeepsTheFrozenBalanceAndTheNewLedgerCharges() {
        val dir = Files.createTempDirectory("comic_restart").toFile()
        try {
            val initial = ComicBatchJobMetadata(projectId = "book", maxBudgetCny = 2.0,
                chapters = listOf(ComicBatchChapterInput(1, "雨", "长街夜雨。")))
            val file = ComicBatchCoordinator.prepareManifestAt(File(dir, "book.json"), initial)
            val saved = checkNotNull(ComicBatchCoordinator.readJobPayload(file))
            val worker = WorkerCheckpointStore(File(dir, "queue"), workerId = "new")
            val name = "batch_comic_book_run_${saved.batchId}"
            worker.save(WorkerCheckpoint(name, BatchGenerationWorker.MODE_BATCH_COMIC, projectId = "book",
                batchId = saved.batchId, comicManifestPath = file.path, maxBudgetCny = 2.0, accumulatedCostCny = 1.5,
                requestId = "old", paused = true, pauseReason = WorkerCheckpoint.PAUSE_REASON_BATCH_BUDGET))
            val paused = checkNotNull(worker.load(name))
            val (admitted, _) = ComicBatchCoordinator.admitBudget(file, saved, 4.0, 0.0, 1.5) {
                paused.requireComicResumeBudget(4.0, it)
            }
            // Process death before the queue checkpoint was written. New ledger charges must not reduce carry.
            val digest = "c".repeat(64)
            fun restart() = worker.admitComicWork(file, admitted, name, paused.updatedAtMs, 4.0, 0.75, digest, digest)
            repeat(2) {
                assertEquals(1.5, restart().second, 0.0)
                assertEquals(2.25, checkNotNull(worker.load(name)).accumulatedCostCny, 0.0)
            }
            val timeout = checkNotNull(worker.pauseComicOnTimeout(name, paused.toJobSpec(), paused.updatedAtMs))
            assertEquals(4.0, timeout.maxBudgetCny, 0.0)
            assertEquals(digest, timeout.comicRouteDigest)
            assertEquals(WorkerCheckpoint.PAUSE_REASON_TIMEOUT, timeout.pauseReason)
            assertTrue(runCatching { restart() }.isFailure)
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun comicApprovalBindsModelRoutesAndPriceWithoutPersistingCredentials() {
        val image = ImageModelConfig(modelName = "paint", apiKey = "image-secret")
        val profile = AgentModelProfile("writer", "编剧", AgentProviderKind.OPENAI_COMPATIBLE,
            "https://example.invalid/v1", "script", "writer-alias")
        val script = profile to "writer-secret"
        val vision = profile.copy(id = "vision", modelName = "check") to "vision-secret"
        val digest = comicRouteDigest(image, 0.15, script, vision)
        assertEquals(digest, comicRouteDigest(image.copy(apiKey = "rotated"), 0.15, profile to "new", vision))
        assertNotEquals(digest, comicRouteDigest(image.copy(modelName = "other"), 0.15, script, vision))
        assertNotEquals(digest, comicRouteDigest(image, 0.16, script, vision))
        assertNotEquals(digest, comicRouteDigest(image.copy(apiKey = ""), 0.15, script, vision))
        assertNotEquals(digest, comicRouteDigest(image, 0.15, profile to "", vision))
        assertNotEquals(digest, comicRouteDigest(image, 0.15, null, vision))
        assertNotEquals(digest, comicRouteDigest(image, 0.15, script, null))
        val spec = BackgroundJobSpec(BatchGenerationWorker.MODE_BATCH_COMIC, projectId = "book", comicRouteDigest = digest)
        assertEquals(spec, BackgroundJobSpec.fromTags(spec.toTags()))
        assertTrue(digest.matches(Regex("[a-f0-9]{64}")))
    }

    @Test
    fun foregroundComicCompletionRemovesOnlyTheMatchingUnchangedQueueRecord() = runTest {
        val dir = Files.createTempDirectory("comic_checkpoint").toFile()
        try {
            val file = ComicBatchCoordinator.prepareManifestAt(File(dir, "book.json"), ComicBatchJobMetadata(
                projectId = "book", chapters = listOf(ComicBatchChapterInput(1, "夜", "入夜。"))))
            val meta = checkNotNull(ComicBatchCoordinator.readJobPayload(file))
            val spec = BackgroundJobSpec(BatchGenerationWorker.MODE_BATCH_COMIC, projectId = "book",
                comicManifestPath = file.path, batchId = meta.batchId)
            val store = WorkerCheckpointStore(File(dir, "queue"))
            val legacy = WorkerCheckpoint(spec.uniqueWorkName, spec.mode, projectId = "book", paused = true,
                comicManifestPath = file.path, accumulatedCostCny = 1.0)
            store.save(legacy)
            val first = checkNotNull(store.comicCheckpoint(file, meta))
            assertEquals(spec.uniqueWorkName, first.workName)
            store.save(legacy.copy(accumulatedCostCny = 1.5))
            assertFalse(store.removeCompletedComicCheckpoint(first))
            assertFalse(ComicBatchCoordinator.removeFinishedManifest(file, meta.batchId))
            val updated = checkNotNull(store.comicCheckpoint(file, meta))
            store.save(legacy.copy(workName = spec.workName, batchId = meta.batchId))
            val scoped = checkNotNull(store.comicCheckpoint(file, meta))
            assertEquals(spec.workName, scoped.workName)
            assertTrue(store.removeCompletedComicCheckpoint(updated))
            ComicBatchCoordinator(file).runBatchChapters(meta.chapters, meta) { input, _ -> input.chapterId }
            assertFalse(ComicBatchCoordinator.removeFinishedManifest(file, "0".repeat(32)))
            assertTrue(ComicBatchCoordinator.removeFinishedManifest(file, meta.batchId))
            assertTrue(store.removeCompletedComicCheckpoint(scoped))
            assertTrue(store.listAll().isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun episodeRenderOptionsSurviveQueueRebuildAndTimeoutCheckpoint() = runTest {
        val dir = Files.createTempDirectory("episode_render").toFile()
        try {
            val options = EpisodeAssemblyOptions(
                finishing = EpisodeFinishingOptions(SubtitleBurnInConfig(fontScale = 1.2f),
                    TransitionDurationPreset.CINEMATIC, WatermarkConfig("样片", WatermarkCorner.TOP_LEFT, 0.3f)),
                bgmVolume = 0.4f, includeChapterTitleCard = true, includeCliffhangerEndCard = true,
                filmColorGrade = FilmColorGrade.COLD_NOIR, qualityPreset = ExportQualityPreset.DRAFT_720P,
                reuseCachedIfUnchanged = true, requireVoiceover = true, expectedBgmPath = "/music/雨巷.wav"
            )
            val spec = BackgroundJobSpec(BatchGenerationWorker.MODE_ASSEMBLE_EPISODE, episodeId = "ep",
                burnSubtitles = false, assembly = options)
            assertEquals(spec, BackgroundJobSpec.fromTags(spec.toTags()))
            val (input, _) = BatchGenerationScheduler.buildInputDataAndManifestRef(spec,
                manifestStore = WorkerPayloadManifestStore(dir))
            val queued = Json.decodeFromString<EpisodeAssemblyOptions>(checkNotNull(input.getString(BatchGenerationWorker.KEY_ASSEMBLY)))
            val checkpoints = WorkerCheckpointStore(dir)
            BatchGenerationWorker.executeAssembleEpisodeWork(
                episodeId = spec.episodeId, burnSubtitles = input.getBoolean(BatchGenerationWorker.KEY_BURN_SUBTITLES, true),
                runAttemptCount = 0, startedAtMs = 0, nowProvider = { 100L }, safeTimeoutMs = 50L,
                checkpointStore = checkpoints, assembly = queued,
                assembler = { _, _, _ -> error("Timeout must checkpoint before rendering") }
            )
            assertEquals(spec, checkpoints.load(spec.workName)?.toJobSpec())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun large600ChapterBatch_offloadsToManifestStaysUnder10KbAndRoundTripsCleanly() {
        val tempDir: File = Files.createTempDirectory("wave12_manifest_test").toFile()
        try {
            val manifestStore = WorkerPayloadManifestStore(tempDir)
            val episodeIds = (1..600).map { idx ->
                "ep_${idx.toString().padStart(4, '0')}_${UUID.nameUUIDFromBytes("ch-$idx".toByteArray())}"
            }
            val rawInlineBytes = episodeIds.joinToString(",").toByteArray(Charsets.UTF_8).size
            assertTrue(
                "Test fixture must exceed WorkManager 10KB limit inline (actual=$rawInlineBytes)",
                rawInlineBytes > Data.MAX_DATA_BYTES
            )

            val spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                projectId = "proj_600_chapters",
                episodeIds = episodeIds,
                burnSubtitles = true,
                enableAutoLipSync = true,
                maxBudgetCny = 120.0,
                targetShotCount = 10
            )

            // Must not throw IllegalStateException ("Data cannot occupy more than 10240 bytes")
            val (inputData, manifestPath) = BatchGenerationScheduler.buildInputDataAndManifestRef(
                spec = spec,
                ignorePowerLimits = false,
                manifestStore = manifestStore
            )

            assertNotNull("Large batch should offload to a manifest file", manifestPath)
            assertTrue(File(manifestPath!!).isFile)
            assertEquals("", inputData.getString(BatchGenerationWorker.KEY_EPISODE_IDS))
            assertEquals(manifestPath, inputData.getString(BatchGenerationWorker.KEY_EPISODE_IDS_MANIFEST))

            val approxDataStringBytes = inputData.keyValueMap.entries.sumOf { (k, v) ->
                k.toByteArray(Charsets.UTF_8).size + (v?.toString()?.toByteArray(Charsets.UTF_8)?.size ?: 0)
            }
            assertTrue(
                "Offloaded WorkManager Data should stay well under 10KB (actual=$approxDataStringBytes)",
                approxDataStringBytes < 2048
            )

            // Worker doWork() resolves all 600 episode IDs seamlessly from manifest
            val resolved = BatchGenerationWorker.resolveEpisodeIds(inputData, tempDir)
            assertEquals(episodeIds, resolved)

            // Tags also use manifest ref and round-trip cleanly via BackgroundJobSpec.fromTags
            val tags = spec.toTags(manifestPath)
            assertTrue(tags.any { it == "${BackgroundJobSpec.TAG_PREFIX_EPISODES_MANIFEST}$manifestPath" })
            assertFalse(tags.any { it.startsWith(BackgroundJobSpec.TAG_PREFIX_EPISODES) })

            val restoredSpec = BackgroundJobSpec.fromTags(tags)
            assertNotNull(restoredSpec)
            assertEquals(spec, restoredSpec)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun smallBatch_remainsBackwardCompatibleWithInlineDataAndTags() {
        val tempDir: File = Files.createTempDirectory("wave12_inline_test").toFile()
        try {
            val manifestStore = WorkerPayloadManifestStore(tempDir)
            val smallIds = listOf("ep_1", "ep_2", "ep_3", "ep_4", "ep_5")
            val spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
                projectId = "proj_small",
                episodeIds = smallIds,
                targetShotCount = 8
            )

            val (inputData, manifestPath) = BatchGenerationScheduler.buildInputDataAndManifestRef(
                spec = spec,
                ignorePowerLimits = true,
                manifestStore = manifestStore
            )

            assertNull(manifestPath)
            assertEquals("ep_1,ep_2,ep_3,ep_4,ep_5", inputData.getString(BatchGenerationWorker.KEY_EPISODE_IDS))
            assertEquals("", inputData.getString(BatchGenerationWorker.KEY_EPISODE_IDS_MANIFEST))
            assertEquals(smallIds, BatchGenerationWorker.resolveEpisodeIds(inputData, tempDir))

            val tags = spec.toTags(manifestPath)
            assertTrue(tags.contains("${BackgroundJobSpec.TAG_PREFIX_EPISODES}ep_1,ep_2,ep_3,ep_4,ep_5"))
            assertEquals(spec, BackgroundJobSpec.fromTags(tags))

            // Legacy Data with only KEY_EPISODE_IDS (no KEY_EPISODE_IDS_MANIFEST) still resolves
            val legacyData = workDataOf(
                BatchGenerationWorker.KEY_EPISODE_IDS to "ep_a, ep_b, ep_a"
            )
            assertEquals(listOf("ep_a", "ep_b"), BatchGenerationWorker.resolveEpisodeIds(legacyData))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun writeEpisodeIds_consecutiveCallsForSameWorkNameProduceDistinctManifestsWithoutClobbering() {
        val tempDir: File = Files.createTempDirectory("wave12_manifest_nonce_test").toFile()
        try {
            val manifestStore = WorkerPayloadManifestStore(tempDir)
            val workName = "auto_produce_project_proj_keep_race"
            val firstIds = (1..150).map { idx -> "ep_first_${idx.toString().padStart(3, '0')}" }
            val secondIds = (1..150).map { idx -> "ep_second_${idx.toString().padStart(3, '0')}" }

            val firstManifest = manifestStore.writeEpisodeIds(workName, firstIds)
            val secondManifest = manifestStore.writeEpisodeIds(workName, secondIds)

            assertNotEquals(
                "Consecutive writeEpisodeIds calls for the same workName must produce distinct manifest paths",
                firstManifest.absolutePath,
                secondManifest.absolutePath
            )
            assertTrue(firstManifest.isFile)
            assertTrue(secondManifest.isFile)
            assertEquals(firstIds, manifestStore.readEpisodeIds(firstManifest.absolutePath))
            assertEquals(secondIds, manifestStore.readEpisodeIds(secondManifest.absolutePath))

            // Simulate a duplicate enqueue under ExistingWorkPolicy.KEEP with the same workName
            val specFirst = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                projectId = "proj_keep_race",
                episodeIds = firstIds
            )
            val specDuplicate = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                projectId = "proj_keep_race",
                episodeIds = secondIds
            )
            assertEquals(specFirst.workName, specDuplicate.workName)

            val (firstData, firstPath) = BatchGenerationScheduler.buildInputDataAndManifestRef(
                spec = specFirst,
                manifestStore = manifestStore
            )
            val (duplicateData, duplicatePath) = BatchGenerationScheduler.buildInputDataAndManifestRef(
                spec = specDuplicate,
                manifestStore = manifestStore
            )

            assertNotNull(firstPath)
            assertNotNull(duplicatePath)
            assertNotEquals(firstPath, duplicatePath)
            assertEquals(firstIds, BatchGenerationWorker.resolveEpisodeIds(firstData, tempDir))
            assertEquals(secondIds, BatchGenerationWorker.resolveEpisodeIds(duplicateData, tempDir))

            // Deleting the duplicate manifest must not affect the active job's manifest
            assertTrue(WorkerPayloadManifestStore.deleteManifestAtPath(duplicatePath))
            assertFalse(File(duplicatePath!!).exists())
            assertTrue(File(firstPath!!).exists())
            assertEquals(firstIds, BatchGenerationWorker.resolveEpisodeIds(firstData, tempDir))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun workerCheckpointStore_concurrentUpdatesPreserveExternalPausedFlagWithoutLostUpdates() {
        val tempDir: File = Files.createTempDirectory("wave12_cp_race_test").toFile()
        val executor = Executors.newFixedThreadPool(4)
        try {
            // Separate instances pointing to the same directory (worker vs scheduler)
            val workerStore = WorkerCheckpointStore(tempDir)
            val schedulerStore = WorkerCheckpointStore(tempDir)
            val workName = "auto_produce_project_race"
            val allEpisodes = (1..60).map { "ep_$it" }

            workerStore.save(
                WorkerCheckpoint(
                    workName = workName,
                    mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                    projectId = "proj_race",
                    episodeIds = allEpisodes,
                    completedEpisodeIds = emptyList(),
                    currentIndex = 0,
                    progressPercent = 0,
                    lastStage = BatchGenerationWorker.STAGE_RUNNING,
                    paused = false
                )
            )

            val startLatch = CountDownLatch(1)
            val doneLatch = CountDownLatch(3)
            val failure = AtomicReference<Throwable?>(null)

            // Thread 1: worker progress updates preserving current?.paused == true
            executor.submit {
                try {
                    startLatch.await(5, TimeUnit.SECONDS)
                    for (i in 1..60) {
                        workerStore.update(workName) { current ->
                            val existingDone = current?.completedEpisodeIds.orEmpty()
                            val nextDone = (existingDone + "ep_$i").distinct()
                            val pct = ((nextDone.size.toFloat() / allEpisodes.size.toFloat()) * 100f).toInt()
                            WorkerCheckpoint(
                                workName = workName,
                                mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                                projectId = "proj_race",
                                episodeIds = allEpisodes,
                                completedEpisodeIds = nextDone,
                                currentIndex = nextDone.size,
                                progressPercent = pct,
                                lastStage = if (current?.paused == true) current.lastStage else "已完成 $i/60 章",
                                paused = current?.paused == true
                            )
                        }
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }

            // Thread 2: external pause request via separate store instance
            executor.submit {
                try {
                    startLatch.await(5, TimeUnit.SECONDS)
                    Thread.sleep(2)
                    val pausedCp = schedulerStore.markPaused(workName, paused = true)
                    assertNotNull(pausedCp)
                    assertTrue(pausedCp!!.paused)
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }

            // Thread 3: concurrent reader verifying atomic swap never exposes corrupt/half-written JSON
            executor.submit {
                try {
                    startLatch.await(5, TimeUnit.SECONDS)
                    repeat(40) {
                        val snapshot = schedulerStore.load(workName)
                        assertNotNull("Atomic swap must never expose a null/corrupt checkpoint", snapshot)
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }

            startLatch.countDown()
            assertTrue("Concurrent tasks timed out", doneLatch.await(15, TimeUnit.SECONDS))
            failure.get()?.let { throw it }

            val finalCp = workerStore.load(workName)
            assertNotNull(finalCp)
            assertTrue("External paused=true flag must never be clobbered", finalCp!!.paused)
            assertEquals(60, finalCp.completedEpisodeIds.size)
            assertFalse(
                "deleteIfNotPaused must not delete a paused checkpoint",
                workerStore.deleteIfNotPaused(workName)
            )
            assertNotNull(workerStore.load(workName))

            val leftoverTmp = tempDir.listFiles { f -> f.name.endsWith(".tmp") }.orEmpty()
            assertTrue("No temporary files should remain after atomic writes", leftoverTmp.isEmpty())
        } finally {
            executor.shutdownNow()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun resolveNotificationId_isDeterministicBoundedAndDistinctAcrossWorkKeys() {
        val keyA = "auto_produce_project_proj_alpha"
        val keyB = "auto_produce_project_proj_beta"
        val keyC = "batch_adapt_proj_alpha"
        val keyD = "assemble_ep_ep_001"
        // "polygenelubricants".hashCode() == Int.MIN_VALUE; verifies no negative overflow
        val minIntHashKey = "polygenelubricants"
        assertEquals(Int.MIN_VALUE, minIntHashKey.hashCode())

        val idA1 = BatchGenerationWorker.resolveNotificationId(keyA)
        val idA2 = BatchGenerationWorker.resolveNotificationId(keyA)
        val idB = BatchGenerationWorker.resolveNotificationId(keyB)
        val idC = BatchGenerationWorker.resolveNotificationId(keyC)
        val idD = BatchGenerationWorker.resolveNotificationId(keyD)
        val idMinHash = BatchGenerationWorker.resolveNotificationId(minIntHashKey)

        assertEquals(idA1, idA2)
        assertNotEquals(idA1, idB)
        assertNotEquals(idA1, idC)
        assertNotEquals(idB, idD)

        val range = BatchGenerationWorker.NOTIFICATION_ID_BASE until
            (BatchGenerationWorker.NOTIFICATION_ID_BASE + BatchGenerationWorker.NOTIFICATION_ID_RANGE)
        listOf(idA1, idB, idC, idD, idMinHash).forEach { id ->
            assertTrue("Notification ID $id must be within $range", id in range)
        }

        assertEquals(BatchGenerationWorker.NOTIFICATION_ID, BatchGenerationWorker.resolveNotificationId(""))
        assertEquals(BatchGenerationWorker.NOTIFICATION_ID, BatchGenerationWorker.resolveNotificationId(null))
    }

    @Test
    fun foregroundUpdateThrottle_suppressesRapidAndDuplicateTicks() {
        var nowMs = 1_000L
        val throttle = ForegroundUpdateThrottle(
            minIntervalMs = 750L,
            nowProvider = { nowMs }
        )

        // Initial promotion always fires
        assertTrue(throttle.shouldUpdate("多章自动制片中", 0))

        // Identical state is suppressed even after interval elapses
        nowMs = 5_000L
        assertFalse(throttle.shouldUpdate("多章自动制片中", 0))

        // Changed percent after interval fires
        assertTrue(throttle.shouldUpdate("多章自动制片中", 10))

        // Rapid ticks within 750ms are throttled
        nowMs = 5_200L
        assertFalse(throttle.shouldUpdate("多章自动制片中", 11))
        nowMs = 5_500L
        assertFalse(throttle.shouldUpdate("第2章 · 生成分镜", 12))

        // Once 750ms elapses, next visible change fires
        nowMs = 5_750L
        assertTrue(throttle.shouldUpdate("第2章 · 生成分镜", 12))

        // Terminal 100% update fires immediately even within interval
        nowMs = 5_800L
        assertTrue(throttle.shouldUpdate("第2章 · 完成", 100))
    }

    @Test
    fun cancellationException_propagatesCleanlyInPolicyLoadAndMidBatchExecution() = runTest {
        // 1. Policy loader rethrows CancellationException while still falling back on normal errors
        val fallbackPolicy = BatchGenerationWorker.loadWorkPolicySafely {
            throw IllegalStateException("transient store error")
        }
        assertEquals(BackgroundWorkPolicy.SAFE_DEFAULT, fallbackPolicy)

        try {
            BatchGenerationWorker.loadWorkPolicySafely {
                throw CancellationException("worker cancelled during policy load")
            }
            fail("Expected CancellationException to propagate from loadWorkPolicySafely")
        } catch (expected: CancellationException) {
            assertEquals("worker cancelled during policy load", expected.message)
        }

        // 2. Mid-batch CancellationException propagates from executeBatchAdaptChaptersWork
        val tempDir: File = Files.createTempDirectory("wave12_cancel_test").toFile()
        try {
            val store = WorkerCheckpointStore(tempDir)
            val workName = "batch_adapt_cancel_mid"
            try {
                BatchGenerationWorker.executeBatchAdaptChaptersWork(
                    projectId = "proj_cancel",
                    episodeIds = listOf("ep1", "ep2", "ep3"),
                    runAttemptCount = 0,
                    checkpointStore = store,
                    workName = workName,
                    adapter = { _, epIds, _ ->
                        if (epIds.single() == "ep2") {
                            throw CancellationException("cancelled mid-batch at ep2")
                        }
                        Result.success(1)
                    }
                )
                fail("Expected mid-batch CancellationException to propagate")
            } catch (expected: CancellationException) {
                assertEquals("cancelled mid-batch at ep2", expected.message)
            }
            // Chapter 1 checkpoint should remain intact for future resume
            assertEquals(listOf("ep1"), store.load(workName)?.completedEpisodeIds)
        } finally {
            tempDir.deleteRecursively()
        }

        // 3. Mid-batch CancellationException propagates from executeAutoProduceProjectWork
        try {
            BatchGenerationWorker.executeAutoProduceProjectWork(
                projectId = "proj_cancel_auto",
                episodeIds = listOf("ep1", "ep2"),
                runAttemptCount = 0,
                producer = { _, _, _, _, _ ->
                    throw CancellationException("cancelled during auto produce project")
                }
            )
            fail("Expected CancellationException to propagate from executeAutoProduceProjectWork")
        } catch (expected: CancellationException) {
            assertEquals("cancelled during auto produce project", expected.message)
        }
    }
}
