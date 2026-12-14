package com.huangguo.drama.media

import androidx.annotation.OptIn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.util.UnstableApi
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.InlineCinemaPreviewPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class DualTrackAudioAndLongFilmTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    // region GainAndFadeAudioProcessor WAV helpers

    @Test
    fun readWavDurationMsReturnsExactDurationAndZeroForInvalidFiles() {
        val monoWav = tempFolder.newFile("mono_1s.wav")
        writePcm16Wav(
            file = monoWav,
            sampleRate = 16_000,
            channels = 1,
            samples = generateSineMono(sampleRate = 16_000, durationMs = 1_000, amplitude = 10_000)
        )
        assertEquals(1_000L, GainAndFadeAudioProcessor.readWavDurationMs(monoWav))

        val stereoWav = tempFolder.newFile("stereo_500ms.wav")
        val stereoFrames = 44_100 / 2
        val stereoInterleaved = ShortArray(stereoFrames * 2) { 4_000 }
        writePcm16Wav(
            file = stereoWav,
            sampleRate = 44_100,
            channels = 2,
            samples = stereoInterleaved
        )
        assertEquals(500L, GainAndFadeAudioProcessor.readWavDurationMs(stereoWav))

        val missingFile = File(tempFolder.root, "does_not_exist.wav")
        assertEquals(0L, GainAndFadeAudioProcessor.readWavDurationMs(missingFile))

        val invalidFile = tempFolder.newFile("broken.wav").apply {
            writeText("not a valid wav header", Charsets.UTF_8)
        }
        assertEquals(0L, GainAndFadeAudioProcessor.readWavDurationMs(invalidFile))
    }

    @Test
    fun measuredSpeechWindowsKeepSpeakerChangesOutOfTheSilenceGap() {
        val voices = listOf(400, 1250).map { ms -> tempFolder.newFile("$ms.wav").also {
            writePcm16Wav(it, 16000, 1, generateSineMono(16000, ms, amplitude = 8000))
        } }
        val file = GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
            voices, 280, tempFolder.newFile("merged.wav"), requireAllSegments = true, embedSpeechTiming = true)
        assertEquals(1930L, GainAndFadeAudioProcessor.readWavDurationMs(file))
        val speech = speechWindows(file, 120L)
        assertEquals(listOf(120L to 520L, 800L to 2050L), speech)
        val cues = EpisodeSubtitleWatermarkRenderer.buildSegmentSubtitleCues("", "阿青：你好\n阿白：你好", 1800L, speech = speech)
        assertEquals(listOf("阿青", "阿白"), cues.map { it.speakerName })
        assertEquals(listOf(120L to 520L, 800L to 1800L), cues.map { it.startMs to it.endMs })
        assertTrue(speechWindows(voices.first(), 0L).isEmpty())
    }

    @Test
    fun concatenateWavFilesWithSilenceProducesExactDurationAndInsertsSilenceGap() {
        val sampleRate = 16_000
        val d1Ms = 600
        val d2Ms = 400
        val silenceGapMs = 350

        val wav1 = tempFolder.newFile("track_1.wav")
        val wav2 = tempFolder.newFile("track_2.wav")
        writePcm16Wav(wav1, sampleRate, 1, generateSineMono(sampleRate, d1Ms, amplitude = 12_000))
        writePcm16Wav(wav2, sampleRate, 1, generateSineMono(sampleRate, d2Ms, amplitude = 8_000))

        val d1 = GainAndFadeAudioProcessor.readWavDurationMs(wav1)
        val d2 = GainAndFadeAudioProcessor.readWavDurationMs(wav2)
        assertEquals(d1Ms.toLong(), d1)
        assertEquals(d2Ms.toLong(), d2)

        val outFile = File(tempFolder.root, "concat_dual_track.wav")
        val result = GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
            wavFiles = listOf(wav1, wav2),
            silenceGapMs = silenceGapMs,
            outputFile = outFile
        )

        assertEquals(outFile.canonicalPath, result.canonicalPath)
        assertTrue(outFile.exists())
        assertEquals(d1 + silenceGapMs + d2, GainAndFadeAudioProcessor.readWavDurationMs(outFile))

        // 验证中间 350ms 静音区间采样点全部为 0
        val allBytes = outFile.readBytes()
        val dataStart = 44
        val silenceStartSample = (sampleRate * d1Ms) / 1000
        val silenceSampleCount = (sampleRate * silenceGapMs) / 1000
        val buf = ByteBuffer.wrap(allBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until silenceSampleCount) {
            val sample = buf.getShort(dataStart + (silenceStartSample + i) * 2)
            assertEquals("Expected zero silence at offset $i", 0.toShort(), sample)
        }

        // 确认无残留 .tmp 文件
        val leftoverTmp = tempFolder.root.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue(leftoverTmp.isEmpty())
    }

    @Test
    fun concatenateWavFilesWithSilenceHandlesStereoResamplingSingleAndEmptyInputs() {
        // 1. 双声道 32kHz + 单声道 16kHz 拼接，自动统一至首个文件采样率 32kHz 单声道
        val stereo32k = tempFolder.newFile("stereo_32k.wav")
        val frames32k = 32_000 / 2 // 500ms
        val interleaved = ShortArray(frames32k * 2) { idx -> if (idx % 2 == 0) 10_000 else 6_000 }
        writePcm16Wav(stereo32k, sampleRate = 32_000, channels = 2, samples = interleaved)

        val mono16k = tempFolder.newFile("mono_16k.wav")
        writePcm16Wav(mono16k, sampleRate = 16_000, channels = 1, samples = generateSineMono(16_000, 500, 9_000))

        val mixedOut = File(tempFolder.root, "mixed_out.wav")
        GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
            wavFiles = listOf(stereo32k, mono16k),
            silenceGapMs = 350,
            outputFile = mixedOut
        )
        assertEquals(500L + 350L + 500L, GainAndFadeAudioProcessor.readWavDurationMs(mixedOut))

        // 验证首个采样点为 (10000 + 6000) / 2 = 8000
        val mixedBuf = ByteBuffer.wrap(mixedOut.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1.toShort(), mixedBuf.getShort(22)) // 单声道
        assertEquals(32_000, mixedBuf.getInt(24)) // 统一为首个有效文件采样率
        assertEquals(8_000.toShort(), mixedBuf.getShort(44))

        // 2. 仅 1 个有效 WAV 直接原子复制输出
        val singleOut = File(tempFolder.root, "single_copy.wav")
        GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
            wavFiles = listOf(File(tempFolder.root, "missing.wav"), mono16k),
            silenceGapMs = 350,
            outputFile = singleOut
        )
        assertEquals(mono16k.length(), singleOut.length())
        assertEquals(500L, GainAndFadeAudioProcessor.readWavDurationMs(singleOut))

        // 3. 全为空或非法文件抛出 IllegalArgumentException
        try {
            GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
                wavFiles = listOf(File(tempFolder.root, "nonexistent.wav")),
                silenceGapMs = 350,
                outputFile = File(tempFolder.root, "should_not_exist.wav")
            )
            fail("Expected IllegalArgumentException for empty valid wav list")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    // endregion

    // region SrtSubtitleExporter.mergeChapterSrtFiles

    @Test
    fun mergeChapterSrtFilesKeepsContinuousMonotonicTimelineAndPreservesNarrationAndDialogue() {
        val ep1 = Episode(
            id = "ep_1",
            projectId = "proj_long",
            episodeNumber = 1,
            title = "第一章 风雪归来",
            synopsis = "主角重返故城"
        )
        val ep2 = Episode(
            id = "ep_2",
            projectId = "proj_long",
            episodeNumber = 2,
            title = "第二章 旧事重提",
            synopsis = "故人相见"
        )
        val ep3 = Episode(
            id = "ep_3",
            projectId = "proj_long",
            episodeNumber = 3,
            title = "第三章 破局之夜",
            synopsis = "决战前夕"
        )

        val ep1Shots = listOf(
            StoryboardShot(
                id = "s1_1",
                episodeId = ep1.id,
                projectId = ep1.projectId,
                shotIndex = 1,
                characterIds = listOf("char_hero"),
                visualPrompt = "风雪古城门全景",
                narration = "大雪封城第三夜，城门终于缓缓开启。",
                dialogue = "我回来了。",
                durationSeconds = 6
            ),
            StoryboardShot(
                id = "s1_2",
                episodeId = ep1.id,
                projectId = ep1.projectId,
                shotIndex = 2,
                visualPrompt = "城墙灯火空镜",
                narration = "十年恩怨，今夜该有个了断。",
                dialogue = "",
                durationSeconds = 4
            )
        )
        val ep2Shots = listOf(
            StoryboardShot(
                id = "s2_1",
                episodeId = ep2.id,
                projectId = ep2.projectId,
                shotIndex = 1,
                characterIds = listOf("char_ally"),
                visualPrompt = "茶楼内中景对峙",
                narration = "",
                dialogue = "你果然没有死。",
                durationSeconds = 4
            ),
            StoryboardShot(
                id = "s2_2",
                episodeId = ep2.id,
                projectId = ep2.projectId,
                shotIndex = 2,
                characterIds = listOf("char_hero"),
                visualPrompt = "茶杯特写推镜",
                narration = "茶烟袅袅，旧日盟约再起波澜。",
                dialogue = "欠我的债，我要一笔一笔讨回来。",
                durationSeconds = 6
            )
        )
        val ep3Shots = listOf(
            StoryboardShot(
                id = "s3_1",
                episodeId = ep3.id,
                projectId = ep3.projectId,
                shotIndex = 1,
                characterIds = listOf("char_hero"),
                visualPrompt = "夜雨长街背影",
                narration = "",
                dialogue = "好戏开场了。",
                durationSeconds = 5
            )
        )

        val outSrt = File(tempFolder.root, "long_film_merged.srt")
        val returned = SrtSubtitleExporter.mergeChapterSrtFiles(
            chapterItems = listOf(
                Triple(ep1, ep1Shots, 12_000L), // 显式时长 12s（比 10s 分镜多 2s 间隔）
                Triple(ep2, ep2Shots, 0L),      // <= 0L 按分镜总时长 10s 估算
                Triple(ep3, ep3Shots, 5_000L)
            ),
            outputFile = outSrt,
            characterNameById = mapOf(
                "char_hero" to "林渊",
                "char_ally" to "苏晚"
            )
        )

        assertEquals(outSrt.canonicalPath, returned.canonicalPath)
        assertTrue(outSrt.exists())

        val content = outSrt.readText(Charsets.UTF_8)
        val blocks = content.trim().split(Regex("\\n\\n+"))
        assertTrue("Expected at least 6 merged cues, got ${blocks.size}", blocks.size >= 6)

        var prevEndMs = 0L
        var expectedIndex = 1
        val parsedCues = mutableListOf<Triple<Long, Long, String>>()
        for (block in blocks) {
            val lines = block.lines()
            assertEquals(expectedIndex, lines[0].trim().toInt())
            val (startMs, endMs) = parseSrtRangeMs(lines[1])
            assertTrue("Cue $expectedIndex start ($startMs) must be >= prevEnd ($prevEndMs)", startMs >= prevEndMs)
            assertTrue("Cue $expectedIndex end ($endMs) must be > start ($startMs)", endMs > startMs)
            prevEndMs = endMs
            expectedIndex++
            parsedCues += Triple(startMs, endMs, lines.drop(2).joinToString("\n"))
        }

        // 验证旁白与角色对白全部保留
        assertTrue(content.contains("【旁白】"))
        assertTrue(content.contains("大雪封城第三夜"))
        assertTrue(content.contains("【林渊】我回来了。"))
        assertTrue(content.contains("【苏晚】你果然没有死。"))
        assertTrue(content.contains("旧日盟约再起波澜"))
        assertTrue(content.contains("好戏开场了。"))

        // 验证第二章字幕起点 >= 12_000ms，第三章字幕起点 >= 22_000ms（12s + 10s估算）
        val ep2Cue = parsedCues.first { it.third.contains("你果然没有死") }
        assertEquals(12_000L, ep2Cue.first)

        val ep3Cue = parsedCues.first { it.third.contains("好戏开场了") }
        assertEquals(22_000L, ep3Cue.first)
        assertEquals(27_000L, ep3Cue.second)

        val leftoverTmp = tempFolder.root.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue(leftoverTmp.isEmpty())
    }

    // endregion

    // region InlineCinemaPreviewPlayer Compose UI

    @Test
    fun inlineCinemaPreviewPlayerRendersPlaceholderWhenNoVideoExists() {
        composeRule.setContent {
            HuangguoTheme {
                InlineCinemaPreviewPlayer(
                    videoPath = "",
                    aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
                    title = "第一章 成片审片"
                )
            }
        }

        composeRule.onNodeWithText("第一章 成片审片").assertIsDisplayed()
        composeRule.onNodeWithText("16:9 电影宽屏").assertIsDisplayed()
        composeRule.onNodeWithText("16:9 电影成片审片台 · 合成导出后可在此直接预览画质与字幕").assertIsDisplayed()
    }

    @Test
    fun inlineCinemaPreviewPlayerRendersLocalFilePreviewAndControlsSafelyInRobolectric() {
        val localMp4 = tempFolder.newFile("cinema_preview.mp4").apply {
            writeBytes(ByteArray(4096) { 0x1A })
        }

        composeRule.setContent {
            HuangguoTheme {
                InlineCinemaPreviewPlayer(
                    videoPath = localMp4.absolutePath,
                    aspectRatio = VideoAspectRatio.PORTRAIT_9_16.ratio,
                    title = "全剧合集审片"
                )
            }
        }

        composeRule.onNodeWithText("全剧合集审片").assertIsDisplayed()
        composeRule.onNodeWithText("9:16 竖屏").assertIsDisplayed()
        composeRule.onNodeWithText("播放").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("暂停").assertIsDisplayed()

        composeRule.onNodeWithText("静音").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("取消静音").assertIsDisplayed()
    }

    // endregion

    private fun generateSineMono(sampleRate: Int, durationMs: Int, amplitude: Int): ShortArray {
        val count = (sampleRate.toLong() * durationMs.toLong() / 1000L).toInt()
        return ShortArray(count) { i ->
            val phase = 2.0 * PI * 440.0 * i / sampleRate
            (sin(phase) * amplitude).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
    }

    private fun writePcm16Wav(file: File, sampleRate: Int, channels: Int, samples: ShortArray) {
        val dataSize = samples.size * 2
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
        for (sample in samples) {
            buffer.putShort(sample)
        }
        file.writeBytes(buffer.array())
    }

    private fun parseSrtRangeMs(rangeLine: String): Pair<Long, Long> {
        val parts = rangeLine.split("-->").map { it.trim() }
        return parseSrtTimestampMs(parts[0]) to parseSrtTimestampMs(parts[1])
    }

    private fun parseSrtTimestampMs(ts: String): Long {
        val (hms, msPart) = ts.split(",")
        val (h, m, s) = hms.split(":").map { it.toLong() }
        return ((h * 60L + m) * 60L + s) * 1000L + msPart.toLong()
    }
}
