package com.huangguo.drama.data

import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.data.local.SecretCipher
import com.huangguo.drama.data.remote.AdapterException
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.isDeterministicImageRejection
import com.huangguo.drama.data.remote.ComfyUiImageClient
import com.huangguo.drama.data.remote.DEFAULT_OKHTTP_MAX_REQUESTS
import com.huangguo.drama.data.remote.DEFAULT_OKHTTP_MAX_REQUESTS_PER_HOST
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.createHighConcurrencyOkHttpDispatcher
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher as MockDispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ImageConcurrencyTest {

    private val minimalPngBytes = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    )

    private val altPngBytes = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
    )

    private val fakeCipher = object : SecretCipher {
        override fun encrypt(plainText: String): String = plainText.reversed()
        override fun decrypt(cipherText: String): String = cipherText.reversed()
    }

    @Test
    fun effectiveMaxConcurrencyClampsWithinBounds() {
        assertEquals(ImageModelConfig.DEFAULT_MAX_CONCURRENCY, ImageModelConfig().effectiveMaxConcurrency())
        assertEquals(1, ImageModelConfig(maxConcurrency = -3).effectiveMaxConcurrency())
        assertEquals(1, ImageModelConfig(maxConcurrency = 0).effectiveMaxConcurrency())
        assertEquals(6, ImageModelConfig(maxConcurrency = 6).effectiveMaxConcurrency())
        assertEquals(50, ImageModelConfig(maxConcurrency = 50).effectiveMaxConcurrency())
        assertEquals(ImageModelConfig.MAX_CONCURRENCY_LIMIT, ImageModelConfig(maxConcurrency = 99).effectiveMaxConcurrency())
    }

    @Test
    fun highConcurrencyDispatcherAllowsEightSimultaneousSameHostRequests() = runBlocking {
        val dispatcher = createHighConcurrencyOkHttpDispatcher()
        assertEquals(DEFAULT_OKHTTP_MAX_REQUESTS, dispatcher.maxRequests)
        assertEquals(DEFAULT_OKHTTP_MAX_REQUESTS_PER_HOST, dispatcher.maxRequestsPerHost)
        assertTrue(dispatcher.maxRequestsPerHost >= ImageModelConfig.MAX_CONCURRENCY_LIMIT)

        val server = MockWebServer()
        val arrived = CountDownLatch(8)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        server.dispatcher = object : MockDispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val now = active.incrementAndGet()
                peak.accumulateAndGet(now, ::maxOf)
                arrived.countDown()
                val allInFlight = arrived.await(5, TimeUnit.SECONDS)
                active.decrementAndGet()
                return if (allInFlight) {
                    MockResponse().setResponseCode(200).setBody("ok")
                } else {
                    MockResponse().setResponseCode(500).setBody("throttled")
                }
            }
        }
        server.start()
        val client = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
        try {
            val codes = coroutineScope {
                (1..8).map { idx ->
                    async(Dispatchers.IO) {
                        val req = Request.Builder().url(server.url("/img/$idx")).build()
                        suspendCancellableCoroutine<Int> { cont ->
                            val call = client.newCall(req)
                            cont.invokeOnCancellation { call.cancel() }
                            call.enqueue(object : Callback {
                                override fun onFailure(call: Call, e: IOException) {
                                    if (cont.isActive) cont.resumeWithException(e)
                                }

                                override fun onResponse(call: Call, response: Response) {
                                    response.use {
                                        if (cont.isActive) cont.resume(it.code)
                                    }
                                }
                            })
                        }
                    }
                }.awaitAll()
            }
            assertEquals(List(8) { 200 }, codes)
            assertEquals(8, peak.get())
        } finally {
            server.shutdown()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun runBoundedShotKeyframesHonorsLimitAndPreservesPartialSuccess() = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val result = runBoundedShotKeyframes(
            shotIds = listOf("s1", "s2", "s3", "s4", "s5", "s6"),
            maxConcurrency = 3
        ) { shotId ->
            val now = active.incrementAndGet()
            peak.accumulateAndGet(now, ::maxOf)
            try {
                delay(60L)
                if (shotId == "s4") Result.failure(IllegalStateException("boom")) else Result.success(shotId)
            } finally {
                active.decrementAndGet()
            }
        }
        assertEquals(3, peak.get())
        assertEquals(5, result.successCount)
        assertEquals(1, result.failureCount)
        assertEquals("boom", result.lastError?.message)
    }

    @Test
    fun partialSuccessStillReportsTheStopAndSeparatesSkippedShots() = runBlocking {
        val result = runBoundedShotKeyframes(listOf("a", "b", "c"), maxConcurrency = 1) { id ->
            if (id == "a") Result.success(id) else Result.failure<String>(BudgetExceededException("费用核验异常"))
        }
        val error = runCatching { result.requireNotInterrupted() }.exceptionOrNull()
        assertTrue(error?.cause is BudgetExceededException)
        assertTrue(error?.message.orEmpty().contains("费用核验异常"))
        assertTrue(error?.message.orEmpty().contains("成功 1 镜，失败 1 镜，跳过 1 镜"))
        BatchShotGenerationResult(1, 1, IOException("单镜失败")).requireNotInterrupted()
    }

    @Test
    fun runBoundedShotKeyframesStopsAfterBudgetExceeded() = runBlocking {
        val invoked = AtomicInteger()
        val result = runBoundedShotKeyframes(
            shotIds = listOf("s1", "s2", "s3", "s4"),
            maxConcurrency = 1
        ) {
            invoked.incrementAndGet()
            Result.failure<String>(BudgetExceededException("budget cap reached"))
        }
        assertEquals(1, invoked.get())
        assertEquals(0, result.successCount)
        assertEquals(4, result.failureCount)
        assertTrue(result.lastError is BudgetExceededException)
    }

    @Test
    fun permanentImageRequestErrorsAreDistinctFromTransientStatuses() {
        assertTrue(AdapterException(400, "invalid image request").isDeterministicImageRejection())
        assertTrue(AdapterException(422, "unsupported image parameters").isDeterministicImageRejection())
        assertFalse(AdapterException(408, "request timeout").isDeterministicImageRejection())
        assertFalse(AdapterException(425, "too early").isDeterministicImageRejection())
        assertFalse(AdapterException(429, "rate limited").isDeterministicImageRejection())
        assertFalse(AdapterException(500, "server error").isDeterministicImageRejection())
    }

    @Test
    fun runBoundedShotKeyframesStopsAfterConfiguredConsecutiveFailures() = runBlocking {
        val invoked = AtomicInteger()
        val result = runBoundedShotKeyframes(
            shotIds = listOf("s1", "s2", "s3", "s4", "s5"),
            maxConcurrency = 1,
            maxConsecutiveFailures = 2
        ) {
            invoked.incrementAndGet()
            Result.failure<String>(IOException("provider rejected image"))
        }

        assertEquals(2, invoked.get())
        assertEquals(0, result.successCount)
        assertEquals(5, result.failureCount)
        assertTrue(result.stoppedAfterConsecutiveFailures)
        assertEquals(2, result.failureThreshold)
        assertEquals(3, result.skippedCount)
        assertTrue(runCatching { result.requireNotInterrupted() }.exceptionOrNull()?.message.orEmpty()
            .contains("失败 2 镜，跳过 3 镜"))
    }

    @Test
    fun generateProjectAssetsConcurrentlySharesSinglePoolAcrossCharactersAndScenes() = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val progressSteps = Collections.synchronizedList(mutableListOf<Pair<Int, Int>>())

        val (charsOk, scenesOk) = generateProjectAssetsConcurrently(
            characterTargets = listOf("c1" to "林墨", "c2" to "苏晚", "c3" to "周野"),
            sceneTargets = listOf("sc1" to "雨巷", "sc2" to "山门", "sc3" to "客栈"),
            maxConcurrency = 4,
            onProgress = { step, total, _ -> progressSteps += step to total },
            generateCharacter = { id ->
                val now = active.incrementAndGet()
                peak.accumulateAndGet(now, ::maxOf)
                try {
                    delay(80L)
                    Result.success(id)
                } finally {
                    active.decrementAndGet()
                }
            },
            generateScene = { id ->
                val now = active.incrementAndGet()
                peak.accumulateAndGet(now, ::maxOf)
                try {
                    delay(80L)
                    Result.success(id)
                } finally {
                    active.decrementAndGet()
                }
            }
        )

        assertEquals(3, charsOk)
        assertEquals(3, scenesOk)
        assertEquals(4, peak.get())
        assertEquals((1..6).toList(), progressSteps.map { it.first }.sorted())
        assertTrue(progressSteps.all { it.second == 6 })
    }

    @Test
    fun syncImageSlotMaxConcurrencyUpdatesAssignedImageProfile() = runBlocking {
        val tempDir = Files.createTempDirectory("agent_slot_concurrency").toFile()
        try {
            val store = AgentModelSlotStore(tempDir, cipher = fakeCipher)
            val profile = AgentModelProfile(
                id = "profile_image_test",
                name = "测试绘图",
                providerKind = AgentProviderKind.COMFYUI,
                baseUrl = "http://127.0.0.1:8188",
                modelName = "sdxl",
                apiKeyAlias = "",
                maxConcurrency = 2
            )
            store.upsertProfile(profile)
            store.assignSlot(AgentModelSlot.IMAGE, profile.id)

            store.syncImageSlotMaxConcurrency(6)
            assertEquals(6, store.resolveProfile(AgentModelSlot.IMAGE)?.maxConcurrency)

            store.syncImageSlotMaxConcurrency(99)
            assertEquals(
                ImageModelConfig.MAX_CONCURRENCY_LIMIT,
                store.resolveProfile(AgentModelSlot.IMAGE)?.maxConcurrency
            )

            store.syncImageSlotMaxConcurrency(0)
            assertEquals(1, store.resolveProfile(AgentModelSlot.IMAGE)?.maxConcurrency)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun magpieSettingsFollowOnlyTheMatchingSlotAndSurviveReload() = runBlocking {
        val dir = Files.createTempDirectory("magpie_slot").toFile()
        try {
            val store = AgentModelSlotStore(dir, cipher = fakeCipher)
            val profile = AgentModelProfile(id = "image", name = "绘图", providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
                baseUrl = "http://localhost:3425/v1", modelName = "ark/seedream-5.0-pro", apiKeyAlias = "image-key")
            store.upsertProfile(profile)
            store.assignSlot(AgentModelSlot.IMAGE, profile.id)
            val config = ImageModelConfig(ImageProviderType.OPENAI_COMPAT, profile.baseUrl, profile.modelName,
                size = "2K", magpieMode = true, maxReferenceImages = 6, maxRetries = 0)
            store.syncImageSlotGenerationSettings(2, image = config)
            store.syncImageSlotGenerationSettings(2, image = config.copy(modelName = "other", magpieMode = false))
            val saved = AgentModelSlotStore(dir, cipher = fakeCipher).resolveProfile(AgentModelSlot.IMAGE)!!
            assertTrue(saved.imageMagpieMode)
            assertEquals("2K", saved.imageSize)
            assertEquals(6, saved.imageMaxReferenceImages)
            assertEquals(0, saved.maxRetries)
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun comfyUiUploadPrefixesFilenameWithContentHash() = runBlocking {
        val tempDir = Files.createTempDirectory("comfy_upload_hash").toFile()
        val server = MockWebServer()
        server.start()
        val client = OkHttpClient.Builder().build()
        try {
            val dirA = File(tempDir, "a").apply { mkdirs() }
            val dirB = File(tempDir, "b").apply { mkdirs() }
            val fileA = File(dirA, "ref.png").apply { writeBytes(minimalPngBytes) }
            val fileB = File(dirB, "ref.png").apply { writeBytes(altPngBytes) }
            val fileACopy = File(dirB, "ref_copy.png").apply { writeBytes(minimalPngBytes) }

            repeat(3) {
                server.enqueue(
                    MockResponse().setResponseCode(200)
                        .setBody("""{"name":"uploaded.png","subfolder":"huangguo","type":"input"}""")
                )
            }

            val comfyClient = ComfyUiImageClient(HttpAdapterSupport(client))
            val config = ImageModelConfig(
                providerType = ImageProviderType.COMFYUI,
                baseUrl = server.url("/").toString().trimEnd('/')
            )

            comfyClient.uploadImage(config, fileA)
            comfyClient.uploadImage(config, fileB)
            comfyClient.uploadImage(config, fileACopy)

            val filenameRegex = Regex("""filename="([^"]+)"""")
            val nameA = checkNotNull(filenameRegex.find(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())?.groupValues?.get(1))
            val nameB = checkNotNull(filenameRegex.find(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())?.groupValues?.get(1))
            val nameACopy = checkNotNull(filenameRegex.find(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())?.groupValues?.get(1))

            assertTrue(nameA.endsWith("_ref.png"))
            assertTrue(nameB.endsWith("_ref.png"))
            assertNotEquals(nameA, nameB)
            assertEquals(nameA.substringBefore("_"), nameACopy.substringBefore("_"))
        } finally {
            server.shutdown()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            tempDir.deleteRecursively()
        }
    }
}
