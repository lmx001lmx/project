package com.huangguo.drama.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.VideoAspectRatio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(UnstableApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DynamicDuckingAndRenderCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUpMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDownMainDispatcher() {
        Dispatchers.resetMain()
    }

    // region BgmDucking 区间合并与动态包络

    @Test
    fun mergeDuckingIntervalsMergesOverlappingAdjacentAndFiltersInvalid() {
        assertTrue(BgmDucking.mergeDuckingIntervals(emptyList()).isEmpty())
        assertTrue(
            mergeDuckingIntervals(
                listOf(
                    DuckingInterval(1000L, 1000L),
                    DuckingInterval(2000L, 1500L),
                    DuckingInterval(-500L, -100L)
                )
            ).isEmpty()
        )

        val merged = BgmDucking.mergeDuckingIntervals(
            listOf(
                DuckingInterval(5_000L, 6_000L),
                DuckingInterval(1_000L, 2_000L),
                DuckingInterval(2_000L, 3_200L), // 相邻
                DuckingInterval(2_800L, 4_000L), // 重叠
                DuckingInterval(-200L, 400L) // 负起点裁剪到 0
            )
        )
        assertEquals(
            listOf(
                DuckingInterval(0L, 400L),
                DuckingInterval(1_000L, 4_000L),
                DuckingInterval(5_000L, 6_000L)
            ),
            merged
        )
    }

    @Test
    fun computeEnvelopeGainCalculatesExactAttackSustainReleaseValues() {
        val intervals = listOf(DuckingInterval(startMs = 2_000L, endMs = 5_000L))
        val ratio = 0.40f
        val attackMs = 250L
        val releaseMs = 350L

        // 区间外（Attack 之前）
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(0L, intervals, ratio, attackMs, releaseMs), 1e-5f)
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(1_750L, intervals, ratio, attackMs, releaseMs), 1e-5f)

        // Attack 感知平滑下压（1750..2000ms，等功率/对数曲线）
        val gQuarter = BgmDucking.computeEnvelopeGain(1_812L, intervals, ratio, attackMs, releaseMs)
        val gHalf = BgmDucking.computeEnvelopeGain(1_875L, intervals, ratio, attackMs, releaseMs)
        assertTrue("Expected smooth attack descent: 1.0 > $gQuarter > $gHalf > $ratio", gQuarter < 1.0f && gQuarter > gHalf && gHalf > ratio)

        // Sustain 区间内维持 duckedGainRatio
        assertEquals(0.40f, BgmDucking.computeEnvelopeGain(2_000L, intervals, ratio, attackMs, releaseMs), 1e-5f)
        assertEquals(0.40f, BgmDucking.computeEnvelopeGain(3_500L, intervals, ratio, attackMs, releaseMs), 1e-5f)
        assertEquals(0.40f, BgmDucking.computeEnvelopeGain(5_000L, intervals, ratio, attackMs, releaseMs), 1e-5f)

        // Release 线性回升（5000..5350ms）
        val gRelHalf = BgmDucking.computeEnvelopeGain(5_175L, intervals, ratio, attackMs, releaseMs)
        assertTrue("Expected smooth release ascent: $ratio < $gRelHalf < 1.0", gRelHalf > ratio && gRelHalf < 1.0f)
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(5_350L, intervals, ratio, attackMs, releaseMs), 1e-5f)
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(8_000L, intervals, ratio, attackMs, releaseMs), 1e-5f)
    }

    @Test
    fun computeEnvelopeGainHandlesMultipleIntervalsEmptyAndZeroRampEdges() {
        // 空区间与负时间戳
        assertEquals(1.0f, computeEnvelopeGain(1_000L, emptyList()), 1e-5f)
        assertEquals(1.0f, computeEnvelopeGain(-50L, listOf(DuckingInterval(0L, 1_000L))), 1e-5f)

        // attackMs <= 0 / releaseMs <= 0 边界
        val single = listOf(DuckingInterval(1_000L, 2_000L))
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(999L, single, 0.45f, attackMs = 0L, releaseMs = 0L), 1e-5f)
        assertEquals(0.45f, BgmDucking.computeEnvelopeGain(1_000L, single, 0.45f, attackMs = 0L, releaseMs = 0L), 1e-5f)
        assertEquals(0.45f, BgmDucking.computeEnvelopeGain(2_000L, single, 0.45f, attackMs = 0L, releaseMs = 0L), 1e-5f)
        assertEquals(1.0f, BgmDucking.computeEnvelopeGain(2_001L, single, 0.45f, attackMs = 0L, releaseMs = 0L), 1e-5f)

        // 多区间且前一段 Release 与后一段 Attack 重叠时取较低增益保持平滑
        val closeIntervals = listOf(
            DuckingInterval(1_000L, 2_000L),
            DuckingInterval(2_300L, 3_000L)
        )
        // 2150ms：段1 release progress = 150/300 = 0.5 -> 0.70；段2 attack progress = (2150-2100)/200 = 0.25 -> 0.85 => min = 0.70
        val overlapEarly = BgmDucking.computeEnvelopeGain(2_150L, closeIntervals, duckedGainRatio = 0.40f, attackMs = 200L, releaseMs = 300L)
        val overlapLate = BgmDucking.computeEnvelopeGain(2_250L, closeIntervals, duckedGainRatio = 0.40f, attackMs = 200L, releaseMs = 300L)
        assertTrue("Expected overlap gain in (0.40, 1.0) and descending: early=$overlapEarly late=$overlapLate",
            overlapEarly in 0.41f..0.99f && overlapLate in 0.40f..overlapEarly)
    }

    // endregion

    // region GainAndFadeAudioProcessor 动态包络 PCM 振幅校验

    @Test
    fun gainProcessorDynamicallyDucksVoiceIntervalAndRecoversOnSilentShot() {
        // 1000 Hz 单声道 => 每帧恰好 1ms
        val sampleRate = 1_000
        val totalFrames = 1_200
        val processor = GainAndFadeAudioProcessor(
            baseGain = 1.0f,
            fadeInMs = 0L,
            fadeOutMs = 0L,
            totalDurationMs = totalFrames.toLong(),
            duckReleaseMs = 100L,
            duckIntervalsMs = listOf(DuckingInterval(startMs = 400L, endMs = 700L)),
            duckedGainRatio = 0.40f,
            duckAttackMs = 100L
        )
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
        processor.flush()

        val input = ByteBuffer.allocate(totalFrames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalFrames) {
            input.putShort(10_000.toShort())
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        val samples = ShortArray(totalFrames) { output.short }

        // 空镜区间（0..300ms）：保持满幅 10000
        assertEquals(10_000.toShort(), samples[100])
        assertEquals(10_000.toShort(), samples[300])

        // Attack 中点（350ms）：感知平滑曲线位于 (4000, 10000) 之间
        assertTrue("Expected attack midpoint sample in 5000..8500, got ${samples[350]}", samples[350] in 5_000..8_500)

        // 人声 Sustain 区间（400..700ms）：压低到 4000
        assertEquals(4_000.toShort(), samples[400])
        assertEquals(4_000.toShort(), samples[550])
        assertEquals(4_000.toShort(), samples[700])

        // Release 中点（750ms）：感知平滑曲线位于 (4000, 10000) 之间
        assertTrue("Expected release midpoint sample in 5000..8500, got ${samples[750]}", samples[750] in 5_000..8_500)

        // 回升后空镜区间（800..1199ms）：恢复 10000
        assertEquals(10_000.toShort(), samples[800])
        assertEquals(10_000.toShort(), samples[1_000])

        // 验证有人声区间振幅显著低于空镜区间
        assertTrue(samples[550] < samples[100])
        assertTrue(samples[550] < samples[1_000])
    }

    @Test
    fun composerBuildVoiceDuckingIntervalsRespectsIntroAudioDurationAndOffsets() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val video1 = tempFolder.newFile("shot1.mp4").apply { writeBytes(ByteArray(32) { 1 }) }
        val video2 = tempFolder.newFile("shot2.mp4").apply { writeBytes(ByteArray(32) { 2 }) }
        val video3 = tempFolder.newFile("shot3.mp4").apply { writeBytes(ByteArray(32) { 3 }) }
        val audio1 = tempFolder.newFile("voice1.wav").apply { writeBytes(ByteArray(64) { 3 }) }
        val audio3 = tempFolder.newFile("voice3.wav").apply { writeBytes(ByteArray(64) { 4 }) }

        val segments = listOf(
            // 段 0: 片头 1000ms 后 1000..5000ms，音频正向偏移 +300ms，人声长 2000ms => [1300, 3300]
            ShotRenderSegment(
                videoFile = video1,
                audioFile = audio1,
                durationMs = 4_000L,
                audioOffsetMs = 300L,
                audioDurationMs = 2_000L
            ),
            // 段 1: 空镜 5000..8000ms => 无闪避
            ShotRenderSegment(
                videoFile = video2,
                audioFile = null,
                durationMs = 3_000L
            ),
            // 段 2: 8000..12000ms，音频负偏移 -500ms，人声原长 3000ms => 剩余 2500ms => [8000, 10500]
            ShotRenderSegment(
                videoFile = video3,
                audioFile = audio3,
                durationMs = 4_000L,
                audioOffsetMs = -500L,
                audioDurationMs = 3_000L
            )
        )

        val intervals = composer.buildVoiceDuckingIntervalsMs(
            segments = segments,
            effectiveDurationsMs = listOf(4_000L, 3_000L, 4_000L),
            introDurationMs = 1_000L
        )
        assertEquals(
            listOf(
                DuckingInterval(1_300L, 3_300L),
                DuckingInterval(8_000L, 10_500L)
            ),
            intervals
        )
    }

    // endregion

    // region RenderFingerprintCache 指纹缓存与失效校验

    @Test
    fun renderFingerprintCacheReusesUnchangedAndInvalidatesOnAnyInputChange() {
        val workDir = tempFolder.newFolder("render_cache")
        val shot1 = File(workDir, "shot_01.mp4").apply { writeBytes(ByteArray(128) { 7 }) }
        val voice1 = File(workDir, "voice_01.wav").apply { writeBytes(ByteArray(64) { 5 }) }
        val bgm = File(workDir, "bgm.mp3").apply { writeBytes(ByteArray(96) { 9 }) }
        val intro = File(workDir, "intro.mp4").apply { writeBytes(ByteArray(80) { 2 }) }
        val outro = File(workDir, "outro.mp4").apply { writeBytes(ByteArray(80) { 4 }) }
        val outputFile = File(workDir, "episode_01.mp4").apply { writeBytes(ByteArray(512) { 11 }) }

        val baseSegment = ShotRenderSegment(
            videoFile = shot1,
            audioFile = voice1,
            dialogue = "第一句台词",
            narration = "旁白开场",
            durationMs = 4_000L,
            sfxCue = "whoosh",
            transitionType = "flash_white",
            trimStartMs = 100L,
            trimEndMs = 3_900L,
            audioOffsetMs = 50L
        )

        fun compute(
            seg: ShotRenderSegment = baseSegment,
            bgmFileArg: File? = bgm,
            aspectRatio: String = VideoAspectRatio.PORTRAIT_9_16.ratio,
            qualityPreset: ExportQualityPreset = ExportQualityPreset.CINEMA_1080P,
            filmColorGrade: FilmColorGrade = FilmColorGrade.WARM_GOLD,
            subtitleStyle: SubtitleStylePreset = SubtitleStylePreset.HONGGUO_GOLD,
            watermarkText: String = "短剧工坊",
            introFile: File? = intro,
            outroFile: File? = outro
        ): String = RenderFingerprintCache.computeFingerprint(
            segments = listOf(seg),
            burnSubtitles = true,
            bgmFile = bgmFileArg,
            bgmVolume = 0.30f,
            subtitleStyle = subtitleStyle,
            filmColorGrade = filmColorGrade,
            aspectRatio = aspectRatio,
            watermarkText = watermarkText,
            qualityPreset = qualityPreset,
            introVideoFile = introFile,
            outroVideoFile = outroFile
        )

        val fp1 = compute()
        assertEquals(64, fp1.length)
        assertEquals(fp1, compute()) // 确定性

        // 未落盘前不命中
        assertFalse(RenderFingerprintCache.tryReuseCachedOutput(fp1, outputFile))

        // 原子记录后命中复用，且无残留 .tmp 文件
        assertTrue(RenderFingerprintCache.recordRenderedOutput(fp1, outputFile))
        assertTrue(RenderFingerprintCache.tryReuseCachedOutput(fp1, outputFile))
        assertTrue(RenderFingerprintCache.fingerprintFileFor(outputFile).exists())
        val leftoverTmp = workDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue(leftoverTmp.isEmpty())

        // 任一输入变更即生成不同指纹且缓存失效
        val mutatedFingerprints = listOf(
            compute(seg = baseSegment.copy(dialogue = "改了台词")),
            compute(seg = baseSegment.copy(narration = "改了旁白")),
            compute(seg = baseSegment.copy(trimStartMs = 200L)),
            compute(seg = baseSegment.copy(sfxCue = "slap")),
            compute(seg = baseSegment.copy(transitionType = "fade_black")),
            compute(bgmFileArg = null),
            compute(aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio),
            compute(qualityPreset = ExportQualityPreset.DRAFT_720P),
            compute(filmColorGrade = FilmColorGrade.COLD_NOIR),
            compute(subtitleStyle = SubtitleStylePreset.CLEAN_WHITE),
            compute(watermarkText = "另一个水印"),
            compute(introFile = null),
            compute(outroFile = null)
        )
        mutatedFingerprints.forEach { mutatedFp ->
            assertNotEquals(fp1, mutatedFp)
            assertFalse(RenderFingerprintCache.tryReuseCachedOutput(mutatedFp, outputFile))
        }

        // 输入文件内容长度或 mtime 变更即失效
        shot1.writeBytes(ByteArray(256) { 13 })
        val fpAfterFileGrow = compute()
        assertNotEquals(fp1, fpAfterFileGrow)
        assertFalse(RenderFingerprintCache.tryReuseCachedOutput(fpAfterFileGrow, outputFile))
    }

    @Test
    fun renderFingerprintCacheMissesWhenTargetMissingOrZeroBytes() {
        val workDir = tempFolder.newFolder("render_cache_missing")
        val outputFile = File(workDir, "episode_02.mp4").apply { writeBytes(ByteArray(256) { 1 }) }
        val fp = "a".repeat(64)

        assertTrue(RenderFingerprintCache.recordRenderedOutput(fp, outputFile))
        assertTrue(RenderFingerprintCache.tryReuseCachedOutput(fp, outputFile))

        // 目标文件被清空为 0 字节时不命中
        outputFile.writeBytes(ByteArray(0))
        assertFalse(RenderFingerprintCache.tryReuseCachedOutput(fp, outputFile))

        // 目标文件被删除时不命中
        assertTrue(outputFile.delete())
        assertFalse(RenderFingerprintCache.tryReuseCachedOutput(fp, outputFile))
    }

    @Test
    fun composeEpisodeReusesCachedOutputWhenEnabledAndSkipsOverwrite() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val workDir = tempFolder.newFolder("composer_cache_reuse")
        val source = File(workDir, "single_shot.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6)) }
        val output = File(workDir, "composed_ep.mp4")

        val progressFirst = mutableListOf<Int>()
        val firstResult = composer.composeEpisode(
            segments = listOf(ShotRenderSegment(videoFile = source)),
            outputFile = output,
            reuseCachedIfUnchanged = true,
            onProgress = { progressFirst += it }
        )
        assertEquals(output.absolutePath, firstResult.absolutePath)
        assertEquals(listOf(100), progressFirst)
        assertTrue(RenderFingerprintCache.fingerprintFileFor(output).exists())

        // 未篡改缓存输出时，二次调用直接命中缓存（不重写文件，lastModified 保持不变）
        val fixedMtime = 1_700_000_000_000L
        output.setLastModified(fixedMtime)
        val progressSecond = mutableListOf<Int>()
        val secondResult = composer.composeEpisode(
            segments = listOf(ShotRenderSegment(videoFile = source)),
            outputFile = output,
            reuseCachedIfUnchanged = true,
            onProgress = { progressSecond += it }
        )
        assertEquals(output.absolutePath, secondResult.absolutePath)
        assertEquals(listOf(100), progressSecond)
        assertEquals(fixedMtime, output.lastModified())

        // 若输出文件字节被篡改（即使长度相同），SHA-256 校验自动失效并重新产出正确成片
        val sentinelBytes = byteArrayOf(9, 8, 7, 6, 5, 4)
        output.writeBytes(sentinelBytes)
        composer.composeEpisode(
            segments = listOf(ShotRenderSegment(videoFile = source)),
            outputFile = output,
            reuseCachedIfUnchanged = true
        )
        assertTrue(output.readBytes().contentEquals(source.readBytes()))

        // 关闭 reuseCachedIfUnchanged（默认 false）时会重新覆盖输出
        composer.composeEpisode(
            segments = listOf(ShotRenderSegment(videoFile = source)),
            outputFile = output,
            reuseCachedIfUnchanged = false
        )
        assertTrue(output.readBytes().contentEquals(source.readBytes()))
    }

    // endregion
}
