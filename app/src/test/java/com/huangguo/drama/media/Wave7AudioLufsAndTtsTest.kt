package com.huangguo.drama.media

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.huangguo.drama.data.remote.AdapterException
import com.huangguo.drama.data.remote.CanonicalTtsEmotion
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LipSyncService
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class Wave7AudioLufsAndTtsTest {

    private lateinit var tempDir: File
    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient
    private lateinit var ttsService: CloudTtsService
    private lateinit var lipSyncService: LipSyncService

    @Before
    fun setUp() {
        tempDir = createTempDirectory("wave7_audio_lufs_tts_test").toFile()
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient()
        ttsService = CloudTtsService(httpClient, File(tempDir, "tts_out"))
        lipSyncService = LipSyncService(HttpAdapterSupport(httpClient), File(tempDir, "lipsync_out"))
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    // -------------------------------------------------------------------------
    // 1. CloudTtsService: CanonicalTtsEmotion 中文语义映射 & 停顿标签清洗
    // -------------------------------------------------------------------------

    @Test
    fun normalizeEmotion_mapsChineseMoodsAndFallsBackToDialogueInference() {
        assertEquals(CanonicalTtsEmotion.FEARFUL, ttsService.normalizeEmotion("紧张悬念", "普通台词"))
        assertEquals(CanonicalTtsEmotion.ANGRY, ttsService.normalizeEmotion("高压对峙", "普通台词"))
        assertEquals(CanonicalTtsEmotion.SAD, ttsService.normalizeEmotion("沉静苍凉", "普通台词"))
        assertEquals(CanonicalTtsEmotion.HAPPY, ttsService.normalizeEmotion("喜悦", "普通台词"))
        assertEquals(CanonicalTtsEmotion.SURPRISED, ttsService.normalizeEmotion("震惊", "普通台词"))
        assertEquals(CanonicalTtsEmotion.DISGUSTED, ttsService.normalizeEmotion("厌恶", "普通台词"))
        assertEquals(CanonicalTtsEmotion.NEUTRAL, ttsService.normalizeEmotion("平静克制", "普通台词"))

        // 未命中中文映射时回退至 inferEmotionFromDialogue
        assertEquals(CanonicalTtsEmotion.ANGRY, ttsService.normalizeEmotion("赛博朋克氛围", "滚出去，别再让我看见你！"))
        assertEquals(CanonicalTtsEmotion.SAD, ttsService.normalizeEmotion("", "对不起，我必须离开"))
        assertEquals(CanonicalTtsEmotion.HAPPY, ttsService.normalizeEmotion("未知标签", "哈哈，太好了"))
        assertEquals(CanonicalTtsEmotion.NEUTRAL, ttsService.normalizeEmotion("未知标签", "今晚八点集合。"))
    }

    @Test
    fun preprocessPauseTags_stripsDirectorPauseAndBreathMarkersCleanly() {
        assertEquals(
            "你听我说，不要回头。",
            ttsService.preprocessPauseTags("「你听我说[停顿500ms]不要回头。」")
        )
        assertEquals(
            "等等，你确定吗？",
            ttsService.preprocessPauseTags("[气口]等等，[停顿 300ms]你确定吗？[气口]")
        )
        assertEquals(
            "小心，后面有人！",
            ttsService.preprocessPauseTags("小心【气口】后面有人！[pause 400ms]")
        )
    }

    // -------------------------------------------------------------------------
    // 2. CloudTtsService: MiniMax / DashScope / OpenAI Compat / Fish Speech
    // -------------------------------------------------------------------------

    @Test
    fun miniMaxTts_strictlyEmitsCanonicalEnglishEmotionAndCleansPauseTags() = runTest {
        // 合法 MP3 伪字节的十六进制表示
        val hexAudio = "4944330300000000000055AA"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"base_resp":{"status_code":0,"status_msg":"success"},"data":{"audio":"$hexAudio"}}""")
        )

        val config = TtsModelConfig(
            providerType = TtsProviderType.MINIMAX_TTS,
            baseUrl = server.url("").toString(),
            apiKey = "mm-test-key",
            modelName = "speech-02-hd",
            speed = 1.1f
        )

        val result = ttsService.synthesizeDialogue(
            config = config,
            text = "别动[停顿400ms]有人来了[气口]",
            voiceId = "male-qn-qingse",
            outputBaseName = "mm_shot_1",
            emotion = "紧张悬念"
        )

        assertTrue(result.usedRemote)
        assertTrue(result.audioFile.exists())
        val reqBody = server.takeRequest().body.readUtf8()
        assertTrue("MiniMax 必须输出合法英文枚举 fearful: $reqBody", reqBody.contains("\"emotion\":\"fearful\""))
        assertFalse("不得残留停顿标签: $reqBody", reqBody.contains("[停顿") || reqBody.contains("[气口]"))
        assertTrue("清洗后文本应保留自然停顿逗号: $reqBody", reqBody.contains("\"text\":\"别动，有人来了\""))
    }

    @Test
    fun dashScopeCosyVoice_retriesOnceWithoutEmotionOnHttp400() = runTest {
        val fakeAudio = "FAKE_COSYVOICE_MP3_BYTES".toByteArray()
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"code":"InvalidParameter","message":"emotion not supported for this voice"}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/mpeg")
                .setBody(Buffer().write(fakeAudio))
        )

        val config = TtsModelConfig(
            providerType = TtsProviderType.DASHSCOPE_COSYVOICE,
            baseUrl = server.url("").toString(),
            apiKey = "ds-test-key",
            modelName = "cosyvoice-v2"
        )

        val result = ttsService.synthesizeDialogue(
            config = config,
            text = "立刻停下！",
            voiceId = "longxiaochun",
            outputBaseName = "ds_retry_1",
            emotion = "高压对峙"
        )

        assertTrue(result.usedRemote)
        assertTrue(result.audioFile.exists())
        assertEquals(2, server.requestCount)

        val firstBody = server.takeRequest().body.readUtf8()
        val secondBody = server.takeRequest().body.readUtf8()
        assertTrue("首次请求应携带标准英文标签 angry: $firstBody", firstBody.contains("\"emotion\":\"angry\""))
        assertFalse("400 重试请求应剥离 emotion 字段: $secondBody", secondBody.contains("\"emotion\""))
    }

    @Test
    fun dashScopeCosyVoice_doesNotRetryOnNon400Error() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setBody("""{"message":"internal error"}""")
        )

        val config = TtsModelConfig(
            providerType = TtsProviderType.DASHSCOPE_COSYVOICE,
            baseUrl = server.url("").toString(),
            apiKey = "ds-test-key"
        )

        try {
            ttsService.synthesizeDialogue(
                config = config,
                text = "测试台词",
                voiceId = "longxiaochun",
                outputBaseName = "ds_500",
                emotion = "沉静苍凉"
            )
            fail("Expected AdapterException on HTTP 500")
        } catch (e: AdapterException) {
            assertEquals(500, e.httpCode)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun openAiCompat_attachesInstructionsOnlyForInstructionCapableModels() = runTest {
        val fakeAudio = "FAKE_OPENAI_MP3".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "audio/mpeg").setBody(Buffer().write(fakeAudio)))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "audio/mpeg").setBody(Buffer().write(fakeAudio)))

        val instructConfig = TtsModelConfig(
            providerType = TtsProviderType.OPENAI_COMPAT_TTS,
            baseUrl = server.url("").toString(),
            apiKey = "sk-test",
            modelName = "gpt-4o-mini-tts"
        )
        ttsService.synthesizeDialogue(
            config = instructConfig,
            text = "终于等到这一天了",
            voiceId = "coral",
            outputBaseName = "oai_instruct",
            emotion = "喜悦"
        )

        val classicConfig = TtsModelConfig(
            providerType = TtsProviderType.OPENAI_COMPAT_TTS,
            baseUrl = server.url("").toString(),
            apiKey = "sk-test",
            modelName = "tts-1"
        )
        ttsService.synthesizeDialogue(
            config = classicConfig,
            text = "终于等到这一天了",
            voiceId = "alloy",
            outputBaseName = "oai_classic",
            emotion = "喜悦"
        )

        val instructBody = server.takeRequest().body.readUtf8()
        val classicBody = server.takeRequest().body.readUtf8()
        assertTrue("gpt-4o-mini-tts 应附带 instructions 语气提示: $instructBody", instructBody.contains("\"instructions\""))
        assertTrue(instructBody.contains("cheerful"))
        assertFalse("tts-1 不应附带 instructions 字段: $classicBody", classicBody.contains("\"instructions\""))
    }

    @Test
    fun fishSpeech_includesClampedSpeedParameter() = runTest {
        val fakeAudio = "FAKE_FISH_MP3".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "audio/mpeg").setBody(Buffer().write(fakeAudio)))

        val config = TtsModelConfig(
            providerType = TtsProviderType.FISH_SPEECH,
            baseUrl = server.url("").toString(),
            apiKey = "fish-key",
            speed = 1.25f
        )

        val result = ttsService.synthesizeDialogue(
            config = config,
            text = "风起云涌[停顿200ms]大战将至",
            voiceId = "ref_voice_01",
            outputBaseName = "fish_shot_1"
        )

        assertTrue(result.audioFile.exists())
        val body = server.takeRequest().body.readUtf8()
        assertTrue("Fish Speech 请求应补齐 speed 参数: $body", body.contains("\"speed\":1.25"))
        assertFalse("Fish Speech 文本应已清洗停顿标签: $body", body.contains("[停顿"))
    }

    // -------------------------------------------------------------------------
    // 3. LufsLoudnessAnalyzer (BS.1770-4 K-Weighting + 400ms 门控)
    // -------------------------------------------------------------------------

    @Test
    fun lufsAnalyzer_measuresSineWaveAndSilenceAndGatingAccurately() {
        val sampleRate = 48_000
        // 纯静音返回 -Infinity
        val silence = ShortArray(sampleRate)
        assertTrue(LufsLoudnessAnalyzer.measureIntegratedLufs(silence, sampleRate, 1).isInfinite())

        // 1 kHz 0 dBFS 正弦波在 BS.1770-4 下约为 -3.01 LUFS
        val fullScaleSine = generateSinePcm16(sampleRate, durationSeconds = 2, freqHz = 1000.0, amplitude = 1.0)
        val fullScaleLufs = LufsLoudnessAnalyzer.measureIntegratedLufs(fullScaleSine, sampleRate, 1)
        assertTrue(
            "0 dBFS 1kHz 正弦波应约为 -3.01 LUFS，实际=$fullScaleLufs",
            abs(fullScaleLufs - (-3.01)) < 0.5
        )

        // -20 dB 正弦波应比 0 dBFS 精确低 20 LU
        val minus20Sine = generateSinePcm16(sampleRate, durationSeconds = 2, freqHz = 1000.0, amplitude = 0.1)
        val minus20Lufs = LufsLoudnessAnalyzer.measureIntegratedLufs(minus20Sine, sampleRate, 1)
        assertTrue(
            "-20 dB 正弦波应比 0 dBFS 低约 20 LU，实际差=${fullScaleLufs - minus20Lufs}",
            abs((fullScaleLufs - minus20Lufs) - 20.0) < 0.25
        )

        // 400ms 门控验证：前后追加 1 秒静音不应大幅拉低 Integrated LUFS
        val paddedWithSilence = ShortArray(sampleRate) + minus20Sine + ShortArray(sampleRate)
        val gatedLufs = LufsLoudnessAnalyzer.measureIntegratedLufs(paddedWithSilence, sampleRate, 1)
        assertTrue(
            "门控应剔除纯静音块，实际 gatedLufs=$gatedLufs vs minus20Lufs=$minus20Lufs",
            abs(gatedLufs - minus20Lufs) < 1.0
        )

        // WAV 文件读取入口校验
        val wavFile = writePcm16Wav(File(tempDir, "sine_1k.wav"), sampleRate, 1, minus20Sine)
        val wavLufs = LufsLoudnessAnalyzer.measureWavIntegratedLufs(wavFile)
        assertEquals(minus20Lufs, wavLufs, 1e-6)
        assertTrue(LufsLoudnessAnalyzer.measureWavIntegratedLufs(File(tempDir, "missing.wav")).isInfinite())
    }

    // -------------------------------------------------------------------------
    // 4. TruePeakLimiterAudioProcessor (精确签名 + -1.0 dBTP 限幅 + 平滑释放)
    // -------------------------------------------------------------------------

    @Test
    fun truePeakLimiter_enforcesCeilingSmoothReleaseAndLifecycle() {
        val processor = TruePeakLimiterAudioProcessor(ceilingDbtp = -1.0f)
        assertEquals(0.89125f, processor.ceilingLinear, 1e-4f)

        // 不支持的编码格式应返回 NOT_SET
        val unsupported = processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, unsupported)

        // 合法 16-bit PCM 立体声配置
        val configured = processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        assertEquals(C.ENCODING_PCM_16BIT, configured.encoding)
        processor.flush()

        val maxAllowedSample = floor(processor.ceilingLinear * 32767.0).toInt()
        val burstFrames = 200
        val releaseFrames = 2400
        val totalFrames = burstFrames + releaseFrames

        val input = ByteBuffer.allocate(totalFrames * 2 * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until totalFrames) {
            val amp = if (f < burstFrames) {
                if (f % 2 == 0) 32767 else -32767
            } else {
                // 突发后进入低电平信号，观察平滑释放
                5000
            }
            input.putShort(amp.toShort())
            input.putShort(amp.toShort())
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        val outSamples = ShortArray(totalFrames * 2) { output.short }

        var observedMaxAbs = 0
        for (s in outSamples) {
            val a = abs(s.toInt())
            if (a > observedMaxAbs) observedMaxAbs = a
        }
        assertTrue(
            "所有输出样本绝对值必须严格 <= $maxAllowedSample（-1.0 dBTP），实际最大=$observedMaxAbs",
            observedMaxAbs <= maxAllowedSample
        )

        // 验证平滑释放：刚进入低电平段时增益仍处于压低状态，随后逐步回升到接近满增益
        val earlyReleaseSample = abs(outSamples[(burstFrames + 5) * 2].toInt())
        val lateReleaseSample = abs(outSamples[(totalFrames - 5) * 2].toInt())
        assertTrue(
            "释放阶段应平滑回升（early=$earlyReleaseSample < late=$lateReleaseSample）",
            earlyReleaseSample < lateReleaseSample
        )
        assertTrue("充分释放后低电平信号应接近原幅值 5000，实际=$lateReleaseSample", lateReleaseSample >= 4800)

        // flush / reset 生命周期恢复增益为 1.0
        processor.flush()
        assertEquals(1.0f, processor.currentGainForTest(), 1e-6f)
        processor.reset()
        assertEquals(1.0f, processor.currentGainForTest(), 1e-6f)
    }

    // -------------------------------------------------------------------------
    // 5. BgmDucking: 感知对数/等功率平滑包络
    // -------------------------------------------------------------------------

    @Test
    fun bgmDucking_computeEnvelopeGainUsesPerceptualLogSmoothCurveAndRespectsAllBounds() {
        val intervals = listOf(DuckingInterval(startMs = 2_000L, endMs = 5_000L))
        val ratio = 0.40f
        val attackMs = 200L
        val releaseMs = 400L

        // 区间外与 Sustain 区间端点精确
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(0L, intervals, ratio, attackMs, releaseMs), 1e-5f)
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(1_800L, intervals, ratio, attackMs, releaseMs), 1e-5f)
        assertEquals(ratio, BgmDucking.computeEnvelopeGain(2_000L, intervals, ratio, attackMs, releaseMs), 1e-5f)
        assertEquals(ratio, BgmDucking.computeEnvelopeGain(5_000L, intervals, ratio, attackMs, releaseMs), 1e-5f)
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(5_400L, intervals, ratio, attackMs, releaseMs), 1e-5f)

        // 中点等于几何均值 sqrt(0.40) ≈ 0.6324555，显著不同于线性中点 0.70
        val expectedMid = sqrt(ratio.toDouble()).toFloat()
        val attackMid = BgmDucking.computeEnvelopeGain(1_900L, intervals, ratio, attackMs, releaseMs)
        val releaseMid = BgmDucking.computeEnvelopeGain(5_200L, intervals, ratio, attackMs, releaseMs)
        assertEquals(expectedMid, attackMid, 1e-4f)
        assertEquals(expectedMid, releaseMid, 1e-4f)
        assertTrue("感知对数中点应严格低于线性中点 0.70", attackMid < 0.70f)

        // 单调性校验（Attack 单调递减，Release 单调递增）
        var prevAttack = 1.0f
        for (t in 1_800L..2_000L step 20L) {
            val g = BgmDucking.computeEnvelopeGain(t, intervals, ratio, attackMs, releaseMs)
            assertTrue("Attack 应单调不增: t=$t, g=$g, prev=$prevAttack", g <= prevAttack + 1e-6f)
            assertTrue(g in ratio..1.0f)
            prevAttack = g
        }
        var prevRelease = ratio
        for (t in 5_000L..5_400L step 40L) {
            val g = BgmDucking.computeEnvelopeGain(t, intervals, ratio, attackMs, releaseMs)
            assertTrue("Release 应单调不减: t=$t, g=$g, prev=$prevRelease", g >= prevRelease - 1e-6f)
            assertTrue(g in ratio..1.0f)
            prevRelease = g
        }

        // 0.0f 与 1.0f 极端边界全部合法且有限
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(1_800L, intervals, 0.0f, attackMs, releaseMs), 1e-5f)
        val zeroMid = BgmDucking.computeEnvelopeGain(1_900L, intervals, 0.0f, attackMs, releaseMs)
        assertTrue("ratio=0.0 中点应在 (0, 1) 内且有限: $zeroMid", zeroMid.isFinite() && zeroMid > 0f && zeroMid < 1f)
        assertEquals(0.0f, BgmDucking.computeEnvelopeGain(2_000L, intervals, 0.0f, attackMs, releaseMs), 1e-5f)
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(3_000L, intervals, 1.0f, attackMs, releaseMs), 1e-5f)
    }

    // -------------------------------------------------------------------------
    // 6. LipSyncService: 真实时长传递 + 音频扩展名/非空/大小校验 + 不可变时间戳命名
    // -------------------------------------------------------------------------

    @Test
    fun lipSync_validatesDurationExtensionSizeAndUsesImmutableTimestampFilenames() = runTest {
        // 扩展名、空文件与大小校验
        assertTrue(
            lipSyncService.validateLipSyncInputs(
                videoUrl = "https://cdn.example.com/v.mp4",
                audioUrl = "https://cdn.example.com/not_audio.jpg"
            ).isFailure
        )
        assertTrue(
            lipSyncService.validateLipSyncInputs(
                videoUrl = "https://cdn.example.com/v.mp4",
                audioUrl = "https://cdn.example.com/a.mp3?token=xyz",
                audioSizeBytes = 0L
            ).isFailure
        )
        assertTrue(
            lipSyncService.validateLipSyncInputs(
                videoUrl = "https://cdn.example.com/v.mp4",
                audioUrl = "https://cdn.example.com/a.wav",
                audioSizeBytes = LipSyncService.MAX_AUDIO_FILE_BYTES + 1L
            ).isFailure
        )
        assertTrue(
            lipSyncService.validateLipSyncInputs(
                videoUrl = "https://cdn.example.com/v.mp4",
                audioUrl = "https://cdn.example.com/a.m4a?sig=1",
                durationSeconds = 12,
                audioSizeBytes = 4096L
            ).isSuccess
        )

        // 本地音频文件校验
        val emptyWav = File(tempDir, "empty.wav").apply { createNewFile() }
        val badExt = File(tempDir, "wrong.txt").apply { writeText("hello") }
        val validMp3 = File(tempDir, "ok.mp3").apply { writeBytes(ByteArray(128) { 1 }) }
        assertTrue(lipSyncService.validateAudioFile(emptyWav).isFailure)
        assertTrue(lipSyncService.validateAudioFile(badExt).isFailure)
        assertTrue(lipSyncService.validateAudioFile(validMp3).isSuccess)

        // applyLipSync 传入越界 audioDurationSeconds 时必须在请求前拦截
        val config = LipSyncModelConfig(
            providerType = LipSyncProviderType.MUSETALK_COMPAT,
            baseUrl = server.url("").toString(),
            apiKey = "muse-key"
        )
        try {
            lipSyncService.applyLipSync(
                config = config,
                videoUrl = "https://cdn.example.com/shot.mp4",
                audioUrl = "https://cdn.example.com/voice.mp3",
                shotId = "shot_dur_err",
                audioDurationSeconds = 90
            )
            fail("Expected IllegalArgumentException for audioDurationSeconds=90")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("1..60"))
        }
        assertEquals(0, server.requestCount)

        // 连续两次下载同一 shotId 生成不可变时间戳文件，互不覆盖
        val fakeMp4V1 = "LIPSYNC_V1_DATA".toByteArray()
        val fakeMp4V2 = "LIPSYNC_V2_DATA_LONGER".toByteArray()
        val dlUrl = server.url("/media/synced.mp4").toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"video_url":"$dlUrl"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(fakeMp4V1)))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"video_url":"$dlUrl"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(fakeMp4V2)))

        val file1 = lipSyncService.applyLipSync(
            config = config,
            videoUrl = "https://cdn.example.com/shot.mp4",
            audioUrl = "https://cdn.example.com/voice.wav",
            shotId = "shot_ver",
            pollIntervalMs = 1L,
            maxAttempts = 2,
            audioDurationSeconds = 8
        )
        val file2 = lipSyncService.applyLipSync(
            config = config,
            videoUrl = "https://cdn.example.com/shot.mp4",
            audioUrl = "https://cdn.example.com/voice.wav",
            shotId = "shot_ver",
            pollIntervalMs = 1L,
            maxAttempts = 2,
            audioDurationSeconds = 8
        )

        val pattern = Regex("""^lipsync_shot_ver_\d+\.mp4$""")
        assertTrue("文件名应符合不可变时间戳格式: ${file1.name}", pattern.matches(file1.name))
        assertTrue("文件名应符合不可变时间戳格式: ${file2.name}", pattern.matches(file2.name))
        assertNotEquals("多版本下载不得覆盖同一文件", file1.name, file2.name)
        assertTrue(file1.exists() && file2.exists())
        assertEquals(fakeMp4V1.size.toLong(), file1.length())
        assertEquals(fakeMp4V2.size.toLong(), file2.length())
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun generateSinePcm16(
        sampleRate: Int,
        durationSeconds: Int,
        freqHz: Double,
        amplitude: Double
    ): ShortArray {
        val total = sampleRate * durationSeconds
        return ShortArray(total) { i ->
            val v = sin(2.0 * PI * freqHz * i / sampleRate) * amplitude * 32767.0
            v.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun writePcm16Wav(file: File, sampleRate: Int, channels: Int, samples: ShortArray): File {
        val dataSize = samples.size * 2
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort(blockAlign.toShort())
        buf.putShort(16)
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        for (s in samples) {
            buf.putShort(s)
        }
        file.writeBytes(buf.array())
        return file
    }
}
