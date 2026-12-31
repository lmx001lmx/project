package com.huangguo.drama.work

import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.huangguo.drama.HuangguoApp
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.comic.ComicBatchChapterInput
import com.huangguo.drama.comic.ComicBatchCoordinator
import com.huangguo.drama.comic.ComicBatchJobMetadata
import com.huangguo.drama.comic.comicRouteDigest
import com.huangguo.drama.comic.legacyComicRouteDigest
import com.huangguo.drama.data.batchCostCny
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.projectBudgetUsageCny
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.withModelCallBudget
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HuangguoApp::class, sdk = [34])
class ComicQueueApprovalTest {
    @Test
    fun routesTrackModelSettingsAndCredentialPresenceWithoutKeepingKeys() {
        val image = ImageModelConfig(apiKey = "key-one")
        val script = AgentModelProfile("script", "编剧", AgentProviderKind.OPENAI_COMPATIBLE,
            "https://example.invalid", "test-model", "script_key") to "key-two"
        val routes = comicRouteDigest(image, script, null)
        assertEquals(64, routes.length)
        assertEquals(routes, comicRouteDigest(image.copy(apiKey = "rotated"), script.first to "rotated", null))
        assertNotEquals(routes, comicRouteDigest(image.copy(apiKey = ""), script, null))
        assertNotEquals(routes, comicRouteDigest(image.copy(modelName = "other"), script, null))
        assertNotEquals(routes, comicRouteDigest(image, script.first.copy(temperature = 0.7) to script.second, null))
        assertNotEquals(routes, comicRouteDigest(image, script, script))
        assertNotEquals(routes, legacyComicRouteDigest(image, 0.0, script, null))
    }

    @Test
    fun fallbackApprovalIsRequiredAndRejectedChangesDoNotAdvanceTheCheckpoint() {
        val dir = Files.createTempDirectory("comic_fallback_approval").toFile()
        try {
            val file = ComicBatchCoordinator.prepareManifestAt(File(dir, "job.json"),
                ComicBatchJobMetadata(projectId = "book", chapters = listOf(ComicBatchChapterInput(1, "夜雨", "长街"))))
            var meta = checkNotNull(ComicBatchCoordinator.readJobPayload(file))
            val name = BackgroundJobSpec(BatchGenerationWorker.MODE_BATCH_COMIC, projectId = meta.projectId,
                batchId = meta.batchId).workName
            val store = WorkerCheckpointStore(File(dir, "checkpoints"), workerId = "fallback")
            val fallback = ImageModelConfig(modelName = "backup")
            val approval = comicRouteDigest(fallback, null, null)
            fun admit(queued: String, live: ImageModelConfig) {
                meta = store.admitComicWork(file, meta, name, -1L, cap = 0.0, recorded = 3.0,
                    queuedRoutes = queued, liveRoutes = comicRouteDigest(live, null, null),
                    legacyRoutes = legacyComicRouteDigest(live, 1.0, null, null), preferFallbackModel = true).first
            }
            val other = fallback.copy(modelName = "replacement")
            assertThrows(IllegalStateException::class.java) { admit("", fallback) }
            assertThrows(IllegalStateException::class.java) { admit(approval, other) }
            assertNull(store.load(name))
            admit(approval, fallback)
            val saved = checkNotNull(store.load(name))
            assertTrue(saved.preferFallbackModel)
            assertEquals(approval, saved.toJobSpec().comicRouteDigest)
            assertEquals(3.0, saved.accumulatedCostCny, 0.0)
            assertThrows(IllegalStateException::class.java) { admit(comicRouteDigest(other, null, null), other) }
            assertEquals(saved, store.load(name))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun onlyTheMigratedRequestCanRetryWithStalePriceTags() {
        val dir = Files.createTempDirectory("comic_route_migration").toFile()
        try {
            val file = ComicBatchCoordinator.prepareManifestAt(File(dir, "job.json"),
                ComicBatchJobMetadata(projectId = "book", chapters = listOf(ComicBatchChapterInput(1, "夜雨", "雨中长街"))))
            var meta = checkNotNull(ComicBatchCoordinator.readJobPayload(file))
            val name = BackgroundJobSpec(BatchGenerationWorker.MODE_BATCH_COMIC, projectId = meta.projectId,
                batchId = meta.batchId).workName
            val checkpoints = File(dir, "checkpoints")
            val store = WorkerCheckpointStore(checkpoints, workerId = "first")
            val image = ImageModelConfig(modelName = "original")
            val queued = legacyComicRouteDigest(image, 1.0, null, null)
            fun admit(owner: WorkerCheckpointStore, price: Double, model: ImageModelConfig = image, version: Long = -1L) {
                meta = owner.admitComicWork(file, meta, name, version, cap = 0.0, recorded = 3.0,
                    queuedRoutes = queued, liveRoutes = comicRouteDigest(model, null, null),
                    legacyRoutes = legacyComicRouteDigest(model, price, null, null)).first
            }
            admit(store, 1.0)
            admit(store, 2.0)
            val checkpoint = checkNotNull(store.load(name))
            assertEquals(comicRouteDigest(image, null, null), checkpoint.comicRouteDigest)
            assertEquals(3.0, checkpoint.accumulatedCostCny, 0.0)
            assertThrows(IllegalStateException::class.java) {
                admit(store, 2.0, image.copy(modelName = "replacement"))
            }
            val other = WorkerCheckpointStore(checkpoints, workerId = "other")
            assertThrows(IllegalStateException::class.java) {
                admit(other, 2.0, version = checkpoint.updatedAtMs)
            }
            assertEquals(checkpoint, store.load(name))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(timeout = 90_000L)
    fun queuedComicKeepsAccountingAcrossManualPauseAndLegacyHardLimits() {
        val app = ApplicationProvider.getApplicationContext<HuangguoApp>()
        // Keep the test driver's synthetic main executor, but let Room and the worker make
        // progress independently of the thread waiting for WorkManager's operation results.
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder()
            .setTaskExecutor(Dispatchers.IO.asExecutor())
            .setWorkerCoroutineContext(Dispatchers.IO)
            .build())
        val manager = WorkManager.getInstance(app)
        val driver = checkNotNull(WorkManagerTestInitHelper.getTestDriver(app))
        val repo = app.repository
        val slots = app.agentModelSlotStore
        val projectId = "queue_approval"
        val store = WorkerCheckpointStore(app)
        MockWebServer().use { server ->
            server.start()
            val panels = (1..4).joinToString(",") { """{"visual_prompt":"雨中长街第${it}景"}""" }
            val content = Json.encodeToString("""{"panels":[$panels]}""")
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":$content}}]}"""))
            runBlocking(Dispatchers.IO) {
                slots.awaitBootstrap()
                repo.dao.upsertProject(DramaProject(id = projectId, title = "夜雨", genre = DramaGenre.ANCIENT_MYSTERY,
                    logline = "雨中长街").toEntity())
                val profile = AgentModelProfile("queue_script", "测试编剧", AgentProviderKind.OPENAI_COMPATIBLE,
                    server.url("/v1").toString(), "test-model", "queue_key")
                slots.upsertProfile(profile, "mock-key")
                slots.assignSlot(AgentModelSlot.SCRIPT, profile.id)
                slots.saveApprovalPolicy(AgentApprovalPolicy(pauseOnBudgetLimit = true, budgetCapCny = 10.0))
                val (routes, migratedRoutes) = slots.withExecutionConfig(repo.configStore) {
                    val image = repo.resolveImageConfigForProject(projectId)
                    val script = checkNotNull(slots.resolveProfileWithApiKey(AgentModelSlot.SCRIPT))
                    check(script.first.id == profile.id && script.second.isNotBlank())
                    legacyComicRouteDigest(image, repo.estimateImageCallCostCny(image), script, null) to
                        comicRouteDigest(image, script, null)
                }
                val file = ComicBatchCoordinator.prepareManifestAt(File(app.filesDir, "comic_batches/queued.json"),
                    ComicBatchJobMetadata(projectId = projectId, maxBudgetCny = 50.0, draftOnly = true,
                        targetPanelCount = 4, chapters = listOf(ComicBatchChapterInput(1, "夜雨", "林晚在雨中穿过长街。"))))
                // Like the planner, leave new slots unbound. A supplied id without a saved
                // revision is an unapproved existing draft and must fail before pricing.
                val payload = checkNotNull(ComicBatchCoordinator.readJobPayload(file))
                val batch = payload.batchId
                val chapterId = ComicBatchCoordinator.inputsForResumeQuote(file, payload).single().chapterId
                assertTrue(chapterId.isNotBlank())
                suspend fun enqueue(): String {
                    return BatchGenerationScheduler.enqueueBatchComicGeneration(app, projectId, file,
                        ignorePowerLimits = true, expectedBatchId = batch, routeDigest = routes)
                }
                fun queued(name: String) = manager.getWorkInfosByTag(name).get().single { !it.state.isFinished }
                suspend fun execute(request: WorkInfo): WorkInfo {
                    driver.setAllConstraintsMet(request.id)
                    val finished = withTimeout(30_000L) {
                        manager.getWorkInfoByIdFlow(request.id).filterNotNull().first { it.state.isFinished }
                    }
                    assertEquals(finished.outputData.toString(), WorkInfo.State.SUCCEEDED, finished.state)
                    return finished
                }

                val expired = runCatching {
                    withContext(ComicCallBudget(repo, projectId, { false })) {
                        BatchGenerationScheduler.enqueueBatchComicGeneration(app, projectId, file,
                            expectedBatchId = batch, routeDigest = routes)
                    }
                }.exceptionOrNull()
                assertTrue(expired is kotlinx.coroutines.CancellationException)
                assertTrue(manager.getWorkInfosForUniqueWork("batch_comic_$projectId").get().isEmpty())
                repo.withModelCallBudget(projectId, 8.0, "SCRIPT", "other") { Unit }
                val name = enqueue()
                val original = queued(name)
                val spec = checkNotNull(BackgroundJobSpec.fromTags(original.tags))
                val manual = checkNotNull(BatchGenerationScheduler.pauseWork(app, name, spec))
                assertTrue(manual.paused)
                assertEquals(routes, manual.comicRouteDigest)
                assertEquals(spec, BackgroundJobSpec.fromTags(original.tags + setOf(
                    "hg_comic_user_approved", "hg_comic_auth_op=invalid", "hg_comic_auth_proj=0")))
                assertFalse(spec.toTags().any { it.startsWith("hg_comic_auth_") || it == "hg_comic_user_approved" })
                repo.withModelCallBudget(projectId, 2.0, "SCRIPT", "other") { Unit }
                assertEquals(name, BatchGenerationScheduler.resumeWork(app, name, ignorePowerLimits = true))
                val resumed = queued(name)
                assertNotEquals(original.id, resumed.id)
                repo.configStore.saveCostGovernanceConfig(CostGovernanceConfig(
                    hardStopEnabled = true, projectBudgetCapCny = 10.0))
                val damaged = app.comicBookStore.adaptationResumeFile(projectId, chapterId)
                damaged.parentFile!!.mkdirs()
                damaged.writeText("{")
                val interrupted = execute(resumed)
                assertEquals(BatchGenerationWorker.STAGE_PAUSED, interrupted.outputData.getString(BatchGenerationWorker.KEY_STAGE))
                val recovery = checkNotNull(store.load(name))
                assertEquals(migratedRoutes, recovery.comicRouteDigest)
                assertEquals(WorkerCheckpoint.PAUSE_REASON_COMIC_CHECKPOINT, recovery.pauseReason)
                assertFalse(recovery.requiresBudgetRefill())
                assertEquals("{", damaged.readText())
                assertEquals(0, server.requestCount)
                assertTrue(damaged.delete()) // Remove the injected fault; this job had no paid result.
                assertEquals(name, BatchGenerationScheduler.resumeWork(app, name, ignorePowerLimits = true))
                val result = execute(queued(name))
                assertEquals(result.outputData.toString(), BatchGenerationWorker.STAGE_COMPLETED,
                    result.outputData.getString(BatchGenerationWorker.KEY_STAGE))
                assertEquals(1, server.requestCount)
                val draft = checkNotNull(app.comicBookStore.loadChapter(projectId, chapterId))
                assertEquals(4, draft.panels.size)
                assertEquals(batch, draft.lastProductionBatchId)
                assertTrue(draft.panels.first().visualPrompt.contains("雨中长街第1景"))
                assertTrue(repo.batchCostCny(batch) > 0.0)
                assertEquals(10.0 + repo.batchCostCny(batch), repo.projectBudgetUsageCny(projectId), 1e-8)
                assertNull(store.load(name))

                assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
            }
        }
    }
}
