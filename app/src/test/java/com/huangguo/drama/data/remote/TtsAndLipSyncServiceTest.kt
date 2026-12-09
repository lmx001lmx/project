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
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

        val service = LipSyncService(support, tempDir)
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
        assertEquals("lipsync_shot_10.mp4", outputFile.name)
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
        assertEquals("lipsync_shot_20.mp4", outputFile.name)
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
}
