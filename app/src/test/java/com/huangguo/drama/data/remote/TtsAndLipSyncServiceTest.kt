package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
class TtsAndLipSyncServiceTest {

    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient
    private lateinit var support: HttpAdapterSupport
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient()
        support = HttpAdapterSupport(httpClient)
        tempDir = createTempDirectory("tts_lipsync_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `openai compat tts strips brackets posts payload and writes mp3 file`() = runTest {
        val fakeMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x01, 0x02, 0x03)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/mpeg")
                .setBody(Buffer().write(fakeMp3))
        )

        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(
            providerType = TtsProviderType.OPENAI_COMPAT_TTS,
            baseUrl = server.url("/v1").toString(),
            modelName = "tts-1-hd",
            apiKey = "sk-openai-tts-test",
            speed = 1.15f
        )

        val result = service.synthesizeDialogue(
            config = config,
            text = "「三十年河东，三十年河西！」",
            voiceId = "nova",
            outputBaseName = "shot_01_openai"
        )

        assertTrue(result.usedRemote)
        assertTrue(result.audioFile.exists())
        assertEquals("shot_01_openai.mp3", result.audioFile.name)
        assertArrayEquals(fakeMp3, result.audioFile.readBytes())
        assertTrue(result.durationMs in 1800L..9000L)

        val recorded = server.takeRequest()
        assertEquals("/v1/audio/speech", recorded.path)
        assertEquals("Bearer sk-openai-tts-test", recorded.getHeader("Authorization"))
        val reqBody = recorded.body.readUtf8()
        assertTrue(reqBody.contains("\"model\":\"tts-1-hd\""))
        assertTrue(reqBody.contains("\"input\":\"三十年河东，三十年河西！\""))
        assertFalse(reqBody.contains("「"))
        assertFalse(reqBody.contains("」"))
        assertTrue(reqBody.contains("\"voice\":\"nova\""))
        assertTrue(reqBody.contains("\"response_format\":\"mp3\""))
    }

    @Test
    fun `fish speech tts posts reference_id and writes mp3 file`() = runTest {
        val fakeMp3 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64, 0x11, 0x22)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/mpeg")
                .setBody(Buffer().write(fakeMp3))
        )

        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(
            providerType = TtsProviderType.FISH_SPEECH,
            baseUrl = server.url("").toString(),
            apiKey = "fish-api-key-999"
        )

        val result = service.synthesizeDialogue(
            config = config,
            text = "「这一局，我赢定了。」",
            voiceId = "ref_voice_female_01",
            outputBaseName = "shot_02_fish"
        )

        assertTrue(result.usedRemote)
        assertTrue(result.audioFile.exists())
        assertEquals("shot_02_fish.mp3", result.audioFile.name)
        assertArrayEquals(fakeMp3, result.audioFile.readBytes())

        val recorded = server.takeRequest()
        assertEquals("/v1/tts", recorded.path)
        assertEquals("Bearer fish-api-key-999", recorded.getHeader("Authorization"))
        val reqBody = recorded.body.readUtf8()
        assertTrue(reqBody.contains("\"text\":\"这一局，我赢定了。\""))
        assertTrue(reqBody.contains("\"reference_id\":\"ref_voice_female_01\""))
        assertTrue(reqBody.contains("\"format\":\"mp3\""))
    }

    @Test
    fun `fish speech tts avoids duplicate v1 segment when baseUrl ends with v1`() = runTest {
        val fakeMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x04)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/mpeg")
                .setBody(Buffer().write(fakeMp3))
        )

        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(
            providerType = TtsProviderType.FISH_SPEECH,
            baseUrl = server.url("/v1").toString(),
            apiKey = "fish-key"
        )

        service.synthesizeDialogue(config, "测试去重", "voice_1", "fish_v1")
        val recorded = server.takeRequest()
        assertEquals("/v1/tts", recorded.path)
    }

    @Test
    fun `cloud tts cleans up temp file when remote response body is empty`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))

        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(
            providerType = TtsProviderType.OPENAI_COMPAT_TTS,
            baseUrl = server.url("/v1").toString(),
            apiKey = "sk-test"
        )

        try {
            service.synthesizeDialogue(config, "空音频测试", "alloy", "empty_tts")
            fail("Expected AdapterException on empty audio body")
        } catch (_: AdapterException) {
            assertFalse(File(tempDir, "empty_tts.mp3").exists())
            assertFalse(File(tempDir, "empty_tts.mp3.tmp").exists())
        }
    }

    @Test
    fun `local synth tts generates valid 16khz mono 16bit pcm wav header`() = runTest {
        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS)

        val result = service.synthesizeDialogue(
            config = config,
            text = "「今夜暴雨将至，全员戒备！」",
            voiceId = "local",
            outputBaseName = "shot_03_local"
        )

        assertFalse(result.usedRemote)
        assertTrue(result.audioFile.exists())
        assertEquals("shot_03_local.wav", result.audioFile.name)
        assertEquals(12 * 260L, result.durationMs)

        val bytes = result.audioFile.readBytes()
        assertTrue(bytes.size > 44)

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 8, buf.getInt(4))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals(16, buf.getInt(16)) // PCM chunk size
        assertEquals(1.toShort(), buf.getShort(20)) // PCM format
        assertEquals(1.toShort(), buf.getShort(22)) // Mono
        assertEquals(16_000, buf.getInt(24)) // 16kHz sample rate
        assertEquals(32_000, buf.getInt(28)) // ByteRate
        assertEquals(2.toShort(), buf.getShort(32)) // BlockAlign
        assertEquals(16.toShort(), buf.getShort(34)) // BitsPerSample
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 44, buf.getInt(40))
    }

    @Test
    fun `local synth tts with android context in robolectric safely falls back to local wav`() = runTest {
        val appContext = RuntimeEnvironment.getApplication()
        val service = CloudTtsService(httpClient, tempDir, context = appContext)
        val config = TtsModelConfig(
            providerType = TtsProviderType.OPENAI_COMPAT_TTS,
            apiKey = ""
        )

        val result = service.synthesizeDialogue(
            config = config,
            text = "「真机优先人声，测试环境自动回退。」",
            voiceId = "local",
            outputBaseName = "shot_04_ctx_fallback"
        )

        assertFalse(result.usedRemote)
        assertTrue(result.audioFile.exists())
        assertEquals("shot_04_ctx_fallback.wav", result.audioFile.name)
        val bytes = result.audioFile.readBytes()
        assertTrue(bytes.size > 44)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
    }

    @Test
    fun `fal lipsync rejects foreign status and result URLs before requesting them`() = runTest {
        MockWebServer().use { foreign ->
            foreign.start()
            foreign.enqueue(MockResponse().setBody("""{"status":"COMPLETED"}"""))
            val service = LipSyncService(support, tempDir)
            val config = LipSyncModelConfig(
                providerType = LipSyncProviderType.FAL_LATENTSYNC,
                baseUrl = server.url("/").toString(),
                apiKey = "test-fal-key"
            )
            val videoUrl = server.url("/source.mp4").toString()
            val audioUrl = server.url("/voice.wav").toString()
            server.enqueue(MockResponse().setBody("""{"status_url":"${foreign.url("/status")}"}"""))

            val foreignStatus = runCatching {
                service.applyLipSync(config, videoUrl, audioUrl, "foreign_status", maxAttempts = 1)
            }
            assertTrue(foreignStatus.exceptionOrNull() is AdapterException)
            assertEquals(1, server.requestCount)
            assertEquals(0, foreign.requestCount)

            server.enqueue(MockResponse().setBody("""{"status_url":"${server.url("/status")}"}"""))
            server.enqueue(
                MockResponse().setBody("""{"status":"COMPLETED","response_url":"${foreign.url("/result")}"}""")
            )
            val foreignResult = runCatching {
                service.applyLipSync(config, videoUrl, audioUrl, "foreign_result", maxAttempts = 1)
            }
            assertTrue(foreignResult.exceptionOrNull() is AdapterException)
            assertEquals(3, server.requestCount)
            assertEquals(0, foreign.requestCount)
            val requests = List(3) { checkNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            assertEquals(listOf("/fal-ai/latentsync", "/fal-ai/latentsync", "/status"), requests.map { it.path })
            assertTrue(requests.all { it.getHeader("Authorization") == "Key test-fal-key" })
        }
    }

    @Test
    fun `fal lipsync blocks a foreign redirect from an authenticated status endpoint`() = runTest {
        MockWebServer().use { foreign ->
            foreign.start()
            foreign.enqueue(MockResponse().setBody("""{"status":"COMPLETED"}"""))
            server.enqueue(MockResponse().setBody("""{"status_url":"${server.url("/status")}"}"""))
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", foreign.url("/status")))
            val service = LipSyncService(support, tempDir)
            val config = LipSyncModelConfig(
                providerType = LipSyncProviderType.FAL_LATENTSYNC,
                baseUrl = server.url("/").toString(),
                apiKey = "test-fal-key"
            )
            val result = runCatching {
                service.applyLipSync(
                    config = config,
                    videoUrl = server.url("/source.mp4").toString(),
                    audioUrl = server.url("/voice.wav").toString(),
                    shotId = "foreign_redirect",
                    maxAttempts = 1
                )
            }

            assertTrue(result.exceptionOrNull() is IOException)
            assertEquals(2, server.requestCount)
            assertEquals(0, foreign.requestCount)
        }
    }

    @Test
    fun `kling lipsync signs jwt submits polls and downloads mp4`() = runTest {
        val fakeMp4 = "FAKE_KLING_LIPSYNC_MP4_STREAM".toByteArray()
        val downloadUrl = server.url("/downloads/kling_synced.mp4").toString()

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"message":"ok","data":{"task_id":"ls_kling_42","task_status":"submitted"}}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"data":{"task_id":"ls_kling_42","task_status":"processing"}}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"data":{"task_id":"ls_kling_42","task_status":"succeed","task_result":{"videos":[{"url":"$downloadUrl"}]}}}"""
            )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "video/mp4")
                .setBody(Buffer().write(fakeMp4))
        )

        var now = 1_000L
        val service = LipSyncService(support, tempDir) { now.also { now += 1_801L } }
        val config = LipSyncModelConfig(
            providerType = LipSyncProviderType.KLING_LIPSYNC,
            baseUrl = server.url("").toString(),
            apiKey = "ak_lip_test",
            secondaryKey = "sk_lip_secret"
        )

        val outputFile = service.applyLipSync(
            config = config,
            videoUrl = "https://cdn.example.com/raw_shot.mp4",
            audioUrl = "https://cdn.example.com/dialogue.mp3",
            shotId = "shot_10",
            pollIntervalMs = 1L,
            maxAttempts = 5
        )

        assertTrue(outputFile.exists())
        assertTrue("Unexpected lipsync filename: ${outputFile.name}", outputFile.name.startsWith("lipsync_shot_10_") && outputFile.name.endsWith(".mp4"))
        assertArrayEquals(fakeMp4, outputFile.readBytes())

        val submitReq = server.takeRequest()
        assertEquals("/v1/videos/lip-sync", submitReq.path)
        val authHeader = submitReq.getHeader("Authorization").orEmpty()
        assertTrue(authHeader.startsWith("Bearer "))
        assertEquals(3, authHeader.removePrefix("Bearer ").split(".").size)
        val submitBody = submitReq.body.readUtf8()
        assertTrue(submitBody.contains("\"video_url\":\"https://cdn.example.com/raw_shot.mp4\""))
        assertTrue(submitBody.contains("\"audio_url\":\"https://cdn.example.com/dialogue.mp3\""))
        assertTrue(submitBody.contains("\"mode\":\"audio2video\""))

        val poll1 = server.takeRequest()
        assertEquals("/v1/videos/lip-sync/ls_kling_42", poll1.path)
        val poll2 = server.takeRequest()
        assertEquals("/v1/videos/lip-sync/ls_kling_42", poll2.path)
        assertEquals("Bearer " + KlingVideoAdapter.signJwtHs256(config.apiKey, config.secondaryKey, 2_801L), poll1.getHeader("Authorization"))
        assertEquals("Bearer " + KlingVideoAdapter.signJwtHs256(config.apiKey, config.secondaryKey, 4_602L), poll2.getHeader("Authorization"))
        val downloadReq = server.takeRequest()
        assertEquals("/downloads/kling_synced.mp4", downloadReq.path)
    }

    @Test
    fun `kling lipsync fails fast on non-zero business error code during polling`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"data":{"task_id":"ls_err_1"}}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":1001,"message":"quota exceeded"}"""
            )
        )

        val service = LipSyncService(support, tempDir)
        val config = LipSyncModelConfig(
            providerType = LipSyncProviderType.KLING_LIPSYNC,
            baseUrl = server.url("").toString(),
            apiKey = "ak_lip_test",
            secondaryKey = "sk_lip_secret"
        )

        try {
            service.applyLipSync(
                config = config,
                videoUrl = "https://cdn.example.com/raw.mp4",
                audioUrl = "https://cdn.example.com/audio.mp3",
                shotId = "shot_err",
                pollIntervalMs = 1L,
                maxAttempts = 5
            )
            fail("Expected AdapterException on non-zero poll code")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("quota exceeded"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `musetalk compat cleans up temp file when downloaded video is empty`() = runTest {
        val directUrl = server.url("/media/empty.mp4").toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"video_url":"$directUrl"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))

        val service = LipSyncService(support, tempDir)
        val config = LipSyncModelConfig(
            providerType = LipSyncProviderType.MUSETALK_COMPAT,
            baseUrl = server.url("").toString(),
            apiKey = "muse-token"
        )

        try {
            service.applyLipSync(
                config = config,
                videoUrl = "https://cdn.example.com/shot.mp4",
                audioUrl = "https://cdn.example.com/shot.wav",
                shotId = "shot_empty_dl",
                pollIntervalMs = 1L,
                maxAttempts = 2
            )
            fail("Expected AdapterException on empty downloaded video")
        } catch (_: AdapterException) {
            assertFalse(File(tempDir, "lipsync_shot_empty_dl.mp4").exists())
            assertTrue(tempDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        }
    }

    @Test
    fun `musetalk compat downloads immediately when video_url is returned directly`() = runTest {
        val fakeMp4 = "FAKE_MUSETALK_MP4_DATA".toByteArray()
        val directUrl = server.url("/media/musetalk_out.mp4").toString()

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"video_url":"$directUrl"}"""
            )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "video/mp4")
                .setBody(Buffer().write(fakeMp4))
        )

        val service = LipSyncService(support, tempDir)
        val config = LipSyncModelConfig(
            providerType = LipSyncProviderType.MUSETALK_COMPAT,
            baseUrl = server.url("").toString(),
            apiKey = "muse-token"
        )

        val outputFile = service.applyLipSync(
            config = config,
            videoUrl = "https://cdn.example.com/shot_20.mp4",
            audioUrl = "https://cdn.example.com/shot_20.wav",
            shotId = "shot_20",
            pollIntervalMs = 1L,
            maxAttempts = 3
        )

        assertTrue(outputFile.exists())
        assertTrue("Unexpected lipsync filename: ${outputFile.name}", outputFile.name.startsWith("lipsync_shot_20_") && outputFile.name.endsWith(".mp4"))
        assertArrayEquals(fakeMp4, outputFile.readBytes())

        val submitReq = server.takeRequest()
        assertEquals("/v1/lip-sync", submitReq.path)
        assertEquals("Bearer muse-token", submitReq.getHeader("Authorization"))
        val body = submitReq.body.readUtf8()
        assertTrue(body.contains("\"video_url\":\"https://cdn.example.com/shot_20.mp4\""))
        assertTrue(body.contains("\"audio_url\":\"https://cdn.example.com/shot_20.wav\""))

        val downloadReq = server.takeRequest()
        assertEquals("/media/musetalk_out.mp4", downloadReq.path)
    }

    @Test
    fun `inferEmotionFromDialogue classifies angry surprised sad happy and neutral`() {
        val service = CloudTtsService(httpClient, tempDir)
        assertEquals("angry", service.inferEmotionFromDialogue("滚出去，别再让我看见你！"))
        assertEquals("angry", service.inferEmotionFromDialogue("放肆，竟敢如此无礼"))
        assertEquals("angry", service.inferEmotionFromDialogue("站住！"))
        assertEquals("surprised", service.inferEmotionFromDialogue("什么？！这不可能！"))
        assertEquals("surprised", service.inferEmotionFromDialogue("你怎么会在这里"))
        assertEquals("sad", service.inferEmotionFromDialogue("对不起，我必须离开"))
        assertEquals("sad", service.inferEmotionFromDialogue("别哭了，原谅我好吗"))
        assertEquals("happy", service.inferEmotionFromDialogue("哈哈，太好了！"))
        assertEquals("happy", service.inferEmotionFromDialogue("恭喜你，终于如愿以偿"))
        assertEquals("neutral", service.inferEmotionFromDialogue("今晚八点在会议室集合。"))
        assertEquals("neutral", service.inferEmotionFromDialogue("   "))
    }

    @Test
    fun `minimax tts decodes hex audio sends inferred emotion and writes mp3`() = runTest {
        val expectedBytes = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x01, 0x02, 0x03)
        val hexAudio = "4944330300010203"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(
                    """{"base_resp":{"status_code":0,"status_msg":"success"},"data":{"audio":"$hexAudio"}}"""
                )
        )

        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(
            providerType = TtsProviderType.MINIMAX_TTS,
            baseUrl = server.url("/v1").toString(),
            modelName = "speech-02-hd",
            apiKey = "minimax-key-001",
            speed = 1.1f
        )

        val result = service.synthesizeDialogue(
            config = config,
            text = "「滚出去，别碰我！」",
            voiceId = "male-qn-qingse",
            outputBaseName = "shot_minimax_ok"
        )

        assertTrue(result.usedRemote)
        assertTrue(result.audioFile.exists())
        assertEquals("shot_minimax_ok.mp3", result.audioFile.name)
        assertArrayEquals(expectedBytes, result.audioFile.readBytes())
        assertFalse(File(tempDir, "shot_minimax_ok.mp3.tmp").exists())

        val recorded = server.takeRequest()
        assertEquals("/v1/t2a_v2", recorded.path)
        assertEquals("Bearer minimax-key-001", recorded.getHeader("Authorization"))
        val reqBody = recorded.body.readUtf8()
        assertTrue(reqBody.contains("\"model\":\"speech-02-hd\""))
        assertTrue(reqBody.contains("\"text\":\"滚出去，别碰我！\""))
        assertTrue(reqBody.contains("\"stream\":false"))
        assertTrue(reqBody.contains("\"voice_id\":\"male-qn-qingse\""))
        assertTrue(reqBody.contains("\"emotion\":\"angry\""))
        assertTrue(reqBody.contains("\"format\":\"mp3\""))
        assertTrue(reqBody.contains("\"sample_rate\":32000"))
    }

    @Test
    fun `minimax tts fails on non-zero business status_code and cleans up files`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(
                    """{"base_resp":{"status_code":1004,"status_msg":"insufficient balance"},"data":{}}"""
                )
        )

        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(
            providerType = TtsProviderType.MINIMAX_TTS,
            baseUrl = server.url("/v1").toString(),
            apiKey = "minimax-key-err"
        )

        try {
            service.synthesizeDialogue(
                config = config,
                text = "测试失败场景",
                voiceId = "female-shaonv",
                outputBaseName = "shot_minimax_err",
                emotion = "sad"
            )
            fail("Expected AdapterException on non-zero MiniMax status_code")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("insufficient balance"))
            assertFalse(File(tempDir, "shot_minimax_err.mp3").exists())
            assertFalse(File(tempDir, "shot_minimax_err.mp3.tmp").exists())
        }

        val recorded = server.takeRequest()
        assertTrue(recorded.body.readUtf8().contains("\"emotion\":\"sad\""))
    }

    @Test
    fun `dashscope cosyvoice downloads audio from json output url and writes mp3`() = runTest {
        val fakeMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x04, 0x10, 0x20, 0x30)
        val downloadUrl = server.url("/audio/cosyvoice_out.mp3").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"output":{"audio":{"url":"$downloadUrl"}}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/mpeg")
                .setBody(Buffer().write(fakeMp3))
        )

        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(
            providerType = TtsProviderType.DASHSCOPE_COSYVOICE,
            baseUrl = server.url("/api/v1").toString(),
            modelName = "cosyvoice-v2",
            apiKey = "sk-dashscope-test",
            speed = 1.05f
        )

        val result = service.synthesizeDialogue(
            config = config,
            text = "「什么？！竟然是你！」",
            voiceId = "longxiaochun",
            outputBaseName = "shot_cosy_url"
        )

        assertTrue(result.usedRemote)
        assertTrue(result.audioFile.exists())
        assertEquals("shot_cosy_url.mp3", result.audioFile.name)
        assertArrayEquals(fakeMp3, result.audioFile.readBytes())
        assertFalse(File(tempDir, "shot_cosy_url.mp3.tmp").exists())

        val genReq = server.takeRequest()
        assertEquals("/api/v1/services/aigc/multimodal-generation/generation", genReq.path)
        assertEquals("Bearer sk-dashscope-test", genReq.getHeader("Authorization"))
        val genBody = genReq.body.readUtf8()
        assertTrue(genBody.contains("\"model\":\"cosyvoice-v2\""))
        assertTrue(genBody.contains("\"text\":\"什么？！竟然是你！\""))
        assertTrue(genBody.contains("\"voice\":\"longxiaochun\""))
        assertTrue(genBody.contains("\"emotion\":\"surprised\""))
        assertTrue(genBody.contains("\"format\":\"mp3\""))
        assertTrue(genBody.contains("\"speech_rate\""))

        val dlReq = server.takeRequest()
        assertEquals("/audio/cosyvoice_out.mp3", dlReq.path)
    }

    @Test
    fun `dashscope cosyvoice writes direct binary audio stream to mp3`() = runTest {
        val fakeMp3 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64, 0x55, 0x66)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/mpeg")
                .setBody(Buffer().write(fakeMp3))
        )

        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(
            providerType = TtsProviderType.DASHSCOPE_COSYVOICE,
            baseUrl = server.url("/api/v1").toString(),
            apiKey = "sk-dashscope-stream"
        )

        val result = service.synthesizeDialogue(
            config = config,
            text = "「哈哈，太好了！」",
            voiceId = "longxiaochun",
            outputBaseName = "shot_cosy_stream"
        )

        assertTrue(result.usedRemote)
        assertTrue(result.audioFile.exists())
        assertEquals("shot_cosy_stream.mp3", result.audioFile.name)
        assertArrayEquals(fakeMp3, result.audioFile.readBytes())
        assertEquals(1, server.requestCount)

        val genReq = server.takeRequest()
        assertTrue(genReq.body.readUtf8().contains("\"emotion\":\"happy\""))
    }

    @Test
    fun `mapInternalVoiceId maps internal tokens per provider and preserves native voices`() {
        val service = CloudTtsService(httpClient, tempDir)

        assertEquals("onyx", service.mapInternalVoiceId("zh_male_calm", TtsProviderType.OPENAI_COMPAT_TTS))
        assertEquals("ash", service.mapInternalVoiceId("zh_male_boss", TtsProviderType.OPENAI_COMPAT_TTS))
        assertEquals("echo", service.mapInternalVoiceId("zh_male_young", TtsProviderType.OPENAI_COMPAT_TTS))
        assertEquals("nova", service.mapInternalVoiceId("zh_female_gentle", TtsProviderType.OPENAI_COMPAT_TTS))
        assertEquals("shimmer", service.mapInternalVoiceId("zh_female_cold", TtsProviderType.OPENAI_COMPAT_TTS))
        assertEquals("sage", service.mapInternalVoiceId("zh_narrator_warm", TtsProviderType.OPENAI_COMPAT_TTS))

        assertEquals("male-qn-badao", service.mapInternalVoiceId("zh_male_boss", TtsProviderType.MINIMAX_TTS))
        assertEquals("female-yujie", service.mapInternalVoiceId("zh_female_cold", TtsProviderType.MINIMAX_TTS))
        assertEquals("presenter_male", service.mapInternalVoiceId("zh_narrator_warm", TtsProviderType.MINIMAX_TTS))

        assertEquals("longcheng", service.mapInternalVoiceId("zh_male_calm", TtsProviderType.DASHSCOPE_COSYVOICE))
        assertEquals("longxiaochun", service.mapInternalVoiceId("zh_female_gentle", TtsProviderType.DASHSCOPE_COSYVOICE))
        assertEquals("longshu", service.mapInternalVoiceId("zh_narrator_warm", TtsProviderType.DASHSCOPE_COSYVOICE))

        // Already-native provider voice IDs must pass through untouched
        assertEquals("nova", service.mapInternalVoiceId("nova", TtsProviderType.OPENAI_COMPAT_TTS))
        assertEquals("male-qn-qingse", service.mapInternalVoiceId("male-qn-qingse", TtsProviderType.MINIMAX_TTS))
        assertEquals("longxiaochun", service.mapInternalVoiceId("longxiaochun", TtsProviderType.DASHSCOPE_COSYVOICE))
        assertEquals("ref_voice_female_01", service.mapInternalVoiceId("ref_voice_female_01", TtsProviderType.FISH_SPEECH))
    }

    @Test
    fun `resolveLocalAndroidTtsProfile differentiates roles and timeout is 25s`() {
        val service = CloudTtsService(httpClient, tempDir)
        assertEquals(25_000L, CloudTtsService.ANDROID_TTS_TIMEOUT_MS)

        val narrator = service.resolveLocalAndroidTtsProfile("zh_narrator_warm", 1.0f)
        val maleBoss = service.resolveLocalAndroidTtsProfile("zh_male_boss", 1.0f)
        val femaleGentle = service.resolveLocalAndroidTtsProfile("zh_female_gentle", 1.0f)
        val elder = service.resolveLocalAndroidTtsProfile("zh_male_elder", 1.0f)

        assertTrue(femaleGentle.pitch > narrator.pitch)
        assertTrue(narrator.pitch > maleBoss.pitch)
        assertTrue(maleBoss.pitch > elder.pitch)
        assertEquals(true, femaleGentle.preferFemale)
        assertEquals(false, maleBoss.preferFemale)
    }
}
