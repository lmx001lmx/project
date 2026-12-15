package com.huangguo.drama.data.remote

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.LanOnlyCleartextInterceptor
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownServiceException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Wave13CrashRecoveryAndLanPolicyTest {
    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var configStore: SecureConfigStore
    private lateinit var testRootDir: File
    private lateinit var shotsDir: File
    private val clipBytes = Buffer()
        .writeInt(24)
        .writeUtf8("ftypisom")
        .writeInt(0)
        .writeUtf8("isommp42")
        .write(ByteArray(4096))
        .readByteArray()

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

    private suspend fun seedShot(
        provider: VideoProviderType = VideoProviderType.SEEDANCE,
        durationSeconds: Int = 5
    ): StoryboardShot {
        val project = DramaProject("project", "Mock drama", DramaGenre.CYBER_SCI_FI, "Test coordinator")
        val episode = Episode("episode", project.id, 1, "Episode 1", "Mock episode")
        val shot = StoryboardShot(
            id = "shot",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "A rainy street",
            dialogue = "Original dialogue",
            providerId = provider.id,
            durationSeconds = durationSeconds
        )
        val dao = db.dramaDao()
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())
        return shot
    }

    private suspend fun saveProvider(
        provider: VideoProviderType, baseUrl: String = "https://${provider.id}.example.test"
    ): VideoModelConfig = VideoModelConfig(
        providerType = provider,
        baseUrl = baseUrl,
        apiKey = "mock-${provider.id}-key",
        maxPollAttempts = 1
    ).also { configStore.saveProviderConfig(it) }

    private fun coordinator(client: OkHttpClient, vararg adapters: VideoModelAdapter): VideoGenerationCoordinator =
        VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = VideoModelAdapterRegistry(adapters.toList()),
            httpClient = client,
            shotsDir = shotsDir,
            circuitBreaker = ProviderCircuitBreaker()
        )

    private fun mockClient(respond: (Request) -> ResponseBody): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(respond(request))
                .build()
        }
        .build()

    private fun mockVideoBody(): ResponseBody = clipBytes.toResponseBody("video/mp4".toMediaType())

    private fun ledgerEntries(): List<ActualCostLedgerEntry> = File(testRootDir, "actual_cost_ledger.jsonl")
        .readLines()
        .map { Json.decodeFromString<ActualCostLedgerEntry>(it) }

    private class StubVideoAdapter(
        override val providerType: VideoProviderType = VideoProviderType.SEEDANCE,
        private val submit: suspend () -> VideoTaskSubmission,
        private val poll: suspend (VideoTaskSubmission) -> VideoTaskStatusResult = { error("Unexpected mock poll") }
    ) : VideoModelAdapter {
        override suspend fun submitTask(config: VideoModelConfig, request: VideoGenerationRequest): VideoTaskSubmission = submit()

        override suspend fun pollStatus(config: VideoModelConfig, submission: VideoTaskSubmission): VideoTaskStatusResult =
            poll(submission)

        override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult = error("Unexpected connection test")
    }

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
    fun `retrying DOWNLOADING shot after provider switch polls original task with original credentials`() = runTest {
        val original = saveProvider(VideoProviderType.SEEDANCE)
        val replacement = saveProvider(VideoProviderType.WANX)
        val pollUrl = "${original.baseUrl}/saved-tasks/task_existing_001"
        val videoUrl = "https://media.example.test/resumed.mp4"
        val shot = seedShot().copy(
            modelName = "seedance-original-model",
            status = ShotStatus.DOWNLOADING,
            progressPercent = 92,
            remoteTaskId = "task_existing_001",
            remotePollEndpoint = pollUrl
        )
        db.dramaDao().upsertShot(shot.toEntity())
        configStore.setActiveDefaultProvider(replacement.providerType.id)

        val requests = CopyOnWriteArrayList<Request>()
        val client = mockClient { request ->
            requests.add(request)
            when (request.url.toString()) {
                pollUrl -> """{"status":"succeeded","content":{"video_url":"$videoUrl"}}""".toResponseBody()
                videoUrl -> mockVideoBody()
                else -> throw IOException("Unexpected mock URL ${request.url}")
            }
        }
        val support = HttpAdapterSupport(client)
        val coordinator = coordinator(client, VolcengineSeedanceAdapter(support), DashScopeWanxAdapter(support))
        coordinator.projectVideoRoutingProvider = { projectId ->
            assertEquals(shot.projectId, projectId)
            ProjectModelRoutingConfig(
                projectId = projectId,
                videoProviderId = replacement.providerType.id,
                videoModelName = "wanx-new-model"
            )
        }

        val completed = coordinator.generateShot(shot.id).getOrThrow()

        assertEquals(listOf(pollUrl, videoUrl), requests.map { it.url.toString() })
        assertTrue(requests.all { it.method == "GET" })
        assertEquals(listOf("Bearer ${original.apiKey}", null), requests.map { it.header("Authorization") })
        assertEquals(ShotStatus.COMPLETED, completed.status)
        assertEquals(original.providerType.id, completed.providerId)
        assertEquals(shot.modelName, completed.modelName)
        assertEquals(shot.remoteTaskId, completed.remoteTaskId)
        assertEquals(shot.remotePollEndpoint, completed.remotePollEndpoint)
        assertFalse(File(testRootDir, "actual_cost_ledger.jsonl").exists())
    }

    @Test
    fun `same shot cannot submit twice while first submit is waiting for task ID`() = runTest {
        val shot = seedShot()
        saveProvider(VideoProviderType.SEEDANCE)
        val submitting = CompletableDeferred<Unit>()
        val finishSubmit = CompletableDeferred<Unit>()
        val submitCount = AtomicInteger()
        val adapter = StubVideoAdapter(
            submit = {
                if (submitCount.incrementAndGet() == 1) {
                    submitting.complete(Unit)
                    finishSubmit.await()
                }
                VideoTaskSubmission(taskId = "claimed-task", immediateVideoUrl = "https://media.example.test/clip.mp4")
            }
        )
        val coordinator = coordinator(mockClient { mockVideoBody() }, adapter)
        val first = async { coordinator.generateShot(shot.id) }

        try {
            submitting.await()
            val inFlight = checkNotNull(db.dramaDao().getShot(shot.id))
            assertEquals(ShotStatus.SUBMITTING.name, inFlight.statusName)
            assertTrue(inFlight.remoteTaskId.isBlank())
            val duplicate = coordinator.generateShot(shot.id, forceNewSubmit = true)
            assertTrue(duplicate.isFailure)
            assertEquals(1, submitCount.get())
        } finally {
            finishSubmit.complete(Unit)
        }
        val completed = first.await().getOrThrow()
        assertEquals("claimed-task", completed.remoteTaskId)
        assertEquals(1, db.dramaDao().getShotTakes(shot.id).size)
        assertEquals(listOf("claimed-task"), ledgerEntries().map { it.taskId })
    }

    @Test
    fun `lost submission response blocks automatic failover and repeat generation after restart`() = runTest {
        val shot = seedShot()
        saveProvider(VideoProviderType.SEEDANCE)
        saveProvider(VideoProviderType.KLING)
        val calls = mutableListOf<String>()
        val primary = StubVideoAdapter(submit = {
            calls += "primary"
            throw IOException("timeout reading response for job 5031")
        })
        val backup = StubVideoAdapter(VideoProviderType.KLING, submit = {
            calls += "backup"
            error("unexpected failover")
        })
        repeat(2) {
            val coordinator = coordinator(mockClient { mockVideoBody() }, primary, backup)
            coordinator.shotBudgetGuard = { _, _, _ -> }
            val failure = checkNotNull(coordinator.generateShot(shot.id).exceptionOrNull())
            assertTrue(failure is UnconfirmedVideoSubmission)
            assertFalse(com.huangguo.drama.work.BatchGenerationWorker.classifyWorkerError(failure).second)
            assertTrue(coordinator.generateShot(shot.id, forceNewSubmit = true).exceptionOrNull() is UnconfirmedVideoSubmission)
        }
        assertEquals(listOf("primary"), calls)
        val pending = BudgetLedgerCoordinator.pendingReservations(File(testRootDir, "actual_cost_ledger.jsonl")).single()
        assertTrue(pending.dispatchStarted)
        assertEquals(shot.id, pending.videoShotId)
    }

    @Test
    fun `custom request validation can be corrected but a success without a task id cannot be replayed`() = runTest {
        val shot = seedShot(VideoProviderType.CUSTOM_REST)
        val config = saveProvider(VideoProviderType.CUSTOM_REST)
        val ledger = File(testRootDir, "actual_cost_ledger.jsonl")
        val calls = AtomicInteger()
        val client = mockClient {
            calls.incrementAndGet()
            "{}".toResponseBody("application/json".toMediaType())
        }
        var archives = 0
        val coordinator = coordinator(client, CustomRestVideoAdapter(HttpAdapterSupport(client)))
        coordinator.shotBudgetGuard = { _, _, _ -> }
        coordinator.archiveBeforeSubmit = { archives++ }
        for (invalid in listOf(config.customTemplate.copy(submitPath = "https://other.example.test/jobs"),
            config.customTemplate.copy(authHeaderName = "Invalid Header"))) {
            configStore.saveProviderConfig(config.copy(customTemplate = invalid))
            val error = coordinator.generateShot(shot.id).exceptionOrNull()
            assertTrue(error != null && error !is UnconfirmedVideoSubmission)
            assertTrue(BudgetLedgerCoordinator.pendingReservations(ledger).isEmpty())
            assertEquals(shot.toEntity(), db.dramaDao().getShot(shot.id))
        }
        assertEquals(0, calls.get())
        assertEquals(0, archives)
        configStore.saveProviderConfig(config)
        repeat(2) {
            assertTrue(coordinator.generateShot(shot.id).exceptionOrNull() is UnconfirmedVideoSubmission)
        }
        assertEquals(1, calls.get())
        assertEquals(1, archives)
        val pending = BudgetLedgerCoordinator.pendingReservations(ledger).single()
        assertTrue(pending.dispatchStarted)
        assertEquals(shot.id, pending.videoShotId)
    }

    @Test
    fun `HTTP 408 with a rate limit message cannot trigger a second submission`() = runTest {
        val shot = seedShot()
        saveProvider(VideoProviderType.SEEDANCE)
        var attempts = 0
        val adapter = StubVideoAdapter(submit = {
            attempts++
            throw AdapterException(408, "request timeout after rate limit")
        })
        val coordinator = coordinator(mockClient { mockVideoBody() }, adapter)
        coordinator.shotBudgetGuard = { _, _, _ -> }
        assertTrue(coordinator.generateShot(shot.id).exceptionOrNull() is UnconfirmedVideoSubmission)
        val forced = kotlinx.coroutines.withContext(com.huangguo.drama.data.OperationCosts()) {
            coordinator.generateShot(shot.id, forceNewSubmit = true)
        }
        assertTrue(forced.exceptionOrNull() is UnconfirmedVideoSubmission)
        assertEquals(1, attempts)
    }

    @Test
    fun `explicit throttling retries the same submission without extra charges`() = runTest {
        val shot = seedShot()
        saveProvider(VideoProviderType.SEEDANCE)
        val ledger = File(testRootDir, "actual_cost_ledger.jsonl")
        var calls = 0
        val adapter = StubVideoAdapter(submit = {
            assertTrue(BudgetLedgerCoordinator.pendingReservations(ledger).single().dispatchStarted)
            when (++calls) {
                1 -> throw AdapterException(429, "rate limited")
                2 -> throw AdapterException(503, "overloaded")
                else -> VideoTaskSubmission("accepted", immediateVideoUrl = "https://media.example.test/clip.mp4")
            }
        })
        val coordinator = coordinator(mockClient { mockVideoBody() }, adapter)
        coordinator.shotBudgetGuard = { _, _, _ -> }
        var backoffs = 0
        coordinator.retryDelayAction = {
            val held = BudgetLedgerCoordinator.pendingReservations(ledger).single()
            assertFalse(held.dispatchStarted)
            assertTrue(held.amountCny > 0.0)
            backoffs++
        }
        assertEquals("accepted", coordinator.generateShot(shot.id).getOrThrow().remoteTaskId)
        assertEquals(2, backoffs)
        assertEquals(3, calls)
        assertEquals(listOf("RATE_LIMITED", "RATE_LIMITED", "SUCCEEDED"), ledgerEntries().map { it.outcome })
        assertEquals(1, ledgerEntries().count { it.amountCny > 0 })
        assertTrue(BudgetLedgerCoordinator.pendingReservations(File(testRootDir, "actual_cost_ledger.jsonl")).isEmpty())
    }

    @Test
    fun `locking during backoff cancels the next attempt without retaining a rejected charge`() = runTest {
        val shot = seedShot()
        saveProvider(VideoProviderType.SEEDANCE)
        var calls = 0
        val adapter = StubVideoAdapter(submit = { calls++; throw AdapterException(429, "rate limited") })
        val coordinator = coordinator(mockClient { mockVideoBody() }, adapter)
        coordinator.shotBudgetGuard = { _, _, _ -> }
        coordinator.isShotLocked = { calls > 0 }
        assertTrue(coordinator.generateShot(shot.id).exceptionOrNull()?.message.orEmpty().contains("锁定"))
        assertEquals(1, calls)
        assertTrue(BudgetLedgerCoordinator.pendingReservations(File(testRootDir, "actual_cost_ledger.jsonl")).isEmpty())
    }

    @Test
    fun `unconfigured provider and budget rejection leave the completed take intact`() = runTest {
        val shot = seedShot().copy(status = ShotStatus.COMPLETED, progressPercent = 100,
            remoteTaskId = "old", remotePollEndpoint = "https://media.example.test/old",
            remoteVideoUrl = "https://media.example.test/old.mp4", localVideoPath = "original.mp4")
        val dao = db.dramaDao()
        dao.upsertShot(shot.toEntity())
        var archived = 0
        var submitted = 0
        val coordinator = coordinator(mockClient { mockVideoBody() }, StubVideoAdapter(submit = {
            submitted++
            error("unexpected billable request")
        }))
        coordinator.archiveBeforeSubmit = { archived++ }
        assertTrue(coordinator.generateShot(shot.id, forceNewSubmit = true).isFailure)
        assertEquals(shot.toEntity(), dao.getShot(shot.id))
        saveProvider(VideoProviderType.SEEDANCE)
        coordinator.shotBudgetGuard = { _, _, _ ->
            assertEquals(shot.toEntity(), dao.getShot(shot.id))
            throw BudgetExceededException("budget")
        }
        val denied = coordinator.generateShot(shot.id, forceNewSubmit = true)
        assertTrue(denied.exceptionOrNull() is BudgetExceededException)
        assertEquals(shot.toEntity(), dao.getShot(shot.id))
        assertEquals(0, submitted)
        assertEquals(0, archived)
    }

    @Test
    fun `cancelled remake restores original metadata unless another editor replaced the shot`() = runTest {
        val shot = seedShot().copy(status = ShotStatus.COMPLETED, progressPercent = 100, modelName = "original",
            remoteTaskId = "accepted", remotePollEndpoint = "https://media.example.test/accepted",
            remoteVideoUrl = "https://media.example.test/old.mp4", localVideoPath = "old.mp4", lipSyncedVideoPath = "lip.mp4")
        val dao = db.dramaDao()
        dao.upsertShot(shot.toEntity())
        saveProvider(VideoProviderType.SEEDANCE)
        for (edit in listOf(false, true)) {
            val sent = CompletableDeferred<Unit>()
            val coordinator = coordinator(mockClient { mockVideoBody() }, StubVideoAdapter(submit = {
                sent.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }))
            val job = async { coordinator.generateShot(shot.id, forceNewSubmit = true) }
            sent.await()
            assertEquals(shot.toEntity(), dao.getShot(shot.id))
            val expected = if (edit) shot.copy(dialogue = "edited", remoteTaskId = "replacement") else shot
            if (edit) dao.upsertShot(expected.toEntity())
            job.cancelAndJoin()
            assertEquals(expected.toEntity(), dao.getShot(shot.id))
        }
    }

    @Test
    fun `rejected forced replacement keeps the previous accepted job resumable`() = runTest {
        val shot = seedShot().copy(status = ShotStatus.POLLING, progressPercent = 62,
            remoteTaskId = "prior", remotePollEndpoint = "https://seedance.example.test/tasks/prior")
        db.dramaDao().upsertShot(shot.toEntity())
        saveProvider(VideoProviderType.SEEDANCE)
        val coordinator = coordinator(mockClient { mockVideoBody() }, StubVideoAdapter(submit = {
            throw AdapterException(422, "invalid prompt")
        }))
        coordinator.shotBudgetGuard = { _, _, _ -> }
        assertTrue(coordinator.generateShot(shot.id, forceNewSubmit = true, enableFailover = false).isFailure)
        assertEquals(shot.toEntity(), db.dramaDao().getShot(shot.id))
        assertTrue(BudgetLedgerCoordinator.pendingReservations(File(testRootDir, "actual_cost_ledger.jsonl")).isEmpty())
    }

    @Test
    fun `cancellation interrupts a blocked model response while retaining the dispatched charge`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val shot = seedShot(VideoProviderType.CUSTOM_REST)
            configStore.saveProviderConfig(VideoModelConfig(providerType = VideoProviderType.CUSTOM_REST,
                baseUrl = server.url("/").toString(), apiKey = "mock-key"))
            val client = OkHttpClient.Builder().readTimeout(15, TimeUnit.SECONDS).build()
            val coordinator = coordinator(client, CustomRestVideoAdapter(HttpAdapterSupport(client)))
            coordinator.shotBudgetGuard = { _, _, _ -> }
            val job = async(Dispatchers.IO) { coordinator.generateShot(shot.id) }
            try {
                assertEquals("POST", server.takeRequest(5, TimeUnit.SECONDS)?.method)
            } finally {
                withTimeout(3_000L) { job.cancelAndJoin() }
            }
            assertEquals(shot.toEntity(), db.dramaDao().getShot(shot.id))
            val ledger = File(testRootDir, "actual_cost_ledger.jsonl")
            assertTrue(BudgetLedgerCoordinator.pendingReservations(ledger).single().dispatchStarted)
            assertTrue(coordinator.generateShot(shot.id).exceptionOrNull() is UnconfirmedVideoSubmission)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `cancelling a dispatched submission retains its liability and blocks another post`() = runTest {
        val shot = seedShot()
        saveProvider(VideoProviderType.SEEDANCE)
        val dispatched = CompletableDeferred<Unit>()
        var calls = 0
        val adapter = StubVideoAdapter(submit = {
            calls++
            check(calls == 1)
            dispatched.complete(Unit)
            kotlinx.coroutines.awaitCancellation()
        })
        val coordinator = coordinator(mockClient { mockVideoBody() }, adapter)
        coordinator.shotBudgetGuard = { _, _, _ -> }
        val job = async { coordinator.generateShot(shot.id) }
        dispatched.await()
        job.cancelAndJoin()
        val pending = BudgetLedgerCoordinator.pendingReservations(File(testRootDir, "actual_cost_ledger.jsonl")).single()
        assertTrue(pending.dispatchStarted)
        assertTrue(coordinator.generateShot(shot.id).exceptionOrNull() is UnconfirmedVideoSubmission)
        assertEquals(1, calls)
    }

    @Test
    fun `missing original provider keeps accepted task and never routes a new submission`() = runTest {
        val accepted = seedShot().copy(status = ShotStatus.POLLING, providerId = "removed_provider", remoteTaskId = "prior")
        db.dramaDao().upsertShot(accepted.toEntity())
        saveProvider(VideoProviderType.SEEDANCE)
        val adapter = StubVideoAdapter(submit = { error("no new submission allowed") })
        val coordinator = coordinator(mockClient { error("no download allowed") }, adapter)
        val result = coordinator.generateShot(accepted.id)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("原视频供应商"))
        assertEquals(accepted.toEntity(), db.dramaDao().getShot(accepted.id))
        assertFalse(File(testRootDir, "actual_cost_ledger.jsonl").exists())
    }

    @Test
    fun `poll transport failure preserves accepted task and retry resumes without failover`() = runTest {
        assertAcceptedTaskResumes(ShotStatus.POLLING)
    }

    @Test
    fun `interrupted video download preserves accepted task and retry resumes without failover`() = runTest {
        assertAcceptedTaskResumes(ShotStatus.DOWNLOADING)
    }

    @Test
    fun `synchronous custom REST result resumes its saved download without a poll endpoint`() = runTest {
        val shot = seedShot(VideoProviderType.CUSTOM_REST)
        val provider = saveProvider(VideoProviderType.CUSTOM_REST)
        val submitUrl = "${provider.baseUrl}${provider.customTemplate.submitPath}"
        val videoUrl = "https://media.example.test/sync-result.mp4"
        val requests = CopyOnWriteArrayList<Request>()
        val downloads = AtomicInteger()
        val client = mockClient { request ->
            requests.add(request)
            when (request.url.toString()) {
                submitUrl -> """{"video_url":"$videoUrl"}""".toResponseBody()
                videoUrl -> {
                    if (downloads.incrementAndGet() == 1) throw IOException("Mock CDN disconnected")
                    mockVideoBody()
                }
                else -> error("Unexpected request ${request.method} ${request.url}")
            }
        }
        val coordinator = coordinator(client, CustomRestVideoAdapter(HttpAdapterSupport(client)))

        assertTrue(coordinator.generateShot(shot.id).exceptionOrNull() is IOException)
        val accepted = checkNotNull(db.dramaDao().getShot(shot.id))
        assertEquals(ShotStatus.DOWNLOADING.name, accepted.statusName)
        assertEquals(videoUrl, accepted.remoteVideoUrl)
        assertTrue(accepted.remotePollEndpoint.isBlank())

        val restored = coordinator.generateShot(shot.id).getOrThrow()
        assertEquals(accepted.remoteTaskId, restored.remoteTaskId)
        assertEquals(ShotStatus.COMPLETED, restored.status)
        assertEquals(listOf(submitUrl, videoUrl, videoUrl), requests.map { it.url.toString() })
        assertEquals(listOf(accepted.remoteTaskId), ledgerEntries().map { it.taskId })
    }

    @Test
    fun `accepted video survives failed Room binding and a settled ledger without a second submission`() = runTest {
        val shot = seedShot()
        val provider = saveProvider(VideoProviderType.SEEDANCE)
        val submits = AtomicInteger()
        val taskId = "accepted-before-room"
        val adapter = StubVideoAdapter(submit = {
            submits.incrementAndGet()
            VideoTaskSubmission(taskId = taskId, pollEndpointHint = "${provider.baseUrl}/tasks/$taskId")
        }, poll = { saved ->
            assertEquals(taskId, saved.taskId)
            VideoTaskStatusResult(taskId, RemoteTaskPhase.SUCCEEDED, videoUrl = "${provider.baseUrl}/clip.mp4")
        })
        val sql = db.openHelper.writableDatabase
        sql.execSQL("""CREATE TRIGGER reject_binding BEFORE INSERT ON storyboard_shots
            WHEN NEW.remoteTaskId = '$taskId' BEGIN SELECT RAISE(ABORT, 'mock binding failure'); END""")
        val client = mockClient { mockVideoBody() }
        try {
            assertTrue(coordinator(client, adapter).generateShot(shot.id).isFailure)
        } finally {
            sql.execSQL("DROP TRIGGER reject_binding")
        }
        val dao = db.dramaDao()
        val failed = checkNotNull(dao.getShot(shot.id))
        assertTrue(failed.remoteTaskId.isBlank())
        assertEquals(listOf(taskId), ledgerEntries().map { it.taskId })
        dao.upsertShot(failed.copy(dialogue = "Edited after acceptance"))
        assertTrue(coordinator(client, adapter).generateShot(shot.id).isFailure)
        assertEquals(1, submits.get())
        dao.upsertShot(failed)
        val restored = coordinator(client, adapter).generateShot(shot.id).getOrThrow()
        assertEquals(ShotStatus.COMPLETED, restored.status)
        assertEquals(taskId, restored.remoteTaskId)
        assertEquals(1, submits.get())
        assertEquals(listOf(taskId), ledgerEntries().map { it.taskId })
    }

    private suspend fun assertAcceptedTaskResumes(failedAt: ShotStatus) {
        val shot = seedShot()
        val submitCount = AtomicInteger()
        val backupSubmitCount = AtomicInteger()
        val polledTasks = mutableListOf<Pair<String, String>>()
        MockWebServer().use { downloadServer ->
            downloadServer.start(InetAddress.getByName("127.0.0.1"), 0)
            val origin = downloadServer.url("/").newBuilder().host("127.0.0.1").build().toString().trimEnd('/')
            val videoUrl = "$origin/clip.mp4"
            val primary = saveProvider(VideoProviderType.SEEDANCE, origin)
            val backup = saveProvider(VideoProviderType.WANX)
            val task = VideoTaskSubmission(
                taskId = "accepted-task",
                pollEndpointHint = "${primary.baseUrl}/tasks/accepted-task"
            )
            if (failedAt == ShotStatus.DOWNLOADING) {
                downloadServer.enqueue(
                    MockResponse().setBody(Buffer().write(clipBytes))
                        .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                )
            }
            val coordinator = coordinator(
                OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
                StubVideoAdapter(
                    submit = {
                        submitCount.incrementAndGet()
                        task
                    },
                    poll = { submission ->
                        polledTasks.add(submission.taskId to submission.pollEndpointHint)
                        if (failedAt == ShotStatus.POLLING && polledTasks.size == 1) {
                            throw IOException("mock poll connection dropped")
                        }
                        VideoTaskStatusResult(submission.taskId, RemoteTaskPhase.SUCCEEDED, videoUrl = videoUrl)
                    }
                ),
                StubVideoAdapter(backup.providerType, submit = {
                    backupSubmitCount.incrementAndGet()
                    error("Accepted tasks must never fail over after a transport error")
                })
            )

            val failed = coordinator.generateShot(shot.id)
            assertTrue("Expected mock transport error, got ${failed.exceptionOrNull()}", failed.exceptionOrNull() is IOException)
            val persisted = checkNotNull(db.dramaDao().getShot(shot.id))
            assertEquals(failedAt.name, persisted.statusName)
            assertEquals(primary.providerType.id, persisted.providerId)
            assertEquals(task.taskId, persisted.remoteTaskId)
            assertEquals(task.pollEndpointHint, persisted.remotePollEndpoint)
            assertTrue(shotsDir.listFiles().orEmpty().isEmpty())

            downloadServer.enqueue(MockResponse().setBody(Buffer().write(clipBytes)))
            val completed = coordinator.generateShot(shot.id).getOrThrow()

            assertEquals(ShotStatus.COMPLETED, completed.status)
            assertEquals(task.taskId, completed.remoteTaskId)
            assertArrayEquals(clipBytes, File(completed.localVideoPath).readBytes())
            assertEquals(List(2) { task.taskId to task.pollEndpointHint }, polledTasks)
            assertEquals(if (failedAt == ShotStatus.DOWNLOADING) 2 else 1, downloadServer.requestCount)
            assertEquals(1, submitCount.get())
            assertEquals(0, backupSubmitCount.get())
            assertEquals(listOf(task.taskId), ledgerEntries().map { it.taskId })
        }
    }

    @Test
    fun `completion preserves reordering during download`() = runTest {
        val shot = seedShot()
        val dao = db.dramaDao()
        val completed = completeAfterConcurrentChange(shot.id) {
            val downloading = checkNotNull(dao.getShot(shot.id))
            assertEquals(ShotStatus.DOWNLOADING.name, downloading.statusName)
            dao.upsertShot(downloading.copy(shotIndex = 2))
        }.getOrThrow()

        assertEquals(shot.dialogue, completed.dialogue)
        assertEquals(2, completed.shotIndex)
        assertEquals(ShotStatus.COMPLETED, completed.status)
        val persisted = checkNotNull(dao.getShot(shot.id))
        assertEquals(completed.dialogue, persisted.dialogue)
        assertEquals(completed.shotIndex, persisted.shotIndex)
        assertEquals(completed.localVideoPath, persisted.localVideoPath)
        assertEquals(completed.localVideoPath, dao.getShotTakes(shot.id).single().localVideoPath)
        assertArrayEquals(clipBytes, File(completed.localVideoPath).readBytes())
    }

    @Test
    fun `changed dialogue rejects late completion and removes downloaded file`() = runTest {
        val shot = seedShot()
        val dao = db.dramaDao()
        val result = completeAfterConcurrentChange(shot.id) {
            val downloading = checkNotNull(dao.getShot(shot.id))
            dao.upsertShot(downloading.copy(dialogue = "Edited dialogue", statusName = ShotStatus.DRAFT.name,
                remoteTaskId = "", remoteVideoUrl = ""))
        }
        assertTrue(result.isFailure)
        val row = checkNotNull(dao.getShot(shot.id))
        assertEquals("Edited dialogue", row.dialogue)
        assertEquals(ShotStatus.DRAFT.name, row.statusName)
        assertTrue(dao.getShotTakes(shot.id).isEmpty())
        assertTrue(row.localVideoPath.isEmpty())
    }

    @Test
    fun `late download failure cannot mark a replacement remote task as failed`() = runTest {
        val shot = seedShot()
        val dao = db.dramaDao()
        val result = completeAfterConcurrentChange(shot.id) {
            val row = checkNotNull(dao.getShot(shot.id))
            dao.upsertShot(row.copy(statusName = ShotStatus.POLLING.name, remoteTaskId = "replacement",
                remoteVideoUrl = "", progressPercent = 31, errorMessage = ""))
        }
        assertTrue(result.isFailure)
        val latest = checkNotNull(dao.getShot(shot.id))
        assertEquals("replacement", latest.remoteTaskId)
        assertEquals(ShotStatus.POLLING.name, latest.statusName)
        assertEquals(31, latest.progressPercent)
        assertEquals("", latest.errorMessage)
        assertTrue(dao.getShotTakes(shot.id).isEmpty())
        assertTrue(shotsDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `completion after deletion leaves no shot take or downloaded video`() = runTest {
        val shot = seedShot()
        val dao = db.dramaDao()
        val result = completeAfterConcurrentChange(shot.id) {
            assertEquals(ShotStatus.DOWNLOADING.name, dao.getShot(shot.id)?.statusName)
            dao.deleteShotCascade(shot.id)
        }

        assertTrue(result.isFailure)
        assertNull(dao.getShot(shot.id))
        assertTrue(dao.getShotTakes(shot.id).isEmpty())
        assertTrue(shotsDir.listFiles().orEmpty().isEmpty())
    }

    private suspend fun completeAfterConcurrentChange(
        shotId: String,
        change: suspend () -> Unit
    ): Result<StoryboardShot> = coroutineScope {
        saveProvider(VideoProviderType.SEEDANCE)
        val downloadStarted = CompletableDeferred<Unit>()
        val finishDownload = CountDownLatch(1)
        val client = mockClient {
            downloadStarted.complete(Unit)
            assertTrue("Timed out waiting for concurrent shot change", finishDownload.await(15, TimeUnit.SECONDS))
            mockVideoBody()
        }
        val adapter = StubVideoAdapter(submit = {
            VideoTaskSubmission(taskId = "pending-clip", immediateVideoUrl = "https://media.example.test/clip.mp4")
        })
        val coordinator = coordinator(client, adapter)
        val generation = async { coordinator.generateShot(shotId) }
        try {
            downloadStarted.await()
            change()
        } finally {
            finishDownload.countDown()
        }
        generation.await()
    }

    @Test
    fun `WANX six second shot uses ten seconds for request guard reservation and settlement`() = runTest {
        assertDurationTier(
            provider = VideoProviderType.WANX,
            requestedSeconds = 6,
            expectedCost = 2.40,
            submitResponse = """{"output":{"task_id":"tier-task"}}""",
            pollResponse = { url -> """{"output":{"task_status":"SUCCEEDED","video_url":"$url"}}""" },
            requestDuration = { body -> body.getValue("parameters").jsonObject.getValue("duration").jsonPrimitive.int },
            createAdapter = ::DashScopeWanxAdapter
        )
    }

    @Test
    fun `Hailuo seven second shot uses ten seconds for request guard reservation and settlement`() = runTest {
        assertDurationTier(
            provider = VideoProviderType.HAILUO,
            requestedSeconds = 7,
            expectedCost = 4.00,
            submitResponse = """{"task_id":"tier-task"}""",
            pollResponse = { url -> """{"status":"Success","video_url":"$url"}""" },
            requestDuration = { body -> body.getValue("duration").jsonPrimitive.int },
            createAdapter = ::MiniMaxHailuoAdapter
        )
    }

    @Test
    fun `Hailuo missing result file preserves accepted job through retries`() = runTest {
        val shot = seedShot(VideoProviderType.HAILUO)
        saveProvider(VideoProviderType.HAILUO)
        val submits = AtomicInteger()
        val lookups = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            var code = 200
            val body = when {
                request.method == "POST" -> {
                    submits.incrementAndGet()
                    """{"task_id":"accepted"}""".toResponseBody()
                }
                request.url.encodedPath == "/v1/query/video_generation" -> {
                    assertEquals("accepted", request.url.queryParameter("task_id"))
                    """{"status":"Success","file_id":"rendered"}""".toResponseBody()
                }
                request.url.encodedPath == "/v1/files/retrieve" -> {
                    code = when (lookups.incrementAndGet()) { 1 -> 404; 2 -> 410; else -> 200 }
                    """{"download_url":"https://media.example.test/done.mp4"}""".toResponseBody()
                }
                else -> mockVideoBody()
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("mock").body(body).build()
        }.build()
        val coordinator = coordinator(client, MiniMaxHailuoAdapter(HttpAdapterSupport(client)))
        for (code in listOf(404, 410)) {
            val error = coordinator.generateShot(shot.id).exceptionOrNull() as AdapterException
            assertEquals(code, error.httpCode)
            val row = checkNotNull(db.dramaDao().getShot(shot.id))
            assertEquals("accepted", row.remoteTaskId)
            assertEquals(ShotStatus.POLLING.name, row.statusName)
        }
        assertEquals(ShotStatus.COMPLETED, coordinator.generateShot(shot.id).getOrThrow().status)
        assertEquals(1, submits.get())
        assertEquals("accepted", ledgerEntries().single().taskId)
    }

    private suspend fun assertDurationTier(
        provider: VideoProviderType,
        requestedSeconds: Int,
        expectedCost: Double,
        submitResponse: String,
        pollResponse: (String) -> String,
        requestDuration: (JsonObject) -> Int,
        createAdapter: (HttpAdapterSupport) -> VideoModelAdapter
    ) {
        val shot = seedShot(provider, durationSeconds = requestedSeconds)
        val config = saveProvider(provider)
        val providerHost = config.baseUrl.toHttpUrl().host
        val videoUrl = "https://media.example.test/tier.mp4"
        val wireDuration = AtomicInteger()
        val client = mockClient { request ->
            when {
                request.url.toString() == videoUrl -> mockVideoBody()
                request.url.host != providerHost ->
                    throw IOException("Unexpected mock host ${request.url.host}")
                request.method == "POST" -> {
                    val buffer = Buffer()
                    checkNotNull(request.body).writeTo(buffer)
                    val body = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
                    wireDuration.set(requestDuration(body))
                    submitResponse.toResponseBody()
                }
                else -> pollResponse(videoUrl).toResponseBody()
            }
        }
        val realAdapter = createAdapter(HttpAdapterSupport(client))
        val ledger = File(testRootDir, "actual_cost_ledger.jsonl")
        val adapter = object : VideoModelAdapter by realAdapter {
            override suspend fun submitTask(config: VideoModelConfig, request: VideoGenerationRequest): VideoTaskSubmission {
                val reservation = BudgetLedgerCoordinator.pendingReservations(ledger).single()
                assertEquals(shot.projectId, reservation.projectId)
                assertEquals(expectedCost, reservation.amountCny, 0.0001)
                return realAdapter.submitTask(config, request)
            }
        }
        val coordinator = coordinator(client, adapter)
        val guards = mutableListOf<Triple<String, VideoProviderType, Int>>()
        coordinator.shotBudgetGuard = { projectId, providerType, duration ->
            guards.add(Triple(projectId, providerType, duration))
        }

        val completed = coordinator.generateShot(shot.id).getOrThrow()

        assertEquals(requestedSeconds, completed.durationSeconds)
        assertEquals(10, wireDuration.get())
        assertEquals(listOf(Triple(shot.projectId, provider, 10)), guards)
        val entry = ledgerEntries().single()
        assertEquals("tier-task", entry.taskId)
        assertEquals(provider.id, entry.providerId)
        assertEquals(wireDuration.get(), entry.durationSeconds)
        assertEquals(expectedCost, entry.amountCny, 0.0001)
        assertTrue(BudgetLedgerCoordinator.pendingReservations(ledger).isEmpty())
        val take = db.dramaDao().getShotTakes(shot.id).single()
        assertTrue(take.note.contains("durationSec=10"))
        assertTrue(take.note.contains("costCny=${String.format(Locale.US, "%.2f", expectedCost)}"))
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
