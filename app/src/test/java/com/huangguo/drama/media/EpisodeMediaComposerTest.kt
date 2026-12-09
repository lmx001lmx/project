package com.huangguo.drama.media

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class EpisodeMediaComposerTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun renderSubtitleBitmapReturnsCompactStripDimensions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val bitmap = composer.renderSubtitleBitmap("「现在轮到我出牌了！」")
        try {
            assertEquals(1080, bitmap.width)
            assertEquals(260, bitmap.height)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun renderSubtitleBitmapHandlesLongCjkDialogueAndWhitespace() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val longDialogue = "「三年之前你把我逐出家门，\n\n三年之后我带着整个天穹集团归来，" +
            "今晚在场的所有人都会记住这一刻，谁也别想从这里轻易离开！」"
        val bitmap = composer.renderSubtitleBitmap(longDialogue)
        try {
            assertEquals(1080, bitmap.width)
            assertEquals(260, bitmap.height)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun writeSilenceWavProducesValidHeaderAndExactDurationBytes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val outFile = File(context.cacheDir, "test_silence_1500ms.wav")
        if (outFile.exists()) outFile.delete()

        val durationMs = 1500L
        composer.writeSilenceWav(outFile, durationMs)

        assertTrue(outFile.exists())
        val bytes = outFile.readBytes()

        val expectedDataBytes = ((16000L * durationMs) / 1000L * 2L).toInt()
        assertEquals(44 + expectedDataBytes, bytes.size)

        val riff = String(bytes, 0, 4, Charsets.US_ASCII)
        val wave = String(bytes, 8, 4, Charsets.US_ASCII)
        val fmt = String(bytes, 12, 4, Charsets.US_ASCII)
        val data = String(bytes, 36, 4, Charsets.US_ASCII)
        assertEquals("RIFF", riff)
        assertEquals("WAVE", wave)
        assertEquals("fmt ", fmt)
        assertEquals("data", data)

        val headerBuf = ByteBuffer.wrap(bytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + expectedDataBytes, headerBuf.getInt(4))
        assertEquals(16, headerBuf.getInt(16))
        assertEquals(1.toShort(), headerBuf.getShort(20)) // PCM
        assertEquals(1.toShort(), headerBuf.getShort(22)) // Mono
        assertEquals(16000, headerBuf.getInt(24)) // SampleRate
        assertEquals(32000, headerBuf.getInt(28)) // ByteRate
        assertEquals(2.toShort(), headerBuf.getShort(32)) // BlockAlign
        assertEquals(16.toShort(), headerBuf.getShort(34)) // BitsPerSample
        assertEquals(expectedDataBytes, headerBuf.getInt(40))

        // Verify payload is pure silence (all zeros)
        for (i in 44 until bytes.size) {
            assertEquals(0.toByte(), bytes[i])
        }
        outFile.delete()
    }

    @Test
    fun writeSilenceWavClampsNonPositiveDurationSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val outFile = File(context.cacheDir, "test_silence_zero.wav")
        if (outFile.exists()) outFile.delete()

        composer.writeSilenceWav(outFile, 0L)
        assertTrue(outFile.exists())
        val bytes = outFile.readBytes()
        // Clamped to 1ms => 16 samples * 2 bytes = 32 data bytes
        assertEquals(44 + 32, bytes.size)
        val headerBuf = ByteBuffer.wrap(bytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 32, headerBuf.getInt(4))
        assertEquals(32, headerBuf.getInt(40))
        outFile.delete()
    }

    @Test
    fun buildBgmClipDurationsMsHandlesShorterLongerExactAndInvalidCases() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        // BGM shorter than video: loop full segments + remainder clip
        assertEquals(
            listOf(10_000L, 10_000L, 5_000L),
            composer.buildBgmClipDurationsMs(bgmDurationMs = 10_000L, totalVideoDurationMs = 25_000L)
        )
        // BGM longer than video: single clipped segment
        assertEquals(
            listOf(12_000L),
            composer.buildBgmClipDurationsMs(bgmDurationMs = 30_000L, totalVideoDurationMs = 12_000L)
        )
        // Exact match
        assertEquals(
            listOf(8_000L),
            composer.buildBgmClipDurationsMs(bgmDurationMs = 8_000L, totalVideoDurationMs = 8_000L)
        )
        // Invalid or corrupted BGM duration
        assertTrue(composer.buildBgmClipDurationsMs(0L, 10_000L).isEmpty())
        assertTrue(composer.buildBgmClipDurationsMs(-100L, 10_000L).isEmpty())
        assertTrue(composer.buildBgmClipDurationsMs(10_000L, 0L).isEmpty())
    }

    @Test
    fun computeSubtitleOverlayScaleAdaptsToVideoWidth() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        assertEquals(1.0f, composer.computeSubtitleOverlayScale(1080), 0.001f)
        assertEquals(1.0f, composer.computeSubtitleOverlayScale(1920), 0.001f)
        assertEquals(1.0f, composer.computeSubtitleOverlayScale(0), 0.001f)
        assertEquals(544f / 1080f, composer.computeSubtitleOverlayScale(544), 0.001f)
        assertEquals(0.35f, composer.computeSubtitleOverlayScale(100), 0.001f)
    }

    @Test
    fun composeEpisodeSingleSegmentFastCopyAndSameFileSafety() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val payload = byteArrayOf(0, 0, 0, 24, 102, 116, 121, 112)
        val source = File(context.cacheDir, "single_seg_src.mp4").apply { writeBytes(payload) }
        val output = File(context.cacheDir, "single_seg_out.mp4").apply { if (exists()) delete() }

        var lastProgress = 0
        val result = composer.composeEpisode(
            segments = listOf(ShotRenderSegment(videoFile = source, dialogue = "")),
            outputFile = output,
            burnSubtitles = false,
            bgmFile = null,
            onProgress = { lastProgress = it }
        )

        assertEquals(output.absolutePath, result.absolutePath)
        assertEquals(100, lastProgress)
        assertArrayEquals(payload, output.readBytes())

        // Copying to the exact same path must not delete the source file
        val samePathResult = composer.composeEpisode(
            segments = listOf(ShotRenderSegment(videoFile = source, dialogue = "")),
            outputFile = source,
            burnSubtitles = false
        )
        assertEquals(source.absolutePath, samePathResult.absolutePath)
        assertArrayEquals(payload, source.readBytes())

        // Empty / missing segments must throw IllegalArgumentException
        try {
            composer.composeEpisode(
                segments = listOf(ShotRenderSegment(videoFile = File(context.cacheDir, "missing_shot.mp4"))),
                outputFile = output
            )
            fail("Expected IllegalArgumentException for missing video segments")
        } catch (_: IllegalArgumentException) {
            // expected
        } finally {
            source.delete()
            output.delete()
        }
    }
}
