package com.huangguo.drama.data.remote

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.LanOnlyCleartextInterceptor
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.huangguo.drama.testutil.VideoDownloadServer
import java.io.File
import java.io.IOException
import java.net.UnknownServiceException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Wave13CrashRecoveryAndLanPolicyTest {
    @get:Rule
    val videoServer = VideoDownloadServer()

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var configStore: SecureConfigStore
    private lateinit var testRootDir: File
    private lateinit var shotsDir: File

    @Before
    fun setUp() {
        ProviderCircuitBreaker.shared.resetAll()
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        configStore = SecureConfigStore(context)
        runBlocking { configStore.clearAllForTest() }
        testRootDir = File(context.cacheDir, "wave13_test_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
        shotsDir = File(testRootDir, "shots").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        ProviderCircuitBreaker.shared.resetAll()
        runBlocking { configStore.clearAllForTest() }
        db.close()
        testRootDir.deleteRecursively()
    }

    private fun buildClientWithLanInterceptor(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(LanOnlyCleartextInterceptor())
        .addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("ok".toResponseBody("text/plain".toMediaType()))
                .build()
        }
        .build()

    // ==================== 1. LanOnlyCleartextInterceptor ====================

    @Test
    fun `LanOnlyCleartextInterceptor allows LAN and loopback http and blocks public http`() {
        val client = buildClientWithLanInterceptor()

        val allowedUrls = listOf(
            "http://192.168.1.50:8080/v1/tts",
            "http://10.0.2.2:8080/v1/videos",
            "http://10.0.3.2:8080/v1/videos",
            "http://localhost:8000/v1/models",
            "http://127.0.0.1:8000/v1/models",
            "http://[::1]:8000/v1/models",
            "http://mac.local:8080/v1/tts",
            "http://172.16.5.10:8080/v1/tts",
            "http://169.254.10.20:8080/v1/tts",
            "https://api.example.com/v1/models"
        )
        for (url in allowedUrls) {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                assertEquals("Expected $url to be permitted", 200, response.code)
            }
        }

        val blockedUrls = listOf(
            "http://api.example.com/v1/models",
            "http://8.8.8.8/v1/models",
            "http://172.32.0.1/v1/models"
        )
        for (url in blockedUrls) {
            var threwIo = false
            try {
                client.newCall(Request.Builder().url(url).build()).execute().close()
            } catch (_: IOException) {
                threwIo = true
            }
            assertTrue("Expected public cleartext URL $url to throw IOException", threwIo)
        }
    }

    // ==================== 2. DOWNLOADING Shot Crash Recovery Resume ====================

    @Test
    fun `retrying DOWNLOADING shot with remoteTaskId resumes polling without re-submitting`() = runTest {
        val project = DramaProject(
            id = "proj_resume",
            title = "断点恢复测试",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "验证 DOWNLOADING 状态断点续接"
        )
        val episode = Episode(
            id = "ep_resume_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集",
            synopsis = "测试"
        )
        val shot = StoryboardShot(
            id = "shot_downloading_1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "霓虹雨夜追逐",
            dialogue = "",
            providerId = VideoProviderType.SEEDANCE.id,
            status = ShotStatus.DOWNLOADING,
            progressPercent = 92,
            remoteTaskId = "task_existing_001",
            remotePollEndpoint = "https://api.example.com/tasks/task_existing_001"
        )
        db.dramaDao().upsertProject(project.toEntity())
        db.dramaDao().upsertEpisode(episode.toEntity())
        db.dramaDao().upsertShot(shot.toEntity())

        val submitCount = AtomicInteger(0)
        val pollCount = AtomicInteger(0)
        val polledTaskId = AtomicReference("")
        val fakeVideoFile = File(shotsDir, "resumed_clip.mp4").apply {
            writeBytes(ByteArray(128) { 1 })
        }

        val seedanceConfig = VideoModelConfig(
            providerType = VideoProviderType.SEEDANCE,
            enabled = true,
            baseUrl = "https://api.example.com/v1",
            modelName = "seedance-1",
            apiKey = "sk-test-key-001",
            pollIntervalMs = 10L,
            maxPollAttempts = 3
        )
        configStore.saveProviderConfig(seedanceConfig)
        configStore.setActiveDefaultProvider(VideoProviderType.SEEDANCE.id)

        val adapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                submitCount.incrementAndGet()
                return VideoTaskSubmission(taskId = "should_not_be_created")
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult {
                pollCount.incrementAndGet()
                polledTaskId.set(submission.taskId)
                return VideoTaskStatusResult(
                    taskId = submission.taskId,
                    phase = RemoteTaskPhase.SUCCEEDED,
                    progressPercent = 100,
                    videoUrl = videoServer.serve(fakeVideoFile)
                )
            }

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "ok", 5L)
        }

        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(listOf(adapter)),
            httpClient = OkHttpClient(),
            shotsDir = shotsDir,
            circuitBreaker = ProviderCircuitBreaker(failureThreshold = 2)
        )

        val result = coordinator.generateShot(
            shotId = shot.id,
            forceNewSubmit = false,
            enableFailover = false
        )

        assertTrue("Expected resumed DOWNLOADING shot to succeed", result.isSuccess)
        assertEquals("Must not re-submit cloud task for DOWNLOADING shot", 0, submitCount.get())
        assertEquals("Must poll existing remoteTaskId", 1, pollCount.get())
        assertEquals("task_existing_001", polledTaskId.get())
        assertEquals("task_existing_001", result.getOrThrow().remoteTaskId)
    }

    // ==================== 3. RemoteTaskPhase.FAILED Does Not Trip Circuit Breaker ====================

    @Test
    fun `RemoteTaskPhase FAILED with prompt rejection does not trip ProviderCircuitBreaker`() = runTest {
        val project = DramaProject(
            id = "proj_cb_422",
            title = "熔断保护测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "验证任务级拒审不误触发熔断"
        )
        val episode = Episode(
            id = "ep_cb_422",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集",
            synopsis = "测试"
        )
        val shot = StoryboardShot(
            id = "shot_cb_422",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "敏感提示词测试",
            dialogue = "",
            providerId = VideoProviderType.SEEDANCE.id,
            status = ShotStatus.DRAFT
        )
        db.dramaDao().upsertProject(project.toEntity())
        db.dramaDao().upsertEpisode(episode.toEntity())
        db.dramaDao().upsertShot(shot.toEntity())

        val seedanceConfig = VideoModelConfig(
            providerType = VideoProviderType.SEEDANCE,
            enabled = true,
            baseUrl = "https://api.example.com/v1",
            modelName = "seedance-1",
            apiKey = "sk-test-key-002",
            pollIntervalMs = 10L,
            maxPollAttempts = 2
        )
        configStore.saveProviderConfig(seedanceConfig)
        configStore.setActiveDefaultProvider(VideoProviderType.SEEDANCE.id)

        val breaker = ProviderCircuitBreaker(failureThreshold = 1, cooldownMs = 60_000L)
        val adapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission = VideoTaskSubmission(taskId = "task_rejected_1")

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.FAILED,
                errorMessage = "Prompt rejected by content moderation"
            )

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "ok", 5L)
        }

        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(listOf(adapter)),
            httpClient = OkHttpClient(),
            shotsDir = shotsDir,
            circuitBreaker = breaker
        )

        val result = coordinator.generateShot(
            shotId = shot.id,
            forceNewSubmit = true,
            enableFailover = false
        )

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as? AdapterException
        assertEquals(422, error?.httpCode)
        val health = breaker.getStatus(VideoProviderType.SEEDANCE.id)
        assertEquals(CircuitState.CLOSED, health.state)
        assertEquals(0, health.consecutiveFailures)
    }

    // ==================== 4. Failover Skips OPEN Providers ====================

    @Test
    fun `failover skips CircuitState OPEN providers and routes only to healthy backup`() = runTest {
        val project = DramaProject(
            id = "proj_failover",
            title = "容灾跳过熔断测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "验证 failover 绝不路由到 OPEN 供应商"
        )
        val episode = Episode(
            id = "ep_failover",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集",
            synopsis = "测试"
        )
        val shot = StoryboardShot(
            id = "shot_failover_1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "城楼雨战",
            dialogue = "",
            providerId = VideoProviderType.SEEDANCE.id,
            status = ShotStatus.DRAFT
        )
        db.dramaDao().upsertProject(project.toEntity())
        db.dramaDao().upsertEpisode(episode.toEntity())
        db.dramaDao().upsertShot(shot.toEntity())

        val seedanceConfig = VideoModelConfig(
            providerType = VideoProviderType.SEEDANCE,
            enabled = true,
            baseUrl = "https://seedance.example.com/v1",
            modelName = "seedance-1",
            apiKey = "sk-seedance"
        )
        val klingConfig = VideoModelConfig(
            providerType = VideoProviderType.KLING,
            enabled = true,
            baseUrl = "https://kling.example.com/v1",
            modelName = "kling-1",
            apiKey = "sk-kling"
        )
        configStore.saveProviderConfig(seedanceConfig)
        configStore.saveProviderConfig(klingConfig)
        configStore.setActiveDefaultProvider(VideoProviderType.SEEDANCE.id)

        val breaker = ProviderCircuitBreaker(failureThreshold = 1, cooldownMs = 60_000L)
        // Trip KLING into CircuitState.OPEN
        breaker.recordFatalFailure(VideoProviderType.KLING.id, "HTTP 503 service unavailable")
        assertEquals(CircuitState.OPEN, breaker.getStatus(VideoProviderType.KLING.id).state)

        val klingSubmitCount = AtomicInteger(0)
        val seedanceAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                throw AdapterException(503, "Seedance 503 service unavailable")
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = error("unused")

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(false, 503, "down", 5L)
        }
        val klingAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.KLING
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                klingSubmitCount.incrementAndGet()
                return VideoTaskSubmission(taskId = "kling_should_not_run")
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = error("unused")

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(false, 503, "down", 5L)
        }

        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(listOf(seedanceAdapter, klingAdapter)),
            httpClient = OkHttpClient(),
            shotsDir = shotsDir,
            circuitBreaker = breaker
        )

        val result = coordinator.generateShot(
            shotId = shot.id,
            forceNewSubmit = true,
            enableFailover = true
        )

        assertTrue("Expected failure when only backup is OPEN", result.isFailure)
        assertEquals("OPEN backup provider must never be called during failover", 0, klingSubmitCount.get())
    }

    // ==================== 5. Preflight UnknownServiceException & Local Blank API Key ====================

    @Test
    fun `ProductionPreflightChecker handles UnknownServiceException and warns on public http`() = runTest {
        val throwingClient = OkHttpClient.Builder()
            .addInterceptor { throw UnknownServiceException("CLEARTEXT communication not permitted") }
            .build()
        val checker = ProductionPreflightChecker(throwingClient)

        val reportWithProbe = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(providerType = VideoProviderType.LOCAL_DEMO),
            backupVideoConfigs = emptyList(),
            imageConfig = ImageModelConfig(),
            ttsConfig = TtsModelConfig(),
            lipSyncConfig = LipSyncModelConfig(),
            imageHostConfig = ImageHostConfig(),
            llmConfig = LlmModelConfig(
                baseUrl = "http://api.example.com/v1",
                apiKey = "sk-test-llm"
            ),
            probeRemote = true
        )
        val llmProbeItem = reportWithProbe.items.first { it.stage == ProductionPreflightChecker.STAGE_LLM }
        assertEquals(PreflightStatus.ERROR, llmProbeItem.status)
        assertTrue(llmProbeItem.detail.contains("明文 HTTP"))
        assertTrue(llmProbeItem.actionHint.contains("https://"))

        val reportWithoutProbe = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(providerType = VideoProviderType.LOCAL_DEMO),
            backupVideoConfigs = emptyList(),
            imageConfig = ImageModelConfig(),
            ttsConfig = TtsModelConfig(),
            lipSyncConfig = LipSyncModelConfig(),
            imageHostConfig = ImageHostConfig(),
            llmConfig = LlmModelConfig(
                baseUrl = "http://api.example.com/v1",
                apiKey = "sk-test-llm"
            ),
            probeRemote = false
        )
        val llmWarnItem = reportWithoutProbe.items.first { it.stage == ProductionPreflightChecker.STAGE_LLM }
        assertEquals(PreflightStatus.WARN, llmWarnItem.status)
        assertTrue(llmWarnItem.detail.contains("公网明文 http://"))
    }

    @Test
    fun `local LAN CUSTOM_REST and FISH_SPEECH allow blank apiKey and omit Authorization header`() = runTest {
        val localCustom = VideoModelConfig(
            providerType = VideoProviderType.CUSTOM_REST,
            baseUrl = "http://192.168.1.50:8188/v1",
            apiKey = ""
        )
        assertTrue(localCustom.isReadyForRemote())

        val publicCustom = VideoModelConfig(
            providerType = VideoProviderType.CUSTOM_REST,
            baseUrl = "https://api.example.com/v1",
            apiKey = ""
        )
        assertFalse(publicCustom.isReadyForRemote())

        val capturedAuthHeader = AtomicReference<String?>("UNSET")
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                capturedAuthHeader.set(chain.request().header("Authorization"))
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "audio/mpeg")
                    .body(ByteArray(64) { 0x49 }.toResponseBody("audio/mpeg".toMediaType()))
                    .build()
            }
            .build()

        val ttsService = CloudTtsService(mockClient, File(testRootDir, "tts"))
        val synthesis = ttsService.synthesizeDialogue(
            config = TtsModelConfig(
                providerType = TtsProviderType.FISH_SPEECH,
                baseUrl = "http://192.168.1.50:8080",
                apiKey = ""
            ),
            text = "测试局域网免密钥配音",
            voiceId = "narrator",
            outputBaseName = "lan_fish_test"
        )
        assertTrue(synthesis.usedRemote)
        assertTrue(synthesis.audioFile.exists() && synthesis.audioFile.length() > 0L)
        assertNull("Authorization header must be omitted when apiKey is blank", capturedAuthHeader.get())

        var invalidUrlCode = -1
        try {
            ttsService.synthesizeDialogue(
                config = TtsModelConfig(
                    providerType = TtsProviderType.FISH_SPEECH,
                    baseUrl = "not a valid url",
                    apiKey = "sk-test"
                ),
                text = "非法地址测试",
                voiceId = "narrator",
                outputBaseName = "invalid_url_test"
            )
        } catch (e: AdapterException) {
            invalidUrlCode = e.httpCode
        }
        assertEquals(0, invalidUrlCode)
    }
}
