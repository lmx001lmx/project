package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProductionPreflightCheckerTest {

    private lateinit var server: MockWebServer
    private lateinit var checker: ProductionPreflightChecker

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        checker = ProductionPreflightChecker(OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `pure local demo config returns LOCAL_FALLBACK for all stages without crashing`() = runTest {
        val report = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(providerType = VideoProviderType.LOCAL_DEMO),
            backupVideoConfigs = emptyList(),
            imageConfig = ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS),
            lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED),
            imageHostConfig = ImageHostConfig(mode = ImageHostMode.CUSTOM_MULTIPART, uploadUrl = ""),
            llmConfig = LlmModelConfig(apiKey = ""),
            probeRemote = true
        )

        assertEquals(6, report.items.size)
        assertTrue(report.items.all { it.status == PreflightStatus.LOCAL_FALLBACK })
        assertFalse(report.readyForCloudProduction)
        assertTrue(report.overallScore in 1..100)
        assertTrue(report.checkedAt > 0L)
        assertTrue(report.summary.isNotBlank())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `cloud video with missing image host triggers WARN linkage and failover backup hint`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[]}"""))

        val report = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = server.url("/api/v3").toString(),
                apiKey = "sk-seedance-valid"
            ),
            backupVideoConfigs = listOf(
                VideoModelConfig(providerType = VideoProviderType.KLING, apiKey = "")
            ),
            imageConfig = ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS),
            lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED),
            imageHostConfig = ImageHostConfig(mode = ImageHostMode.CUSTOM_MULTIPART, uploadUrl = ""),
            llmConfig = LlmModelConfig(apiKey = ""),
            probeRemote = true
        )

        val imageHostItem = report.items.first { it.stage == ProductionPreflightChecker.STAGE_IMAGE_HOST }
        assertEquals(PreflightStatus.WARN, imageHostItem.status)
        assertTrue(
            imageHostItem.actionHint.contains(
                "云端图生视频需要公网图片 URL，建议切换为免配置免费临时图床 (24h) 或配置 OSS 预签名直传"
            )
        )

        val videoItem = report.items.first { it.stage == ProductionPreflightChecker.STAGE_VIDEO }
        assertEquals(PreflightStatus.READY, videoItem.status)
        assertTrue(videoItem.actionHint.contains("备用"))
        assertTrue(videoItem.actionHint.contains("故障转移"))
    }

    @Test
    fun `full cloud config with MockWebServer 200 returns high score and readyForCloudProduction true`() = runTest {
        // 5 remote probes: LLM, Image, Video, TTS, LipSync
        repeat(5) {
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"demo-model"}]}"""))
        }

        val baseUrl = server.url("/v1").toString()
        val report = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = baseUrl,
                apiKey = "sk-video-primary"
            ),
            backupVideoConfigs = listOf(
                VideoModelConfig(
                    providerType = VideoProviderType.KLING,
                    baseUrl = baseUrl,
                    apiKey = "sk-video-backup"
                )
            ),
            imageConfig = ImageModelConfig(
                providerType = ImageProviderType.OPENAI_COMPAT,
                baseUrl = baseUrl,
                apiKey = "sk-image-valid"
            ),
            ttsConfig = TtsModelConfig(
                providerType = TtsProviderType.MINIMAX_TTS,
                baseUrl = baseUrl,
                apiKey = "sk-tts-valid"
            ),
            lipSyncConfig = LipSyncModelConfig(
                providerType = LipSyncProviderType.KLING_LIPSYNC,
                baseUrl = baseUrl,
                apiKey = "sk-lipsync-valid"
            ),
            imageHostConfig = ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE),
            llmConfig = LlmModelConfig(
                baseUrl = baseUrl,
                modelName = "deepseek-chat",
                apiKey = "sk-llm-valid"
            ),
            probeRemote = true
        )

        assertEquals(6, report.items.size)
        assertTrue(report.items.all { it.status == PreflightStatus.READY })
        assertTrue(report.readyForCloudProduction)
        assertEquals(100, report.overallScore)

        val videoItem = report.items.first { it.stage == ProductionPreflightChecker.STAGE_VIDEO }
        assertTrue(videoItem.detail.contains("1 个"))
        assertEquals("", videoItem.actionHint)

        // Verify Authorization Bearer header and /models path on first probe (LLM)
        val firstRequest = server.takeRequest()
        assertEquals("GET", firstRequest.method)
        assertEquals("/v1/models", firstRequest.path)
        assertEquals("Bearer sk-llm-valid", firstRequest.getHeader("Authorization"))
    }

    @Test
    fun `invalid api key returning 401 yields ERROR and Chinese repair hint`() = runTest {
        // LLM -> 401, Video -> 401
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid_api_key"}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))

        val baseUrl = server.url("/v1").toString()
        val report = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(
                providerType = VideoProviderType.HAILUO,
                baseUrl = baseUrl,
                apiKey = "sk-bad-video-key"
            ),
            backupVideoConfigs = emptyList(),
            imageConfig = ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS),
            lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED),
            imageHostConfig = ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE),
            llmConfig = LlmModelConfig(
                baseUrl = baseUrl,
                modelName = "deepseek-chat",
                apiKey = "sk-bad-llm-key"
            ),
            probeRemote = true
        )

        val llmItem = report.items.first { it.stage == ProductionPreflightChecker.STAGE_LLM }
        assertEquals(PreflightStatus.ERROR, llmItem.status)
        assertTrue(llmItem.detail.contains("401"))
        assertTrue(llmItem.actionHint.contains("Key"))

        val videoItem = report.items.first { it.stage == ProductionPreflightChecker.STAGE_VIDEO }
        assertEquals(PreflightStatus.ERROR, videoItem.status)
        assertTrue(videoItem.detail.contains("401"))
        assertTrue(videoItem.actionHint.contains("Key"))

        assertFalse(report.readyForCloudProduction)
        assertTrue(report.summary.contains("错误"))
    }

    @Test
    fun `404 or 405 on models endpoint is treated as READY reachable and disabled lipsync keeps high score`() = runTest {
        // LLM -> 404, Image -> 405, Video -> 200, TTS -> 404
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(405))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[]}"""))
        server.enqueue(MockResponse().setResponseCode(404))

        val baseUrl = server.url("/api").toString()
        val report = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(
                providerType = VideoProviderType.RUNWAY,
                baseUrl = baseUrl,
                apiKey = "sk-runway-ok"
            ),
            backupVideoConfigs = listOf(
                VideoModelConfig(
                    providerType = VideoProviderType.WANX,
                    baseUrl = baseUrl,
                    apiKey = "sk-wanx-backup"
                )
            ),
            imageConfig = ImageModelConfig(
                providerType = ImageProviderType.DASHSCOPE_WANX_IMG,
                baseUrl = baseUrl,
                apiKey = "sk-img-ok"
            ),
            ttsConfig = TtsModelConfig(
                providerType = TtsProviderType.FISH_SPEECH,
                baseUrl = baseUrl,
                apiKey = "sk-tts-ok"
            ),
            lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED),
            imageHostConfig = ImageHostConfig(
                mode = ImageHostMode.PRESIGNED_PUT,
                uploadUrl = "https://oss.example.com/upload?sig=abc"
            ),
            llmConfig = LlmModelConfig(
                baseUrl = baseUrl,
                modelName = "qwen-plus",
                apiKey = "sk-llm-ok"
            ),
            probeRemote = true
        )

        val llmItem = report.items.first { it.stage == ProductionPreflightChecker.STAGE_LLM }
        assertEquals(PreflightStatus.READY, llmItem.status)
        assertTrue(llmItem.detail.contains("/models"))

        val imageItem = report.items.first { it.stage == ProductionPreflightChecker.STAGE_IMAGE }
        assertEquals(PreflightStatus.READY, imageItem.status)

        val lipItem = report.items.first { it.stage == ProductionPreflightChecker.STAGE_LIP_SYNC }
        assertEquals(PreflightStatus.LOCAL_FALLBACK, lipItem.status)

        assertTrue(report.readyForCloudProduction)
        assertTrue(report.overallScore >= 95)
    }

    @Test
    fun `network exception is caught and converted to ERROR with Chinese hint`() = runTest {
        val unreachableServer = MockWebServer()
        unreachableServer.start()
        val deadUrl = unreachableServer.url("/v1").toString()
        unreachableServer.shutdown()

        val report = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = deadUrl,
                apiKey = "sk-video-unreachable"
            ),
            backupVideoConfigs = emptyList(),
            imageConfig = ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS),
            lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED),
            imageHostConfig = ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE),
            llmConfig = LlmModelConfig(apiKey = ""),
            probeRemote = true
        )

        val videoItem = report.items.first { it.stage == ProductionPreflightChecker.STAGE_VIDEO }
        assertEquals(PreflightStatus.ERROR, videoItem.status)
        assertTrue(videoItem.actionHint.isNotBlank())
        assertFalse(report.readyForCloudProduction)
    }
}
