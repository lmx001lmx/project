package com.huangguo.drama.media

import androidx.media3.common.util.UnstableApi
import com.huangguo.drama.domain.model.ShotStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

@androidx.annotation.OptIn(UnstableApi::class)
class AudioFirstChapterSplitterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun splitBySilence_threeVoicedSectionsWithTwoSilenceGaps_producesThreeValidWavSegments() {
        val sampleRate = 16_000
        // 3 段正弦波有声区（各 4000ms）+ 2 段静音间隔（各 600ms），总时长 13200ms
        val sourceWav = File(tempFolder.root, "chapter_three_parts.wav")
        writeMultiSegmentPcm16Wav(
            file = sourceWav,
            sampleRate = sampleRate,
            parts = listOf(
                WavePart(durationMs = 4_000L, frequencyHz = 440.0, amplitude = 0.55),
                WavePart(durationMs = 600L, frequencyHz = 0.0, amplitude = 0.0),
                WavePart(durationMs = 4_000L, frequencyHz = 523.25, amplitude = 0.55),
                WavePart(durationMs = 600L, frequencyHz = 0.0, amplitude = 0.0),
                WavePart(durationMs = 4_000L, frequencyHz = 659.25, amplitude = 0.55)
            )
        )
        assertEquals(13_200L, GainAndFadeAudioProcessor.readWavDurationMs(sourceWav))

        val outputDir = File(tempFolder.root, "silence_clips")
        val result = AudioFirstChapterSplitter.splitChapterAudio(
            projectId = "proj_audio_first",
            episodeId = "ep_01",
            sourceAudioFile = sourceWav,
            outputDir = outputDir,
            subtitleContent = null,
            targetShotMs = 5_000L,
            maxShotMs = 10_000L,
            windowMs = 50L,
            silenceRmsThreshold = 0.015,
            minSilenceMs = 350L
        )

        assertEquals(AudioFirstChapterSplitter.MODE_SILENCE, result.mode)
        assertEquals(13_200L, result.totalDurationMs)
        assertEquals(3, result.segments.size)
        assertEquals(3, result.shots.size)

        // 切点应落在两段静音中点附近（约 4300ms 与 8900ms）
        assertTrue(result.segments[0].endMs in 4_000L..4_600L)
        assertTrue(result.segments[1].endMs in 8_600L..9_200L)
        assertEquals(13_200L, result.segments[2].endMs)

        var sumDurationMs = 0L
        for (i in result.segments.indices) {
            val seg = result.segments[i]
            val shot = result.shots[i]
            val clipped = seg.clippedWavFile
            assertNotNull("第 ${i + 1} 段应产出独立 WAV 文件", clipped)
            assertTrue("WAV 文件应存在", clipped!!.exists())
            assertTrue("WAV 文件应包含合法头部和数据", clipped.length() > 44L)

            val headerBytes = clipped.readBytes()
            assertEquals("RIFF", String(headerBytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(headerBytes, 8, 4, Charsets.US_ASCII))

            val actualWavDurationMs = GainAndFadeAudioProcessor.readWavDurationMs(clipped)
            assertTrue(
                "第 ${i + 1} 段 WAV 实际时长($actualWavDurationMs)应与段时长(${seg.durationMs})一致",
                abs(actualWavDurationMs - seg.durationMs) <= 5L
            )

            assertEquals(i + 1, seg.index)
            assertEquals(i + 1, shot.shotIndex)
            assertEquals("proj_audio_first", shot.projectId)
            assertEquals("ep_01", shot.episodeId)
            assertEquals(ShotStatus.DRAFT, shot.status)
            assertEquals(seg.durationMs, shot.audioDurationMs)
            assertEquals(clipped.absolutePath, shot.localAudioPath)
            assertTrue(shot.durationSeconds >= 1)
            assertTrue(shot.visualPrompt.isNotBlank())
            sumDurationMs += seg.durationMs
        }
        assertEquals(13_200L, sumDurationMs)

        // 景别与运镜应合理交替
        assertTrue(result.shots[0].scale != result.shots[1].scale)
        assertTrue(result.shots[0].cameraMovement != result.shots[1].cameraMovement)
    }

    @Test
    fun splitBySubtitles_srtShortEntriesMergedAndWavSlicedAccurately() {
        val sampleRate = 16_000
        val sourceWav = File(tempFolder.root, "chapter_srt.wav")
        writeMultiSegmentPcm16Wav(
            file = sourceWav,
            sampleRate = sampleRate,
            parts = listOf(
                WavePart(durationMs = 12_000L, frequencyHz = 330.0, amplitude = 0.4)
            )
        )

        val srtContent = listOf(
            "1",
            "00:00:00,000 --> 00:00:01,500",
            "【旁白】暴雨夜的江边码头，",
            "",
            "2",
            "00:00:01,500 --> 00:00:03,500",
            "一道黑影正缓缓走近。",
            "",
            "3",
            "00:00:03,500 --> 00:00:07,500",
            "“你终于来了，我等了你三年！”",
            "",
            "4",
            "00:00:07,500 --> 00:00:09,000",
            "林风抬起眼眸，",
            "",
            "5",
            "00:00:09,000 --> 00:00:11,500",
            "掌心雷光隐现。"
        ).joinToString("\n")

        val outputDir = File(tempFolder.root, "srt_clips")
        val result = AudioFirstChapterSplitter.splitChapterAudio(
            projectId = "proj_srt",
            episodeId = "ep_02",
            sourceAudioFile = sourceWav,
            outputDir = outputDir,
            subtitleContent = srtContent,
            minShotMs = 3_000L,
            maxShotMs = 10_000L
        )

        assertEquals(AudioFirstChapterSplitter.MODE_SRT, result.mode)
        assertEquals(12_000L, result.totalDurationMs)
        // 1+2 合并为 0..3500；3 独立为 3500..7500；4+5 合并为 7500..11500
        assertEquals(3, result.segments.size)
        assertEquals(3, result.shots.size)

        assertEquals(0L, result.segments[0].startMs)
        assertEquals(3_500L, result.segments[0].endMs)
        assertEquals(3_500L, result.segments[0].durationMs)
        assertTrue(result.segments[0].text.contains("暴雨夜"))
        assertTrue(result.segments[0].text.contains("黑影"))

        assertEquals(3_500L, result.segments[1].startMs)
        assertEquals(7_500L, result.segments[1].endMs)
        assertEquals(4_000L, result.segments[1].durationMs)

        assertEquals(7_500L, result.segments[2].startMs)
        assertEquals(11_500L, result.segments[2].endMs)
        assertEquals(4_000L, result.segments[2].durationMs)

        for (seg in result.segments) {
            val wav = seg.clippedWavFile
            assertNotNull(wav)
            assertTrue(wav!!.exists())
            val actualDuration = GainAndFadeAudioProcessor.readWavDurationMs(wav)
            assertTrue(abs(actualDuration - seg.durationMs) <= 5L)
        }

        // 第 1 段为旁白，第 2 段带引号识别为人物对白
        assertTrue(result.shots[0].narration.contains("暴雨夜"))
        assertEquals("", result.shots[0].dialogue)
        assertTrue(result.shots[1].dialogue.contains("你终于来了"))
        assertEquals("", result.shots[1].narration)
        assertEquals("高潮冲突", result.shots[1].emotionMood)
    }

    @Test
    fun parseLrcEntriesAndSplitByLrc_parsesTimestampsAndProducesStoryboardDrafts() {
        val lrcContent = listOf(
            "[ti:第一章 初入青云宗]",
            "[ar:演播者]",
            "[00:00.00]清晨的薄雾笼罩山门，",
            "[00:01.80]少年背着木剑拾级而上。",
            "[00:04.50]“外门考核今日开始，不得喧哗！”",
            "[00:09.00]广场之上已聚满百余名弟子。"
        ).joinToString("\n")

        val parsed = AudioFirstChapterSplitter.parseLrcEntries(
            lrcContent = lrcContent,
            fallbackTotalDurationMs = 13_000L
        )
        assertEquals(4, parsed.size)
        assertEquals(0L, parsed[0].startMs)
        assertEquals(1_800L, parsed[0].endMs)
        assertEquals(1_800L, parsed[1].startMs)
        assertEquals(4_500L, parsed[1].endMs)
        assertEquals(4_500L, parsed[2].startMs)
        assertEquals(9_000L, parsed[2].endMs)
        assertEquals(9_000L, parsed[3].startMs)
        assertEquals(13_000L, parsed[3].endMs)

        // 即使未提供 WAV（或为非 WAV 格式），也应安全生成带精确时间码和文案的分镜草案
        val fakeMp3 = File(tempFolder.root, "chapter.mp3").apply {
            writeBytes("ID3fake-mp3-data".toByteArray())
        }
        val outputDir = File(tempFolder.root, "lrc_clips")
        val result = AudioFirstChapterSplitter.splitChapterAudio(
            projectId = "proj_lrc",
            episodeId = "ep_03",
            sourceAudioFile = fakeMp3,
            outputDir = outputDir,
            subtitleContent = lrcContent,
            minShotMs = 3_000L,
            maxShotMs = 10_000L,
            fallbackTotalDurationMs = 13_000L
        )

        assertEquals(AudioFirstChapterSplitter.MODE_LRC, result.mode)
        assertEquals(13_000L, result.totalDurationMs)
        // 0..1800 与 1800..4500 合并为 0..4500；4500..9000；9000..13000 -> 共 3 段
        assertEquals(3, result.segments.size)
        assertEquals(3, result.shots.size)
        assertNull(result.segments[0].clippedWavFile)
        assertEquals("", result.shots[0].localAudioPath)
        assertEquals(4_500L, result.shots[0].audioDurationMs)
        assertEquals(5, result.shots[0].durationSeconds)
        assertTrue(result.shots[1].dialogue.contains("外门考核"))
    }

    @Test
    fun abnormalInputs_emptyFileNonWavAndBlankSubtitles_degradeSafelyWithoutCrashing() {
        val outputDir = File(tempFolder.root, "abnormal_clips")

        // 1. 空文件
        val emptyFile = File(tempFolder.root, "empty.wav").apply { writeBytes(ByteArray(0)) }
        val emptyRes = AudioFirstChapterSplitter.splitBySilence(
            projectId = "proj_err",
            episodeId = "ep_err_1",
            sourceWavFile = emptyFile,
            outputDir = outputDir
        )
        assertEquals(0L, emptyRes.totalDurationMs)
        assertTrue(emptyRes.segments.isEmpty())
        assertTrue(emptyRes.shots.isEmpty())

        // 2. 非 WAV 文件
        val nonWavFile = File(tempFolder.root, "not_a_wav.bin").apply {
            writeBytes("NOT_A_RIFF_WAVE_FILE_CONTENT_1234567890".toByteArray())
        }
        val nonWavRes = AudioFirstChapterSplitter.splitBySilence(
            projectId = "proj_err",
            episodeId = "ep_err_2",
            sourceWavFile = nonWavFile,
            outputDir = outputDir
        )
        assertEquals(0L, nonWavRes.totalDurationMs)
        assertTrue(nonWavRes.segments.isEmpty())
        assertTrue(nonWavRes.shots.isEmpty())
        assertFalse(
            AudioFirstChapterSplitter.slicePcmWav(
                sourceWav = nonWavFile,
                startMs = 0L,
                endMs = 1_000L,
                outputWav = File(outputDir, "invalid.wav")
            )
        )

        // 3. 空字幕 + 无音频
        val blankRes = AudioFirstChapterSplitter.splitChapterAudio(
            projectId = "proj_err",
            episodeId = "ep_err_3",
            sourceAudioFile = null,
            outputDir = outputDir,
            subtitleContent = "   \n  "
        )
        assertEquals(AudioFirstChapterSplitter.MODE_EMPTY, blankRes.mode)
        assertTrue(blankRes.segments.isEmpty())
        assertTrue(blankRes.shots.isEmpty())
        assertTrue(AudioFirstChapterSplitter.parseLrcEntries("", 5_000L).isEmpty())
    }

    private data class WavePart(
        val durationMs: Long,
        val frequencyHz: Double,
        val amplitude: Double
    )

    private fun writeMultiSegmentPcm16Wav(
        file: File,
        sampleRate: Int,
        parts: List<WavePart>
    ) {
        val totalSamples = parts.sumOf { ((sampleRate.toLong() * it.durationMs) / 1000L).toInt() }
        val dataSizeBytes = totalSamples * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSizeBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(1) // mono
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSizeBytes)
        }.array()

        val pcmBytes = ByteArray(dataSizeBytes)
        var sampleCursor = 0
        for (part in parts) {
            val partSamples = ((sampleRate.toLong() * part.durationMs) / 1000L).toInt()
            for (i in 0 until partSamples) {
                val value = if (part.amplitude <= 0.0 || part.frequencyHz <= 0.0) {
                    0
                } else {
                    val angle = 2.0 * PI * part.frequencyHz * (i.toDouble() / sampleRate.toDouble())
                    (sin(angle) * part.amplitude * 32767.0)
                        .roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                }
                val offset = sampleCursor * 2
                pcmBytes[offset] = (value and 0xFF).toByte()
                pcmBytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
                sampleCursor++
            }
        }

        file.parentFile?.mkdirs()
        file.outputStream().use { out ->
            out.write(header)
            out.write(pcmBytes)
        }
    }
}
