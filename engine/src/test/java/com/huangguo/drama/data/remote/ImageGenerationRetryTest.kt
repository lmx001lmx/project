package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.util.Base64

class ImageGenerationRetryTest {

    private val validPngBytes = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAEUlEQVR4nGP4z8DwH4QZYAwAR8oH+WdZbrcAAAAASUVORK5CYII="
    )

    @Test
    fun effectiveMaxRetriesClampsWithinBounds() {
        assertEquals(ImageModelConfig.DEFAULT_MAX_RETRIES, ImageModelConfig().effectiveMaxRetries())
        assertEquals(0, ImageModelConfig(maxRetries = -5).effectiveMaxRetries())
        assertEquals(0, ImageModelConfig(maxRetries = 0).effectiveMaxRetries())
        assertEquals(4, ImageModelConfig(maxRetries = 4).effectiveMaxRetries())
        assertEquals(ImageModelConfig.MAX_RETRIES_LIMIT, ImageModelConfig(maxRetries = 99).effectiveMaxRetries())
    }

    @Test
    fun postImageSubmissionWithRetryHonorsBudgetAndSafetyRules() = runBlocking {
        val support = HttpAdapterSupport(OkHttpClient())

        // budget 0: single attempt, no retry on 503
        var calls = 0
        val zeroResp = postImageSubmissionWithRetry(
            config = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT),
            support = support,
            circuitBreaker = null,
            retryBudget = PaidRetryBudget(0),
            baseBackoffMs = 1L
        ) {
            calls++
            HttpCallResult(503, false, "busy", null, retryAfterMs = 1L)
        }
        assertEquals(503, zeroResp.code)
        assertEquals(1, calls)

        // budget 4: allows 4 retries (5 total calls), exceeding previous hardcoded limit of 3
        calls = 0
        val fourResp = postImageSubmissionWithRetry(
            config = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT),
            support = support,
            circuitBreaker = null,
            retryBudget = PaidRetryBudget(4),
            baseBackoffMs = 1L
        ) {
            calls++
            if (calls < 5) HttpCallResult(429, false, "rate limited", null, retryAfterMs = 1L)
            else HttpCallResult(200, true, "ok", null)
        }
        assertEquals(200, fourResp.code)
        assertEquals(5, calls)

        // pre-connect ConnectException retries and clears ModelSubmission safely
        calls = 0
        var beforeRetryCount = 0
        val submission = ModelSubmission(
            beforeBackoff = { beforeRetryCount++ },
            beforePost = {}
        )
        val connectResp = withContext(submission) {
            postImageSubmissionWithRetry(
                config = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT),
                support = support,
                circuitBreaker = null,
                retryBudget = PaidRetryBudget(2),
                baseBackoffMs = 1L
            ) {
                calls++
                if (calls == 1) {
                    throw ConnectException("refused")
                }
                HttpCallResult(200, true, "ok", null)
            }
        }
        assertEquals(200, connectResp.code)
        assertEquals(2, calls)
        assertEquals(1, beforeRetryCount)

        // SocketTimeoutException is ambiguous (may already be billed) and must NOT retry
        calls = 0
        try {
            postImageSubmissionWithRetry(
                config = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT),
                support = support,
                circuitBreaker = null,
                retryBudget = PaidRetryBudget(3),
                baseBackoffMs = 1L
            ) {
                calls++
                throw SocketTimeoutException("read timeout")
            }
            fail("Expected SocketTimeoutException")
        } catch (_: SocketTimeoutException) {
            assertEquals(1, calls)
        }

        // HTTP 500 and 422 must NOT retry
        for (code in listOf(400, 422, 500)) {
            calls = 0
            val resp = postImageSubmissionWithRetry(
                config = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT),
                support = support,
                circuitBreaker = null,
                retryBudget = PaidRetryBudget(3),
                baseBackoffMs = 1L
            ) {
                calls++
                HttpCallResult(code, false, "err", null, retryAfterMs = 1L)
            }
            assertEquals(code, resp.code)
            assertEquals(1, calls)
        }

        // CancellationException must propagate without retrying
        calls = 0
        try {
            postImageSubmissionWithRetry(
                config = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT),
                support = support,
                circuitBreaker = null,
                retryBudget = PaidRetryBudget(3),
                baseBackoffMs = 1L
            ) {
                calls++
                throw CancellationException("stop")
            }
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            assertEquals(1, calls)
        }
    }

    @Test
    fun openAiGenerationAndDownloadHonorConfiguredMaxRetries() = runBlocking {
        val dir = Files.createTempDirectory("img-retry-openai").toFile()
        try {
            MockWebServer().use { server ->
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), dir)
                val baseConfig = ImageModelConfig(
                    providerType = ImageProviderType.OPENAI_COMPAT,
                    baseUrl = server.url("/v1").toString(),
                    modelName = "gpt-image-1",
                    apiKey = "test-key",
                    size = "1024x1024"
                )

                // maxRetries = 0: fails immediately on first 503
                server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0").setBody("busy"))
                val zeroErr = runCatching {
                    service.generateKeyframe(
                        config = baseConfig.copy(maxRetries = 0),
                        prompt = "test",
                        shotLabel = "S1",
                        outputName = "retry_zero"
                    )
                }.exceptionOrNull()
                assertTrue(zeroErr is AdapterException && zeroErr.httpCode == 503)
                assertEquals(1, server.requestCount)

                // maxRetries = 2: retries two 503s and succeeds on 3rd POST
                val beforeOk = server.requestCount
                server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0").setBody("busy"))
                server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "0").setBody("limit"))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                val ok = service.generateKeyframe(
                    config = baseConfig.copy(maxRetries = 2),
                    prompt = "test",
                    shotLabel = "S2",
                    outputName = "retry_two"
                )
                assertTrue(ok.usedRemote)
                assertEquals(beforeOk + 3, server.requestCount)

                // CDN download with maxRetries = 0 fails on first 503
                val beforeDlZero = server.requestCount
                val dlUrl = server.url("/cdn/zero.png").toString()
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"url":"$dlUrl"}]}"""))
                server.enqueue(MockResponse().setResponseCode(503))
                val dlZeroErr = runCatching {
                    service.generateKeyframe(
                        config = baseConfig.copy(maxRetries = 0),
                        prompt = "dl0",
                        shotLabel = "S3",
                        outputName = "retry_dl_zero"
                    )
                }.exceptionOrNull()
                assertTrue(dlZeroErr is AdapterException && dlZeroErr.httpCode == 503)
                assertEquals(beforeDlZero + 2, server.requestCount)

                // CDN download with maxRetries = 2 recovers after two 503s
                val beforeDlTwo = server.requestCount
                val dlUrl2 = server.url("/cdn/two.png").toString()
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"url":"$dlUrl2"}]}"""))
                server.enqueue(MockResponse().setResponseCode(503))
                server.enqueue(MockResponse().setResponseCode(503))
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "image/png")
                        .setBody(Buffer().write(validPngBytes))
                )
                val dlOk = service.generateKeyframe(
                    config = baseConfig.copy(maxRetries = 2),
                    prompt = "dl2",
                    shotLabel = "S4",
                    outputName = "retry_dl_two"
                )
                assertTrue(dlOk.localFile.readBytes().contentEquals(validPngBytes))
                assertEquals(beforeDlTwo + 4, server.requestCount)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun comfyUiPromptAndDownloadHonorConfiguredMaxRetries() = runBlocking {
        val dir = Files.createTempDirectory("img-retry-comfy").toFile()
        try {
            MockWebServer().use { server ->
                val client = ComfyUiImageClient(HttpAdapterSupport(OkHttpClient()))
                val cfg = ImageModelConfig(
                    providerType = ImageProviderType.COMFYUI,
                    baseUrl = server.url("").toString().trimEnd('/'),
                    modelName = "m.safetensors",
                    maxRetries = 1,
                    comfyUi = ComfyUiConfig(pollIntervalMs = 200L, maxPollAttempts = 5)
                )
                val compiled = ComfyUiWorkflowBuilder.compile(
                    ComfyUiPromptRequest(cfg.comfyUi, cfg.modelName, "p", "", "768x1024", seed = 1L)
                ).copy(saveImageNodeId = "1")

                server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0").setBody("busy"))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"prompt_id":"job-r1"}"""))
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody(
                        """{"job-r1":{"status":{"completed":true},"outputs":{"1":{"images":[{"filename":"ok.png","type":"output"}]}}}}"""
                    )
                )
                server.enqueue(MockResponse().setResponseCode(503))
                server.enqueue(
                    MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "image/png")
                        .setBody(Buffer().write(validPngBytes))
                )
                val out = File(dir, "comfy_retry.png")
                client.generate(cfg, compiled, out)
                assertTrue(out.readBytes().contentEquals(validPngBytes))
                assertEquals(5, server.requestCount)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
