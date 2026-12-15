package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentLlmMessage
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentTransportExhaustedException
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.agent.RepositoryShotMediaRegenerator
import com.huangguo.drama.comic.ComicBatchChapterInput
import com.huangguo.drama.comic.ComicBatchCoordinator
import com.huangguo.drama.comic.ComicBatchJobMetadata
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicCharacterBibleEntry
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.writeComicTestPng
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.AdapterException
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.ImageHostUploader
import com.huangguo.drama.data.remote.LipSyncService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.ShotRewriteContext
import com.huangguo.drama.data.remote.ShotRewritePreset
import com.huangguo.drama.data.remote.SingleShotAiRewriter
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import com.huangguo.drama.work.BatchGenerationWorker
import com.huangguo.drama.work.WorkerCheckpoint
import com.huangguo.drama.work.WorkerCheckpointStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.huangguo.drama.testutil.VideoDownloadServer
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Wave12BudgetGovernanceTest {
    @get:Rule
    val videoServer = VideoDownloadServer()

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        ProviderCircuitBreaker.shared.resetAll()
        context = ApplicationProvider.getApplicationContext()
        runBlocking {
            SecureConfigStore(context).saveCostGovernanceConfig(CostGovernanceConfig())
        }
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "wave12_budget_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            SecureConfigStore(context).saveCostGovernanceConfig(CostGovernanceConfig())
        }
        ProviderCircuitBreaker.shared.resetAll()
        db.close()
        testRootDir.deleteRecursively()
    }

    private fun buildFixture(
        subDirName: String,
        adapter: VideoModelAdapter? = null
    ): Pair<DramaRepository, VideoGenerationCoordinator> {
        val deviceRoot = File(testRootDir, subDirName).apply { mkdirs() }
        val exportsDir = File(deviceRoot, "exports").apply { mkdirs() }
        val keyframesDir = File(deviceRoot, "keyframes").apply { mkdirs() }
        val audioDir = File(deviceRoot, "audio").apply { mkdirs() }
        val shotsDir = File(deviceRoot, "shots").apply { mkdirs() }
        val theaterCacheDir = File(deviceRoot, "theater_cache").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val configStore = SecureConfigStore(context)
        val registry = VideoModelAdapterRegistry(listOfNotNull(adapter))
        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = okHttpClient,
            shotsDir = shotsDir,
            circuitBreaker = ProviderCircuitBreaker()
        )
        val repository = DramaRepository(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            coordinator = coordinator,
            scriptGenerator = LlmScriptGenerator(httpSupport),
            synthesizer = LocalDramaVideoSynthesizer(),
            episodeAssembler = EpisodeVideoAssembler(context),
            theaterCacheDir = theaterCacheDir,
            exportsDir = exportsDir,
            imageService = ImageGenerationService(httpSupport, keyframesDir),
            imageHostUploader = ImageHostUploader(okHttpClient),
            cloudTtsService = CloudTtsService(okHttpClient, audioDir),
            lipSyncService = LipSyncService(httpSupport, shotsDir),
            keyframesDir = keyframesDir,
            audioDir = audioDir,
            httpSupport = httpSupport,
            appContext = context,
            roomDatabase = db
        )
        return repository to coordinator
    }

    @Test
    fun ledgerAllowsNestedChecksButDoesNotLendOwnershipToChildJobs() = runTest {
        val (repo) = buildFixture("ledger_owner")
        val coordinator = BudgetLedgerCoordinator
        coordinator.withLedgerLock {
            assertEquals(0.0, repo.batchCostCny("parent"), 0.0)
            val child = kotlinx.coroutines.coroutineScope {
                async { runCatching { coordinator.reserveBudget(repo.costLedgerFile, "p", 1.0, "child") {} } }.await()
            }
            assertTrue(child.exceptionOrNull() is IllegalStateException)
        }
        assertTrue(coordinator.pendingReservations(repo.costLedgerFile).isEmpty())
    }

    @Test
    fun agentOperationCapIncludesUnsettledCallsEvenWithoutGlobalHardStop() = runTest {
        val (repo) = buildFixture("operation_cap")
        val operation = OperationCosts(maxCostCny = 1.0)
        var sent = 0
        withContext(operation) {
            val pending = BudgetLedgerCoordinator.reserveBudget(repo.costLedgerFile, "p", 0.6, "pending") {}
            BudgetLedgerCoordinator.beginDispatch(pending)
            repo.withModelCallBudget("p", 0.4, "SCRIPT", "mock") { sent++ }
            val refused = runCatching { repo.withModelCallBudget("p", 0.01, "SCRIPT", "mock") { sent++ } }
            assertTrue(refused.exceptionOrNull() is BudgetExceededException)
            assertEquals(1, sent)
            assertEquals(0.4, operation.amountCny(), 0.00001)
            assertEquals(1.0, repo.batchCostCny(operation.id), 0.00001)
        }
    }

    @Test
    fun pausedComicCannotSpendPastAgentProjectCapAfterOtherWorkUsesRemainingFunds() = runTest {
        val (repo) = buildFixture("comic_approval_race")
        repo.withModelCallBudget("p", 8.0, "SCRIPT", "mock") { Unit }
        val queued = com.huangguo.drama.work.BackgroundJobSpec(BatchGenerationWorker.MODE_BATCH_COMIC,
            projectId = "p", batchId = "a".repeat(32), comicAuthOpCapCny = 2.0, comicAuthProjectCapCny = 10.0,
            comicManifestPath = "comic.json", comicRouteDigest = "b".repeat(64))
        val store = WorkerCheckpointStore(File(repo.costLedgerFile.parentFile, "queue"), workerId = "test")
        val resumed = checkNotNull(store.pauseComicOnTimeout(queued.workName, queued, -1L)).toJobSpec()
        repo.withModelCallBudget("p", 2.0, "SCRIPT", "other") { Unit }
        var sent = false
        withContext(OperationCosts(resumed.batchId, resumed.comicAuthOpCapCny, resumed.comicAuthProjectCapCny) +
            BatchCostLimit(resumed.batchId, 20.0)) {
            val blocked = runCatching { repo.withModelCallBudget("p", 1.0, "IMAGE", "mock") { sent = true } }
            assertTrue(blocked.exceptionOrNull() is BudgetExceededException)
        }
        assertFalse(sent)
        assertEquals(10.0, repo.projectBudgetUsageCny("p"), 0.00001)
    }

    @Test
    fun agentRechecksProjectFundsWhenAPreviouslyPricedToolStarts() = runTest {
        val (repo) = buildFixture("approval_race")
        val priced = OperationCosts(maxCostCny = 1.0, projectCapCny = 1.0)
        val other = BudgetLedgerCoordinator.reserveBudget(repo.costLedgerFile, "p", 0.6, "other") {}
        BudgetLedgerCoordinator.beginDispatch(other)
        var sends = 0
        withContext(priced) {
            val blocked = runCatching { repo.withModelCallBudget("p", 0.41, "VISION", "mock") { sends++ } }
            assertTrue(blocked.exceptionOrNull() is BudgetExceededException)
            repo.withModelCallBudget("p", 0.4, "VISION", "mock") { sends++ }
        }
        assertEquals(1, sends)
        assertEquals(1.0, repo.projectBudgetUsageCny("p"), 0.00001)
        assertEquals(0.4, repo.batchCostCny(priced.id), 0.00001)
    }

    @Test
    fun recoveryReleasesOnlyUnsentOrSettledRequestsAndCountsOutstandingBalanceOnce() = runTest {
        val (repo) = buildFixture("reservation_recovery")
        val ledger = repo.costLedgerFile
        val coordinator = BudgetLedgerCoordinator
        val operation = OperationCosts("batch:recover")
        suspend fun previousRequest(sent: Boolean) = withContext(operation) {
            val reservation = coordinator.reserveBudget(ledger, "project", 2.0, "tts") {}
                .copy(processId = "previous", dispatchStarted = sent)
            File("${reservation.ledgerKey}.reservations", "${reservation.id}.json")
                .writeText(Json.encodeToString(reservation))
            reservation
        }
        previousRequest(false)
        val settled = previousRequest(true)
        val partial = previousRequest(true)
        val current = coordinator.reserveBudget(ledger, "project", 1.0, "current") {}
        val entries = listOf(settled.id to 2.0, partial.id to 0.75).map { (id, amount) ->
            ActualCostLedgerEntry(id, 1L, "s", "tts", "tts", "model", "TTS_SYNTHESIS", 1, amount,
                projectId = "project", reservationId = id, operationId = operation.id)
        }
        ledger.writeText(entries.joinToString("\n") { Json.encodeToString(it) })
        repeat(2) {
            val pending = coordinator.reconcile(ledger, entries).single()
            assertEquals(partial.id, pending.id)
            assertEquals(1.25, pending.amountCny, 0.0001)
            assertEquals(setOf(partial.id, current.id), coordinator.pendingReservations(ledger).map { it.id }.toSet())
            assertEquals(4.0, repo.batchCostCny(operation.id), 0.0001)
            assertEquals(5.0, repo.projectBudgetUsageCny("project"), 0.0001)
            assertEquals(2.75, repo.getProjectActualCostCny("project"), 0.0001)
            assertEquals(0.0, repo.projectBudgetUsageCny("other"), 0.0)
        }
    }

    @Test
    fun resumedBatchRejectsOverrunBeforeDispatchAndIgnoresOtherBatches() = runTest {
        val (repo) = buildFixture("batch_isolation")
        val sent = mutableListOf<String>()
        suspend fun submit(id: String, amount: Double) = withContext(OperationCosts(id) + BatchCostLimit(id, 1.0)) {
            repo.withModelCallBudget("same_project", amount, "SCRIPT", "mock") { sent += id }
        }
        submit("first", 0.8)
        submit("second", 1.0)
        val rejected = runCatching { submit("first", 0.21) }
        assertTrue(rejected.exceptionOrNull() is BudgetExceededException)
        submit("first", 0.2)
        assertEquals(listOf("first", "second", "first"), sent)
        assertEquals(1.0, repo.batchCostCny("first"), 0.0001)
        assertEquals(1.0, repo.batchCostCny("second"), 0.0001)
        assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
    }

    @Test
    fun comicNestedApprovalAndRestartKeepFrozenSpendAndPendingReservations() = runTest {
        val (repo) = buildFixture("comic_resume")
        val file = ComicBatchCoordinator.prepareManifestAt(File(testRootDir, "comic.json"),
            ComicBatchJobMetadata(projectId = "book", maxBudgetCny = 2.0,
                chapters = listOf(ComicBatchChapterInput(1, "夜雨", "天亮了。"))))
        val meta = checkNotNull(ComicBatchCoordinator.readJobPayload(file))
        val id = meta.batchId
        val (approved, carried) = ComicBatchCoordinator.admitBudget(file, meta, 2.0, repo.batchCostCny(id), 0.7) {
            assertEquals(0.7, it, 0.00001)
        }
        var sent = 0
        withContext(OperationCosts(id) + BatchCostLimit(id, 2.0, carried)) {
            withContext(OperationCosts("approval", maxCostCny = 0.5)) {
                repo.withModelCallBudget("book", 0.5, "SCRIPT", "mock") { sent++ }
            }
        }
        assertEquals(0.5, repo.batchCostCny("approval"), 0.00001)
        assertEquals(0.5, repo.batchCostCny(id), 0.00001)
        assertEquals(1, repo.clearActualCostLedger())
        val (reopened) = buildFixture("comic_resume")
        val (_, frozen) = ComicBatchCoordinator.admitBudget(file, approved, 2.0, reopened.batchCostCny(id), 0.2) {
            assertEquals(1.2, it, 0.00001)
        }
        assertEquals(0.7, frozen, 0.00001)
        withContext(OperationCosts(id) + BatchCostLimit(id, 2.0, frozen)) {
            withContext(OperationCosts("pending")) {
                val reservation = BudgetLedgerCoordinator.reserveBudget(reopened.costLedgerFile, "book", 0.3, "vision") {}
                BudgetLedgerCoordinator.beginDispatch(reservation)
            }
            reopened.withModelCallBudget("book", 0.5, "IMAGE", "mock") { sent++ }
            val rejected = runCatching { reopened.withModelCallBudget("book", 0.01, "IMAGE", "mock") { sent++ } }
            assertTrue(rejected.exceptionOrNull() is BudgetExceededException)
        }
        assertEquals(2, sent)
        assertEquals(1.3, reopened.batchCostCny(id), 0.00001)
        assertEquals(0.3, reopened.batchCostCny("pending"), 0.00001)
    }

    @Test
    fun clearingDetailsKeepsBatchProjectAndMonthlySpendAcrossReopen() = runTest {
        val (repo) = buildFixture("clear_resume")
        val batch = OperationCosts("resume") + BatchCostLimit("resume", 100.0)
        var sent = 0
        withContext(batch) {
            repo.withModelCallBudget("p", 80.0, "SCRIPT", "private-model") { sent++ }
            assertEquals(1, repo.clearActualCostLedger())
            assertTrue(repo.readActualCostLedgerEntries().isEmpty())
            assertFalse(repo.costLedgerFile.readText().contains("private-model"))
            assertTrue(runCatching { repo.withModelCallBudget("p", 30.0, "SCRIPT", "m") { sent++ } }
                .exceptionOrNull() is BudgetExceededException)
        }
        val (reopened) = buildFixture("clear_resume")
        assertEquals(0, reopened.clearActualCostLedger())
        assertEquals(80.0, reopened.batchCostCny("resume"), 0.0)
        assertEquals(80.0, reopened.getProjectActualCostCny("p"), 0.0)
        assertTrue(runCatching { BatchCostLimit("resume", 100.0).checkNext(reopened, 30.0, "resume") }
            .exceptionOrNull() is BudgetExceededException)
        for (monthly in listOf(false, true)) {
            reopened.configStore.saveCostGovernanceConfig(CostGovernanceConfig(hardStopEnabled = true,
                monthlyBudgetCapCny = if (monthly) 100.0 else 0.0, projectBudgetCapCny = if (monthly) 0.0 else 100.0))
            val id = if (monthly) "other" else "p"
            assertTrue(runCatching { reopened.withModelCallBudget(id, 30.0, "SCRIPT", "m") { sent++ } }
                .exceptionOrNull() is BudgetExceededException)
            reopened.assertWithinBudget(id, 20.0, "exact")
        }
        assertEquals(1, sent)
    }

    @Test
    fun pausedWorkerCannotSpendClearedCostsAgainAfterRestart() = runTest {
        val (repo) = buildFixture("paused_budget")
        val work = "auto_produce_project_p"
        val root = File(repo.sidecarRootDir, "workers")
        val ids = listOf("done", "next")
        withContext(OperationCosts("batch:$work")) {
            repo.withModelCallBudget("p", 80.0, "SCRIPT", "m") { Unit }
        }
        WorkerCheckpointStore(root).save(WorkerCheckpoint(work, BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
            projectId = "p", episodeIds = ids, completedEpisodeIds = listOf("done"), paused = true,
            lastStage = "已手动暂停", accumulatedCostCny = 80.0, carriedCostCny = 0.0, maxBudgetCny = 100.0))
        assertEquals(1, repo.clearActualCostLedger())
        var sent = 0
        repeat(2) {
            val store = WorkerCheckpointStore(root)
            val saved = checkNotNull(store.load(work))
            assertTrue(saved.paused)
            store.save(saved.copy(paused = false))
            val (reopened) = buildFixture("paused_budget")
            BatchGenerationWorker.runAutoProduceProjectWithCheckpoint(
                projectId = "p", episodeIds = ids, maxBudgetCny = 100.0, checkpointStore = store, workName = work,
                perRequestBudgetGuard = true, readBatchCostCny = { reopened.batchCostCny(it) },
                produceEpisode = { episode, _, _, _ ->
                    assertEquals("next", episode)
                    runCatching {
                        reopened.withModelCallBudget("p", 30.0, "SCRIPT", "m") { sent++ }
                        error("unexpected dispatch")
                    }
                })
            val paused = checkNotNull(store.load(work))
            assertTrue(paused.paused)
            assertEquals(80.0, paused.accumulatedCostCny, 0.0)
            assertEquals(0, reopened.clearActualCostLedger())
        }
        assertEquals(0, sent)
    }

    @Test
    fun trashBetweenReservationAndDispatchStopsProductionUntilRestored() = runTest {
        val (repo) = buildFixture("trash_gate")
        val store = repo.projectLifecycleStore(context.filesDir)
        val id = UUID.randomUUID().toString()
        val episode = insertMediaShot(id).episodeId
        var sent = 0
        try {
            val stopped = runCatching {
                repo.withMediaBudgetReservation(id, 1.0, "IMAGE", beforeDispatch = { store.softDeleteProject(id) }) { sent++ }
            }
            assertTrue(stopped.exceptionOrNull() is BudgetExceededException)
            assertTrue(repo.isProjectTrashed(id))
            assertEquals(id, BatchGenerationWorker.trashedWorkOwner(repo, id, ""))
            assertEquals(id, BatchGenerationWorker.trashedWorkOwner(repo, "", episode))
            assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
            assertTrue(runCatching { repo.withModelCallBudget(id, 1.0, "SCRIPT", "m") { sent++ } }.isFailure)
            assertEquals(0, sent)
            store.restoreProject(id)
            assertNull(BatchGenerationWorker.trashedWorkOwner(repo, "", episode))
            repo.withModelCallBudget(id, 1.0, "SCRIPT", "m") { sent++ }
            assertEquals(1, sent)
        } finally { store.purgeRecord(id) }
    }

    @Test
    fun oldVideoJournalCannotReleaseAnAcceptedTaskOrChargeTwiceAfterInterruptedCleanup() = runTest {
        val (repo) = buildFixture("accepted_legacy")
        val shot = insertMediaShot("accepted_legacy").copy(providerId = VideoProviderType.SEEDANCE.id,
            status = ShotStatus.POLLING, remoteTaskId = "known")
        repo.dao.upsertShot(shot.toEntity())
        val item = withContext(OperationCosts("batch:video")) {
            BudgetLedgerCoordinator.reserveBudget(repo.costLedgerFile, shot.projectId, 1.8, "视频生成", shot.id) {}
        }.copy(processId = "old-process", dispatchStarted = true)
        val journal = File("${item.ledgerKey}.reservations", "${item.id}.json")
        journal.writeText(Json.encodeToString(item))
        assertEquals("known", repo.pendingModelCharges().single().acceptedTaskId)
        assertTrue(repo.reconcileModelCharge(item.id, false).isFailure)
        assertTrue(repo.reconcileModelCharge(item.id, true).isSuccess)
        journal.writeText(Json.encodeToString(item))
        val (reopened) = buildFixture("accepted_legacy")
        assertTrue(reopened.reconcileModelCharge(item.id, true).isFailure)
        assertEquals(1.8, reopened.batchCostCny("batch:video"), 0.00001)
        assertEquals("known", reopened.dao.getShot(shot.id)?.remoteTaskId)
        assertFalse(journal.exists())
    }

    @Test
    fun lostVideoResponseCanOnlyBeResolvedAfterDispatchAndOriginalIdResumesWithoutNewPost() = runBlocking {
        var posts = 0
        var polls = 0
        val adapter = object : VideoModelAdapter {
            override val providerType = VideoProviderType.SEEDANCE
            override suspend fun submitTask(config: VideoModelConfig, request: VideoGenerationRequest): VideoTaskSubmission {
                posts++
                throw java.io.IOException("response lost")
            }
            override suspend fun pollStatus(config: VideoModelConfig, submission: VideoTaskSubmission): VideoTaskStatusResult {
                assertEquals("original", submission.taskId)
                polls++
                throw java.io.IOException("offline")
            }
            override suspend fun testConnection(config: VideoModelConfig) = error("not used")
        }
        val (repo, coordinator) = buildFixture("lost_video", adapter)
        val shot = insertMediaShot("lost_video").copy(providerId = adapter.providerType.id)
        db.dramaDao().upsertShot(shot.toEntity())
        repo.configStore.saveProviderConfig(VideoModelConfig(providerType = adapter.providerType,
            apiKey = "fake", modelName = "test", enabled = true, pollIntervalMs = 1L, maxPollAttempts = 1))
        assertTrue(coordinator.generateShot(shot.id, enableFailover = false).isFailure)
        val first = repo.pendingModelCharges().single()
        assertTrue(coordinator.generateShot(shot.id).isFailure)
        assertEquals(1, posts)
        assertTrue(repo.reconcileModelCharge(first.id, false).isSuccess)
        assertEquals(0.0, repo.projectBudgetUsageCny(shot.projectId), 0.0)
        assertTrue(coordinator.generateShot(shot.id, enableFailover = false).isFailure)
        val pending = repo.pendingModelCharges().single()
        val (reopened, resumed) = buildFixture("lost_video", adapter)
        assertTrue(reopened.reconcileModelCharge(pending.id, true, "original").isSuccess)
        assertTrue(reopened.reconcileModelCharge(pending.id, true).isFailure)
        assertEquals(pending.amountCny, reopened.projectBudgetUsageCny(shot.projectId), 0.00001)
        assertTrue(resumed.generateShot(shot.id, enableFailover = false).isFailure)
        assertEquals(2, posts)
        assertTrue(polls > 0)
    }

    private fun scriptReply(name: String): MockResponse {
        val payload = if (name == "拆集") {
            """{"episodes":[{"episodeTitle":"归航","characters":[{"name":"船长"}],"scenes":[{"name":"码头"}],"shots":[{"visualPrompt":"画面拆集","characterName":"船长","sceneName":"码头"}]}]}"""
        } else {
            """{"episodes":[{"title":"$name","shots":[{"visualPrompt":"画面$name"}]}]}"""
        }
        return MockResponse().setBody("""{"choices":[{"message":{"content":${Json.encodeToString(payload)}}}]}""")
    }

    private suspend fun rejectScriptInsert(work: suspend () -> Unit) {
        val sql = db.openHelper.writableDatabase
        sql.execSQL("""CREATE TRIGGER reject_script BEFORE INSERT ON storyboard_shots
            BEGIN SELECT RAISE(ABORT, 'reject_script'); END""")
        try {
            val failure = runCatching { work() }.exceptionOrNull()
            assertTrue("Expected Room insert to fail: $failure", generateSequence(failure) { it.cause }
                .any { it.message.orEmpty().contains("reject_script") })
        } finally {
            sql.execSQL("DROP TRIGGER reject_script")
        }
    }

    private fun scriptFiles() = File(context.filesDir, "script_resume").walkTopDown()
        .filter { it.isFile && it.extension == "json" }.toList()

    @Test
    fun legacyLocalBibleRefreshStaysOfflineAndNewSourceUsesGroundedModelNamesOnce() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repo) = buildFixture("bible_refresh")
            repo.saveLlmConfig(LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "fake"))
            val text = "之前说过的事。\n她叫姜秀妍。"
            val label = "第1章正文[0,${text.length})"
            val marker = "【来源：$label · ${text.encodeUtf8().sha256().hex().take(24)}】"
            val notes = """
                手写设定：序章在冬季。

                【本地规则提取】仅识别部分人物、场景和摘录，请核对原著。
                【作品】《回程》
                【题材风格参考，非原著设定】长篇小说：长篇小说写实电影世界观，自然光影与连贯叙事节奏
                【核心人物】之前
                【核心设定与主线】【$label】 之前说过的事。 她叫姜秀妍。
                【提取人物】之前
                ${marker}（本地规则）

                手写补充：请保留。
            """.trimIndent()
            val project = DramaProject("bible", "回程", DramaGenre.NOVEL_GENERAL, "梗概", storyBibleNotes = notes)
            val original = CharacterAsset("manual", project.id, "之前", "手工设置", "蓝衣", "白鞋")
            repo.dao.upsertProject(project.toEntity())
            repo.saveCharacter(original)
            repo.dao.upsertEpisodes(listOf(
                Episode("a", project.id, 1, "初见", "", sourceNovelText = text).toEntity(),
                Episode("b", project.id, 2, "重逢", "", sourceNovelText = "信封上的署名是温澜。").toEntity()
            ))
            val answer = "【核心人物】温澜（记者、旧友）、江月（未出现）\n【时代与世界观】现代"
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":${Json.encodeToString(answer)}}}]}"""))
            server.enqueue(MockResponse().setResponseCode(500))
            assertTrue(repo.storyBibleCoverage(project.id).contains("待本地重提"))
            assertEquals(1 to 0, repo.extractStoryBibleFromNovel(project.id).getOrThrow())
            assertEquals(0, server.requestCount)
            assertEquals(0.0, repo.projectBudgetUsageCny(project.id), 0.00001)
            val refreshed = checkNotNull(repo.dao.getProject(project.id)).storyBibleNotes
            assertTrue(refreshed, refreshed.contains("【核心人物】姜秀妍"))
            assertFalse(refreshed, refreshed.contains("【提取人物】之前"))
            assertTrue(refreshed.startsWith("手写设定：序章在冬季。"))
            assertTrue(refreshed.endsWith("手写补充：请保留。"))
            assertEquals(original.toEntity(), repo.dao.getCharacter(original.id))
            assertEquals(1 to 0, repo.extractStoryBibleFromNovel(project.id).getOrThrow())
            assertEquals(setOf("之前", "姜秀妍", "温澜"), repo.dao.getCharacters(project.id).map { it.name }.toSet())
            assertTrue(repo.storyBibleCoverage(project.id).contains("待补齐：无"))
            assertEquals(0 to 0, repo.extractStoryBibleFromNovel(project.id).getOrThrow())
            assertEquals(1, server.requestCount)
            val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8()
            assertFalse(request.contains("姜秀妍"))
            assertTrue(request.contains("温澜"))
            assertTrue(repo.projectBudgetUsageCny(project.id) > 0.0)
        }
    }

    @Test
    fun chapterRoomRollbackPreservesOldShotsAndReusesOnlyTheMatchingPaidResponse() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            for (name in listOf("原版", "改稿", "再生成", "多余请求")) server.enqueue(scriptReply(name))
            val (repo) = buildFixture("chapter_room")
            val old = insertMediaShot("chapter_room")
            repo.configStore.saveLlmConfig(LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "fake"))
            val before = repo.dao.getEpisodeShots(old.episodeId)
            suspend fun adapt(repository: DramaRepository, feedback: String = "") =
                repository.adaptImportedChapterFaithfully(old.episodeId, 4, feedback).getOrThrow().single().visualPrompt
            rejectScriptInsert { adapt(repo) }
            assertEquals(before, repo.dao.getEpisodeShots(old.episodeId))
            assertEquals(1, server.requestCount)
            val original = scriptFiles().single()
            assertTrue(original.readText().contains("画面原版"))
            rejectScriptInsert { adapt(buildFixture("chapter_room").first, "改为近景") }
            assertEquals(before, repo.dao.getEpisodeShots(old.episodeId))
            assertEquals(2, server.requestCount)
            assertEquals(2, scriptFiles().size)
            val (reopened) = buildFixture("chapter_room")
            val charged = reopened.projectBudgetUsageCny(old.projectId)
            assertTrue(charged > 0.0)
            assertEquals("画面原版", adapt(reopened))
            assertEquals(2, server.requestCount)
            assertEquals(charged, reopened.projectBudgetUsageCny(old.projectId), 0.00001)
            assertFalse(original.exists())
            assertTrue(scriptFiles().single().readText().contains("画面改稿"))
            assertEquals("画面再生成", adapt(reopened))
            assertEquals(3, server.requestCount)
            reopened.deleteProject(old.projectId)
            assertTrue(scriptFiles().isEmpty())
        }
    }

    @Test
    fun singleRequestScriptsSurviveInsertFailureAcrossRepositoryReopen() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val name = "append_room"
            val (repo) = buildFixture(name)
            repo.configStore.saveLlmConfig(LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "fake"))
            val id = insertMediaShot(name).projectId
            val operations = listOf<suspend (DramaRepository) -> Episode>(
                { it.generateScriptAndStoryboard(id, "沿江夜航", 1, 1).episodes.single() },
                { it.generateNextEpisode(id).getOrThrow() },
                { it.importNovelAndSplitEpisodes(id, "清晨，船已到岸。", 1).getOrThrow().single() }
            )
            server.enqueue(scriptReply("新作"))
            server.enqueue(scriptReply("续写"))
            server.enqueue(scriptReply("拆集"))
            server.enqueue(scriptReply("多余请求"))
            for ((index, operation) in operations.withIndex()) {
                val old = repo.dao.getProjectEpisodes(id)
                rejectScriptInsert { operation(buildFixture(name).first) }
                assertEquals(old, repo.dao.getProjectEpisodes(id))
                assertEquals(1, scriptFiles().size)
                val saved = operation(buildFixture(name).first)
                val expected = listOf("新作", "续写", "拆集")[index]
                val shot = repo.dao.getEpisodeShots(saved.id).single()
                assertEquals("画面$expected", shot.visualPrompt)
                if (expected == "拆集") {
                    assertEquals("归航", saved.title)
                    assertEquals(repo.dao.getScenes(id).single().id, shot.sceneId)
                    assertTrue(shot.characterIdsJson.contains(repo.dao.getCharacters(id).single().id))
                }
                assertEquals(index + 1, server.requestCount)
                assertTrue(scriptFiles().isEmpty())
            }
        }
    }

    @Test
    fun permanentComicDeletionRetriesPrivateCheckpointsAndExcludesOnlyItsOwnHistory() = runBlocking {
        val (repo) = buildFixture("comic_purge")
        val removed = insertMediaShot("remove_book").projectId
        val retained = insertMediaShot("keep_book").projectId
        val store = ComicBookStore(context.filesDir)
        val exclusive = writeComicTestPng(store.panelImageFile(removed, "ch", "a"))
        val shared = writeComicTestPng(store.panelImageFile(removed, "ch", "b"))
        val original = store.saveChapter(ComicChapter("ch", removed, 1, "雨", panels = listOf(
            ComicPanel("a", 0, visualPrompt = "雨", imagePath = exclusive.path),
            ComicPanel("b", 1, visualPrompt = "雪", imagePath = shared.path))))
        store.updateContinuity(original, "雪夜")
        val bibles = ComicBibleStore(context.filesDir)
        bibles.saveBible(ComicBibleState(retained, characters = listOf(
            ComicCharacterBibleEntry("甲", frontPortraitPath = shared.path))))
        val recovery = File(context.filesDir, "agent_comics/.candidate_resume")
        recovery.writeText("unavailable")
        repo.deleteProject(removed)
        assertNull(repo.dao.getProject(removed))
        assertTrue(repo.pendingDeletionCleanup.value)
        assertTrue(shared.isFile && exclusive.isFile)
        assertTrue(recovery.delete())
        val stale = File(recovery, "$removed/ch/a/manifest.json").apply { parentFile!!.mkdirs(); writeText("old") }
        val live = File(recovery, "$retained/ch/a/manifest.json").apply { parentFile!!.mkdirs(); writeText("live") }
        repo.retryDeletionCleanup()
        assertFalse(repo.pendingDeletionCleanup.value)
        assertFalse(exclusive.exists())
        assertFalse(stale.exists())
        assertTrue(shared.isFile)
        assertEquals("live", live.readText())
        assertEquals(shared.path, bibles.loadBible(retained)?.characters?.single()?.frontPortraitPath)
    }

    @Test
    fun permanentDeletionRetriesAllCheckpointRootsWithoutDeletingOtherProjects() = runBlocking {
        val name = "checkpoint_cleanup"
        val (repo) = buildFixture(name)
        val removed = insertMediaShot("delete_draft").projectId
        val retained = insertMediaShot("keep_draft").projectId
        val primary = repo.scriptCheckpointRoot()
        assertEquals(context.filesDir, primary)
        assertTrue(repo.sidecarRootDir.canonicalFile != primary.canonicalFile)
        val roots = listOf(primary, repo.sidecarRootDir, context.cacheDir)
        fun seed(root: File, id: String): File {
            val bucket = id.encodeUtf8().sha256().hex().take(24)
            return File(root, "script_resume/$bucket/draft.json").apply {
                parentFile!!.mkdirs()
                writeText(id)
            }
        }
        val drafts = roots.map { seed(it, removed) }
        val other = roots.map { seed(it, retained) }
        repo.projectLifecycleStore(primary).softDeleteProject(removed)
        repo.retryDeletionCleanup()
        assertTrue(repo.isProjectTrashed(removed))
        assertTrue(drafts.all { it.isFile })
        // Make the second root inaccessible, without relying on Unix permissions in CI.
        val parent = File(repo.sidecarRootDir, "script_resume")
        val backup = File(repo.sidecarRootDir, "saved_drafts")
        assertTrue(parent.renameTo(backup))
        parent.writeText("blocked")
        repo.deleteProject(removed)
        assertNull(repo.dao.getProject(removed))
        assertTrue(repo.pendingDeletionCleanup.value)
        assertFalse(drafts.first().exists())
        assertTrue(drafts.last().exists())
        assertTrue(parent.delete())
        assertTrue(backup.renameTo(parent))
        val (reopened) = buildFixture(name)
        reopened.retryDeletionCleanup()
        assertFalse(reopened.pendingDeletionCleanup.value)
        assertTrue(drafts.none { it.exists() })
        assertTrue(other.all { it.readText() == retained })
        reopened.deleteProject(retained)
        assertTrue(other.none { it.exists() })
    }

    @Test
    fun agedChapterCheckpointSurvivesCleanupAndReopenWithoutRepeatingPaidChunk() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "fake")
            val project = DramaProject(id = "resume_fake", title = "旧雨", genre = DramaGenre.ANCIENT_MYSTERY, logline = "旧雨")
            val text = "前段江畔旧雨。".repeat(200) + "\n" + "后段山间清风。".repeat(200)
            for (name in listOf("甲", "乙", "丙")) {
                val payload = """{"storyMemorySummary":"记忆$name","characters":[{"name":"林掌柜"}],"scenes":[{"name":"河堤"}],"episodes":[{"shots":[{"visualPrompt":"画面$name","characterName":"林掌柜","sceneName":"河堤"}]}]}"""
                server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":${Json.encodeToString(payload)}}}]}"""))
            }
            var checks = 0
            suspend fun adapt(repo: DramaRepository) = withContext(ScriptRequestBudget(context.cacheDir) { _, _, _, send ->
                if (++checks == 2) throw BudgetExceededException("pause")
                send()
            }) {
                repo.withScriptBilling(project.id) {
                    repo.scriptGenerator.adaptNovelChapterFaithfully(config, project, 1, "旧雨", text, budgetGate = { _, _ -> })
                }
            }
            val (repo) = buildFixture("aged_checkpoint")
            assertTrue(runCatching { adapt(repo) }.exceptionOrNull() is BudgetExceededException)
            assertEquals(1, server.requestCount)
            val managedRoot = File(context.filesDir, "script_resume")
            val checkpoint = managedRoot.walkTopDown().single { it.isFile && it.extension == "json" }
            assertEquals(managedRoot, checkpoint.parentFile?.parentFile)
            assertTrue(checkpoint.setLastModified(1L))
            val stale = File(repo.sidecarRootDir, "theater_cache/old.tmp").apply { writeText("stale"); setLastModified(1L) }
            val legacy = File(context.cacheDir, "script_resume/${checkpoint.name}")
            legacy.parentFile!!.mkdirs()
            assertTrue(checkpoint.renameTo(legacy))
            val oldCache = File(repo.sidecarRootDir, "theater_cache/script_resume/${checkpoint.name}")
            legacy.copyTo(oldCache)
            assertTrue(oldCache.setLastModified(1L))
            repo.cleanupOrphanedStorage().getOrThrow()
            assertFalse(stale.exists())
            assertTrue(oldCache.exists())
            val (reopened) = buildFixture("aged_checkpoint")
            reopened.scriptCheckpointRoot()
            assertFalse(legacy.exists())
            // The old flat cache has no project ID. Move it intact, then match by request digest on resume.
            val migrated = File(managedRoot, checkpoint.name)
            assertTrue(migrated.isFile)
            reopened.cleanupOrphanedStorage().getOrThrow()
            val result = adapt(buildFixture("aged_checkpoint").first)
            assertEquals(listOf("画面甲", "画面乙"), result.shots.map { it.visualPrompt })
            assertEquals(2, server.requestCount)
            assertFalse(checkpoint.exists())
            assertFalse(migrated.exists())
        }
    }

    private suspend fun insertMediaShot(projectId: String, remoteVideoUrl: String = ""): StoryboardShot {
        val project = DramaProject(
            id = projectId,
            title = "Media budget",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "Media budget fixture"
        )
        val episode = Episode(
            id = "${projectId}_episode",
            projectId = projectId,
            episodeNumber = 1,
            title = "Episode",
            synopsis = "Media budget fixture"
        )
        val shot = StoryboardShot(
            id = "${projectId}_shot",
            projectId = projectId,
            episodeId = episode.id,
            shotIndex = 1,
            visualPrompt = "A person talking",
            dialogue = if (remoteVideoUrl.isBlank()) "" else "Hello",
            narration = if (remoteVideoUrl.isBlank()) "字".repeat(500) else "",
            remoteVideoUrl = remoteVideoUrl
        )
        db.dramaDao().apply {
            upsertProject(project.toEntity())
            upsertEpisode(episode.toEntity())
            upsertShot(shot.toEntity())
        }
        return shot
    }

    private suspend fun configureMockImage(store: SecureConfigStore, server: MockWebServer) {
        store.saveImageConfig(
            ImageModelConfig(
                providerType = ImageProviderType.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString(),
                apiKey = "test-image-key"
            )
        )
    }

    private class PausedMediaResponse(
        private val submitPath: String,
        private val response: MockResponse,
        private val resultPath: String? = null,
        private val resultResponse: MockResponse = MockResponse().setResponseCode(404)
    ) : Dispatcher() {
        val requestReceived = CompletableDeferred<Unit>()
        val sendResponse = CountDownLatch(1)

        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
            submitPath -> {
                requestReceived.complete(Unit)
                if (sendResponse.await(10, TimeUnit.SECONDS)) response else MockResponse().setResponseCode(504)
            }
            resultPath -> resultResponse
            else -> MockResponse().setResponseCode(404)
        }
    }

    @Test
    fun regenerationCannotOverwriteAnEditOrTaskAcceptedWhileWaiting() = runTest {
        val (repo) = buildFixture("regeneration_race")
        val original = insertMediaShot("regeneration_race")
        for (changed in listOf(original.copy(visualPrompt = "other editor"),
            original.copy(status = ShotStatus.SUBMITTING),
            original.copy(status = ShotStatus.POLLING, providerId = VideoProviderType.KLING.id, remoteTaskId = "accepted"))) {
            repo.dao.upsertShot(original.toEntity())
            val regenerator = RepositoryShotMediaRegenerator(repo) { repo.dao.upsertShot(changed.toEntity()) }
            val result = regenerator.regenerateShotMedia(original.projectId, original.id, "image", "overwrite", true)
            assertFalse(result.succeeded)
            assertFalse(result.promptApplied)
            assertEquals(changed.toEntity(), repo.dao.getShot(original.id))
        }
        assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
    }

    @Test
    fun samePriceShotOrModelChangeStopsBeforeDispatchAndReleasesPreparedReservation() = runTest {
        val (repo) = buildFixture("planned_media")
        val shot = insertMediaShot("planned_media")
        val image = repo.resolveImageConfigForProject(shot.projectId)
        val plan = MediaGenerationPlan(listOf(shot), image = image) {}
        withContext(plan) {
            repo.dao.upsertShot(shot.copy(visualPrompt = "changed at same timestamp").toEntity())
            assertTrue(repo.generateShotKeyframe(shot.id).exceptionOrNull()?.message.orEmpty().contains("重新核价"))
            assertTrue(runCatching { repo.generateAllShotsInEpisode(shot.episodeId) }.isFailure)
            repo.dao.upsertShot(shot.toEntity())
            repo.configStore.saveImageConfig(image.copy(modelName = "same-cost-model"))
            assertTrue(repo.generateShotKeyframe(shot.id).exceptionOrNull()?.message.orEmpty().contains("生图模型"))
        }
        var sent = false
        val refused = runCatching {
            repo.withMediaBudgetReservation(shot.projectId, 0.15, "test", beforeDispatch = {
                error("model changed")
            }) { sent = true }
        }
        assertTrue(refused.isFailure)
        assertFalse(sent)
        assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
        assertTrue(repo.readActualCostLedgerEntries().isEmpty())
    }

    @Test
    fun `portrait and TTS calls count each others in flight cost before the ledger append`() = runBlocking {
        // A portrait costs 0.15 and the 500-character narration costs 0.06. Either fits alone.
        for (imageFirst in listOf(true, false)) {
            MockWebServer().use { server ->
                server.start()
                val (repository) = buildFixture("media_concurrency_$imageFirst")
                val shot = insertMediaShot("media_concurrency_$imageFirst")
                val character = CharacterAsset(
                    id = "${shot.projectId}_character",
                    projectId = shot.projectId,
                    name = "Lin",
                    roleTag = "Lead",
                    appearancePrompt = "Short hair",
                    wardrobePrompt = "Plain shirt"
                )
                db.dramaDao().upsertCharacter(character.toEntity())
                configureMockImage(repository.configStore, server)
                repository.configStore.saveTtsConfig(
                    TtsModelConfig(
                        providerType = TtsProviderType.OPENAI_COMPAT_TTS,
                        baseUrl = server.url("/v1").toString(),
                        apiKey = "test-tts-key"
                    )
                )
                repository.configStore.saveCostGovernanceConfig(
                    CostGovernanceConfig(projectBudgetCapCny = 0.20, hardStopEnabled = true)
                )
                val paused = if (imageFirst) {
                    PausedMediaResponse(
                        "/v1/images/generations",
                        MockResponse().setBody(
                            """{"data":[{"b64_json":"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aK1sAAAAASUVORK5CYII="}]}"""
                        )
                    )
                } else {
                    PausedMediaResponse(
                        "/v1/audio/speech",
                        MockResponse().setHeader("Content-Type", "audio/mpeg")
                            .setBody(Buffer().write(byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x01, 0x02, 0x03)))
                    )
                }
                server.dispatcher = paused

                withTimeout(15_000L) {
                    val first = async {
                        if (imageFirst) repository.generateCharacterPortrait(character.id).getOrThrow()
                        else repository.generateShotAudio(shot.id).getOrThrow()
                    }
                    try {
                        paused.requestReceived.await()
                        assertTrue(repository.readActualCostLedgerEntries().isEmpty())
                        val rejection = if (imageFirst) repository.generateShotAudio(shot.id).exceptionOrNull()
                        else repository.generateCharacterPortrait(character.id).exceptionOrNull()
                        assertTrue("Expected budget rejection, got $rejection", rejection is BudgetExceededException)
                        assertEquals(1, server.requestCount)
                    } finally {
                        paused.sendResponse.countDown()
                    }
                    first.await()
                }

                val entry = repository.readActualCostLedgerEntries().single()
                assertEquals(if (imageFirst) "IMAGE_PORTRAIT" else "TTS_SYNTHESIS", entry.action)
                assertEquals(if (imageFirst) 0.15 else 0.06, entry.amountCny, 0.001)
                assertTrue(BudgetLedgerCoordinator.pendingReservations(repository.costLedgerFile).isEmpty())
            }
        }
    }

    @Test
    fun `late image results leave deleted characters and scenes absent and remove the image`() = runBlocking {
        for (portrait in listOf(true, false)) {
            MockWebServer().use { server ->
                server.start()
                val fixture = "deleted_image_target_$portrait"
                val (repository) = buildFixture(fixture)
                val shot = insertMediaShot(fixture)
                val dao = db.dramaDao()
                val character = CharacterAsset("deleted_character", shot.projectId, "Lin", "Lead", "Short hair", "Plain shirt")
                val scene = SceneAsset("deleted_scene", shot.projectId, "Courtyard", "An empty courtyard after rain")
                dao.upsertCharacter(character.toEntity())
                dao.upsertScene(scene.toEntity())
                configureMockImage(repository.configStore, server)
                val paused = PausedMediaResponse(
                    "/v1/images/generations",
                    MockResponse().setBody(
                        """{"data":[{"b64_json":"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aK1sAAAAASUVORK5CYII="}]}"""
                    )
                )
                server.dispatcher = paused

                val error = withTimeout(15_000L) {
                    val generation = async {
                        if (portrait) repository.generateCharacterPortrait(character.id).exceptionOrNull()
                        else repository.generateSceneConceptArt(scene.id).exceptionOrNull()
                    }
                    try {
                        paused.requestReceived.await()
                        if (portrait) repository.deleteCharacter(character.id)
                        else repository.deleteScene(scene.id)
                    } finally {
                        paused.sendResponse.countDown()
                    }
                    generation.await()
                }

                assertTrue("Expected deletion during generation, got $error", error?.message.orEmpty().contains("已被删除"))
                if (portrait) assertNull(dao.getCharacter(character.id))
                else assertNull(dao.getScene(scene.id))
                assertTrue(repository.keyframesDir.walkTopDown().none { it.isFile })
                assertEquals(1, server.requestCount)
                assertEquals(1, repository.readActualCostLedgerEntries().size)
            }
        }
    }

    @Test
    fun lateTurnaroundCannotOverwritePreviousSheetAfterCharacterEdit() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repo) = buildFixture("turnaround_edit")
            val shot = insertMediaShot("turnaround_project")
            val character = CharacterAsset("turnaround", shot.projectId, "Lin", "Lead", "Short hair", "Plain shirt")
            repo.saveCharacter(character)
            val original = repo.turnaroundFileFor(character.id).apply { parentFile!!.mkdirs(); writeText("original") }
            configureMockImage(repo.configStore, server)
            val paused = PausedMediaResponse("/v1/images/generations", MockResponse().setBody(
                """{"data":[{"b64_json":"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aK1sAAAAASUVORK5CYII="}]}"""
            ))
            server.dispatcher = paused
            withTimeout(15_000L) {
                val result = async { repo.generateCharacterTurnaroundSheet(shot.projectId, character.id) }
                try {
                    paused.requestReceived.await()
                    repo.saveCharacter(character.copy(appearancePrompt = "Long hair"))
                } finally {
                    paused.sendResponse.countDown()
                }
                assertTrue(result.await().isFailure)
            }
            assertEquals("original", original.readText())
            assertEquals(listOf(original), repo.characterTurnaroundsDir.listFiles()!!.toList())
            assertEquals("Long hair", repo.dao.getCharacter(character.id)?.appearancePrompt)
            assertEquals(1, repo.readActualCostLedgerEntries().size)
        }
    }

    @Test
    fun `in flight model calls block replay and reconciliation until settlement ends`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val paused = PausedMediaResponse("/chat", MockResponse().setResponseCode(502))
            server.dispatcher = paused
            val (repo) = buildFixture("in_flight_model")
            val http = HttpAdapterSupport(OkHttpClient())
            suspend fun submit() = repo.withModelCallBudget("p", 0.1, "SCRIPT", "m", accepted = { it.isSuccessful }) {
                http.postJson(server.url("/chat").toString(), """{"prompt":"private text"}""", mapOf("Authorization" to "Bearer secret"))
            }
            withTimeout(15_000L) {
                val first = async { submit() }
                try {
                    paused.requestReceived.await()
                    val active = BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).single()
                    assertTrue(active.requestFingerprint.matches(Regex("[0-9a-f]{64}")))
                    assertTrue(repo.pendingModelCharges().isEmpty())
                    assertTrue(repo.reconcileModelCharge(active.id, false).isFailure)
                    assertTrue(runCatching { submit() }.exceptionOrNull() is BudgetExceededException)
                    assertEquals(1, server.requestCount)
                } finally {
                    paused.sendResponse.countDown()
                }
                assertEquals(502, first.await().code)
            }
            val pending = repo.pendingModelCharges().single()
            assertTrue(pending.awaitingReconciliation)
            assertTrue(repo.reconcileModelCharge(pending.id, charged = false).isSuccess)
            assertEquals(0.0, repo.projectBudgetUsageCny("p"), 0.00001)
            // Simulate a crash after receipt fsync but before journal deletion.
            File("${pending.ledgerKey}.reservations", "${pending.id}.json").writeText(Json.encodeToString(pending))
            assertTrue(repo.reconcileModelCharge(pending.id, charged = true).isFailure)
            assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
            assertEquals("MODEL_CONFIRMED_UNCHARGED", repo.readActualCostLedgerEntries().single().action)
        }
    }

    @Test
    fun `reconciliation settles only the remainder of non video reservations and preserves operation`() = runTest {
        val (repo) = buildFixture("model_remainder")
        val ledger = repo.costLedgerFile
        val video = BudgetLedgerCoordinator.reserveBudget(ledger, "p", 5.0, "视频生成", videoShotId = "s") {}
        BudgetLedgerCoordinator.beginDispatch(video)
        assertTrue(repo.reconcileModelCharge(video.id, charged = false).isFailure)
        val item = withContext(OperationCosts("op")) {
            BudgetLedgerCoordinator.reserveBudget(ledger, "p", 0.50, "SCRIPT") {}
        }
        BudgetLedgerCoordinator.beginDispatch(item)
        BudgetLedgerCoordinator.markAwaitingReconciliation(item)
        val partial = ActualCostLedgerEntry(id = "part", timestamp = item.createdAtMs, projectId = "p", shotId = "",
            providerId = "llm", providerName = "LLM", modelName = "m", action = "MODEL_REQUEST", durationSeconds = 0,
            amountCny = 0.20, reservationId = item.id, operationId = "op")
        assertTrue(repo.actualCostLedger.appendWithStatus(partial))
        assertTrue(repo.actualCostLedger.appendWithStatus(partial.copy(id = "copy", historicalCopy = true, operationId = "")))
        assertTrue(runCatching { repo.clearActualCostLedger() }.isFailure)
        assertEquals(0.30, repo.pendingModelCharges().single().amountCny, 0.00001)
        assertTrue(repo.reconcileModelCharge(item.id, charged = true).isSuccess)
        assertTrue(repo.reconcileModelCharge(item.id, charged = true).isFailure)
        assertEquals(0.50, repo.batchCostCny("op"), 0.00001)
        assertEquals(video.id, BudgetLedgerCoordinator.pendingReservations(ledger).single().id)
    }

    @Test
    fun `director retries explicit throttling once and holds ambiguous responses without replay`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repo) = buildFixture("director_billing")
            val profile = AgentModelProfile(id = "test", name = "Test", providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(), modelName = "test-model", apiKeyAlias = "test")
            val client = NovelAgentClient(maxRetries = 1, baseRetryDelayMs = 1L)
            suspend fun plan() = repo.withModelCallBudget("p", 0.02, "DIRECTOR", profile.modelName) {
                client.completeWithTools(profile, "test-key", listOf(AgentLlmMessage("user", "hello")), emptyList())
            }
            server.enqueue(MockResponse().setResponseCode(429))
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}"""))
            assertEquals("ok", plan().content)
            assertEquals(2, server.requestCount)
            assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
            server.enqueue(MockResponse().setResponseCode(502))
            server.enqueue(MockResponse().setBody("broken success"))
            server.enqueue(MockResponse().setResponseCode(401))
            assertTrue(runCatching { plan() }.isFailure)
            assertEquals(3, server.requestCount)
            assertTrue(runCatching { plan() }.exceptionOrNull() is BudgetExceededException)
            assertEquals(3, server.requestCount)
            val first = repo.pendingModelCharges().single()
            assertTrue(repo.reconcileModelCharge(first.id, charged = true).isSuccess)
            assertTrue(runCatching { plan() }.exceptionOrNull() is AgentTransportExhaustedException)
            assertEquals(4, server.requestCount)
            assertEquals(1, BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).size)
            assertEquals(0.04, repo.getProjectActualCostCny("p"), 0.00001)
            assertEquals(0.06, repo.projectBudgetUsageCny("p"), 0.00001)
            assertTrue(repo.reconcileModelCharge(repo.pendingModelCharges().single().id, charged = true).isSuccess)
            // The queued 401 rejects the original POST and releases just that reservation.
            assertTrue(runCatching { plan() }.isFailure)
            assertEquals(5, server.requestCount)
            assertEquals(0.06, repo.projectBudgetUsageCny("p"), 0.00001)
            server.enqueue(MockResponse().setResponseCode(303).addHeader("Location", "/status"))
            server.enqueue(MockResponse().setResponseCode(429))
            server.enqueue(MockResponse().setResponseCode(401))
            assertTrue(runCatching { plan() }.exceptionOrNull() is AgentTransportExhaustedException)
            assertEquals(7, server.requestCount)
            assertEquals(0.08, repo.projectBudgetUsageCny("p"), 0.00001)
        }
    }

    @Test
    fun `image rejection releases the reservation but a forbidden result download retains it`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repo) = buildFixture("image_rejection")
            val shot = insertMediaShot("image_rejection")
            configureMockImage(repo.configStore, server)
            server.enqueue(MockResponse().setResponseCode(403))
            assertTrue(repo.generateShotKeyframe(shot.id).isFailure)
            assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())

            server.enqueue(MockResponse().setBody("""{"data":[{"url":"${server.url("/image.png")}"}]}"""))
            server.enqueue(MockResponse().setResponseCode(403))
            assertTrue(repo.generateShotKeyframe(shot.id).isFailure)
            assertEquals(3, server.requestCount)
            val pending = BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).single()
            assertTrue(pending.dispatchStarted)
            assertEquals(0.15, pending.amountCny, 0.00001)
            assertTrue(repo.readActualCostLedgerEntries().isEmpty())
        }
    }

    @Test
    fun `new hosting URL for the same local audio cannot replay an unresolved lip sync`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repo) = buildFixture("lip_identity")
            val audio = File(testRootDir, "voice.wav").apply { writeText("first") }
            val shot = insertMediaShot("lip_identity", server.url("/input.mp4").toString())
                .copy(localAudioPath = audio.absolutePath)
            repo.dao.upsertShot(shot.toEntity())
            repo.configStore.saveLipSyncConfig(LipSyncModelConfig(providerType = LipSyncProviderType.FAL_LATENTSYNC,
                baseUrl = server.url("/").toString(), apiKey = "test-lip"))
            suspend fun submit(hostedName: String): Result<StoryboardShot> {
                repo.configStore.saveAudioHostConfig(AudioHostConfig(enabled = true,
                    publicUrlOverride = "https://media.example.test/$hostedName.wav"))
                return repo.applyLipSyncToShot(shot.id)
            }
            server.enqueue(MockResponse().setResponseCode(502))
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(MockResponse().setResponseCode(403))
            assertTrue(submit("old").isFailure)
            assertEquals(1, server.requestCount)
            assertTrue(submit("new").exceptionOrNull() is BudgetExceededException)
            assertEquals(1, server.requestCount)
            audio.writeText("other")
            assertTrue(submit("changed").isFailure)
            assertEquals(2, server.requestCount)
            assertEquals(1, repo.pendingModelCharges().size)
        }
    }

    @Test
    fun `missing lip sync status after acceptance keeps its batch reservation`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repo) = buildFixture("lip_poll")
            val shot = insertMediaShot("lip_poll", server.url("/input.mp4").toString())
            repo.configStore.saveLipSyncConfig(LipSyncModelConfig(providerType = LipSyncProviderType.FAL_LATENTSYNC,
                baseUrl = server.url("/").toString(), apiKey = "test-lip"))
            server.enqueue(MockResponse().setBody("""{"request_id":"accepted"}"""))
            server.enqueue(MockResponse().setResponseCode(404))
            val operation = OperationCosts()
            withContext(operation) {
                assertTrue(repo.applyLipSyncToShot(shot.id, server.url("/voice.wav").toString()).isFailure)
            }
            assertEquals(2, server.requestCount)
            assertEquals("POST", server.takeRequest().method)
            assertEquals("GET", server.takeRequest().method)
            assertEquals(0.65, repo.batchCostCny(operation.id), 0.00001)
            assertEquals(0.65, repo.projectBudgetUsageCny(shot.projectId), 0.00001)
            assertEquals(0.0, repo.getProjectActualCostCny(shot.projectId), 0.0)
        }
    }

    @Test
    fun `multi turn retry reuses settled narration at the cap and reserves only the next spoken line`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repo) = buildFixture("speech_resume")
            val shot = insertMediaShot("speech_resume").copy(dialogue = "Hello")
            db.dramaDao().upsertShot(shot.toEntity())
            repo.configStore.saveTtsConfig(TtsModelConfig(providerType = TtsProviderType.DASHSCOPE_COSYVOICE,
                baseUrl = server.url("/api/v1").toString(), apiKey = "test-speech"))
            repo.configStore.saveCostGovernanceConfig(CostGovernanceConfig(projectBudgetCapCny = 0.05, hardStopEnabled = true))
            server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setBody("ID3_mock_audio"))
            server.enqueue(MockResponse().setResponseCode(502))
            assertTrue(repo.generateShotAudio(shot.id).exceptionOrNull() is BudgetExceededException)
            assertEquals(1, server.requestCount)
            assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
            repo.configStore.saveCostGovernanceConfig(CostGovernanceConfig(projectBudgetCapCny = 0.0505, hardStopEnabled = true))
            assertTrue(repo.generateShotAudio(shot.id).isFailure)
            assertEquals(2, server.requestCount)
            assertTrue(server.takeRequest().body.readUtf8().contains(shot.narration))
            assertTrue(server.takeRequest().body.readUtf8().contains(shot.dialogue))
            assertEquals(0.05, repo.readActualCostLedgerEntries().single().amountCny, 0.00001)
            assertEquals(0.0005, BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).single().amountCny, 0.00001)
            assertEquals(shot.toEntity(), db.dramaDao().getShot(shot.id))
        }
    }

    @Test
    fun `CosyVoice retries a rejected emotion once and charges only the accepted POST`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repo) = buildFixture("speech_compat")
            val shot = insertMediaShot("speech_compat")
            repo.configStore.saveTtsConfig(TtsModelConfig(providerType = TtsProviderType.DASHSCOPE_COSYVOICE,
                baseUrl = server.url("/api/v1").toString(), apiKey = "test-speech"))
            server.enqueue(MockResponse().setResponseCode(400))
            server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg")
                .setBody(Buffer().writeUtf8("ID3").write(ByteArray(256))))
            repo.generateShotAudio(shot.id).getOrThrow()
            assertEquals(2, server.requestCount)
            assertTrue(server.takeRequest().body.readUtf8().contains("\"emotion\""))
            assertFalse(server.takeRequest().body.readUtf8().contains("\"emotion\""))
            assertEquals(0.05, repo.readActualCostLedgerEntries().single().amountCny, 0.00001)
            assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
        }
    }

    @Test
    fun `ambiguous compatibility fallback blocks the original speech request without a new reservation`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repo) = buildFixture("speech_ambiguous")
            val shot = insertMediaShot("speech_ambiguous")
            repo.configStore.saveTtsConfig(TtsModelConfig(providerType = TtsProviderType.DASHSCOPE_COSYVOICE,
                baseUrl = server.url("/api/v1").toString(), apiKey = "test-speech"))
            server.enqueue(MockResponse().setResponseCode(400))
            server.enqueue(MockResponse().setResponseCode(502))
            server.enqueue(MockResponse().setResponseCode(403))
            assertTrue(repo.generateShotAudio(shot.id).isFailure)
            val item = repo.pendingModelCharges().single()
            assertTrue(item.requestFingerprint.isNotBlank() && item.attemptFingerprint != item.requestFingerprint)
            val (reopened) = buildFixture("speech_ambiguous")
            assertTrue(reopened.generateShotAudio(shot.id).exceptionOrNull() is BudgetExceededException)
            assertEquals(2, server.requestCount)
            assertEquals(item.id, BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).single().id)
            assertTrue(reopened.reconcileModelCharge(item.id, charged = false).isSuccess)
            assertTrue(reopened.generateShotAudio(shot.id).isFailure)
            assertEquals(3, server.requestCount)
            assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).isEmpty())
        }
    }

    @Test
    fun `CosyVoice download 400 never resubmits accepted speech without emotion`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repo) = buildFixture("speech_download")
            val shot = insertMediaShot("speech_download")
            repo.configStore.saveTtsConfig(TtsModelConfig(providerType = TtsProviderType.DASHSCOPE_COSYVOICE,
                baseUrl = server.url("/api/v1").toString(), apiKey = "test-speech"))
            server.enqueue(MockResponse().setBody("""{"output":{"audio":{"url":"${server.url("/audio.mp3")}"}}}"""))
            server.enqueue(MockResponse().setResponseCode(400))
            server.enqueue(MockResponse().setResponseCode(422))
            assertTrue(repo.generateShotAudio(shot.id).isFailure)
            assertEquals(2, server.requestCount)
            assertEquals("POST", server.takeRequest().method)
            assertEquals("GET", server.takeRequest().method)
            val pending = BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).single()
            assertEquals(0.05, pending.amountCny, 0.00001)
        }
    }

    @Test
    fun `accepted lip sync retains a durable charge when the ledger append fails`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repository) = buildFixture("unsettled_lip_sync")
            val shot = insertMediaShot("unsettled_lip_sync", server.url("/input.mp4").toString())
            val audioUrl = server.url("/voice.wav").toString()
            repository.configStore.saveLipSyncConfig(
                LipSyncModelConfig(
                    providerType = LipSyncProviderType.FAL_LATENTSYNC,
                    baseUrl = server.url("/").toString(),
                    apiKey = "test-lip-sync-key"
                )
            )
            configureMockImage(repository.configStore, server)
            repository.configStore.saveCostGovernanceConfig(
                CostGovernanceConfig(projectBudgetCapCny = 0.70, hardStopEnabled = true)
            )
            val paused = PausedMediaResponse(
                "/fal-ai/latentsync",
                MockResponse().setBody("""{"video":{"url":"${server.url("/output.mp4")}"}}"""),
                "/output.mp4",
                MockResponse().setBody(Buffer().write(com.huangguo.drama.testutil.mp4HeaderFixture(96)))
            )
            server.dispatcher = paused
            val ledger = repository.costLedgerFile

            withTimeout(15_000L) {
                val lipSync = async { repository.applyLipSyncToShot(shot.id, audioUrl) }
                try {
                    paused.requestReceived.await()
                    val keyframe = repository.generateShotKeyframe(shot.id)
                    assertTrue("Expected budget rejection, got $keyframe", keyframe.exceptionOrNull() is BudgetExceededException)
                    assertEquals(1, server.requestCount)
                    // Force a write error after the reservation is created and the vendor receives the request.
                    assertTrue(ledger.mkdir())
                } finally {
                    paused.sendResponse.countDown()
                }
                assertTrue(lipSync.await().getOrThrow().lipSyncedVideoPath.isNotBlank())
            }

            assertTrue(ledger.delete())
            val journal = File("${ledger.canonicalPath}.reservations")
            assertEquals(1, journal.listFiles { file -> file.extension == "json" }?.size)
            val (reopened) = buildFixture("unsettled_lip_sync")
            val pending = BudgetLedgerCoordinator.pendingReservations(reopened.costLedgerFile).single()
            assertEquals(shot.projectId, pending.projectId)
            assertEquals(0.65, pending.amountCny, 0.001)
            assertTrue(reopened.readActualCostLedgerEntries().isEmpty())
            val retry = reopened.generateShotKeyframe(shot.id)
            assertTrue("Expected budget rejection after reopening, got $retry", retry.exceptionOrNull() is BudgetExceededException)
            assertEquals(2, server.requestCount)

            val settledCharge = com.huangguo.drama.domain.model.ActualCostLedgerEntry(
                id = "settled_lip_sync",
                timestamp = System.currentTimeMillis(),
                shotId = shot.id,
                providerId = LipSyncProviderType.FAL_LATENTSYNC.id,
                providerName = "fal",
                modelName = "LatentSync",
                action = "LIP_SYNC",
                durationSeconds = 0,
                amountCny = 0.65,
                projectId = shot.projectId,
                reservationId = pending.id
            )
            assertTrue(reopened.actualCostLedger.appendWithStatus(settledCharge))
            // 账本已落盘、预留尚未清除时，同一笔费用只计算一次。
            reopened.assertWithinBudget(shot.projectId, 0.04, "Settled reservation")

            val (separate) = buildFixture("independent_media_ledger")
            separate.assertWithinBudget(shot.projectId, 0.15, "Independent ledger")
        }
    }

    @Test
    fun `a paid keyframe fails closed when the cost ledger is unreadable or malformed`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val (repository) = buildFixture("unreadable_ledger")
            val shot = insertMediaShot("unreadable_ledger")
            configureMockImage(repository.configStore, server)
            repository.configStore.saveCostGovernanceConfig(
                CostGovernanceConfig(monthlyBudgetCapCny = 1.0, hardStopEnabled = true)
            )
            val ledger = repository.costLedgerFile
            assertTrue(ledger.mkdir())
            server.enqueue(MockResponse().setResponseCode(500))

            val unreadable = repository.generateShotKeyframe(shot.id)
            assertTrue("Expected budget rejection, got $unreadable", unreadable.exceptionOrNull() is BudgetExceededException)
            assertEquals(0, server.requestCount)

            assertTrue(ledger.delete())
            ledger.writeText("{\"truncated\":\n")
            assertTrue(repository.readActualCostLedgerEntries().isEmpty())

            val malformed = repository.generateShotKeyframe(shot.id)
            assertTrue("Expected budget rejection, got $malformed", malformed.exceptionOrNull() is BudgetExceededException)
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `agent approval cannot override either independent hard cap`() = runBlocking {
        val (repository) = buildFixture("isolated_approval")
        val slots = AgentModelSlotStore(File(testRootDir, "agent"))
        val governance = CostGovernanceConfig(monthlyBudgetCapCny = 0.10, hardStopEnabled = true)
        repository.configStore.saveCostGovernanceConfig(governance)
        val approved = runCatching {
            slots.withBudgetHardStopBypassed(repository.configStore) {
                repository.assertWithinBudget("approved", 0.15, "Approved media")
            }
        }
        assertTrue("Agent approval must not bypass the independent monthly cap", approved.exceptionOrNull() is BudgetExceededException)

        val later = runCatching { repository.assertWithinBudget("approved", 0.15, "Later media") }
        assertTrue(later.exceptionOrNull() is BudgetExceededException)
        assertEquals(governance, SecureConfigStore(context).getCostGovernanceConfig())

        val projectOnly = repository.configStore.getCostGovernanceConfig().copy(
            monthlyBudgetCapCny = 0.0,
            projectBudgetCapCny = 0.10,
            hardStopEnabled = true
        )
        repository.configStore.saveCostGovernanceConfig(projectOnly)
        val overProject = runCatching {
            slots.withBudgetHardStopBypassed(repository.configStore) {
                repository.assertWithinBudget("approved", 0.09, "Within project cap")
                repository.assertWithinBudget("approved", 0.15, "Approved project cap")
            }
        }
        assertTrue(overProject.exceptionOrNull() is BudgetExceededException)
        val unrelated = runCatching { repository.assertWithinBudget("unrelated", 0.15, "Unapproved project cap") }
        assertTrue(unrelated.exceptionOrNull() is BudgetExceededException)
    }

    @Test
    fun `concurrent shots hitting budget hard stop cannot overspend via TOCTOU race`() = runBlocking {
        val dao = db.dramaDao()
        val validVideoFile = File(testRootDir, "concurrent_clip.mp4").apply {
            writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture(128))
        }

        val submitCount = AtomicInteger(0)
        val firstSubmitEntered = CompletableDeferred<Unit>()
        val allowFirstSubmitFinish = CompletableDeferred<Unit>()

        val seedanceAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE

            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                val n = submitCount.incrementAndGet()
                if (n == 1) {
                    firstSubmitEntered.complete(Unit)
                    allowFirstSubmitFinish.await()
                }
                return VideoTaskSubmission(
                    taskId = "seedance_task_$n",
                    immediateVideoUrl = videoServer.serve(validVideoFile)
                )
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100,
                videoUrl = videoServer.serve(validVideoFile)
            )

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }

        val (repository, coordinator) = buildFixture("toctou_repo", seedanceAdapter)
        coordinator.setMaxConcurrency(3)

        // Seedance 5s = 0.36 * 5 = 1.80 CNY. Cap = 2.00 CNY -> at most 1 shot allowed.
        repository.configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = videoServer.baseUrl,
                apiKey = "seedance_live_key",
                modelName = "seedance-v1",
                pollIntervalMs = 10L,
                maxPollAttempts = 1,
                enabled = true
            )
        )
        repository.configStore.saveCostGovernanceConfig(
            CostGovernanceConfig(
                monthlyBudgetCapCny = 2.0,
                projectBudgetCapCny = 2.0,
                hardStopEnabled = true
            )
        )

        val project = DramaProject(
            id = "proj_toctou",
            title = "并发预算熔断测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "验证并发分镜无法绕过硬熔断",
            defaultProviderId = VideoProviderType.SEEDANCE.id
        )
        val episode = Episode(
            id = "ep_toctou",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "测试"
        )
        val shots = (1..3).map { idx ->
            StoryboardShot(
                id = "shot_toctou_$idx",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = idx,
                scale = ShotScale.MS,
                cameraMovement = CameraMovement.PUSH_IN,
                visualPrompt = "分镜 $idx 画面",
                dialogue = "",
                durationSeconds = 5,
                providerId = VideoProviderType.SEEDANCE.id
            )
        }
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        shots.forEach { dao.upsertShot(it.toEntity()) }

        val (res1, res2, res3) = withTimeout(15_000L) {
            // Start shot 1 and wait until it is in-flight inside submitTask (before ledger append)
            val job1 = async(Dispatchers.Default) { coordinator.generateShot(shots[0].id) }
            try {
                firstSubmitEntered.await()

                // While shot 1 is still in-flight, launch shots 2 and 3 concurrently
                val job2 = async(Dispatchers.Default) { coordinator.generateShot(shots[1].id) }
                val job3 = async(Dispatchers.Default) { coordinator.generateShot(shots[2].id) }

                val r2 = job2.await()
                val r3 = job3.await()

                // Release shot 1 so it finishes and settles its reservation into the ledger
                allowFirstSubmitFinish.complete(Unit)
                val r1 = job1.await()
                Triple(r1, r2, r3)
            } finally {
                allowFirstSubmitFinish.complete(Unit)
            }
        }

        assertTrue("Expected shot 1 to succeed, got ${res1.exceptionOrNull()}", res1.isSuccess)
        assertTrue("Expected shot 2 to fail with BudgetExceededException", res2.exceptionOrNull() is BudgetExceededException)
        assertTrue("Expected shot 3 to fail with BudgetExceededException", res3.exceptionOrNull() is BudgetExceededException)
        assertEquals("Adapter submitTask must only be invoked once", 1, submitCount.get())

        val totalSpent = repository.getProjectActualCostCny(project.id)
        assertEquals(1.80, totalSpent, 0.001)
        assertTrue(BudgetLedgerCoordinator.pendingReservations(repository.costLedgerFile).isEmpty())
    }

    @Test
    fun `projectId is persisted in ledger entries and survives shot deletion`() = runTest {
        val dao = db.dramaDao()
        val validVideoFile = File(testRootDir, "persist_proj_clip.mp4").apply {
            writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture(128))
        }

        val seedanceAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE

            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission = VideoTaskSubmission(
                taskId = "task_persist_1",
                immediateVideoUrl = videoServer.serve(validVideoFile)
            )

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100,
                videoUrl = videoServer.serve(validVideoFile)
            )

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }

        val (repository, coordinator) = buildFixture("persist_proj_repo", seedanceAdapter)
        repository.configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = videoServer.baseUrl,
                apiKey = "seedance_live_key",
                modelName = "seedance-v1",
                pollIntervalMs = 10L,
                maxPollAttempts = 1,
                enabled = true
            )
        )
        repository.configStore.saveCostGovernanceConfig(
            CostGovernanceConfig(
                monthlyBudgetCapCny = 10.0,
                projectBudgetCapCny = 2.0,
                hardStopEnabled = true
            )
        )

        val project = DramaProject(
            id = "proj_survive_delete",
            title = "删镜保留花费测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "删除分镜后项目累计花费不丢失",
            defaultProviderId = VideoProviderType.SEEDANCE.id
        )
        val episode = Episode(
            id = "ep_survive_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "测试"
        )
        val shot = StoryboardShot(
            id = "shot_to_delete",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            scale = ShotScale.CU,
            cameraMovement = CameraMovement.FIXED,
            visualPrompt = "古风夜雨特写",
            dialogue = "",
            durationSeconds = 5,
            providerId = VideoProviderType.SEEDANCE.id
        )
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())

        val genResult = coordinator.generateShot(shot.id)
        assertTrue("Expected generation success, got ${genResult.exceptionOrNull()}", genResult.isSuccess)

        val entries = repository.readActualCostLedgerEntries()
        assertEquals(1, entries.size)
        assertEquals(project.id, entries.first().projectId)
        assertEquals(episode.id, entries.first().episodeId)
        assertEquals(1.80, entries.first().amountCny, 0.001)

        // Delete the shot from Room completely
        dao.deleteShot(shot.id)

        // Project spend must still be attributed via persisted projectId
        assertEquals(1.80, repository.getProjectActualCostCny(project.id), 0.001)

        // Hard-stop budget check must still enforce cap even after shot deletion
        try {
            repository.assertWithinBudget(project.id, 0.50, "测试追加花费")
            fail("Expected BudgetExceededException after shot deletion")
        } catch (expected: BudgetExceededException) {
            assertTrue(expected.message.orEmpty().contains("项目预算硬熔断"))
        }
    }

    @Test
    fun `LLM budget gate blocks remote calls in LlmScriptGenerator and SingleShotAiRewriter`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"choices":[{"message":{"content":"{}"}}]}""")
        )
        server.start()
        try {
            val baseUrl = server.url("/v1").toString()
            val llmConfig = LlmModelConfig(
                apiKey = "sk-test-budget-gate",
                baseUrl = baseUrl,
                modelName = "deepseek-chat"
            )
            val support = HttpAdapterSupport(OkHttpClient())
            val generator = LlmScriptGenerator(support)
            val rewriter = SingleShotAiRewriter(support)

            val overBudgetGate: suspend (Double, String) -> Unit = { estimatedCost, label ->
                assertTrue("Expected positive estimated cost, got $estimatedCost", estimatedCost > 0.0)
                assertTrue("Expected non-blank label", label.isNotBlank())
                throw BudgetExceededException("预算已超限：$label")
            }

            // 1) LlmScriptGenerator.generateEpisodesAndShots must throw BudgetExceededException and skip HTTP
            try {
                generator.generateEpisodesAndShots(
                    projectId = "proj_llm_1",
                    title = "预算门控测试",
                    genre = DramaGenre.GOD_OF_WAR,
                    premise = "豪门反转短剧测试",
                    characters = emptyList(),
                    episodeCount = 1,
                    shotsPerEpisode = 4,
                    defaultProviderId = VideoProviderType.SEEDANCE.id,
                    llmConfig = llmConfig,
                    budgetGate = overBudgetGate
                )
                fail("Expected BudgetExceededException from generateEpisodesAndShots")
            } catch (expected: BudgetExceededException) {
                assertTrue(expected.message.orEmpty().contains("预算已超限"))
            }

            // 2) LlmScriptGenerator.extractStoryBible must return Result.failure(BudgetExceededException) and skip HTTP
            val bibleResult = generator.extractStoryBible(
                config = llmConfig,
                title = "预算门控测试",
                genre = DramaGenre.ANCIENT_MYSTERY,
                sampledNovelText = "夜雨滂沱，顾沉舟推开府衙大门。",
                budgetGate = overBudgetGate
            )
            assertTrue(bibleResult.isFailure)
            assertTrue(bibleResult.exceptionOrNull() is BudgetExceededException)

            // 3) SingleShotAiRewriter.rewriteShot must return Result.failure(BudgetExceededException) and skip HTTP
            val shot = StoryboardShot(
                id = "shot_rw_1",
                episodeId = "ep_1",
                projectId = "proj_llm_1",
                shotIndex = 1,
                visualPrompt = "雨夜走廊对峙",
                dialogue = "你终于来了。"
            )
            val rewriteResult = rewriter.rewriteShot(
                config = llmConfig,
                context = ShotRewriteContext(
                    projectTitle = "预算门控测试",
                    episodeTitle = "第1集",
                    previousShot = null,
                    currentShot = shot,
                    nextShot = null
                ),
                preset = ShotRewritePreset.CINEMATIC_CAMERA,
                budgetGate = overBudgetGate
            )
            assertTrue(rewriteResult.isFailure)
            assertTrue(rewriteResult.exceptionOrNull() is BudgetExceededException)

            // No remote HTTP request was sent to MockWebServer
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `error message sanitizer strips Bearer Key and api_key secrets before Room persistence`() = runTest {
        val raw = "HTTP 401 failed: Bearer sk-live-bearer-998877, Key fal_live_key_112233, " +
            "url=https://api.example.com/v1?api_key=query_secret_445566&x=1, api_key=inline_secret_778899, " +
            "Authorization: Key header_secret_001122, X-Api-Key: xhdr_secret_334455"
        val sanitized = VideoGenerationCoordinator.sanitizeErrorMessage(raw)

        assertFalse("Bearer token leaked: $sanitized", sanitized.contains("sk-live-bearer-998877"))
        assertFalse("Key token leaked: $sanitized", sanitized.contains("fal_live_key_112233"))
        assertFalse("Query api_key leaked: $sanitized", sanitized.contains("query_secret_445566"))
        assertFalse("Inline api_key leaked: $sanitized", sanitized.contains("inline_secret_778899"))
        assertFalse("Authorization header leaked: $sanitized", sanitized.contains("header_secret_001122"))
        assertFalse("X-Api-Key header leaked: $sanitized", sanitized.contains("xhdr_secret_334455"))
        assertTrue("Expected redaction placeholder in: $sanitized", sanitized.contains("[REDACTED]"))

        // Normal prose with lowercase 'key' must not be corrupted
        val normal = "missing key frame in shot 3"
        assertEquals(normal, VideoGenerationCoordinator.sanitizeErrorMessage(normal))

        // End-to-end check: error written to Room is sanitized & downloadClient has callTimeout configured
        val dao = db.dramaDao()
        val failingAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE

            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                throw AdapterException(
                    httpCode = 401,
                    message = "Rejected Bearer sk-room-leak-12345 Key fal_room_leak_67890 api_key=room_secret_abc"
                )
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = error("unused")

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(false, 401, "Unauthorized", 1L)
        }

        val (repository, coordinator) = buildFixture("sanitize_repo", failingAdapter)
        assertTrue("Expected downloadClient callTimeout > 0", coordinator.downloadClient.callTimeoutMillis > 0)

        repository.configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                apiKey = "seedance_live_key",
                modelName = "seedance-v1",
                enabled = true
            )
        )

        val project = DramaProject(
            id = "proj_sanitize",
            title = "脱敏测试",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "脱敏验证",
            defaultProviderId = VideoProviderType.SEEDANCE.id
        )
        val episode = Episode(
            id = "ep_sanitize",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "测试"
        )
        val shot = StoryboardShot(
            id = "shot_sanitize",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "赛博街头",
            dialogue = "",
            durationSeconds = 5,
            providerId = VideoProviderType.SEEDANCE.id
        )
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())

        val result = coordinator.generateShot(shot.id, enableFailover = false)
        assertTrue(result.isFailure)

        val persisted = dao.getShot(shot.id)
        assertNotNull(persisted)
        assertEquals(ShotStatus.FAILED.name, persisted!!.statusName)
        assertFalse("Persisted errorMessage leaked Bearer", persisted.errorMessage.contains("sk-room-leak-12345"))
        assertFalse("Persisted errorMessage leaked Key", persisted.errorMessage.contains("fal_room_leak_67890"))
        assertFalse("Persisted errorMessage leaked api_key", persisted.errorMessage.contains("room_secret_abc"))
        assertTrue("Persisted errorMessage missing [REDACTED]", persisted.errorMessage.contains("[REDACTED]"))
    }
}
