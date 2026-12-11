package com.huangguo.drama.data.remote

import com.huangguo.drama.data.local.AudioHostConfig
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class Wave9AudioHostAndSeedTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    // =========================================================================
    // 1. CloudTtsService.parsePauseSegments & WAV silence gap concatenation
    // =========================================================================

    @Test
    fun `parsePauseSegments preserves numeric ms and seconds pauses with clamping and breath pause`() {
        val tts = CloudTtsService(httpClient, tempFolder.newFolder("tts_parse"))

        val segments = tts.parsePauseSegments(
            "「你站住[停顿500ms]别走[pause=1.2s]呼[气口]听我解释」"
        )

        assertEquals(4, segments.size)
        assertEquals("你站住" to 500L, segments[0])
        assertEquals("别走" to 1200L, segments[1])
        assertEquals("呼" to 200L, segments[2])
        assertEquals("听我解释" to 0L, segments[3])
    }

    @Test
    fun `parsePauseSegments clamps out of range durations to 100ms through 5000ms`() {
        val tts = CloudTtsService(httpClient, tempFolder.newFolder("tts_clamp"))

        val segments = tts.parsePauseSegments("快[停顿20ms]慢[pause=9.5s]停")

        assertEquals(3, segments.size)
        assertEquals("快" to 100L, segments[0])
        assertEquals("慢" to 5000L, segments[1])
        assertEquals("停" to 0L, segments[2])
    }

    @Test
    fun `parsePauseSegments returns single zero-pause segment when no tags present`() {
        val tts = CloudTtsService(httpClient, tempFolder.newFolder("tts_single"))

        val segments = tts.parsePauseSegments("普通台词，没有停顿标签。")

        assertEquals(listOf("普通台词，没有停顿标签。" to 0L), segments)
    }

    @Test
    fun `synthesizeDialogue local WAV concatenates real silence gap when pause tag is present`() = runTest {
        val audioDir = tempFolder.newFolder("tts_wav")
        val tts = CloudTtsService(httpClient, audioDir)
        val localConfig = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS)

        val withPause = tts.synthesizeDialogue(
            config = localConfig,
            text = "你好[停顿600ms]世界",
            voiceId = "alloy",
            outputBaseName = "with_pause"
        )
        assertTrue(withPause.audioFile.exists())
        val wavBytes = withPause.audioFile.readBytes()
        assertTrue(wavBytes.size > 44)
        assertEquals("RIFF", String(wavBytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wavBytes, 8, 4, Charsets.US_ASCII))

        // First segment "你好" -> 2 * 260 = 520ms (8320 samples = 16640 bytes),
        // followed by 600ms silence (9600 samples = 19200 zero bytes)
        val dataSize = ByteBuffer.wrap(wavBytes, 40, 4).order(ByteOrder.LITTLE_ENDIAN).int
        assertEquals(wavBytes.size - 44, dataSize)
        val firstSegmentBytes = ((16_000L * 520L) / 1000L).toInt() * 2
        val silenceBytes = ((16_000L * 600L) / 1000L).toInt() * 2
        val silenceSlice = wavBytes.copyOfRange(44 + firstSegmentBytes, 44 + firstSegmentBytes + silenceBytes)
        assertTrue("Expected zero-filled silence gap in WAV PCM data", silenceSlice.all { it == 0.toByte() })

        // Single-segment fallback without pause tags
        val plain = tts.synthesizeDialogue(
            config = localConfig,
            text = "你好世界",
            voiceId = "alloy",
            outputBaseName = "plain"
        )
        assertTrue(plain.audioFile.exists())
        assertTrue(plain.durationMs >= 1800L)
    }

    // =========================================================================
    // 2. ImageHostUploader.uploadAudio
    // =========================================================================

    @Test
    fun `uploadAudio supports publicUrlOverride without issuing network request`() = runTest {
        val uploader = ImageHostUploader(httpClient)
        val audioFile = File(tempFolder.root, "sample.wav").apply { writeBytes(ByteArray(64) { 1 }) }

        val url = uploader.uploadAudio(
            config = AudioHostConfig(
                enabled = true,
                publicUrlOverride = "https://cdn.example.com/audio/sample.wav"
            ),
            audioFile = audioFile
        )

        assertEquals("https://cdn.example.com/audio/sample.wav", url)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `uploadAudio uploads multipart with custom header and parses responseUrlJsonPath`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"result":{"audio_url":"https://cdn.example.com/u/clip.mp3"}}""")
        )
        val uploader = ImageHostUploader(httpClient)
        val audioFile = File(tempFolder.root, "clip.mp3").apply { writeBytes(ByteArray(32) { 2 }) }

        val url = uploader.uploadAudio(
            config = AudioHostConfig(
                enabled = true,
                uploadUrl = server.url("/upload-audio").toString(),
                apiKey = "secret-audio-token",
                authHeaderName = "X-Audio-Key",
                authValuePrefix = "Token ",
                formFieldName = "audio_file",
                responseUrlJsonPath = "result.audio_url"
            ),
            audioFile = audioFile
        )

        assertEquals("https://cdn.example.com/u/clip.mp3", url)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/upload-audio", req.path)
        assertEquals("Token secret-audio-token", req.getHeader("X-Audio-Key"))
        val bodyStr = req.body.readUtf8()
        assertTrue(bodyStr.contains("""name="audio_file""""))
        assertTrue(bodyStr.contains("""filename="clip.mp3""""))
    }

    @Test
    fun `uploadAudio rejects non-http response URL`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":{"url":"ftp://invalid.example.com/clip.wav"}}""")
        )
        val uploader = ImageHostUploader(httpClient)
        val audioFile = File(tempFolder.root, "bad.wav").apply { writeBytes(ByteArray(16) { 3 }) }

        try {
            uploader.uploadAudio(
                config = AudioHostConfig(
                    enabled = true,
                    uploadUrl = server.url("/upload-audio").toString()
                ),
                audioFile = audioFile
            )
            fail("Expected AdapterException for non-http URL")
        } catch (e: AdapterException) {
            assertTrue(e.message.orEmpty().contains("非法"))
        }
    }

    // =========================================================================
    // 3. ProductionPreflightChecker AudioHostConfig check in checkLipSyncStage
    // =========================================================================

    @Test
    fun `checkLipSyncStage warns when lip-sync is enabled without AudioHostConfig or fallback ImageHostConfig`() = runTest {
        val checker = ProductionPreflightChecker(httpClient)

        val report = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(providerType = VideoProviderType.LOCAL_DEMO),
            backupVideoConfigs = emptyList(),
            imageConfig = ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS),
            lipSyncConfig = LipSyncModelConfig(
                providerType = LipSyncProviderType.KLING_LIPSYNC,
                baseUrl = "https://api.example.com/v1",
                apiKey = "sk-lipsync-valid"
            ),
            imageHostConfig = ImageHostConfig(mode = ImageHostMode.CUSTOM_MULTIPART, uploadUrl = ""),
            llmConfig = LlmModelConfig(apiKey = ""),
            probeRemote = false,
            audioHostConfig = AudioHostConfig(enabled = false, uploadUrl = "")
        )

        val lipSyncItem = report.items.first { it.stage == ProductionPreflightChecker.STAGE_LIP_SYNC }
        assertEquals(PreflightStatus.WARN, lipSyncItem.status)
        assertTrue(lipSyncItem.detail.contains("音频托管"))
        assertTrue(lipSyncItem.actionHint.contains("AudioHostConfig"))
    }

    @Test
    fun `checkLipSyncStage is READY when AudioHostConfig is configured even without ImageHostConfig`() = runTest {
        val checker = ProductionPreflightChecker(httpClient)

        val report = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(providerType = VideoProviderType.LOCAL_DEMO),
            backupVideoConfigs = emptyList(),
            imageConfig = ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS),
            lipSyncConfig = LipSyncModelConfig(
                providerType = LipSyncProviderType.MUSETALK_COMPAT,
                baseUrl = "https://api.example.com/v1",
                apiKey = "sk-lipsync-valid"
            ),
            imageHostConfig = ImageHostConfig(mode = ImageHostMode.CUSTOM_MULTIPART, uploadUrl = ""),
            llmConfig = LlmModelConfig(apiKey = ""),
            probeRemote = false,
            audioHostConfig = AudioHostConfig(
                enabled = true,
                uploadUrl = "https://audio-host.example.com/upload"
            )
        )

        val lipSyncItem = report.items.first { it.stage == ProductionPreflightChecker.STAGE_LIP_SYNC }
        assertEquals(PreflightStatus.READY, lipSyncItem.status)
    }

    @Test
    fun `checkLipSyncStage is READY when fallback ImageHostConfig is configured`() = runTest {
        val checker = ProductionPreflightChecker(httpClient)

        val item = checker.checkLipSyncStage(
            config = LipSyncModelConfig(
                providerType = LipSyncProviderType.KLING_LIPSYNC,
                baseUrl = "https://api.example.com/v1",
                apiKey = "sk-lipsync-valid"
            ),
            probeRemote = false,
            audioHostConfig = AudioHostConfig(enabled = false),
            imageHostConfig = ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE)
        )

        assertEquals(PreflightStatus.READY, item.status)
    }

    // =========================================================================
    // 4. ImageGenerationService seed JSON serialization
    // =========================================================================

    @Test
    fun `generateKeyframe serializes seed in OpenAI compat JSON when non-null and omits when null`() = runTest {
        val tinyPngB64 = Base64.getEncoder().encodeToString(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"b64_json":"$tinyPngB64"}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"b64_json":"$tinyPngB64"}]}"""))

        val service = ImageGenerationService(
            support = HttpAdapterSupport(httpClient),
            keyframesDir = tempFolder.newFolder("kf_openai")
        )
        val config = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/v1").toString(),
            apiKey = "sk-img-test",
            modelName = "seedream-3.0"
        )

        service.generateKeyframe(
            config = config,
            prompt = "电影感雨夜霓虹街道",
            shotLabel = "S1",
            outputName = "with_seed",
            seed = 424242L
        )
        service.generateKeyframe(
            config = config,
            prompt = "电影感雨夜霓虹街道",
            shotLabel = "S2",
            outputName = "without_seed",
            seed = null
        )

        val reqWithSeed = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(424242L, reqWithSeed["seed"]?.jsonPrimitive?.long)

        val reqWithoutSeed = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertFalse(reqWithoutSeed.containsKey("seed"))
    }

    @Test
    fun `generateKeyframe serializes parameters seed in DashScope Wanx JSON when non-null and omits when null`() = runTest {
        val imgUrl = server.url("/img.png").toString()
        // Run 1: submit -> poll SUCCEEDED -> download image
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_id":"task-1"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"output":{"task_status":"SUCCEEDED","results":[{"url":"$imgUrl"}]}}""")
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("PNGDATA"))
        // Run 2: submit -> poll SUCCEEDED -> download image
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_id":"task-2"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"output":{"task_status":"SUCCEEDED","results":[{"url":"$imgUrl"}]}}""")
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("PNGDATA"))

        val service = ImageGenerationService(
            support = HttpAdapterSupport(httpClient),
            keyframesDir = tempFolder.newFolder("kf_dashscope")
        )
        val config = ImageModelConfig(
            providerType = ImageProviderType.DASHSCOPE_WANX_IMG,
            baseUrl = server.url("/api/v1").toString(),
            apiKey = "sk-dash-test",
            modelName = "wanx2.1-t2i-turbo"
        )

        service.generateKeyframe(
            config = config,
            prompt = "古风青砖庭院",
            shotLabel = "D1",
            outputName = "dash_with_seed",
            seed = 987654L
        )
        service.generateKeyframe(
            config = config,
            prompt = "古风青砖庭院",
            shotLabel = "D2",
            outputName = "dash_without_seed",
            seed = null
        )

        val submit1 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        server.takeRequest() // poll 1
        server.takeRequest() // download 1
        val submit2 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject

        val params1 = submit1["parameters"]!!.jsonObject
        assertEquals(987654L, params1["seed"]?.jsonPrimitive?.long)

        val params2 = submit2["parameters"]!!.jsonObject
        assertFalse(params2.containsKey("seed"))
    }
}
