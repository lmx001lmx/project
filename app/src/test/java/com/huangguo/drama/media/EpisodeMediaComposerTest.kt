package com.huangguo.drama.media

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
class EpisodeMediaComposerTest {

    @Test
    fun renderSubtitleBitmapReturnsCompactStripDimensions() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val composer = EpisodeMediaComposer(context)

        val bitmap = composer.renderSubtitleBitmap("「现在轮到我出牌了！」")

        assertEquals(1080, bitmap.width)
        assertEquals(260, bitmap.height)
    }

    @Test
    fun writeSilenceWavProducesValidHeaderAndExactDurationBytes() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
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
    }
}
