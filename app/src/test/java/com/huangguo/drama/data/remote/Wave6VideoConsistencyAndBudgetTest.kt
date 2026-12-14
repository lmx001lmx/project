package com.huangguo.drama.data.remote

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

@RunWith(RobolectricTestRunner::class)
class Wave6VideoConsistencyAndBudgetTest {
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
        testRootDir = File(context.cacheDir, "wave6_consistency_${UUID.randomUUID().toString().take(8)}").apply {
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
    fun `generateShot injects shotPromptContext into positive prompt negative prompt and referenceImageUrls`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)
        val validVideoFile = File(testRootDir, "valid_clip.mp4").apply {
            writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture())
        }

        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = videoServer.baseUrl,
                apiKey = "test_seedance_key",
                pollIntervalMs = 10L,
                maxPollAttempts = 1,
                enabled = true
            )
        )

        val baseProject = DramaProject(
            id = "proj_ctx",
            title = "寒夜惊蛰",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "雨夜复仇",
            visualStyle = "电影写实",
            defaultProviderId = VideoProviderType.SEEDANCE.id
        )
        val effectiveProject = baseProject.copy(
            storyBibleNotes = "民国上海滩暗调雨夜，全片统一青橙胶片色调"
        )
        val hero = CharacterAsset(
            id = "char_hero",
            projectId = "proj_ctx",
            name = "沈墨",
            roleTag = "男主",
            appearancePrompt = "冷峻黑发青年，左眉尾细疤",
            wardrobePrompt = "黑色羊绒长风衣",
            outfitState = "黑色羊绒长风衣",
            referenceImageUrl = "https://cdn.example.com/hero_ref.png"
        )
        val scene = SceneAsset(
            id = "scene_dock",
            projectId = "proj_ctx",
            name = "十六铺雨夜码头",
            environmentPrompt = "湿滑石板路与煤油灯雾气",
            lightingStyle = "冷蓝逆光"
        )
        val episode = Episode(
            id = "ep_ctx",
            projectId = "proj_ctx",
            episodeNumber = 1,
            title = "第1集",
            synopsis = "码头对峙"
        )
        val shot = StoryboardShot(
            id = "shot_ctx_1",
            episodeId = "ep_ctx",
            projectId = "proj_ctx",
            shotIndex = 1,
            scale = ShotScale.MS,
            cameraMovement = CameraMovement.PUSH_IN,
            characterIds = listOf("char_hero"),
            sceneId = "scene_dock",
            visualPrompt = "沈墨缓步穿过雨雾走向码头尽头",
            dialogue = "今晚账该清了。",
            durationSeconds = 5,
            providerId = VideoProviderType.SEEDANCE.id
        )

        dao.upsertProject(baseProject.toEntity())
        dao.upsertCharacter(hero.toEntity())
        dao.upsertScene(scene.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())

        var capturedRequest: VideoGenerationRequest? = null
        val seedanceAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE

            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                capturedRequest = request
                return VideoTaskSubmission(
                    taskId = "task_ctx_ok",
                    immediateVideoUrl = videoServer.serve(validVideoFile)
                )
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100
            )

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }

        val coordinator = VideoGenerationCoordinator(
            dao = dao,
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(listOf(seedanceAdapter)),
            httpClient = OkHttpClient(),
            shotsDir = shotsDir,
            circuitBreaker = ProviderCircuitBreaker()
        )
        val moodboardUrl = "https://cdn.example.com/moodboard_shanghai.jpg"
        coordinator.shotPromptContextProvider = { projectId, _, _, _ ->
            assertEquals("proj_ctx", projectId)
            ShotPromptContext(
                effectiveProject = effectiveProject,
                continuityDirectives = "左臂缠绕浸透雨水的白色绷带；怀表链挂在风衣内襟",
                turnaroundCharacterIds = setOf("char_hero"),
                customNegativePrompt = "现代汽车, 霓虹广告牌",
                moodboardUrl = moodboardUrl
            )
        }

        val result = coordinator.generateShot("shot_ctx_1")
        assertTrue("Expected success but got ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(ShotStatus.COMPLETED, result.getOrThrow().status)

        val request = capturedRequest
        assertNotNull(request)
        request!!
        assertTrue(
            "Positive prompt should include effectiveProject storyBibleNotes",
            request.prompt.contains("民国上海滩暗调雨夜，全片统一青橙胶片色调")
        )
        assertTrue(
            "Positive prompt should include continuityDirectives",
            request.prompt.contains("左臂缠绕浸透雨水的白色绷带")
        )
        assertTrue(
            "Positive prompt should include turnaround consistency anchor",
            request.prompt.contains("多角度三视图一致性锚定") && request.prompt.contains("沈墨")
        )
        assertTrue(
            "Negative prompt should include customNegativePrompt tokens",
            request.negativePrompt.contains("现代汽车") && request.negativePrompt.contains("霓虹广告牌")
        )
        assertTrue(
            "referenceImageUrls should retain character ref and append moodboardUrl",
            request.referenceImageUrls.contains("https://cdn.example.com/hero_ref.png") &&
                request.referenceImageUrls.contains(moodboardUrl)
        )
    }

    @Test
    fun `shotBudgetGuard BudgetExceededException hard-fuses without failover or retry`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)

        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                apiKey = "test_seedance_key",
                pollIntervalMs = 10L,
                maxPollAttempts = 1,
                enabled = true
            )
        )
        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.KLING,
                apiKey = "test_kling_key",
                pollIntervalMs = 10L,
                maxPollAttempts = 1,
                enabled = true
            )
        )

        val project = DramaProject(
            id = "proj_budget",
            title = "预算硬熔断测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "测试项目",
            defaultProviderId = VideoProviderType.SEEDANCE.id
        )
        val episode = Episode(
            id = "ep_budget",
            projectId = "proj_budget",
            episodeNumber = 1,
            title = "第1集",
            synopsis = "测试"
        )
        val shot = StoryboardShot(
            id = "shot_budget_1",
            episodeId = "ep_budget",
            projectId = "proj_budget",
            shotIndex = 1,
            visualPrompt = "霓虹走廊追逐镜头",
            dialogue = "",
            durationSeconds = 6,
            providerId = VideoProviderType.SEEDANCE.id
        )
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())

        var primarySubmitCalls = 0
        var fallbackSubmitCalls = 0
        val seedanceAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                primarySubmitCalls++
                return VideoTaskSubmission("should_not_submit_primary")
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = error("Should not poll")

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }
        val klingAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.KLING
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                fallbackSubmitCalls++
                return VideoTaskSubmission("should_not_submit_fallback")
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = error("Should not poll")

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }

        val breaker = ProviderCircuitBreaker()
        val coordinator = VideoGenerationCoordinator(
            dao = dao,
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(listOf(seedanceAdapter, klingAdapter)),
            httpClient = OkHttpClient(),
            shotsDir = shotsDir,
            circuitBreaker = breaker
        )

        var guardInvocations = 0
        var guardedProjectId = ""
        var guardedProvider: VideoProviderType? = null
        var guardedDuration = -1
        coordinator.shotBudgetGuard = { projectId, providerType, durationSeconds ->
            guardInvocations++
            guardedProjectId = projectId
            guardedProvider = providerType
            guardedDuration = durationSeconds
            throw BudgetExceededException("项目预算已达上限 ¥10.00，拒绝提交新镜头")
        }

        val result = coordinator.generateShot("shot_budget_1", enableFailover = true)
        assertTrue("Expected failure when budget exceeded", result.isFailure)
        val err = result.exceptionOrNull()
        assertTrue("Expected BudgetExceededException but got $err", err is BudgetExceededException)
        assertEquals(1, guardInvocations)
        assertEquals("proj_budget", guardedProjectId)
        assertEquals(VideoProviderType.SEEDANCE, guardedProvider)
        assertEquals(6, guardedDuration)
        assertEquals("Primary adapter must never be invoked after budget rejection", 0, primarySubmitCalls)
        assertEquals("Fallback adapter must never be invoked on BudgetExceededException", 0, fallbackSubmitCalls)
        assertEquals(0, breaker.getStatus(VideoProviderType.SEEDANCE.id).consecutiveFailures)

        val persisted = dao.getShot("shot_budget_1")!!
        assertEquals(ShotStatus.FAILED.name, persisted.statusName)
        assertTrue(persisted.errorMessage.contains("项目预算已达上限"))
    }

    @Test
    fun `shotBudgetGuard CancellationException is rethrown directly`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)

        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                apiKey = "test_seedance_key",
                enabled = true
            )
        )
        val project = DramaProject(
            id = "proj_cancel",
            title = "取消测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "测试",
            defaultProviderId = VideoProviderType.SEEDANCE.id
        )
        val episode = Episode(id = "ep_cancel", projectId = "proj_cancel", episodeNumber = 1, title = "第1集", synopsis = "测试")
        val shot = StoryboardShot(
            id = "shot_cancel_1",
            episodeId = "ep_cancel",
            projectId = "proj_cancel",
            shotIndex = 1,
            visualPrompt = "测试取消传播",
            dialogue = "",
            providerId = VideoProviderType.SEEDANCE.id
        )
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())

        val seedanceAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission = error("Should not submit")

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = error("Should not poll")

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }

        val coordinator = VideoGenerationCoordinator(
            dao = dao,
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(listOf(seedanceAdapter)),
            httpClient = OkHttpClient(),
            shotsDir = shotsDir,
            circuitBreaker = ProviderCircuitBreaker()
        )
        coordinator.shotBudgetGuard = { _, _, _ ->
            throw CancellationException("user cancelled generation")
        }

        try {
            coordinator.generateShot("shot_cancel_1", enableFailover = true)
            fail("Expected CancellationException to be rethrown")
        } catch (ce: CancellationException) {
            assertEquals("user cancelled generation", ce.message)
        }

        val persisted = dao.getShot("shot_cancel_1")!!
        assertFalse(persisted.statusName == ShotStatus.FAILED.name)
    }
}
