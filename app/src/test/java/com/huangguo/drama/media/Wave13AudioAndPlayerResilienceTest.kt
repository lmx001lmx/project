package com.huangguo.drama.media

import android.media.AudioFormat
import com.huangguo.drama.ui.workbench.PreviewClip
import com.huangguo.drama.ui.workbench.buildPreviewClipTimelineEntries
import com.huangguo.drama.ui.workbench.resolveActiveShotAtEpisodePosition
import com.huangguo.drama.ui.workbench.resolveActiveShotFromTimelineEntries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Wave13AudioAndPlayerResilienceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // region Dynamic BGM Loop Cap & Temp WAV Cleanup

    @Test
    fun buildBgmClipDurationsMsCoversFull30MinuteEpisodeWithShortBgm() {
        val thirtyMinutesMs = 30L * 60L * 1000L // 1,800,000 ms
        val fiveSecondBgmMs = 5_000L

        val expectedLoops = EpisodeAudioMixPipeline.resolveMaxBgmLoopSegments(
            bgmDurationMs = fiveSecondBgmMs,
            totalVideoDurationMs = thirtyMinutesMs
        )
        assertEquals(360, expectedLoops)

        val clips = EpisodeAudioMixPipeline.buildBgmClipDurationsMs(
            bgmDurationMs = fiveSecondBgmMs,
            totalVideoDurationMs = thirtyMinutesMs
        )
        assertEquals(360, clips.size)
        assertEquals(thirtyMinutesMs, clips.sum())
        assertTrue(clips.all { it == fiveSecondBgmMs })
    }

    @Test
    fun buildBgmClipDurationsMsHandlesRemainderAndCapsAtSafeUpperBound() {
        val thirtyMinutesPlusMs = 30L * 60L * 1000L + 2_500L
        val tenSecondBgmMs = 10_000L

        val clips = EpisodeAudioMixPipeline.buildBgmClipDurationsMs(
            bgmDurationMs = tenSecondBgmMs,
            totalVideoDurationMs = thirtyMinutesPlusMs
        )
        assertEquals(181, clips.size)
        assertEquals(2_500L, clips.last())
        assertEquals(thirtyMinutesPlusMs, clips.sum())

        assertTrue(runCatching { EpisodeAudioMixPipeline.buildBgmClipDurationsMs(100L, 500_000L) }
            .exceptionOrNull() is IllegalArgumentException)
        assertEquals(720_000L, EpisodeAudioMixPipeline.silenceChunks(720_000L).sum())
        assertTrue(EpisodeAudioMixPipeline.silenceChunks(720_000L).all { it in 1L..600_000L })
    }

    @Test
    fun cleanupSupersededTempWavDeletesOnlySupersededGeneratedFiles() {
        val originalAudio = tempFolder.newFile("voice_source.wav").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val decodedTmp = tempFolder.newFile("decoded_0.wav").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val normTmp = tempFolder.newFile("norm_0.wav").apply { writeBytes(byteArrayOf(7, 8, 9)) }
        val generatedGapFiles = mutableListOf(decodedTmp, normTmp)

        // Superseding decodedTmp with normTmp deletes decodedTmp and removes it from tracking
        EpisodeAudioMixPipeline.cleanupSupersededTempWav(
            candidate = decodedTmp,
            retainedFile = normTmp,
            originalAudio = originalAudio,
            generatedGapFiles = generatedGapFiles
        )
        assertFalse(decodedTmp.exists())
        assertFalse(generatedGapFiles.contains(decodedTmp))
        assertTrue(normTmp.exists())
        assertTrue(generatedGapFiles.contains(normTmp))

        // Must never delete retainedFile or originalAudio
        EpisodeAudioMixPipeline.cleanupSupersededTempWav(
            candidate = normTmp,
            retainedFile = normTmp,
            originalAudio = originalAudio,
            generatedGapFiles = generatedGapFiles
        )
        EpisodeAudioMixPipeline.cleanupSupersededTempWav(
            candidate = originalAudio,
            retainedFile = normTmp,
            originalAudio = originalAudio,
            generatedGapFiles = generatedGapFiles
        )
        assertTrue(normTmp.exists())
        assertTrue(originalAudio.exists())
        assertEquals(listOf(normTmp), generatedGapFiles)
    }

    // endregion

    // region PCM Encoding Amplitude Extraction Math

    @Test
    fun bytesPerSampleMatchesPcmEncodingWidths() {
        assertEquals(4, AudioWaveformExtractor.bytesPerSampleForPcmEncoding(AudioFormat.ENCODING_PCM_FLOAT))
        assertEquals(2, AudioWaveformExtractor.bytesPerSampleForPcmEncoding(AudioFormat.ENCODING_PCM_16BIT))
        assertEquals(1, AudioWaveformExtractor.bytesPerSampleForPcmEncoding(AudioFormat.ENCODING_PCM_8BIT))
        // Unknown encoding falls back safely to 16-bit (2 bytes)
        assertEquals(2, AudioWaveformExtractor.bytesPerSampleForPcmEncoding(AudioFormat.ENCODING_INVALID))
    }

    @Test
    fun readNormalizedPcmSampleAbsDecodesFloat16BitAnd8BitCorrectly() {
        // 32-bit float PCM: 0.0f, -0.5f, 1.5f (clamped to 1.0), NaN (safe 0.0)
        val floatBuf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0.0f)
            putFloat(-0.5f)
            putFloat(1.5f)
            putFloat(Float.NaN)
            flip()
        }
        assertEquals(0.0, AudioWaveformExtractor.readNormalizedPcmSampleAbs(floatBuf, 0, AudioFormat.ENCODING_PCM_FLOAT), 1e-6)
        assertEquals(0.5, AudioWaveformExtractor.readNormalizedPcmSampleAbs(floatBuf, 4, AudioFormat.ENCODING_PCM_FLOAT), 1e-6)
        assertEquals(1.0, AudioWaveformExtractor.readNormalizedPcmSampleAbs(floatBuf, 8, AudioFormat.ENCODING_PCM_FLOAT), 1e-6)
        assertEquals(0.0, AudioWaveformExtractor.readNormalizedPcmSampleAbs(floatBuf, 12, AudioFormat.ENCODING_PCM_FLOAT), 1e-6)

        // 16-bit signed PCM: 0, 16384 (~0.5), -32768 (1.0)
        val pcm16Buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0)
            putShort(16384)
            putShort(Short.MIN_VALUE)
            flip()
        }
        assertEquals(0.0, AudioWaveformExtractor.readNormalizedPcmSampleAbs(pcm16Buf, 0, AudioFormat.ENCODING_PCM_16BIT), 1e-6)
        assertEquals(0.5, AudioWaveformExtractor.readNormalizedPcmSampleAbs(pcm16Buf, 2, AudioFormat.ENCODING_PCM_16BIT), 1e-6)
        assertEquals(1.0, AudioWaveformExtractor.readNormalizedPcmSampleAbs(pcm16Buf, 4, AudioFormat.ENCODING_PCM_16BIT), 1e-6)

        // 8-bit unsigned PCM: 128 (silence = 0.0), 192 (0.5), 0 (1.0), 255 (~127/128)
        val pcm8Buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(128.toByte())
            put(192.toByte())
            put(0.toByte())
            put(255.toByte())
            flip()
        }
        assertEquals(0.0, AudioWaveformExtractor.readNormalizedPcmSampleAbs(pcm8Buf, 0, AudioFormat.ENCODING_PCM_8BIT), 1e-6)
        assertEquals(0.5, AudioWaveformExtractor.readNormalizedPcmSampleAbs(pcm8Buf, 1, AudioFormat.ENCODING_PCM_8BIT), 1e-6)
        assertEquals(1.0, AudioWaveformExtractor.readNormalizedPcmSampleAbs(pcm8Buf, 2, AudioFormat.ENCODING_PCM_8BIT), 1e-6)
        assertEquals(127.0 / 128.0, AudioWaveformExtractor.readNormalizedPcmSampleAbs(pcm8Buf, 3, AudioFormat.ENCODING_PCM_8BIT), 1e-6)
    }

    // endregion

    // region Cumulative Clip Offset Lookup Helper

    @Test
    fun cumulativeClipTimelineEntriesResolveActiveShotAcrossBoundaries() {
        val clips = listOf(
            PreviewClip(
                shotId = "shot-1",
                shotNumber = 1,
                videoPath = "/tmp/s1.mp4",
                durationMs = 3_000L,
                trimStartMs = 200L,
                speakerName = "林晚",
                dialogue = "开场台词"
            ),
            PreviewClip(
                shotId = "shot-2",
                shotNumber = 2,
                videoPath = "/tmp/s2.mp4",
                trimStartMs = 500L,
                trimEndMs = 4_500L, // effective 4_000L
                durationMs = 6_000L,
                narration = "第二镜旁白"
            ),
            PreviewClip(
                shotId = "shot-3",
                shotNumber = 3,
                videoPath = "/tmp/s3.mp4",
                durationMs = 5_000L,
                dialogue = "尾声"
            )
        )

        val entries = buildPreviewClipTimelineEntries(clips)
        assertEquals(3, entries.size)
        // Clip 1 has durationMs = 3_000L and trimStartMs = 200L -> effective 2_800L
        assertEquals(0L, entries[0].startOffsetMs)
        assertEquals(2_800L, entries[0].endOffsetMs)
        assertEquals(2_800L, entries[1].startOffsetMs)
        assertEquals(6_800L, entries[1].endOffsetMs)
        assertEquals(6_800L, entries[2].startOffsetMs)
        assertEquals(11_800L, entries[2].endOffsetMs)

        // Start of episode -> shot-1
        val atStart = resolveActiveShotFromTimelineEntries(entries, episodePositionMs = 0L)
        assertEquals("shot-1", atStart.shotId)
        assertEquals("林晚：开场台词", atStart.subtitleText)
        assertEquals(0L, atStart.shotStartOffsetMs)
        assertEquals(200L, atStart.shotTrimStartMs)

        // Exact boundary 2800ms -> shot-2
        val atBoundary = resolveActiveShotFromTimelineEntries(entries, episodePositionMs = 2_800L)
        assertEquals("shot-2", atBoundary.shotId)
        assertEquals("第二镜旁白", atBoundary.subtitleText)
        assertEquals(2_800L, atBoundary.shotStartOffsetMs)
        assertEquals(500L, atBoundary.shotTrimStartMs)

        // Inside shot-3
        val inThird = resolveActiveShotFromTimelineEntries(entries, episodePositionMs = 9_500L)
        assertEquals("shot-3", inThird.shotId)
        assertEquals("尾声", inThird.subtitleText)
        assertEquals(6_800L, inThird.shotStartOffsetMs)

        // Beyond total duration -> clamps to last shot
        val pastEnd = resolveActiveShotFromTimelineEntries(entries, episodePositionMs = 99_000L)
        assertEquals("shot-3", pastEnd.shotId)
        assertEquals(6_800L, pastEnd.shotStartOffsetMs)

        // Legacy entry point produces identical result
        assertEquals(inThird, resolveActiveShotAtEpisodePosition(clips, episodePositionMs = 9_500L))

        // Empty list falls back cleanly
        val fallback = resolveActiveShotFromTimelineEntries(
            timelineEntries = emptyList(),
            episodePositionMs = 1_234L,
            fallbackShotId = "fallback-id",
            fallbackSubtitleText = "  备用字幕  ",
            fallbackShotStartOffsetMs = 100L,
            fallbackShotTrimStartMs = 50L
        )
        assertEquals("fallback-id", fallback.shotId)
        assertEquals("备用字幕", fallback.subtitleText)
        assertEquals(100L, fallback.shotStartOffsetMs)
        assertEquals(50L, fallback.shotTrimStartMs)
    }

    // endregion
}
