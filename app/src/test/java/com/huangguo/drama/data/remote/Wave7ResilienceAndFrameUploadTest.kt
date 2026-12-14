package com.huangguo.drama.data.remote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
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
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.FrameExtractorHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import com.huangguo.drama.testutil.VideoDownloadServer
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Wave7ResilienceAndFrameUploadTest {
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
        testRootDir = File(context.cacheDir, "wave7_resilience_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
        shotsDir = File(testRootDir, "shots").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        ShadowMediaMetadataRetriever.reset()
        db.close()
        testRootDir.deleteRecursively()
    }

    @Test
    fun `circuit breaker enforces HALF_OPEN single-flight lock, read-only status, release, and timeout fallback`() {
        var nowMs = 1_000_000L
        val cooldownMs = 60_000L
        val probeTimeoutMs = 30_000L
        val breaker = ProviderCircuitBreaker(
            failureThreshold = 2,
            cooldownMs = cooldownMs,
            clockMs = { nowMs },
            halfOpenProbeTimeoutMs = probeTimeoutMs
        )

        breaker.recordFatalFailure("seedance", "HTTP 503 Overload")
        breaker.recordFatalFailure("seedance", "HTTP 503 Overload")
        assertEquals(CircuitState.OPEN, breaker.getStatus("seedance").state)
        assertFalse(breaker.isAllowingRequest("seedance"))

        // Advance past cooldown; read-only status queries must report HALF_OPEN without consuming probe slot
        nowMs += cooldownMs
        val readOnlyStatus = breaker.getStatus("seedance")
        assertEquals(CircuitState.HALF_OPEN, readOnlyStatus.state)
        assertEquals(0L, readOnlyStatus.remainingCooldownMs)
        val snapStatus = breaker.snapshotAllStatuses(listOf("seedance")).single()
        assertEquals(CircuitState.HALF_OPEN, snapStatus.state)

        // First request acquires the single-flight HALF_OPEN probe lock
        assertTrue(breaker.isAllowingRequest("seedance"))
        // Concurrent requests must be blocked while probe is in flight
        assertFalse(breaker.isAllowingRequest("seedance"))
        assertFalse(breaker.isAllowingRequest("seedance"))

        // Explicit release allows a new single-flight probe
        breaker.releaseHalfOpenProbe("seedance")
        assertTrue(breaker.isAllowingRequest("seedance"))
        assertFalse(breaker.isAllowingRequest("seedance"))

        // Timeout fallback releases leaked in-flight probe after probeTimeoutMs
        nowMs += probeTimeoutMs - 1L
        assertFalse(breaker.isAllowingRequest("seedance"))
        nowMs += 1L
        assertTrue(breaker.isAllowingRequest("seedance"))
        assertFalse(breaker.isAllowingRequest("seedance"))

        // Success closes the circuit and allows normal concurrency
        breaker.recordSuccess("seedance")
        assertEquals(CircuitState.CLOSED, breaker.getStatus("seedance").state)
        assertTrue(breaker.isAllowingRequest("seedance"))
        assertTrue(breaker.isAllowingRequest("seedance"))
    }

    @Test
    fun `circuit breaker persists state atomically and reloads only unexpired entries`() {
        var nowMs = 2_000_000L
        val sidecarFile = File(testRootDir, "circuit_breaker_state.json")

        val breaker1 = ProviderCircuitBreaker(
            failureThreshold = 2,
            cooldownMs = 120_000L,
            clockMs = { nowMs }
        )
        breaker1.attachPersistenceFile(sidecarFile)

        // Trip kling at t=2_000_000 (expires at 2_120_000)
        breaker1.recordFatalFailure("kling", "HTTP 502 Bad Gateway")
        breaker1.recordFatalFailure("kling", "HTTP 502 Bad Gateway")

        // Advance 100s and trip seedance at t=2_100_000 (expires at 2_220_000)
        nowMs += 100_000L
        breaker1.recordFatalFailure("seedance", "HTTP 429 Too Many Requests")
        breaker1.recordFatalFailure("seedance", "HTTP 429 Too Many Requests")

        assertTrue("Sidecar JSON should exist", sidecarFile.exists() && sidecarFile.length() > 0L)
        assertFalse("Atomic .tmp file must not remain", File(testRootDir, "${sidecarFile.name}.tmp").exists())

        // Advance 30s to t=2_130_000 -> kling is expired (2_120_000 <= 2_130_000), seedance still has 90s cooldown
        nowMs += 30_000L
        val breaker2 = ProviderCircuitBreaker(
            failureThreshold = 2,
            cooldownMs = 120_000L,
            clockMs = { nowMs }
        )
        breaker2.attachPersistenceFile(sidecarFile)

        val seedanceStatus = breaker2.getStatus("seedance")
        assertEquals(CircuitState.OPEN, seedanceStatus.state)
        assertEquals(90_000L, seedanceStatus.remainingCooldownMs)
        assertFalse(breaker2.isAllowingRequest("seedance"))

        val klingStatus = breaker2.getStatus("kling")
        assertEquals(CircuitState.CLOSED, klingStatus.state)
        assertTrue(breaker2.isAllowingRequest("kling"))
    }

    @Test
    fun `SecretRedactor redacts bearer, sk, ak, jwt, json secrets, and url query secrets`() {
        val raw = buildString {
            append("Header Authorization: Bearer abcdef1234567890 ")
            append("key=sk-live1234567890abcdef ")
            append("ak=ak-prod9876543210fedcba ")
            append("jwt=eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTYifQ.sig123456789 ")
            append("""json={"api_key":"my_secret_api_key","secret":"s3cr3tVal","token":"tok_999","authorization":"Basic xyz123","status":"ok"} """)
            append("url=https://cdn.example.com/a.mp4?signature=sigValue123&token=tokValue456&api_key=keyVal789&auth=authVal000&page=2")
        }

        val redacted = SecretRedactor.redact(raw)

        assertFalse(redacted.contains("abcdef1234567890"))
        assertFalse(redacted.contains("sk-live1234567890abcdef"))
        assertFalse(redacted.contains("ak-prod9876543210fedcba"))
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"))
        assertFalse(redacted.contains("my_secret_api_key"))
        assertFalse(redacted.contains("s3cr3tVal"))
        assertFalse(redacted.contains("tok_999"))
        assertFalse(redacted.contains("Basic xyz123"))
        assertFalse(redacted.contains("sigValue123"))
        assertFalse(redacted.contains("tokValue456"))
        assertFalse(redacted.contains("keyVal789"))
        assertFalse(redacted.contains("authVal000"))

        assertTrue(redacted.contains("[REDACTED]"))
        assertTrue(redacted.contains("\"status\":\"ok\""))
        assertTrue(redacted.contains("page=2"))
    }

    @Test
    fun `HttpAdapterSupport extracts redacted errors and parses clamped Retry-After header`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val support = HttpAdapterSupport(OkHttpClient())

            // 1. Retry-After: 5 -> 5000ms + redacted error message
            server.enqueue(
                MockResponse()
                    .setResponseCode(429)
                    .addHeader("Retry-After", "5")
                    .setBody("""{"error":{"message":"Rate limit exceeded for Bearer sk-secretkey99887766"}}""")
            )
            val res1 = support.get(server.url("/v1/test").toString())
            assertEquals(429, res1.code)
            assertEquals(5_000L, res1.retryAfterMs)
            val errMsg = support.extractErrorMessage(res1)
            assertFalse(errMsg.contains("sk-secretkey99887766"))
            assertTrue(errMsg.contains("[REDACTED]"))

            // 2. Retry-After: 0 -> clamped to 500ms
            server.enqueue(
                MockResponse()
                    .setResponseCode(429)
                    .addHeader("Retry-After", "0")
                    .setBody("""{"message":"too fast"}""")
            )
            val res2 = support.get(server.url("/v1/test").toString())
            assertEquals(500L, res2.retryAfterMs)

            // 3. Retry-After: 180 -> clamped to 60_000ms
            server.enqueue(
                MockResponse()
                    .setResponseCode(503)
                    .addHeader("Retry-After", "180")
                    .setBody("overloaded")
            )
            val res3 = support.get(server.url("/v1/test").toString())
            assertEquals(60_000L, res3.retryAfterMs)

            // 4. Missing Retry-After -> null
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
            val res4 = support.get(server.url("/v1/test").toString())
            assertNull(res4.retryAfterMs)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `coordinator auto-uploads local keyframe and lastFrameUrl, persists to DAO, and never backfills firstFrame from referenceImageUrls`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val dao = db.dramaDao()
            val configStore = SecureConfigStore(context)
            val validVideoFile = File(testRootDir, "done_clip.mp4").apply {
                writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture())
            }
            val localKeyframe = File(testRootDir, "kf_local.png").apply {
                writeBytes(ByteArray(32) { 0x42 })
            }
            val localLastFrame = File(testRootDir, "tail_local.jpg").apply {
                writeBytes(ByteArray(32) { 0x55 })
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
            configStore.saveImageHostConfig(
                ImageHostConfig(
                    mode = ImageHostMode.CUSTOM_MULTIPART,
                    uploadUrl = server.url("/upload").toString(),
                    responseUrlJsonPath = "data.url"
                )
            )

            val project = DramaProject(
                id = "proj_upload",
                title = "首尾帧自动上传",
                genre = DramaGenre.ANCIENT_MYSTERY,
                logline = "测试本地帧上传",
                defaultProviderId = VideoProviderType.SEEDANCE.id
            )
            val character = CharacterAsset(
                id = "char_1",
                projectId = "proj_upload",
                name = "林川",
                roleTag = "主角",
                appearancePrompt = "黑发青年",
                wardrobePrompt = "长风衣",
                referenceImageUrl = "https://cdn.example.com/char_ref.png"
            )
            val episode = Episode("ep_up", "proj_upload", 1, "第1集", "开篇")
            val shotWithLocalFrames = StoryboardShot(
                id = "shot_local_frames",
                episodeId = "ep_up",
                projectId = "proj_upload",
                shotIndex = 1,
                scale = ShotScale.MS,
                cameraMovement = CameraMovement.PUSH_IN,
                characterIds = listOf("char_1"),
                visualPrompt = "林川推开雨夜木门",
                dialogue = "",
                keyframeLocalPath = localKeyframe.absolutePath,
                firstFrameUrl = "",
                lastFrameUrl = localLastFrame.absolutePath,
                providerId = VideoProviderType.SEEDANCE.id
            )
            val shotWithoutFirstFrame = StoryboardShot(
                id = "shot_no_first_frame",
                episodeId = "ep_up",
                projectId = "proj_upload",
                shotIndex = 2,
                characterIds = listOf("char_1"),
                visualPrompt = "纯文生+角色参考镜头",
                dialogue = "",
                keyframeLocalPath = "",
                firstFrameUrl = "",
                lastFrameUrl = "",
                providerId = VideoProviderType.SEEDANCE.id
            )

            dao.upsertProject(project.toEntity())
            dao.upsertCharacter(character.toEntity())
            dao.upsertEpisode(episode.toEntity())
            dao.upsertShot(shotWithLocalFrames.toEntity())
            dao.upsertShot(shotWithoutFirstFrame.toEntity())

            // Enqueue 2 upload responses for keyframeLocalPath and lastFrameUrl
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":{"url":"https://img.example.com/uploaded_kf.png"}}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":{"url":"https://img.example.com/uploaded_tail.jpg"}}"""))

            val capturedRequests = mutableListOf<VideoGenerationRequest>()
            val adapter = object : VideoModelAdapter {
                override val providerType: VideoProviderType = VideoProviderType.SEEDANCE
                override suspend fun submitTask(
                    config: VideoModelConfig,
                    request: VideoGenerationRequest
                ): VideoTaskSubmission {
                    capturedRequests.add(request)
                    return VideoTaskSubmission("task_${request.shotId}", immediateVideoUrl = videoServer.serve(validVideoFile))
                }

                override suspend fun pollStatus(
                    config: VideoModelConfig,
                    submission: VideoTaskSubmission
                ): VideoTaskStatusResult = VideoTaskStatusResult(submission.taskId, RemoteTaskPhase.SUCCEEDED, 100)

                override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                    ConnectionTestResult(true, 200, "OK", 1L)
            }

            val coordinator = VideoGenerationCoordinator(
                dao = dao,
                configStore = configStore,
                adapterRegistry = VideoModelAdapterRegistry(listOf(adapter)),
                httpClient = OkHttpClient(),
                shotsDir = shotsDir,
                imageHostUploader = ImageHostUploader(OkHttpClient()),
                circuitBreaker = ProviderCircuitBreaker()
            )

            // 1. Shot with local keyframe + local lastFrame -> uploaded & written back to DAO
            val res1 = coordinator.generateShot(shotWithLocalFrames.id)
            assertTrue("Expected success: ${res1.exceptionOrNull()}", res1.isSuccess)
            val req1 = capturedRequests[0]
            assertEquals("https://img.example.com/uploaded_kf.png", req1.firstFrameUrl)
            assertEquals("https://img.example.com/uploaded_tail.jpg", req1.lastFrameUrl)

            val persisted1 = dao.getShot(shotWithLocalFrames.id)!!
            assertEquals("https://img.example.com/uploaded_kf.png", persisted1.firstFrameUrl)
            assertEquals("https://img.example.com/uploaded_tail.jpg", persisted1.lastFrameUrl)

            // 2. Shot without firstFrame / keyframe -> firstFrameUrl stays blank (NOT backfilled from referenceImageUrls)
            val res2 = coordinator.generateShot(shotWithoutFirstFrame.id)
            assertTrue("Expected success: ${res2.exceptionOrNull()}", res2.isSuccess)
            val req2 = capturedRequests[1]
            assertEquals("", req2.firstFrameUrl)
            assertTrue(req2.referenceImageUrls.contains("https://cdn.example.com/char_ref.png"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `coordinator clears unuploadable local frames and logs warning instead of leaking local paths`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val dao = db.dramaDao()
            val configStore = SecureConfigStore(context)
            val validVideoFile = File(testRootDir, "done_clip2.mp4").apply {
                writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture())
            }
            val localFirst = File(testRootDir, "unuploadable_first.png").apply {
                writeBytes(ByteArray(32) { 0x11 })
            }
            val localLast = File(testRootDir, "unuploadable_last.png").apply {
                writeBytes(ByteArray(32) { 0x22 })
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
            configStore.saveImageHostConfig(
                ImageHostConfig(
                    mode = ImageHostMode.CUSTOM_MULTIPART,
                    uploadUrl = server.url("/upload").toString(),
                    responseUrlJsonPath = "data.url"
                )
            )

            // Both uploads fail with HTTP 500
            server.enqueue(MockResponse().setResponseCode(500).setBody("upload failed"))
            server.enqueue(MockResponse().setResponseCode(500).setBody("upload failed"))

            val project = DramaProject("proj_fail_up", "失败置空", DramaGenre.ANCIENT_MYSTERY, "测试", defaultProviderId = VideoProviderType.SEEDANCE.id)
            val ep = Episode("ep_fail_up", "proj_fail_up", 1, "第1集", "测试")
            val shot = StoryboardShot(
                id = "shot_fail_up",
                episodeId = "ep_fail_up",
                projectId = "proj_fail_up",
                shotIndex = 1,
                visualPrompt = "夜景街道",
                dialogue = "",
                firstFrameUrl = localFirst.absolutePath,
                lastFrameUrl = localLast.absolutePath,
                providerId = VideoProviderType.SEEDANCE.id
            )
            dao.upsertProject(project.toEntity())
            dao.upsertEpisode(ep.toEntity())
            dao.upsertShot(shot.toEntity())

            var capturedReq: VideoGenerationRequest? = null
            val adapter = object : VideoModelAdapter {
                override val providerType: VideoProviderType = VideoProviderType.SEEDANCE
                override suspend fun submitTask(
                    config: VideoModelConfig,
                    request: VideoGenerationRequest
                ): VideoTaskSubmission {
                    capturedReq = request
                    return VideoTaskSubmission("task_sanitized", immediateVideoUrl = videoServer.serve(validVideoFile))
                }

                override suspend fun pollStatus(
                    config: VideoModelConfig,
                    submission: VideoTaskSubmission
                ): VideoTaskStatusResult = VideoTaskStatusResult(submission.taskId, RemoteTaskPhase.SUCCEEDED, 100)

                override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                    ConnectionTestResult(true, 200, "OK", 1L)
            }

            val coordinator = VideoGenerationCoordinator(
                dao = dao,
                configStore = configStore,
                adapterRegistry = VideoModelAdapterRegistry(listOf(adapter)),
                httpClient = OkHttpClient(),
                shotsDir = shotsDir,
                imageHostUploader = ImageHostUploader(OkHttpClient()),
                circuitBreaker = ProviderCircuitBreaker()
            )

            val res = coordinator.generateShot(shot.id)
            assertTrue(res.isSuccess)
            assertNotNull(capturedReq)
            assertEquals("Local firstFrameUrl must never leak to remote API", "", capturedReq!!.firstFrameUrl)
            assertEquals("Local lastFrameUrl must never leak to remote API", "", capturedReq!!.lastFrameUrl)

            val logs = dao.observeTaskLogs().first()
            assertTrue(
                "Expected FRAME_UPLOAD failure log",
                logs.any { it.shotId == shot.id && it.action == "FRAME_UPLOAD" && !it.success }
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `executeWithRateLimitRetry honors retryAfterMs with jitter and logEvent redacts secrets`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)
        val validVideoFile = File(testRootDir, "done_retry.mp4").apply {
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
        val project = DramaProject("proj_retry", "限流重试", DramaGenre.ANCIENT_MYSTERY, "测试", defaultProviderId = VideoProviderType.SEEDANCE.id)
        val ep = Episode("ep_retry", "proj_retry", 1, "第1集", "测试")
        val shot = StoryboardShot(
            id = "shot_retry",
            episodeId = "ep_retry",
            projectId = "proj_retry",
            shotIndex = 1,
            visualPrompt = "霓虹雨巷",
            dialogue = "",
            providerId = VideoProviderType.SEEDANCE.id
        )
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(ep.toEntity())
        dao.upsertShot(shot.toEntity())

        var attempts = 0
        val adapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                attempts++
                if (attempts == 1) {
                    throw AdapterException(
                        httpCode = 429,
                        message = "Too Many Requests Authorization: Bearer sk-leaktest1234567890",
                        rawBody = """{"api_key":"sk-rawbodysecret987654"}""",
                        retryAfterMs = 3_000L
                    )
                }
                return VideoTaskSubmission("task_ok", immediateVideoUrl = videoServer.serve(validVideoFile))
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(submission.taskId, RemoteTaskPhase.SUCCEEDED, 100)

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }

        val recordedDelays = mutableListOf<Long>()
        val coordinator = VideoGenerationCoordinator(
            dao = dao,
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(listOf(adapter)),
            httpClient = OkHttpClient(),
            shotsDir = shotsDir,
            circuitBreaker = ProviderCircuitBreaker()
        )
        coordinator.retryJitterProvider = { 150L }
        coordinator.retryDelayAction = { ms -> recordedDelays.add(ms) }

        val res = coordinator.generateShot(shot.id)
        assertTrue(res.isSuccess)
        assertEquals(listOf(3_150L), recordedDelays)

        val logs = dao.observeTaskLogs().first()
        val retryLog = logs.firstOrNull { it.shotId == shot.id && it.action == "RETRY_SUBMIT" }
        assertNotNull(retryLog)
        assertFalse(retryLog!!.message.contains("sk-leaktest1234567890"))
        assertTrue(retryLog.message.contains("[REDACTED]"))
    }

    @Test
    fun `dynamic concurrency gate prevents doubling race during hot setMaxConcurrency updates`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)
        val validVideoFile = File(testRootDir, "done_gate.mp4").apply {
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
        val project = DramaProject("proj_gate", "动态并发", DramaGenre.ANCIENT_MYSTERY, "测试", defaultProviderId = VideoProviderType.SEEDANCE.id)
        val ep = Episode("ep_gate", "proj_gate", 1, "第1集", "测试")
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(ep.toEntity())
        listOf("shot_g1", "shot_g2", "shot_g3").forEachIndexed { idx, id ->
            dao.upsertShot(
                StoryboardShot(
                    id = id,
                    episodeId = "ep_gate",
                    projectId = "proj_gate",
                    shotIndex = idx + 1,
                    visualPrompt = "镜头 $id",
                    dialogue = "",
                    providerId = VideoProviderType.SEEDANCE.id
                ).toEntity()
            )
        }

        val entered1 = CompletableDeferred<Unit>()
        val entered2 = CompletableDeferred<Unit>()
        val release1 = CompletableDeferred<Unit>()
        val release2 = CompletableDeferred<Unit>()
        val entered3 = CompletableDeferred<Unit>()
        val currentInFlight = AtomicInteger(0)
        val peakInFlight = AtomicInteger(0)

        val adapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                val active = currentInFlight.incrementAndGet()
                peakInFlight.accumulateAndGet(active, ::maxOf)
                try {
                    when (request.shotId) {
                        "shot_g1" -> {
                            entered1.complete(Unit)
                            release1.await()
                        }
                        "shot_g2" -> {
                            entered2.complete(Unit)
                            release2.await()
                        }
                        "shot_g3" -> {
                            entered3.complete(Unit)
                        }
                    }
                    return VideoTaskSubmission("task_${request.shotId}", immediateVideoUrl = videoServer.serve(validVideoFile))
                } finally {
                    currentInFlight.decrementAndGet()
                }
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(submission.taskId, RemoteTaskPhase.SUCCEEDED, 100)

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }

        val coordinator = VideoGenerationCoordinator(
            dao = dao,
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(listOf(adapter)),
            httpClient = OkHttpClient(),
            shotsDir = shotsDir,
            circuitBreaker = ProviderCircuitBreaker()
        )
        coordinator.setMaxConcurrency(2)

        val job1 = async { coordinator.generateShot("shot_g1") }
        val job2 = async { coordinator.generateShot("shot_g2") }
        entered1.await()
        entered2.await()
        assertEquals(2, coordinator.activeConcurrencyCount())

        // Hot-update limit down to 1 while 2 are active: 3rd shot MUST NOT slip in!
        coordinator.setMaxConcurrency(1)
        val job3 = async { coordinator.generateShot("shot_g3") }
        repeat(5) { yield() }
        assertFalse("3rd shot must wait while 2 are active", entered3.isCompleted)

        // Finish shot 1 -> still 1 active == limit(1), so 3rd shot STILL must wait
        release1.complete(Unit)
        assertTrue(job1.await().isSuccess)
        repeat(5) { yield() }
        assertFalse("3rd shot must still wait when activeCount == new limit (1)", entered3.isCompleted)

        // Finish shot 2 -> activeCount drops to 0 < 1, so 3rd shot enters cleanly
        release2.complete(Unit)
        assertTrue(job2.await().isSuccess)
        entered3.await()
        assertTrue(job3.await().isSuccess)

        assertEquals("Peak concurrency must never exceed 2 during hot update", 2, peakInFlight.get())
        assertEquals(0, coordinator.activeConcurrencyCount())
    }

    @Test
    fun `extractLastFrame uses stepped backoff without 0L fallback and writes atomically`() = runTest {
        val fakeVideo = File(testRootDir, "tail_backoff.mp4").apply {
            writeBytes(byteArrayOf(0, 0, 0, 24, 102, 116, 121, 112))
        }
        ShadowMediaMetadataRetriever.addMetadata(
            fakeVideo.absolutePath,
            MediaMetadataRetriever.METADATA_KEY_DURATION,
            "2000"
        )

        // Case 1: Only frame at 0L exists (none at -80/-250/-500ms) -> must return null and keep existing file intact
        val frameAtZero = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }
        ShadowMediaMetadataRetriever.addFrame(fakeVideo.absolutePath, 0L, frameAtZero)

        val existingOut = File(testRootDir, "existing_tail.jpg").apply {
            writeBytes(byteArrayOf(0x01, 0x02, 0x03))
        }
        val zeroFallbackResult = FrameExtractorHelper.extractLastFrame(fakeVideo, existingOut)
        assertNull("extractLastFrame must not fall back to 0L frame", zeroFallbackResult)
        assertTrue("Existing output file must remain intact on failed extraction", existingOut.exists() && existingOut.length() == 3L)
        assertFalse(File(testRootDir, "${existingOut.name}.tmp").exists())

        // Case 2: Frame registered at duration - 250ms = 1750ms = 1_750_000us -> stepped backoff succeeds atomically
        val tailBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
        }
        ShadowMediaMetadataRetriever.addFrame(fakeVideo.absolutePath, 1_750_000L, tailBitmap)

        val tailOut = File(testRootDir, "nested/tail_stepped.jpg")
        val steppedResult = FrameExtractorHelper.extractLastFrame(fakeVideo, tailOut)
        assertEquals(tailOut, steppedResult)
        assertTrue(tailOut.exists() && tailOut.length() > 0L)
        assertFalse(File(tailOut.parentFile, "${tailOut.name}.tmp").exists())
    }
}
