package com.huangguo.drama.media

import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.workbench.buildTimelineDuckingIntervals
import com.huangguo.drama.ui.workbench.resolveSnappedTrimMs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class Wave10WaveformAndTimelineSnapTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        AudioWaveformExtractor.clearCache()
    }

    // region AudioWaveformExtractor

    @Test
    fun extractWavAmplitudes_distinguishesSilenceAndFullScaleSineWave() {
        val silenceWav = File(tempFolder.root, "silence.wav")
        val sineWav = File(tempFolder.root, "sine_full.wav")
        writePcm16Wav(
            file = silenceWav,
            sampleRate = 16_000,
            channels = 1,
            sampleCount = 16_000,
            generator = { _, _ -> 0 }
        )
        writePcm16Wav(
            file = sineWav,
            sampleRate = 16_000,
            channels = 1,
            sampleCount = 16_000,
            generator = { frameIdx, _ ->
                (sin(2.0 * PI * 440.0 * frameIdx / 16_000.0) * 32_767.0).roundToInt().toShort()
            }
        )

        val silenceAmps = AudioWaveformExtractor.extractWavAmplitudes(silenceWav, bucketCount = 32)
        val sineAmps = AudioWaveformExtractor.extractWavAmplitudes(sineWav, bucketCount = 32)

        assertNotNull(silenceAmps)
        assertNotNull(sineAmps)
        assertEquals(32, silenceAmps!!.size)
        assertEquals(32, sineAmps!!.size)

        for (v in silenceAmps) {
            assertEquals("静音分桶应为 0f", 0f, v, 1e-5f)
        }
        for (v in sineAmps) {
            assertTrue("满幅正弦波振幅应在 (0.6, 1.0] 范围内，实际=$v", v > 0.6f && v <= 1.0f)
        }
    }

    @Test
    fun extractWavAmplitudes_supportsStereoAndSkipsExtraJunkChunk() {
        val wavFile = File(tempFolder.root, "stereo_with_junk.wav")
        // 前半段静音、后半段满幅方波，验证流式分桶位置准确且跳过额外 JUNK chunk
        val sampleCount = 8_000
        writePcm16Wav(
            file = wavFile,
            sampleRate = 16_000,
            channels = 2,
            sampleCount = sampleCount,
            includeJunkChunk = true,
            generator = { frameIdx, _ ->
                if (frameIdx < sampleCount / 2) 0 else 28_000
            }
        )

        val amps = AudioWaveformExtractor.extractWavAmplitudes(wavFile, bucketCount = 16)
        assertNotNull(amps)
        assertEquals(16, amps!!.size)
        for (i in 0 until 8) {
            assertEquals("前半段静音桶 $i 应为 0f", 0f, amps[i], 1e-4f)
        }
        for (i in 8 until 16) {
            assertTrue("后半段高幅桶 $i 应大于 0.7f，实际=${amps[i]}", amps[i] > 0.7f && amps[i] <= 1.0f)
        }
    }

    @Test
    fun extractAmplitudesCached_hitsCacheAndInvalidatesOnMtimeChange() {
        val wavFile = File(tempFolder.root, "cached_voice.wav")
        writePcm16Wav(
            file = wavFile,
            sampleRate = 8_000,
            channels = 1,
            sampleCount = 4_000,
            generator = { _, _ -> 0 }
        )
        assertTrue(wavFile.setLastModified(1_700_000_000_000L))

        val first = AudioWaveformExtractor.extractAmplitudesCached(wavFile, bucketCount = 16)
        assertNotNull(first)
        assertEquals(1, AudioWaveformExtractor.cacheSize())
        assertTrue(first!!.all { it == 0f })

        // 写入相同字节长度但不同采样内容，且刻意保持相同 lastModified -> 应命中缓存返回旧值
        writePcm16Wav(
            file = wavFile,
            sampleRate = 8_000,
            channels = 1,
            sampleCount = 4_000,
            generator = { _, _ -> 30_000 }
        )
        assertTrue(wavFile.setLastModified(1_700_000_000_000L))
        val cacheHit = AudioWaveformExtractor.extractAmplitudesCached(wavFile, bucketCount = 16)
        assertNotNull(cacheHit)
        assertArrayEquals("相同 path/length/lastModified 应命中 LRU 缓存", first, cacheHit!!, 1e-6f)

        // 更新 lastModified -> 缓存失效并读取新波形
        assertTrue(wavFile.setLastModified(1_700_000_005_000L))
        val refreshed = AudioWaveformExtractor.extractAmplitudesCached(wavFile, bucketCount = 16)
        assertNotNull(refreshed)
        assertTrue("修改 mtime 后应重新提取高幅波形", refreshed!!.all { it > 0.7f })
        assertEquals(2, AudioWaveformExtractor.cacheSize())
    }

    @Test
    fun extractAmplitudes_invalidOrMissingFilesReturnNullSafely() {
        val missing = File(tempFolder.root, "does_not_exist.wav")
        assertNull(AudioWaveformExtractor.extractWavAmplitudes(missing))
        assertNull(AudioWaveformExtractor.extractAmplitudesCached(missing))

        val emptyFile = File(tempFolder.root, "empty.wav").apply { writeBytes(ByteArray(0)) }
        assertNull(AudioWaveformExtractor.extractWavAmplitudes(emptyFile))
        assertNull(AudioWaveformExtractor.extractAmplitudesCached(emptyFile))

        val garbage = File(tempFolder.root, "broken.mp3").apply {
            writeBytes("not a valid audio file header at all".toByteArray())
        }
        assertNull(AudioWaveformExtractor.extractWavAmplitudes(garbage))
        assertNull(AudioWaveformExtractor.extractAmplitudesCached(garbage))

        val invalidBucketsWav = File(tempFolder.root, "valid_for_bucket_check.wav")
        writePcm16Wav(invalidBucketsWav, 8_000, 1, 800) { _, _ -> 10_000 }
        assertNull(AudioWaveformExtractor.extractWavAmplitudes(invalidBucketsWav, bucketCount = 0))
        assertNull(AudioWaveformExtractor.extractAmplitudesCached(invalidBucketsWav, bucketCount = -4))
    }

    @Test
    fun sliceAmplitudesForRange_extractsExpectedSubRegionWithinBounds() {
        val source = floatArrayOf(0.1f, 0.1f, 0.1f, 0.1f, 0.9f, 0.9f, 0.9f, 0.9f)
        val firstHalf = AudioWaveformExtractor.sliceAmplitudesForRange(source, 0f, 0.4f, targetBuckets = 4)
        val secondHalf = AudioWaveformExtractor.sliceAmplitudesForRange(source, 0.6f, 1.0f, targetBuckets = 4)

        assertEquals(4, firstHalf.size)
        assertEquals(4, secondHalf.size)
        assertTrue("前半段切片应保持低幅", firstHalf.all { it in 0f..0.2f })
        assertTrue("后半段切片应保持高幅", secondHalf.all { it in 0.8f..1.0f })
    }

    // endregion

    // region resolveSnappedTrimMs

    @Test
    fun resolveSnappedTrimMs_handlesHitBoundaryClosestAndMiss() {
        val targets = listOf(1_000L, 2_000L, 2_150L, 4_000L)

        // 命中阈值内锚点
        assertEquals(2_000L to 2_000L, resolveSnappedTrimMs(2_050L, targets, thresholdMs = 120L))

        // 恰好等于阈值边界也应磁吸命中
        assertEquals(1_000L to 1_000L, resolveSnappedTrimMs(1_120L, targets, thresholdMs = 120L))

        // 多个候选都在阈值内时，选择距离最近的锚点
        assertEquals(2_150L to 2_150L, resolveSnappedTrimMs(2_100L, targets, thresholdMs = 120L))

        // 超出阈值 1ms 不磁吸
        assertEquals(1_121L to null, resolveSnappedTrimMs(1_121L, targets, thresholdMs = 120L))

        // 空目标或非正阈值不磁吸
        assertEquals(1_500L to null, resolveSnappedTrimMs(1_500L, emptyList(), thresholdMs = 120L))
        assertEquals(2_000L to null, resolveSnappedTrimMs(2_000L, targets, thresholdMs = 0L))
        assertEquals(2_000L to null, resolveSnappedTrimMs(2_000L, targets, thresholdMs = -50L))
    }

    // endregion

    // region buildTimelineDuckingIntervals

    @Test
    fun buildTimelineDuckingIntervals_matchesBgmDuckingSemanticsWithOffsetsAndMerging() {
        assertTrue(buildTimelineDuckingIntervals(emptyList()).isEmpty())

        val shots = listOf(
            // Shot 1: 5s，有配音，正偏移 +500ms，音频时长 2000ms -> [500, 2500]
            sampleShot(
                id = "s1",
                index = 1,
                durationSeconds = 5,
                localAudioPath = "/tmp/v1.wav",
                audioDurationMs = 2_000L,
                audioOffsetMs = 500L
            ),
            // Shot 2: 3s，无配音 -> 不闪避，光标推进至 8000ms
            sampleShot(
                id = "s2",
                index = 2,
                durationSeconds = 3,
                localAudioPath = ""
            ),
            // Shot 3: 4s（裁剪 1000..4000 -> 有效 3s，[8000, 11000]），有配音且无偏移 -> [8000, 11000]
            sampleShot(
                id = "s3",
                index = 3,
                durationSeconds = 4,
                trimStartMs = 1_000L,
                trimEndMs = 4_000L,
                localAudioPath = "/tmp/v3.wav",
                audioDurationMs = 0L,
                audioOffsetMs = 0L
            ),
            // Shot 4: 4s（[11000, 15000]），有配音，负偏移 -500ms，音频时长 2000ms -> 剩余 1500ms -> [11000, 12500]
            // 与 Shot 3 的 [8000, 11000] 首尾相接，应自动合并为 [8000, 12500]
            sampleShot(
                id = "s4",
                index = 4,
                durationSeconds = 4,
                localAudioPath = "/tmp/v4.wav",
                audioDurationMs = 2_000L,
                audioOffsetMs = -500L
            )
        )

        val intervals = buildTimelineDuckingIntervals(shots)
        assertEquals(
            listOf(
                DuckingInterval(startMs = 500L, endMs = 2_500L),
                DuckingInterval(startMs = 8_000L, endMs = 12_500L)
            ),
            intervals
        )

        // 验证与 BgmDucking.computeEnvelopeGain 协同工作：闪避区间内增益为 DUCKED_GAIN_RATIO，空档期恢复 1.0f
        assertEquals(BgmDucking.DUCKED_GAIN_RATIO, BgmDucking.computeEnvelopeGain(1_500L, intervals), 1e-4f)
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(5_000L, intervals), 1e-4f)
        assertEquals(BgmDucking.DUCKED_GAIN_RATIO, BgmDucking.computeEnvelopeGain(10_000L, intervals), 1e-4f)
    }

    // endregion

    // region Helpers

    private fun sampleShot(
        id: String,
        index: Int,
        durationSeconds: Int = 5,
        localAudioPath: String = "",
        audioDurationMs: Long = 0L,
        audioOffsetMs: Long = 0L,
        trimStartMs: Long = 0L,
        trimEndMs: Long = 0L
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = index,
        visualPrompt = "test prompt",
        dialogue = "测试台词",
        durationSeconds = durationSeconds,
        localAudioPath = localAudioPath,
        audioDurationMs = audioDurationMs,
        audioOffsetMs = audioOffsetMs,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs
    )

    private fun writePcm16Wav(
        file: File,
        sampleRate: Int,
        channels: Int,
        sampleCount: Int,
        includeJunkChunk: Boolean = false,
        generator: (frameIndex: Int, channelIndex: Int) -> Short
    ) {
        val bytesPerFrame = channels * 2
        val dataSize = sampleCount * bytesPerFrame
        val junkPayload = if (includeJunkChunk) byteArrayOf(1, 2, 3, 4, 5, 6) else ByteArray(0)
        val junkChunkTotalSize = if (includeJunkChunk) 8 + junkPayload.size else 0
        val riffSize = 4 + (8 + 16) + junkChunkTotalSize + (8 + dataSize)

        val out = ByteArrayOutputStream(riffSize + 8)
        val header = ByteBuffer.allocate(36 + junkChunkTotalSize + 8).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(riffSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))

        // fmt chunk
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(sampleRate * bytesPerFrame)
        header.putShort(bytesPerFrame.toShort())
        header.putShort(16) // bits per sample

        if (includeJunkChunk) {
            header.put("JUNK".toByteArray(Charsets.US_ASCII))
            header.putInt(junkPayload.size)
            header.put(junkPayload)
        }

        // data chunk
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)
        out.write(header.array())

        val pcmBuf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until sampleCount) {
            for (ch in 0 until channels) {
                pcmBuf.putShort(generator(f, ch))
            }
        }
        out.write(pcmBuf.array())
        file.writeBytes(out.toByteArray())
    }

    // endregion
}
