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
import com.huangguo.drama.data.batchCostCny
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.projectBudgetUsageCny
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.withModelCallBudget
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import java.io.File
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HuangguoApp::class, sdk = [34])
class ComicQueueApprovalTest {
    @Test(timeout = 90_000L)
    fun queuedComicRechecksAgentFundsAfterManualPauseAndRequiresNewApproval() {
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
                val routes = slots.withExecutionConfig(repo.configStore) {
                    val image = repo.resolveImageConfigForProject(projectId)
                    val script = checkNotNull(slots.resolveProfileWithApiKey(AgentModelSlot.SCRIPT))
                    check(script.first.id == profile.id && script.second.isNotBlank())
                    comicRouteDigest(image, repo.estimateImageCallCostCny(image), script, null)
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
                suspend fun enqueue(shouldConfirm: Boolean): String {
                    var confirmations = 0
                    val auth = withContext(ComicCallBudget(repo, projectId, { true })) {
                        app.novelAgentCore.requestComicBatchApproval(projectId, "编排漫画", 1.0) {
                            confirmations++
                            shouldConfirm
                        }
                    }
                    assertEquals(if (shouldConfirm) 1 else 0, confirmations)
                    assertEquals(shouldConfirm, auth.approvedByUser)
                    return BatchGenerationScheduler.enqueueBatchComicGeneration(app, projectId, file,
                        ignorePowerLimits = true, expectedBatchId = batch, routeDigest = routes,
                        authorizedOperationCapCny = auth.operationCapCny, authorizedProjectCapCny = auth.projectCapCny,
                        approvedByUser = auth.approvedByUser)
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
                            expectedBatchId = batch, routeDigest = routes,
                            authorizedOperationCapCny = 1.0, approvedByUser = true)
                    }
                }.exceptionOrNull()
                assertTrue(expired is kotlinx.coroutines.CancellationException)
                assertTrue(manager.getWorkInfosForUniqueWork("batch_comic_$projectId").get().isEmpty())
                repo.withModelCallBudget(projectId, 8.0, "SCRIPT", "other") { Unit }
                val name = enqueue(false)
                val original = queued(name)
                val spec = checkNotNull(BackgroundJobSpec.fromTags(original.tags))
                assertEquals(2.0, checkNotNull(spec.comicAuthOpCapCny), 0.0)
                assertEquals(10.0, checkNotNull(spec.comicAuthProjectCapCny), 0.0)
                val manual = checkNotNull(BatchGenerationScheduler.pauseWork(app, name, spec))
                assertTrue(manual.paused)
                assertEquals(spec.comicAuthProjectCapCny, manual.comicAuthProjectCapCny)
                repo.withModelCallBudget(projectId, 2.0, "SCRIPT", "other") { Unit }
                assertEquals(name, BatchGenerationScheduler.resumeWork(app, name, ignorePowerLimits = true))
                val resumed = queued(name)
                assertNotEquals(original.id, resumed.id)
                val blocked = execute(resumed)
                assertEquals(blocked.outputData.toString(), BatchGenerationWorker.STAGE_PAUSED,
                    blocked.outputData.getString(BatchGenerationWorker.KEY_STAGE))
                val paused = checkNotNull(store.load(name))
                assertEquals(resumed.id.toString(), paused.requestId)
                assertEquals(WorkerCheckpoint.PAUSE_REASON_HARD_BUDGET, paused.pauseReason)
                assertTrue(paused.lastStage, paused.lastStage.contains("项目可用预算已变化"))
                assertFalse(paused.requiresBudgetRefill())
                assertEquals(0, server.requestCount)
                assertEquals(0.0, repo.batchCostCny(batch), 0.0)
                assertEquals(10.0, repo.projectBudgetUsageCny(projectId), 0.0)
                assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
                assertNull(app.comicBookStore.loadChapter(projectId, chapterId))

                // A new user approval is scoped to this batch. The old automated threshold must
                // not block it again, and the request must still be charged to the same ledger.
                // Unrestricted work can start as soon as it is enqueued by the test scheduler.
                // Persist the independent hard stop before starting the newly approved request.
                repo.configStore.saveCostGovernanceConfig(CostGovernanceConfig(
                    hardStopEnabled = true, projectBudgetCapCny = 10.0))
                assertEquals(name, enqueue(true))
                val approved = queued(name)
                val newSpec = checkNotNull(BackgroundJobSpec.fromTags(approved.tags))
                assertTrue(newSpec.comicUserApproved)
                assertEquals(1.0, checkNotNull(newSpec.comicAuthOpCapCny), 0.0)
                assertNull(newSpec.comicAuthProjectCapCny)
                val hardStop = execute(approved)
                assertEquals(hardStop.outputData.toString(), BatchGenerationWorker.STAGE_PAUSED,
                    hardStop.outputData.getString(BatchGenerationWorker.KEY_STAGE))
                val limited = checkNotNull(store.load(name))
                assertTrue(limited.lastStage, limited.lastStage.contains("项目预算硬熔断"))
                assertEquals(1.0, checkNotNull(limited.comicAuthOpCapCny), 0.0)
                assertNull(limited.comicAuthProjectCapCny)
                assertEquals(0, server.requestCount)
                repo.configStore.saveCostGovernanceConfig(CostGovernanceConfig())
                val damaged = app.comicBookStore.adaptationResumeFile(projectId, chapterId)
                damaged.parentFile!!.mkdirs()
                damaged.writeText("{")
                assertEquals(name, BatchGenerationScheduler.resumeWork(app, name, ignorePowerLimits = true))
                val interrupted = execute(queued(name))
                assertEquals(BatchGenerationWorker.STAGE_PAUSED, interrupted.outputData.getString(BatchGenerationWorker.KEY_STAGE))
                val recovery = checkNotNull(store.load(name))
                assertEquals(WorkerCheckpoint.PAUSE_REASON_COMIC_CHECKPOINT, recovery.pauseReason)
                assertFalse(recovery.requiresBudgetRefill())
                assertEquals(limited.comicAuthOpCapCny, recovery.comicAuthOpCapCny)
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

                // Jobs from before the authorization fields were added have neither cap.
                // An active Agent approval policy must not turn that into unlimited authority.
                server.enqueue(MockResponse().setResponseCode(400))
                val legacyFile = ComicBatchCoordinator.prepareManifestAt(File(app.filesDir, "comic_batches/legacy.json"),
                    ComicBatchJobMetadata(projectId = projectId, draftOnly = true, targetPanelCount = 4,
                        chapters = listOf(ComicBatchChapterInput(2, "天明", "天亮了。"))))
                val legacyName = BatchGenerationScheduler.enqueueBatchComicGeneration(app, projectId,
                    legacyFile, ignorePowerLimits = true, routeDigest = routes)
                val legacyResult = execute(queued(legacyName))
                assertEquals(legacyResult.outputData.toString(), BatchGenerationWorker.STAGE_PAUSED,
                    legacyResult.outputData.getString(BatchGenerationWorker.KEY_STAGE))
                val legacy = checkNotNull(store.load(legacyName))
                assertTrue(legacy.lastStage, legacy.lastStage.contains("重新核价"))
                assertEquals(1, server.requestCount)
                assertEquals(0.0, repo.batchCostCny(legacy.batchId), 0.0)
                assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
            }
        }
    }
}
