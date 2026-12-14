package com.huangguo.drama.data.remote

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.TakeStorageCleaner
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.VideoQualityInspector
import com.huangguo.drama.media.VideoQualityReport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.huangguo.drama.testutil.VideoDownloadServer
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class Wave9RoutingAndBudgetGuardTest {
    @get:Rule
    val videoServer = VideoDownloadServer()

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File
    private lateinit var shotsDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "wave9_routing_budget_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
        shotsDir = File(testRootDir, "shots").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        db.close()
        testRootDir.deleteRecursively()
    }

    @Test
    fun `VideoQualityInspector scores crisp dynamic frames high and flags blurry or near-static shots`() {
        // Default values on VideoQualityReport preserve backward compatibility
        val passedDefault = VideoQualityReport(passed = true, reason = "ok")
        val failedDefault = VideoQualityReport(passed = false, reason = "bad")
        assertEquals(85, passedDefault.qaScore)
        assertEquals(30, failedDefault.qaScore)
        assertEquals(0.0, passedDefault.sharpnessScore, 1e-6)
        assertTrue(passedDefault.warnings.isEmpty())

        val size = 32
        // 1) Crisp, dynamic, well-exposed frames
        val crispFrames = (0..2).map { frameIdx ->
            DoubleArray(size * size) { idx ->
                val x = idx % size
                val y = idx / size
                val checker = if ((x + y + frameIdx) % 2 == 0) 90.0 else 170.0
                checker + frameIdx * 15.0
            }
        }
        val crisp = VideoQualityInspector.assessFrames(crispFrames, size)
        assertTrue("Expected crisp qaScore >= 85, got ${crisp.qaScore}", crisp.qaScore >= 85)
        assertTrue("Expected crisp sharpness > 15, got ${crisp.sharpnessScore}", crisp.sharpnessScore > 15.0)
        assertTrue("Expected no warnings for crisp dynamic frames: ${crisp.warnings}", crisp.warnings.isEmpty())

        // 2) Blurry / low-gradient frames with healthy motion
        val blurryFrames = (0..2).map { frameIdx ->
            DoubleArray(size * size) { 100.0 + frameIdx * 20.0 }
        }
        val blurry = VideoQualityInspector.assessFrames(blurryFrames, size)
        assertTrue("Expected blurry sharpness < 4.0, got ${blurry.sharpnessScore}", blurry.sharpnessScore < 4.0)
        assertTrue("Expected blurry qaScore < crisp qaScore", blurry.qaScore < crisp.qaScore)
        assertTrue(
            "Expected blur warning in ${blurry.warnings}",
            blurry.warnings.any { it.contains("模糊") || it.contains("清晰度") }
        )

        // 3) Near-static frames (motionDelta ~ 1.5, between 0.8 and 3.0) with sharp edges
        val nearStaticFrames = (0..2).map { frameIdx ->
            DoubleArray(size * size) { idx ->
                val x = idx % size
                val y = idx / size
                val base = if ((x + y) % 2 == 0) 90.0 else 170.0
                base + frameIdx * 1.5
            }
        }
        val nearStatic = VideoQualityInspector.assessFrames(nearStaticFrames, size)
        assertTrue(
            "Expected near-static warning in ${nearStatic.warnings}",
            nearStatic.warnings.any { it.contains("静止") || it.contains("动态") }
        )
    }

    @Test
    fun `generateShot applies project routing overrides passes globalSeed and encodes take note metadata`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)
        val validVideoFile = File(testRootDir, "routed_clip.mp4").apply {
            writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture(128))
        }

        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                apiKey = "seedance_key",
                modelName = "seedance-default",
                defaultResolution = "720p",
                enabled = true
            )
        )
        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.KLING,
                baseUrl = videoServer.baseUrl,
                apiKey = "kling_key",
                modelName = "kling-v1",
                defaultResolution = "720p",
                pollIntervalMs = 10L,
                maxPollAttempts = 1,
                enabled = true
            )
        )

        val project = DramaProject(
            id = "proj_route_1",
            title = "项目路由测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "测试项目路由与随机种子",
            defaultProviderId = VideoProviderType.SEEDANCE.id
        )
        val episode = Episode(
            id = "ep_route_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "测试"
        )
        val shot = StoryboardShot(
            id = "shot_route_1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            scale = ShotScale.MS,
            cameraMovement = CameraMovement.PUSH_IN,
            visualPrompt = "雨夜街道独行",
            dialogue = "",
            durationSeconds = 5,
            providerId = VideoProviderType.SEEDANCE.id
        )
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())

        var capturedConfig: VideoModelConfig? = null
        var capturedRequest: VideoGenerationRequest? = null

        val klingAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.KLING
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                capturedConfig = config
                capturedRequest = request
                return VideoTaskSubmission(
                    taskId = "kling_task_1",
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

        val coordinator = VideoGenerationCoordinator(
            dao = dao,
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(listOf(klingAdapter)),
            httpClient = OkHttpClient(),
            shotsDir = shotsDir,
            circuitBreaker = ProviderCircuitBreaker()
        )
        coordinator.projectVideoRoutingProvider = { projectId ->
            assertEquals(project.id, projectId)
            ProjectModelRoutingConfig(
                projectId = projectId,
                videoProviderId = VideoProviderType.KLING.id,
                videoModelName = "kling-v2-pro",
                videoResolution = "1080p"
            )
        }
        coordinator.shotPromptContextProvider = { _, _, _, _ ->
            ShotPromptContext(globalSeed = 987654321L)
        }

        val result = coordinator.generateShot(shot.id)
        assertTrue("Expected success, got ${result.exceptionOrNull()}", result.isSuccess)
        assertNotNull(capturedConfig)
        assertEquals(VideoProviderType.KLING, capturedConfig!!.providerType)
        assertEquals("kling-v2-pro", capturedConfig!!.modelName)
        assertEquals("1080p", capturedConfig!!.defaultResolution)

        assertNotNull(capturedRequest)
        assertEquals(987654321L, capturedRequest!!.seed)
        assertEquals("1080p", capturedRequest!!.resolution)

        // Verify persisted ShotTake.note is parsed by TakeStorageCleaner
        val takes = dao.getShotTakes(shot.id)
        assertEquals(1, takes.size)
        val candidates = TakeStorageCleaner.parseCandidates(
            shot = dao.getShot(shot.id)!!,
            takes = takes
        )
        assertEquals(1, candidates.size)
        val candidate = candidates.first()
        assertEquals(987654321L, candidate.seed)
        assertTrue(takes.single().note.contains("qaVerdict=UNKNOWN"))
        assertEquals(30, candidate.qaScore)
        assertEquals(2.40, candidate.costCny, 0.01)
    }

    @Test
    fun `collectReferenceImageUrls reserves one slot for scene concept art when characters exceed limit`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)
        val coordinator = VideoGenerationCoordinator(
            dao = dao,
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(emptyList()),
            httpClient = OkHttpClient(),
            shotsDir = shotsDir,
            circuitBreaker = ProviderCircuitBreaker()
        )

        val characters = (1..5).map { idx ->
            CharacterAsset(
                id = "char_$idx",
                projectId = "proj_ref",
                name = "角色$idx",
                roleTag = "配角",
                appearancePrompt = "黑发",
                wardrobePrompt = "黑衣",
                referenceImageUrl = "https://cdn.example.com/char_$idx.png"
            )
        }
        val scene = SceneAsset(
            id = "scene_1",
            projectId = "proj_ref",
            name = "雨夜宫殿",
            environmentPrompt = "暴雨中的古殿",
            referenceImageUrl = "https://cdn.example.com/scene_1.png"
        )
        val shot = StoryboardShot(
            id = "shot_ref_1",
            episodeId = "ep_ref",
            projectId = "proj_ref",
            shotIndex = 1,
            characterIds = characters.map { it.id },
            sceneId = scene.id,
            visualPrompt = "群像对峙",
            dialogue = ""
        )

        val urls = coordinator.collectReferenceImageUrls(shot, characters, scene)
        assertEquals(4, urls.size)
        assertTrue("Scene concept art must be preserved in reference slots: $urls", "https://cdn.example.com/scene_1.png" in urls)
        assertEquals("https://cdn.example.com/scene_1.png", urls.last())
    }

    @Test
    fun `generateShot fails over on 401 and releases half-open probe on fallback BudgetExceededException`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)

        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                apiKey = "seedance_key",
                enabled = true
            )
        )
        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.KLING,
                apiKey = "kling_key",
                enabled = true
            )
        )

        val project = DramaProject(
            id = "proj_failover",
            title = "鉴权故障切换与预算守卫",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "测试",
            defaultProviderId = VideoProviderType.SEEDANCE.id
        )
        val episode = Episode(id = "ep_fo", projectId = project.id, episodeNumber = 1, title = "第1集", synopsis = "测试")
        val shot = StoryboardShot(
            id = "shot_fo_1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "测试故障切换",
            dialogue = "",
            providerId = VideoProviderType.SEEDANCE.id
        )
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())

        var nowMs = 1_000L
        val circuitBreaker = ProviderCircuitBreaker(
            failureThreshold = 1,
            cooldownMs = 5_000L,
            clockMs = { nowMs }
        )
        // Put KLING into HALF_OPEN state so selecting it as fallback acquires a half-open probe
        circuitBreaker.recordFatalFailure(VideoProviderType.KLING.id, "HTTP 503")
        nowMs += 6_000L // cooldown elapsed -> next isAllowingRequest transitions to HALF_OPEN

        var klingBudgetChecked = false
        val seedanceAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE
            override suspend fun submitTask(config: VideoModelConfig, request: VideoGenerationRequest): VideoTaskSubmission {
                throw AdapterException(401, "HTTP 401 Unauthorized")
            }
            override suspend fun pollStatus(config: VideoModelConfig, submission: VideoTaskSubmission): VideoTaskStatusResult =
                error("Should not poll")
            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(false, 401, "Unauthorized", 1L)
        }
        val klingAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.KLING
            override suspend fun submitTask(config: VideoModelConfig, request: VideoGenerationRequest): VideoTaskSubmission =
                error("Should be blocked by budget guard")
            override suspend fun pollStatus(config: VideoModelConfig, submission: VideoTaskSubmission): VideoTaskStatusResult =
                error("Should not poll")
            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }

        val coordinator = VideoGenerationCoordinator(
            dao = dao,
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(listOf(seedanceAdapter, klingAdapter)),
            httpClient = OkHttpClient(),
            shotsDir = shotsDir,
            circuitBreaker = circuitBreaker
        )
        coordinator.shotBudgetGuard = { _, providerType, _ ->
            if (providerType == VideoProviderType.KLING) {
                klingBudgetChecked = true
                throw BudgetExceededException("已超出项目预算上限 ¥10.00")
            }
        }

        val result = coordinator.generateShot(shot.id, enableFailover = true)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is BudgetExceededException)
        assertTrue("Expected failover from 401 to KLING budget guard", klingBudgetChecked)

        // Half-open probe must have been released so subsequent request is allowed
        assertTrue(
            "Expected KLING half-open probe to be released after BudgetExceededException",
            circuitBreaker.isAllowingRequest(VideoProviderType.KLING.id)
        )
        val logs = dao.observeTaskLogs().first()
        assertTrue("Expected BUDGET_GUARD log entry", logs.any { it.action == "BUDGET_GUARD" })
    }

    @Test
    fun `AutoEpisodeDirector stops immediately without retry or remaining shots on BudgetExceededException`() = runTest {
        val director = AutoEpisodeDirector()
        val shot1 = StoryboardShot(
            id = "s1",
            episodeId = "ep1",
            projectId = "p1",
            shotIndex = 1,
            visualPrompt = "镜头1",
            dialogue = ""
        )
        val shot2 = StoryboardShot(
            id = "s2",
            episodeId = "ep1",
            projectId = "p1",
            shotIndex = 2,
            visualPrompt = "镜头2",
            dialogue = ""
        )
        val shot3 = StoryboardShot(
            id = "s3",
            episodeId = "ep1",
            projectId = "p1",
            shotIndex = 3,
            visualPrompt = "镜头3",
            dialogue = ""
        )

        val videoCalls = mutableListOf<Pair<String, Boolean>>()
        val summary = director.produceEpisodeEndToEnd(
            shots = listOf(shot1, shot2, shot3),
            generateAudio = { Result.success(shot1) },
            generateKeyframe = { id ->
                val target = listOf(shot1, shot2, shot3).first { it.id == id }
                Result.success(target.copy(firstFrameUrl = "https://cdn.example.com/$id.png"))
            },
            extractPrevTailFrame = { Result.failure(IllegalStateException("skip")) },
            generateVideo = { shotId, forceNewSubmit ->
                videoCalls += shotId to forceNewSubmit
                when (shotId) {
                    "s1" -> Result.success(shot1.copy(localVideoPath = "/mock/s1.mp4"))
                    "s2" -> Result.failure(BudgetExceededException("已超出项目预算上限 ¥20.00，停止云端生成"))
                    else -> error("Shot $shotId should never be executed after budget stop")
                }
            },
            assembleEpisode = { Result.success("/mock/ep1_partial.mp4") },
            isVideoValid = { it.startsWith("/mock/") }
        )

        // Must NOT retry s2 and must NOT invoke s3
        assertEquals(listOf("s1" to false, "s2" to false), videoCalls)
        assertEquals(1, summary.videosSucceeded)
        assertEquals(1, summary.videosFailed)
        assertTrue(
            "Expected budget stop reason recorded in notes: ${summary.notes}",
            summary.notes.any { it.contains("预算") }
        )
    }

    @Test
    fun `AutoEpisodeDirector also stops immediately on budget-exceeded error message marker`() = runTest {
        val director = AutoEpisodeDirector()
        val shot1 = StoryboardShot(
            id = "m1",
            episodeId = "ep2",
            projectId = "p2",
            shotIndex = 1,
            visualPrompt = "镜头1",
            dialogue = ""
        )
        val shot2 = StoryboardShot(
            id = "m2",
            episodeId = "ep2",
            projectId = "p2",
            shotIndex = 2,
            visualPrompt = "镜头2",
            dialogue = ""
        )

        val videoCalls = mutableListOf<String>()
        val summary = director.produceEpisodeEndToEnd(
            shots = listOf(shot1, shot2),
            generateAudio = { Result.success(shot1) },
            generateKeyframe = { id ->
                val target = if (id == "m1") shot1 else shot2
                Result.success(target.copy(firstFrameUrl = "https://cdn.example.com/$id.png"))
            },
            extractPrevTailFrame = { Result.failure(IllegalStateException("skip")) },
            generateVideo = { shotId, _ ->
                videoCalls += shotId
                Result.failure(IllegalStateException("BUDGET_GUARD: budget exceeded for project p2"))
            },
            assembleEpisode = { Result.success("/mock/ep2.mp4") },
            isVideoValid = { false }
        )

        assertEquals(listOf("m1"), videoCalls)
        assertEquals(0, summary.videosSucceeded)
        assertEquals(1, summary.videosFailed)
        assertTrue(summary.notes.any { it.contains("BUDGET_GUARD") })
    }
}
