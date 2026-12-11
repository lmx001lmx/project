package com.huangguo.drama.data.remote

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.AndroidKeystoreCipher
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.ConfigHealthStatus
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.DecryptResult
import com.huangguo.drama.data.local.DecryptStatus
import com.huangguo.drama.data.local.KeystoreInvalidatedException
import com.huangguo.drama.data.local.SecretCipher
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class Wave12RemoteResilienceAndKeystoreTest {

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var server: MockWebServer
    private lateinit var support: HttpAdapterSupport

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        runBlocking {
            SecureConfigStore(context, cipher = AndroidKeystoreCipher(allowPlaintextFallback = true))
                .clearAllForTest()
        }
        tempDir = File(context.cacheDir, "wave12_resilience_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
        server = MockWebServer()
        server.start()
        support = HttpAdapterSupport(OkHttpClient())
    }

    @After
    fun tearDown() {
        runBlocking {
            SecureConfigStore(context, cipher = AndroidKeystoreCipher(allowPlaintextFallback = true))
                .clearAllForTest()
        }
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `all six video adapters preserve retryAfterMs on 429 submit and poll responses`() = runTest {
        val baseUrl = server.url("").toString().trimEnd('/')
        val request = VideoGenerationRequest(
            shotId = "shot_429",
            prompt = "雨夜霓虹街角特写"
        )
        val adapters: List<Pair<VideoModelAdapter, VideoModelConfig>> = listOf(
            VolcengineSeedanceAdapter(support) to VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = baseUrl,
                apiKey = "test_key"
            ),
            KlingVideoAdapter(support) to VideoModelConfig(
                providerType = VideoProviderType.KLING,
                baseUrl = baseUrl,
                apiKey = "test_key"
            ),
            MiniMaxHailuoAdapter(support) to VideoModelConfig(
                providerType = VideoProviderType.HAILUO,
                baseUrl = baseUrl,
                apiKey = "test_key"
            ),
            DashScopeWanxAdapter(support) to VideoModelConfig(
                providerType = VideoProviderType.WANX,
                baseUrl = baseUrl,
                apiKey = "test_key"
            ),
            RunwayVideoAdapter(support) to VideoModelConfig(
                providerType = VideoProviderType.RUNWAY,
                baseUrl = baseUrl,
                apiKey = "test_key"
            ),
            CustomRestVideoAdapter(support) to VideoModelConfig(
                providerType = VideoProviderType.CUSTOM_REST,
                baseUrl = baseUrl,
                apiKey = "test_key"
            )
        )

        for ((adapter, config) in adapters) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(429)
                    .addHeader("Retry-After", "7")
                    .setBody("""{"message":"rate limited"}""")
            )
            try {
                adapter.submitTask(config, request)
                fail("Expected AdapterException on 429 submit for ${adapter.providerType}")
            } catch (e: AdapterException) {
                assertEquals("submit HTTP code for ${adapter.providerType}", 429, e.httpCode)
                assertEquals("submit retryAfterMs for ${adapter.providerType}", 7_000L, e.retryAfterMs)
            }

            server.enqueue(
                MockResponse()
                    .setResponseCode(429)
                    .addHeader("Retry-After", "12")
                    .setBody("""{"message":"poll rate limited"}""")
            )
            val submission = VideoTaskSubmission(
                taskId = "task_123",
                pollEndpointHint = "$baseUrl/tasks/task_123"
            )
            try {
                adapter.pollStatus(config, submission)
                fail("Expected AdapterException on 429 poll for ${adapter.providerType}")
            } catch (e: AdapterException) {
                assertEquals("poll HTTP code for ${adapter.providerType}", 429, e.httpCode)
                assertEquals("poll retryAfterMs for ${adapter.providerType}", 12_000L, e.retryAfterMs)
            }
        }
    }

    @Test
    fun `lip sync service retries bounded 429 responses during polling before succeeding`() = runTest {
        val baseUrl = server.url("").toString().trimEnd('/')
        val videoDownloadUrl = server.url("/output/synced.mp4").toString()
        val lipSyncService = LipSyncService(support, tempDir)
        val config = LipSyncModelConfig(
            providerType = LipSyncProviderType.FAL_LATENTSYNC,
            baseUrl = baseUrl,
            apiKey = "fal_test_secret_123456"
        )

        // 1) Submit accepted
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"request_id":"req_429_retry","status_url":"$baseUrl/status/req_429_retry"}""")
        )
        // 2) First poll returns 429 without Retry-After (uses pollIntervalMs = 0L in test)
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setBody("""{"detail":"too many requests"}""")
        )
        // 3) Retry poll succeeds
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"status":"COMPLETED","video":{"url":"$videoDownloadUrl"}}""")
        )
        // 4) Video download
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("fake-mp4-binary-payload")
        )

        val resultFile = lipSyncService.applyLipSync(
            config = config,
            videoUrl = "https://cdn.example.com/input.mp4",
            audioUrl = "https://cdn.example.com/voice.mp3",
            shotId = "shot_sync_429",
            pollIntervalMs = 0L,
            maxAttempts = 5
        )
        assertTrue(resultFile.exists())
        assertTrue(resultFile.length() > 0L)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `provider circuit breaker redacts Authorization Key and Bearer tokens from in-memory and persisted reasons`() {
        val persistFile = File(tempDir, "circuit_breaker_state.json")
        var nowMs = 1_000_000L
        val breaker = ProviderCircuitBreaker(
            failureThreshold = 2,
            cooldownMs = 60_000L,
            clockMs = { nowMs }
        )
        breaker.attachPersistenceFile(persistFile)

        val falSecret = "fal_super_secret_key_99887766"
        val bearerSecret = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1c2VyIn0.secretSig9988"
        val apiKeyQuerySecret = "query_secret_token_554433"
        val skSecret = "sk-live-secret-1122334455"

        breaker.recordFatalFailure(
            providerId = "fal_latentsync",
            reason = "HTTP 401 failed: Authorization: Key $falSecret, api_key=$apiKeyQuerySecret"
        )
        val falStatus = breaker.getStatus("fal_latentsync")
        assertFalse(falStatus.lastError.contains(falSecret))
        assertFalse(falStatus.lastError.contains(apiKeyQuerySecret))
        assertTrue(falStatus.lastError.contains("[REDACTED]"))

        breaker.recordFatalFailure(
            providerId = "seedance",
            reason = "HTTP 401 failed: Authorization: Bearer $bearerSecret ($skSecret)"
        )
        val seedanceStatus = breaker.getStatus("seedance")
        assertFalse(seedanceStatus.lastError.contains(bearerSecret))
        assertFalse(seedanceStatus.lastError.contains(skSecret))
        assertTrue(seedanceStatus.lastError.contains("[REDACTED]"))

        assertTrue(persistFile.exists())
        val persistedRaw = persistFile.readText(Charsets.UTF_8)
        assertFalse("Persisted JSON must not leak fal Key token", persistedRaw.contains(falSecret))
        assertFalse("Persisted JSON must not leak Bearer token", persistedRaw.contains(bearerSecret))
        assertFalse("Persisted JSON must not leak api_key param", persistedRaw.contains(apiKeyQuerySecret))
        assertFalse("Persisted JSON must not leak sk- token", persistedRaw.contains(skSecret))
        assertTrue(persistedRaw.contains("[REDACTED]"))
    }

    @Test
    fun `secure config store blocks destructive overwrite across all encrypted stores when keystore is degraded`() = runTest {
        val healthyStore = SecureConfigStore(context, cipher = AndroidKeystoreCipher(allowPlaintextFallback = true))
        healthyStore.resetCorruptedEncryptedConfigs()

        // Seed one healthy secret (video configs); other encrypted stores may be empty or populated.
        healthyStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                apiKey = "sk-seedance-original-precious-key"
            )
        )
        assertEquals(ConfigHealthStatus.HEALTHY, healthyStore.configHealthStateFlow.first().status)

        val encryptInvocations = AtomicInteger(0)
        val degradedCipher = object : SecretCipher {
            override fun encrypt(plainText: String): String {
                encryptInvocations.incrementAndGet()
                return "enc_v1:should_never_be_written"
            }

            override fun decrypt(cipherText: String): String = ""

            override fun decryptWithStatus(cipherText: String): DecryptResult = DecryptResult(
                status = DecryptStatus.KEYSTORE_INVALIDATED,
                errorMessage = "Simulated KeyPermanentlyInvalidatedException"
            )
        }
        val degradedStore = SecureConfigStore(context, cipher = degradedCipher)
        val health = degradedStore.configHealthStateFlow.first()
        assertEquals(ConfigHealthStatus.KEYSTORE_INVALIDATED, health.status)
        assertTrue(health.blocksOverwrite)

        val blockedOperations: List<Pair<String, suspend () -> Unit>> = listOf(
            "saveProviderConfig" to {
                degradedStore.saveProviderConfig(
                    VideoModelConfig(providerType = VideoProviderType.KLING, apiKey = "sk-new-kling")
                )
            },
            "saveLlmConfig" to {
                degradedStore.saveLlmConfig(LlmModelConfig(apiKey = "sk-new-llm"))
            },
            "saveImageConfig" to {
                degradedStore.saveImageConfig(ImageModelConfig(apiKey = "sk-new-img"))
            },
            "saveTtsConfig" to {
                degradedStore.saveTtsConfig(TtsModelConfig(apiKey = "sk-new-tts"))
            },
            "saveLipSyncConfig" to {
                degradedStore.saveLipSyncConfig(LipSyncModelConfig(apiKey = "sk-new-lipsync"))
            },
            "saveImageHostConfig" to {
                degradedStore.saveImageHostConfig(ImageHostConfig(apiKey = "sk-new-imghost"))
            },
            "saveAudioHostConfig" to {
                degradedStore.saveAudioHostConfig(AudioHostConfig(enabled = true, apiKey = "sk-new-audiohost"))
            },
            "saveCostGovernanceConfig" to {
                degradedStore.saveCostGovernanceConfig(CostGovernanceConfig(monthlyBudgetCapCny = 99.0))
            }
        )

        for ((name, op) in blockedOperations) {
            try {
                op()
                fail("Expected KeystoreInvalidatedException for $name when Keystore is degraded")
            } catch (expected: KeystoreInvalidatedException) {
                assertTrue("$name error should mention Keystore", expected.message.orEmpty().contains("Keystore"))
            }
        }

        // Critically: cipher.encrypt must NEVER have been invoked, preventing shared key alias regeneration.
        assertEquals(0, encryptInvocations.get())

        // Original secret must remain intact when read back with the healthy cipher.
        assertEquals(
            "sk-seedance-original-precious-key",
            healthyStore.getProviderConfig(VideoProviderType.SEEDANCE.id).apiKey
        )
    }
}
