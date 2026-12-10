package com.huangguo.drama.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class AudioProcessorAndSrtTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // region GainAndFadeAudioProcessor

    @Test
    fun processorAcceptsPcm16BitAndRejectsOtherEncodings() {
        val processor = GainAndFadeAudioProcessor()

        val pcm16 = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)
        assertEquals(pcm16, processor.configure(pcm16))
        processor.flush()
        assertTrue(processor.isActive)

        val pcmFloat = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, processor.configure(pcmFloat))
        processor.flush()
        assertFalse(processor.isActive)

        val pcm8 = AudioProcessor.AudioFormat(44_100, 1, C.ENCODING_PCM_8BIT)
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, processor.configure(pcm8))
        processor.flush()
        assertFalse(processor.isActive)

        processor.reset()
        assertFalse(processor.isActive)
    }

    @Test
    fun computeGainAtMsCoversFadeInDuckingSteadyAndFadeOut() {
        val processor = GainAndFadeAudioProcessor(
            baseGain = 0.40f,
            duckedGain = 0.16f,
            fadeInMs = 800L,
            fadeOutMs = 1000L,
            totalDurationMs = 10_000L,
            duckingIntervalsMs = listOf(2_000L..5_000L)
        )

        // 淡入阶段（0..800ms）
        assertEquals(0.0f, processor.computeGainAtMs(0L), 0.0001f)
        assertEquals(0.20f, processor.computeGainAtMs(400L), 0.0001f)
        assertEquals(0.40f, processor.computeGainAtMs(800L), 0.0001f)

        // 稳态（无配音）
        assertEquals(0.40f, processor.computeGainAtMs(1_500L), 0.0001f)

        // 人声闪避区间（2000..5000ms）
        assertEquals(0.16f, processor.computeGainAtMs(2_000L), 0.0001f)
        assertEquals(0.16f, processor.computeGainAtMs(3_500L), 0.0001f)
        assertEquals(0.16f, processor.computeGainAtMs(5_000L), 0.0001f)

        // 人声结束后按 duckReleaseMs 平滑回升到基础增益
        val releaseMs = GainAndFadeAudioProcessor.DEFAULT_DUCK_RELEASE_MS
        assertEquals(0.16f + 0.24f * (1f / releaseMs), processor.computeGainAtMs(5_001L), 0.0001f)
        assertEquals(0.16f + 0.24f * (releaseMs / 2f) / releaseMs, processor.computeGainAtMs(5_000L + releaseMs / 2L), 0.0001f)
        assertEquals(0.40f, processor.computeGainAtMs(5_000L + releaseMs), 0.0001f)
        assertEquals(0.40f, processor.computeGainAtMs(9_000L), 0.0001f)

        // 淡出阶段（9000..10000ms）
        assertEquals(0.20f, processor.computeGainAtMs(9_500L), 0.0001f)
        assertEquals(0.0f, processor.computeGainAtMs(10_000L), 0.0001f)
        assertEquals(0.0f, processor.computeGainAtMs(10_500L), 0.0001f)
    }

    @Test
    fun computeGainAtMsClampsOutOfRangeGains() {
        val highGain = GainAndFadeAudioProcessor(
            baseGain = 5.0f,
            duckedGain = -0.5f,
            fadeInMs = 0L,
            fadeOutMs = 0L,
            duckingIntervalsMs = listOf(100L..200L)
        )
        assertEquals(2.0f, highGain.computeGainAtMs(50L), 0.0001f)
        assertEquals(0.0f, highGain.computeGainAtMs(150L), 0.0001f)
    }

    @Test
    fun queueInputScalesStereoPcm16SamplesAcrossDuckingAndClampsClipping() {
        // 1000 Hz 采样率 => 每帧恰好 1ms，方便精确校验时间点
        val sampleRate = 1000
        val channels = 2
        val processor = GainAndFadeAudioProcessor(
            baseGain = 0.50f,
            duckedGain = 0.20f,
            fadeInMs = 0L,
            fadeOutMs = 0L,
            totalDurationMs = 10L,
            duckingIntervalsMs = listOf(2L..3L),
            duckReleaseMs = 0L
        )
        processor.configure(AudioProcessor.AudioFormat(sampleRate, channels, C.ENCODING_PCM_16BIT))
        processor.flush()

        val frameCount = 5
        val input = ByteBuffer.allocate(frameCount * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frameCount) {
            input.putShort(10_000.toShort())
            input.putShort((-10_000).toShort())
        }
        input.flip()

        processor.queueInput(input)
        assertEquals(0, input.remaining())

        val output = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(frameCount * channels * 2, output.remaining())

        val expectedLeft = shortArrayOf(5000, 5000, 2000, 2000, 5000)
        val expectedRight = shortArrayOf(-5000, -5000, -2000, -2000, -5000)
        for (f in 0 until frameCount) {
            assertEquals("Frame $f left", expectedLeft[f], output.short)
            assertEquals("Frame $f right", expectedRight[f], output.short)
        }
    }

    @Test
    fun queueInputPreventsInt16OverflowAndResetsFrameCounterOnFlush() {
        val sampleRate = 1000
        val processor = GainAndFadeAudioProcessor(
            baseGain = 2.0f,
            duckedGain = 2.0f,
            fadeInMs = 2L,
            fadeOutMs = 0L,
            totalDurationMs = 10L
        )
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
        processor.flush()

        // Frame 0 (0ms): gain = 0 -> 0
        // Frame 1 (1ms): gain = 1.0 -> 30000
        // Frame 2 (2ms): gain = 2.0 -> 60000 clamped to Short.MAX_VALUE (32767)
        // Frame 3 (3ms): gain = 2.0 -> -60000 clamped to Short.MIN_VALUE (-32768)
        val input1 = ByteBuffer.allocate(4 * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(30_000)
            putShort(30_000)
            putShort(30_000)
            putShort((-30_000).toShort())
            flip()
        }
        processor.queueInput(input1)
        val out1 = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0.toShort(), out1.short)
        assertEquals(30_000.toShort(), out1.short)
        assertEquals(Short.MAX_VALUE, out1.short)
        assertEquals(Short.MIN_VALUE, out1.short)

        // flush 后 processedFrames 必须归零，再次喂入从 0ms 淡入重新计算
        processor.flush()
        val input2 = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(20_000)
            flip()
        }
        processor.queueInput(input2)
        val out2 = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0.toShort(), out2.short)
    }

    // endregion

    // region SrtSubtitleExporter

    @Test
    fun formatSrtTimestampHandlesZeroMillisMinutesHoursAndNegative() {
        assertEquals("00:00:00,000", SrtSubtitleExporter.formatSrtTimestamp(0L))
        assertEquals("00:00:00,000", SrtSubtitleExporter.formatSrtTimestamp(-500L))
        assertEquals("00:00:05,250", SrtSubtitleExporter.formatSrtTimestamp(5_250L))
        assertEquals("00:02:15,007", SrtSubtitleExporter.formatSrtTimestamp(135_007L))
        assertEquals("01:02:03,456", SrtSubtitleExporter.formatSrtTimestamp(3_723_456L))
    }

    @Test
    fun wrapCjkSubtitleStripsCornerQuotesAndWrapsIntoAtMostTwoLines() {
        assertEquals(
            "现在轮到我出牌了！",
            SrtSubtitleExporter.wrapCjkSubtitle("「现在轮到我出牌了！」")
        )
        assertEquals("", SrtSubtitleExporter.wrapCjkSubtitle("「   」"))

        // 超过 18 字且含中文标点：在标点处智能折行
        val withPunctuation = "「三年之前你把我逐出家门，三年之后我带着天穹集团归来！」"
        val wrappedPunct = SrtSubtitleExporter.wrapCjkSubtitle(withPunctuation, maxCharsPerLine = 18)
        val punctLines = wrappedPunct.split("\n")
        assertEquals(2, punctLines.size)
        assertEquals("三年之前你把我逐出家门，", punctLines[0])
        assertEquals("三年之后我带着天穹集团归来！", punctLines[1])
        assertFalse(wrappedPunct.contains("「"))
        assertFalse(wrappedPunct.contains("」"))

        // 无标点超长台词：按 18 字折行且严格最多 2 行
        val noPunctuation = "这是一段没有任何标点符号的超长中文台词测试用于验证智能折行逻辑是否稳定可靠"
        val wrappedHard = SrtSubtitleExporter.wrapCjkSubtitle(noPunctuation, maxCharsPerLine = 18)
        val hardLines = wrappedHard.split("\n")
        assertEquals(2, hardLines.size)
        assertEquals(18, hardLines[0].length)
        assertEquals(noPunctuation, hardLines[0] + hardLines[1])
    }

    @Test
    fun exportSrtSortsByShotIndexSkipsEmptyDialogueWithoutTimelineDriftAndWritesAtomically() {
        val shots = listOf(
            // 故意乱序输入，验证按 shotIndex 排序
            StoryboardShot(
                id = "s3",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 3,
                visualPrompt = "v3",
                dialogue = "「今晚在场的所有人，谁也别想轻易离开这个宴会厅！」",
                durationSeconds = 4
            ),
            StoryboardShot(
                id = "s1",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 1,
                visualPrompt = "v1",
                dialogue = "「终于等到这一天了。」",
                durationSeconds = 3
            ),
            StoryboardShot(
                id = "s2",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 2,
                visualPrompt = "v2",
                dialogue = "   「」  ", // 空台词镜头：应跳过但保留 5000ms 时长推进
                durationSeconds = 5
            )
        )

        val outFile = File(tempFolder.root, "episode_01.srt")
        val returned = SrtSubtitleExporter.exportSrt(shots = shots, outputFile = outFile)

        assertEquals(outFile.absolutePath, returned.absolutePath)
        assertTrue(outFile.exists())

        // 确认无残留 .tmp 临时文件
        val leftoverTmp = tempFolder.root.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue(leftoverTmp.isEmpty())

        val expected = buildString {
            append("1\n")
            append("00:00:00,000 --> 00:00:03,000\n")
            append("终于等到这一天了。\n\n")
            append("2\n")
            append("00:00:08,000 --> 00:00:12,000\n")
            append("今晚在场的所有人，\n谁也别想轻易离开这个宴会厅！\n\n")
        }
        assertEquals(expected, outFile.readText(Charsets.UTF_8))
    }

    @Test
    fun exportSrtSupportsCustomDurationResolver() {
        val shots = listOf(
            StoryboardShot(
                id = "s1",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 1,
                visualPrompt = "v1",
                dialogue = "第一句台词",
                durationSeconds = 5,
                audioDurationMs = 2_450L
            ),
            StoryboardShot(
                id = "s2",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 2,
                visualPrompt = "v2",
                dialogue = "第二句台词",
                durationSeconds = 5,
                audioDurationMs = 1_550L
            )
        )

        val outFile = File(tempFolder.root, "custom_dur.srt")
        SrtSubtitleExporter.exportSrt(
            shots = shots,
            durationResolverMs = { shot ->
                if (shot.audioDurationMs > 0L) shot.audioDurationMs else shot.durationSeconds * 1000L
            },
            outputFile = outFile
        )

        val content = outFile.readText(Charsets.UTF_8)
        assertTrue(content.contains("00:00:00,000 --> 00:00:02,450"))
        assertTrue(content.contains("00:00:02,450 --> 00:00:04,000"))
    }

    // endregion

    // region EpisodeMediaComposer.computeDialogueDuckingIntervalsMs

    @Test
    fun computeDialogueDuckingIntervalsMsMergesAdjacentAndSkipsSilentSegments() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        // 段 0 有配音 (0..3000)，段 1 有配音 (3000..7000) -> 合并为 0..7000
        // 段 2 无配音 (7000..9000) -> 跳过
        // 段 3 有配音 (9000..13500) -> 9000..13500
        val intervals = composer.computeDialogueDuckingIntervalsMs(
            durationsMs = listOf(3_000L, 4_000L, 2_000L, 4_500L),
            hasVoiceover = listOf(true, true, false, true)
        )
        assertEquals(listOf(0L..7_000L, 9_000L..13_500L), intervals)

        // 全无配音
        assertTrue(
            composer.computeDialogueDuckingIntervalsMs(
                durationsMs = listOf(3_000L, 4_000L),
                hasVoiceover = listOf(false, false)
            ).isEmpty()
        )

        // 空列表与非正时长边界
        assertTrue(composer.computeDialogueDuckingIntervalsMs(emptyList(), emptyList()).isEmpty())
        assertEquals(
            listOf(2_000L..5_000L),
            composer.computeDialogueDuckingIntervalsMs(
                durationsMs = listOf(0L, 2_000L, 3_000L, -100L),
                hasVoiceover = listOf(true, false, true, true)
            )
        )
    }

    // endregion
}
