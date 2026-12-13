package com.huangguo.drama.media

import androidx.media3.common.util.UnstableApi
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LipSyncService
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory
import kotlin.math.abs

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class Wave6AudioCompatAndLipSyncTest {

    private lateinit var tempDir: File
    private lateinit var server: MockWebServer
    private lateinit var lipSyncService: LipSyncService

    @Before
    fun setUp() {
        tempDir = createTempDirectory("wave6_audio_lipsync_test").toFile()
        server = MockWebServer()
        server.start()
        lipSyncService = LipSyncService(
            support = HttpAdapterSupport(OkHttpClient()),
            outputDir = File(tempDir, "lipsync_out")
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    // -------------------------------------------------------------------------
    // 1. GainAndFadeAudioProcessor.ensurePcm16MonoWav — 合法 WAV 直通
    // -------------------------------------------------------------------------

    @Test
    fun ensurePcm16MonoWav_validMonoWav_returnsInputDirectlyWithoutOverhead() {
        val inputWav = createPcm16WavFile(
            file = File(tempDir, "valid_mono.wav"),
            sampleRate = 16_000,
            channels = 1,
            durationMs = 200
        )
        val outputWav = File(tempDir, "should_not_be_created.wav")

        val result = GainAndFadeAudioProcessor.ensurePcm16MonoWav(inputWav, outputWav)

        assertSame(inputWav, result)
        assertFalse("合法单声道 WAV 应零拷贝直通，不应生成额外输出文件", outputWav.exists())
        assertNoLeftoverTempFiles(tempDir)
    }

    @Test
    fun ensurePcm16MonoWav_validStereoWav_returnsInputDirectly() {
        val inputWav = createPcm16WavFile(
            file = File(tempDir, "valid_stereo.wav"),
            sampleRate = 44_100,
            channels = 2,
            durationMs = 150
        )
        val outputWav = File(tempDir, "stereo_out.wav")

        val result = GainAndFadeAudioProcessor.ensurePcm16MonoWav(inputWav, outputWav)

        assertSame(inputWav, result)
        assertFalse("合法双声道 16-bit PCM WAV 应直接返回原文件", outputWav.exists())
    }

    // -------------------------------------------------------------------------
    // 2. GainAndFadeAudioProcessor.ensurePcm16MonoWav — 损坏/非法文件边界处理
    // -------------------------------------------------------------------------

    @Test
    fun ensurePcm16MonoWav_missingEmptyOrDirectoryInput_throwsIllegalArgumentException() {
        val outputWav = File(tempDir, "out.wav")

        val missing = File(tempDir, "missing.mp3")
        try {
            GainAndFadeAudioProcessor.ensurePcm16MonoWav(missing, outputWav)
            fail("Expected IllegalArgumentException for missing file")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("does not exist"))
        }

        val empty = File(tempDir, "empty.mp3").apply { createNewFile() }
        try {
            GainAndFadeAudioProcessor.ensurePcm16MonoWav(empty, outputWav)
            fail("Expected IllegalArgumentException for empty file")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("empty"))
        }

        val dirInput = File(tempDir, "sub_dir").apply { mkdirs() }
        try {
            GainAndFadeAudioProcessor.ensurePcm16MonoWav(dirInput, outputWav)
            fail("Expected IllegalArgumentException for directory input")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertFalse(outputWav.exists())
    }

    @Test
    fun ensurePcm16MonoWav_corruptMp3InRobolectric_throwsIOExceptionAndCleansTempFiles() {
        val fakeMp3 = File(tempDir, "cloud_tts.mp3").apply {
            writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10) + ByteArray(64) { 0x5A })
        }
        val outputWav = File(tempDir, "decoded.wav")

        try {
            GainAndFadeAudioProcessor.ensurePcm16MonoWav(fakeMp3, outputWav)
            fail("Expected IOException when decoding corrupt/unavailable MP3 in Robolectric")
        } catch (e: IOException) {
            assertTrue("异常信息应清晰可读", e.message.orEmpty().isNotBlank())
        }

        assertFalse("解码失败不应留下目标输出文件", outputWav.exists())
        assertNoLeftoverTempFiles(tempDir)
    }

    @Test
    fun ensurePcm16MonoWav_truncatedWavHeader_doesNotPassThroughAndCleansTempFiles() {
        val truncatedWav = File(tempDir, "truncated.wav").apply {
            writeBytes("RIFF\u0024\u0000\u0000\u0000WAVEfmt ".toByteArray(Charsets.US_ASCII))
        }
        val outputWav = File(tempDir, "truncated_out.wav")

        try {
            GainAndFadeAudioProcessor.ensurePcm16MonoWav(truncatedWav, outputWav)
            fail("Expected IOException for truncated WAV header")
        } catch (_: IOException) {
            // expected
        }

        assertFalse(outputWav.exists())
        assertNoLeftoverTempFiles(tempDir)
    }

    // -------------------------------------------------------------------------
    // 3. concatenateWavFilesWithSilence — 混合兼容与临时文件清理
    // -------------------------------------------------------------------------

    @Test
    fun concatenateWavFilesWithSilence_skipsUndecodableMp3AndConcatenatesValidWavsCleanly() {
        val wav1 = createPcm16WavFile(File(tempDir, "seg1.wav"), sampleRate = 16_000, channels = 1, durationMs = 200)
        val fakeMp3 = File(tempDir, "corrupt_tts.mp3").apply {
            writeBytes("ID3_CORRUPT_MP3_PAYLOAD".toByteArray(Charsets.US_ASCII))
        }
        val wav2 = createPcm16WavFile(File(tempDir, "seg2.wav"), sampleRate = 16_000, channels = 1, durationMs = 300)
        val mergedOut = File(tempDir, "merged.wav")

        val result = GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
            wavFiles = listOf(wav1, fakeMp3, wav2),
            silenceGapMs = 100,
            outputFile = mergedOut
        )

        assertEquals(mergedOut.absolutePath, result.absolutePath)
        assertTrue(mergedOut.exists())
        val durationMs = GainAndFadeAudioProcessor.readWavDurationMs(mergedOut)
        assertTrue("拼接后时长应约为 600ms，实际为 ${durationMs}ms", abs(durationMs - 600L) <= 10L)
        assertNoLeftoverTempFiles(tempDir)
    }

    @Test
    fun requiredDialogueDoesNotReplaceAnExistingTrackWhenOneTurnCannotDecode() {
        val first = createPcm16WavFile(File(tempDir, "first.wav"), sampleRate = 16_000, channels = 1, durationMs = 200)
        val broken = File(tempDir, "lost.mp3").apply { writeText("ID3_CORRUPT_MP3_PAYLOAD") }
        val previous = File(tempDir, "selected.wav").apply { writeText("previous take") }
        val failure = runCatching {
            GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
                wavFiles = listOf(first, broken), outputFile = previous, requireAllSegments = true
            )
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("previous take", previous.readText())
        assertNoLeftoverTempFiles(tempDir)
    }

    @Test
    fun concatenateWavFilesWithSilence_mixedStereoAndSampleRates_producesUnifiedWav() {
        val stereoWav = createPcm16WavFile(File(tempDir, "stereo_44k.wav"), sampleRate = 44_100, channels = 2, durationMs = 100)
        val monoWav = createPcm16WavFile(File(tempDir, "mono_16k.wav"), sampleRate = 16_000, channels = 1, durationMs = 200)
        val mergedOut = File(tempDir, "unified.wav")

        val result = GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
            wavFiles = listOf(stereoWav, monoWav),
            silenceGapMs = 50,
            outputFile = mergedOut
        )

        assertTrue(result.exists())
        val durationMs = GainAndFadeAudioProcessor.readWavDurationMs(result)
        assertTrue("重采样混音拼接后时长应约为 350ms，实际为 ${durationMs}ms", abs(durationMs - 350L) <= 15L)
        assertNoLeftoverTempFiles(tempDir)
    }

    @Test
    fun concatenateWavFilesWithSilence_onlyUndecodableFiles_throwsIllegalArgumentExceptionAndCleansTemp() {
        val fakeMp3 = File(tempDir, "only_corrupt.mp3").apply {
            writeBytes("NOT_A_VALID_AUDIO_STREAM".toByteArray(Charsets.US_ASCII))
        }
        val mergedOut = File(tempDir, "should_fail.wav")

        try {
            GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
                wavFiles = listOf(fakeMp3),
                silenceGapMs = 100,
                outputFile = mergedOut
            )
            fail("Expected IllegalArgumentException when no valid audio inputs can be decoded")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("No valid 16-bit PCM WAV"))
        }

        assertFalse(mergedOut.exists())
        assertNoLeftoverTempFiles(tempDir)
    }

    // -------------------------------------------------------------------------
    // 4. LipSyncService — 各供应商分支统一入口校验
    // -------------------------------------------------------------------------

    @Test
    fun applyLipSync_disabledProvider_throwsIllegalStateExceptionBeforeValidation() = runTest {
        val config = LipSyncModelConfig(
            providerType = LipSyncProviderType.DISABLED,
            baseUrl = server.url("").toString()
        )
        try {
            lipSyncService.applyLipSync(
                config = config,
                videoUrl = "invalid",
                audioUrl = "invalid",
                shotId = "shot_disabled"
            )
            fail("Expected IllegalStateException for DISABLED provider")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("未启用"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun applyLipSync_klingAndMuseTalkAndFal_rejectBlankAndNonHttpUrlsBeforeNetworkCall() = runTest {
        val providers = listOf(
            LipSyncProviderType.KLING_LIPSYNC,
            LipSyncProviderType.MUSETALK_COMPAT,
            LipSyncProviderType.FAL_LATENTSYNC
        )
        val invalidPairs = listOf(
            "" to "https://cdn.example.com/audio.mp3",
            "   " to "https://cdn.example.com/audio.mp3",
            "file:///sdcard/shot.mp4" to "https://cdn.example.com/audio.mp3",
            "/data/user/0/app/shot.mp4" to "https://cdn.example.com/audio.mp3",
            "ftp://cdn.example.com/shot.mp4" to "https://cdn.example.com/audio.mp3",
            "https://cdn.example.com/shot.mp4" to "",
            "https://cdn.example.com/shot.mp4" to "   ",
            "https://cdn.example.com/shot.mp4" to "file:///sdcard/dialogue.wav",
            "https://cdn.example.com/shot.mp4" to "content://media/external/audio/1",
            "https://cdn.example.com/shot.mp4" to "not-a-valid-url"
        )

        for (provider in providers) {
            val config = LipSyncModelConfig(
                providerType = provider,
                baseUrl = server.url("").toString(),
                apiKey = "test-api-key",
                secondaryKey = "test-secret-key"
            )
            for ((videoUrl, audioUrl) in invalidPairs) {
                try {
                    lipSyncService.applyLipSync(
                        config = config,
                        videoUrl = videoUrl,
                        audioUrl = audioUrl,
                        shotId = "shot_${provider.name}",
                        pollIntervalMs = 1L,
                        maxAttempts = 1
                    )
                    fail("Expected IllegalArgumentException for $provider with video='$videoUrl', audio='$audioUrl'")
                } catch (e: IllegalArgumentException) {
                    assertTrue(
                        "错误信息应提示 URL 校验失败: ${e.message}",
                        e.message.orEmpty().contains("URL")
                    )
                }
            }
        }
        assertEquals("非法输入必须在网络请求前被拦截", 0, server.requestCount)
    }

    @Test
    fun applyLipSync_museTalkCompat_trimsValidUrlsAndSucceeds() = runTest {
        val fakeMp4 = "FAKE_LIPSYNC_MP4_BYTES".toByteArray()
        val downloadUrl = server.url("/media/musetalk_synced.mp4").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"video_url":"$downloadUrl"}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(okio.Buffer().write(fakeMp4))
        )

        val config = LipSyncModelConfig(
            providerType = LipSyncProviderType.MUSETALK_COMPAT,
            baseUrl = server.url("").toString(),
            apiKey = "muse-key"
        )

        val outFile = lipSyncService.applyLipSync(
            config = config,
            videoUrl = "  https://cdn.example.com/raw_shot.mp4  ",
            audioUrl = "  http://cdn.example.com/tts_line.mp3  ",
            shotId = "shot_muse_ok",
            pollIntervalMs = 1L,
            maxAttempts = 2
        )

        assertTrue(outFile.exists())
        assertEquals(fakeMp4.size.toLong(), outFile.length())
        val submitReq = server.takeRequest()
        val submitBody = submitReq.body.readUtf8()
        assertTrue(submitBody.contains("\"video_url\":\"https://cdn.example.com/raw_shot.mp4\""))
        assertTrue(submitBody.contains("\"audio_url\":\"http://cdn.example.com/tts_line.mp3\""))
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun createPcm16WavFile(
        file: File,
        sampleRate: Int,
        channels: Int,
        durationMs: Int
    ): File {
        val frameCount = (sampleRate.toLong() * durationMs.toLong() / 1000L).toInt().coerceAtLeast(1)
        val dataSize = frameCount * channels * 2
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2

        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(channels.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(byteRate)
        buffer.putShort(blockAlign.toShort())
        buffer.putShort(16)
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        for (i in 0 until frameCount * channels) {
            buffer.putShort(((i % 100) * 100).toShort())
        }
        file.writeBytes(buffer.array())
        return file
    }

    private fun assertNoLeftoverTempFiles(dir: File) {
        val leftovers = dir.listFiles().orEmpty().filter {
            it.name.endsWith(".tmp") || it.name.startsWith(".concat_decoded_")
        }
        assertTrue("不应残留临时文件: ${leftovers.map { it.name }}", leftovers.isEmpty())
    }
}
