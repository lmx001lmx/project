package com.huangguo.drama.media

import com.huangguo.drama.ui.workbench.PreviewAudioSourceStrategy
import com.huangguo.drama.ui.workbench.PreviewClip
import com.huangguo.drama.ui.workbench.resolveSinglePeriodPreviewAudioPlan
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Wave12AudioAndPreviewPlayerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- 1. Streaming WAV offset & padding (multi-buffer > 64KB, trailing chunk, same-file) ---

    @Test
    fun applyAudioOffsetToWav_streamsLargeFilePositiveNegativeTrailingChunkAndSameFileSafely() {
        val workDir = tempFolder.newFolder("wave12_streaming_offset")
        val sampleRate = 16_000
        val durationMs = 3_000L // 96,000 PCM bytes (> 11x 8KB stream buffer)
        val originalPcm = createDeterministicPcm16Mono(sampleRate, durationMs)
        val trailingChunk = "LIST\u0004\u0000\u0000\u0000INFO".toByteArray(Charsets.US_ASCII)

        val inputWav = File(workDir, "large_input.wav")
        writePcm16MonoWavWithTrailing(inputWav, sampleRate, originalPcm, trailingChunk)

        // 1a. Zero offset returns input directly without creating output
        val zeroOut = File(workDir, "zero.wav")
        assertSame(inputWav, EpisodeAudioMixPipeline.applyAudioOffsetToWav(inputWav, zeroOut, 0L))
        assertFalse(zeroOut.exists())

        // 1b. Positive offset (+350ms -> 11,200 leading zero bytes) preserves PCM & trailing chunk
        val posOut = File(workDir, "pos_350ms.wav")
        EpisodeAudioMixPipeline.applyAudioOffsetToWav(inputWav, posOut, 350L)
        assertTrue(posOut.exists())
        val posBytes = posOut.readBytes()
        val expectedOffsetBytes = ((sampleRate.toLong() * 350L) / 1000L * 2L).toInt()
        val expectedPosDataSize = originalPcm.size + expectedOffsetBytes
        assertValidWavHeader(posBytes, expectedPosDataSize, trailingChunk.size)
        for (i in 44 until 44 + expectedOffsetBytes) {
            assertEquals("Leading silence byte $i must be 0", 0.toByte(), posBytes[i])
        }
        assertArrayEquals(
            originalPcm,
            posBytes.copyOfRange(44 + expectedOffsetBytes, 44 + expectedPosDataSize)
        )
        assertArrayEquals(
            trailingChunk,
            posBytes.copyOfRange(44 + expectedPosDataSize, posBytes.size)
        )

        // 1c. Negative offset (-350ms -> trims first 11,200 bytes) preserves remaining PCM & trailing chunk
        val negOut = File(workDir, "neg_350ms.wav")
        EpisodeAudioMixPipeline.applyAudioOffsetToWav(inputWav, negOut, -350L)
        assertTrue(negOut.exists())
        val negBytes = negOut.readBytes()
        val expectedNegDataSize = originalPcm.size - expectedOffsetBytes
        assertValidWavHeader(negBytes, expectedNegDataSize, trailingChunk.size)
        assertArrayEquals(
            originalPcm.copyOfRange(expectedOffsetBytes, originalPcm.size),
            negBytes.copyOfRange(44, 44 + expectedNegDataSize)
        )
        assertArrayEquals(
            trailingChunk,
            negBytes.copyOfRange(44 + expectedNegDataSize, negBytes.size)
        )

        // 1d. In-place (same input & output file) offset completes cleanly via atomic temp replacement
        val inPlaceWav = File(workDir, "in_place.wav")
        EpisodeAudioMixPipeline.writePcm16MonoWav(inPlaceWav, sampleRate, originalPcm)
        EpisodeAudioMixPipeline.applyAudioOffsetToWav(inPlaceWav, inPlaceWav, 100L)
        val inPlaceBytes = inPlaceWav.readBytes()
        val expected100MsBytes = ((sampleRate.toLong() * 100L) / 1000L * 2L).toInt()
        assertValidWavHeader(inPlaceBytes, originalPcm.size + expected100MsBytes, 0)
        assertArrayEquals(
            originalPcm,
            inPlaceBytes.copyOfRange(44 + expected100MsBytes, inPlaceBytes.size)
        )
    }

    // --- 2. Exact A/V duration sync (no 80ms cumulative drift) ---

    @Test
    fun resolveTailSilenceGapMs_eliminatesCumulativeAvSyncDriftAcross60Shots() {
        // Previously ignored 50ms shortfall (<= 80ms) must now be padded immediately
        assertEquals(50L to 0L, EpisodeAudioMixPipeline.resolveTailSilenceGapMs(3_000L, 2_950L))
        assertEquals(10L to 0L, EpisodeAudioMixPipeline.resolveTailSilenceGapMs(3_000L, 2_990L))
        assertEquals(0L to 9L, EpisodeAudioMixPipeline.resolveTailSilenceGapMs(3_000L, 2_991L))
        assertEquals(0L to 0L, EpisodeAudioMixPipeline.resolveTailSilenceGapMs(3_000L, 3_200L))

        // 60 shots each 50ms shorter than video -> 0ms cumulative drift (previously 3,000ms!)
        var drift50 = 0L
        var totalPadded50 = 0L
        repeat(60) {
            val (gapMs, nextDrift) = EpisodeAudioMixPipeline.resolveTailSilenceGapMs(
                videoDurationMs = 4_000L,
                audioDurationMs = 3_950L,
                accumulatedDriftMs = drift50
            )
            totalPadded50 += gapMs
            drift50 = nextDrift
        }
        assertEquals(3_000L, totalPadded50)
        assertEquals(0L, drift50)

        // 60 shots each 4ms shorter (below 10ms threshold) -> accumulates & flushes, max drift < 10ms
        var drift4 = 0L
        var totalPadded4 = 0L
        repeat(60) {
            val (gapMs, nextDrift) = EpisodeAudioMixPipeline.resolveTailSilenceGapMs(
                videoDurationMs = 4_000L,
                audioDurationMs = 3_996L,
                accumulatedDriftMs = drift4
            )
            totalPadded4 += gapMs
            drift4 = nextDrift
            assertTrue("Residual drift must stay strictly under 10ms", drift4 < EpisodeAudioMixPipeline.MIN_AUDIO_GAP_PADDING_MS)
        }
        assertEquals(240L, totalPadded4)
        assertEquals(0L, drift4)
    }

    // --- 3. CancellationException propagation in prepareSegmentAudioForWavPipeline ---

    @Test
    fun prepareSegmentAudioForWavPipeline_rethrowsCancellationExceptionButFallsBackOnDecodeError() {
        val workDir = tempFolder.newFolder("wave12_cancel_test")
        val mp3File = File(workDir, "voice.mp3").apply {
            writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x03))
        }
        val tmpWav = File(workDir, "decoded.wav")

        // CancellationException MUST be rethrown, never swallowed
        try {
            EpisodeAudioMixPipeline.prepareSegmentAudioForWavPipeline(
                audio = mp3File,
                tmpWav = tmpWav,
                decoder = { _, _ -> throw CancellationException("job cancelled") }
            )
            fail("Expected CancellationException to be rethrown")
        } catch (ce: CancellationException) {
            assertEquals("job cancelled", ce.message)
        }

        // Non-cancellation exception still falls back to original file
        val fallback = EpisodeAudioMixPipeline.prepareSegmentAudioForWavPipeline(
            audio = mp3File,
            tmpWav = tmpWav,
            decoder = { _, _ -> throw IllegalStateException("corrupt stream") }
        )
        assertSame(mp3File, fallback)
    }

    // --- 4. Preview media-source single-period alignment (no REASON_PERIOD_COUNT_MISMATCH) ---

    @Test
    fun resolveSinglePeriodPreviewAudioPlan_alwaysProducesAtMostOnePeriod() {
        val voiceFile = tempFolder.newFile("preview_voice_w12.wav").apply {
            writeBytes(ByteArray(256) { 0x01 })
        }
        val videoFile = tempFolder.newFile("preview_video_w12.mp4").apply {
            writeBytes(ByteArray(256) { 0x02 })
        }
        val baseClip = PreviewClip(
            shotId = "shot_w12",
            shotNumber = 1,
            videoPath = videoFile.absolutePath,
            audioPath = voiceFile.absolutePath,
            trimStartMs = 1_000L,
            trimEndMs = 6_000L,
            durationMs = 8_000L,
            audioDurationMs = 7_000L
        )

        // Positive offset (+500ms): must stay 1-period SINGLE_AUDIO_CLIP and not prematurely truncate audioEndMs
        val positiveOffsetPlan = resolveSinglePeriodPreviewAudioPlan(baseClip.copy(audioOffsetMs = 500L))
        assertEquals(PreviewAudioSourceStrategy.SINGLE_AUDIO_CLIP, positiveOffsetPlan.strategy)
        assertEquals(1, positiveOffsetPlan.periodCount)
        assertEquals(0L, positiveOffsetPlan.audioStartMs)
        assertEquals(5_000L, positiveOffsetPlan.audioEndMs)
        assertEquals(500L, positiveOffsetPlan.droppedLeadingSilenceMs)

        // Negative offset (-500ms): 1-period SINGLE_AUDIO_CLIP trimmed from 500ms..5500ms
        val negativeOffsetPlan = resolveSinglePeriodPreviewAudioPlan(baseClip.copy(audioOffsetMs = -500L))
        assertEquals(PreviewAudioSourceStrategy.SINGLE_AUDIO_CLIP, negativeOffsetPlan.strategy)
        assertEquals(1, negativeOffsetPlan.periodCount)
        assertEquals(500L, negativeOffsetPlan.audioStartMs)
        assertEquals(5_500L, negativeOffsetPlan.audioEndMs)
        assertEquals(0L, negativeOffsetPlan.droppedLeadingSilenceMs)

        // Short voice (2000ms on 5000ms clip): 1-period SINGLE_AUDIO_CLIP (no trailing SilenceMediaSource concat)
        val shortVoicePlan = resolveSinglePeriodPreviewAudioPlan(
            baseClip.copy(audioOffsetMs = 0L, audioDurationMs = 2_000L)
        )
        assertEquals(PreviewAudioSourceStrategy.SINGLE_AUDIO_CLIP, shortVoicePlan.strategy)
        assertEquals(1, shortVoicePlan.periodCount)
        assertEquals(0L, shortVoicePlan.audioStartMs)
        assertEquals(2_000L, shortVoicePlan.audioEndMs)

        // Positive offset exceeding clip duration: 1-period SINGLE_SILENCE
        val silenceOnlyPlan = resolveSinglePeriodPreviewAudioPlan(baseClip.copy(audioOffsetMs = 6_000L))
        assertEquals(PreviewAudioSourceStrategy.SINGLE_SILENCE, silenceOnlyPlan.strategy)
        assertEquals(1, silenceOnlyPlan.periodCount)
        assertEquals(5_000L, silenceOnlyPlan.silenceDurationMs)

        // No audio and zero clip duration: NONE (periodCount = 0)
        val emptyPlan = resolveSinglePeriodPreviewAudioPlan(
            PreviewClip(
                shotId = "shot_empty",
                shotNumber = 2,
                videoPath = videoFile.absolutePath,
                audioPath = ""
            )
        )
        assertEquals(PreviewAudioSourceStrategy.NONE, emptyPlan.strategy)
        assertEquals(0, emptyPlan.periodCount)

        // No audio with positive clip duration (5000ms): NONE (avoid wrapping in SilenceMediaSource)
        val silentClipWithDurationPlan = resolveSinglePeriodPreviewAudioPlan(
            PreviewClip(
                shotId = "shot_silent_with_duration",
                shotNumber = 3,
                videoPath = videoFile.absolutePath,
                audioPath = "",
                durationMs = 5_000L
            )
        )
        assertEquals(PreviewAudioSourceStrategy.NONE, silentClipWithDurationPlan.strategy)
        assertEquals(0, silentClipWithDurationPlan.periodCount)
    }

    // --- Helpers ---

    private fun createDeterministicPcm16Mono(sampleRate: Int, durationMs: Long): ByteArray {
        val sampleCount = ((sampleRate.toLong() * durationMs) / 1000L).toInt()
        val buf = ByteBuffer.allocate(sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            val sample = ((i * 37) % 16_000 - 8_000).toShort()
            buf.putShort(sample)
        }
        return buf.array()
    }

    private fun writePcm16MonoWavWithTrailing(
        file: File,
        sampleRate: Int,
        pcmData: ByteArray,
        trailingBytes: ByteArray
    ) {
        val dataSize = pcmData.size
        val riffSize = 36 + dataSize + trailingBytes.size
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        FileOutputStream(file).use { out ->
            out.write(header)
            out.write(pcmData)
            out.write(trailingBytes)
        }
    }

    private fun assertValidWavHeader(wavBytes: ByteArray, expectedDataSize: Int, trailingSize: Int) {
        assertEquals(44 + expectedDataSize + trailingSize, wavBytes.size)
        assertEquals("RIFF", String(wavBytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wavBytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wavBytes, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wavBytes, 36, 4, Charsets.US_ASCII))
        val header = ByteBuffer.wrap(wavBytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + expectedDataSize + trailingSize, header.getInt(4))
        assertEquals(expectedDataSize, header.getInt(40))
    }
}
