package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.agent.AgentModelSlotStore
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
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
            cloudTtsService = CloudTtsService(okHttpClient, audioDir),
            lipSyncService = LipSyncService(httpSupport, shotsDir),
            keyframesDir = keyframesDir,
            audioDir = audioDir,
            httpSupport = httpSupport,
            appContext = context
        )
        return repository to coordinator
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
                MockResponse().setBody(Buffer().write(ByteArray(96) { 5 }))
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
    fun `an approved agent budget bypass is isolated from projects outside the approval context`() = runBlocking {
        val (repository) = buildFixture("isolated_approval")
        val slots = AgentModelSlotStore(File(testRootDir, "agent"))
        val governance = CostGovernanceConfig(monthlyBudgetCapCny = 0.10, hardStopEnabled = true)
        repository.configStore.saveCostGovernanceConfig(governance)
        val approvalEntered = CompletableDeferred<Unit>()
        val finishApproval = CompletableDeferred<Unit>()

        withTimeout(15_000L) {
            val approved = async {
                slots.withBudgetHardStopBypassed(repository.configStore) {
                    repository.assertWithinBudget("approved", 0.15, "Approved media")
                    approvalEntered.complete(Unit)
                    finishApproval.await()
                }
            }
            try {
                approvalEntered.await()
                assertEquals(governance, SecureConfigStore(context).getCostGovernanceConfig())
                val unrelated = async(Dispatchers.Default) {
                    runCatching { repository.assertWithinBudget("unrelated", 0.15, "Concurrent media") }
                }.await()
                assertTrue(unrelated.exceptionOrNull() is BudgetExceededException)
            } finally {
                finishApproval.complete(Unit)
            }
            approved.await()
        }

        val later = runCatching { repository.assertWithinBudget("approved", 0.15, "Later media") }
        assertTrue(later.exceptionOrNull() is BudgetExceededException)
        assertEquals(governance, SecureConfigStore(context).getCostGovernanceConfig())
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
