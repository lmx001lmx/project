package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
class SfxAndTransitionComposerTest {

    // --- inferSfxCue & enum fromId tests ---

    @Test
    fun inferSfxCueCoversAllSixCategoriesAndEnumFromIdFallbacks() {
        // 1. SLAP
        assertEquals(SfxCueType.SLAP, BuiltInSfxSynthesizer.inferSfxCue("女主扬手一巴掌甩过去", ""))
        assertEquals(SfxCueType.SLAP, BuiltInSfxSynthesizer.inferSfxCue("", "这一记耳光你受着！"))
        assertEquals(SfxCueType.SLAP, BuiltInSfxSynthesizer.inferSfxCue("当众打脸反派", ""))
        assertEquals(SfxCueType.SLAP, BuiltInSfxSynthesizer.inferSfxCue("反手扇了过去", ""))

        // 2. SHATTER
        assertEquals(SfxCueType.SHATTER, BuiltInSfxSynthesizer.inferSfxCue("红酒杯摔在地上碎成渣", ""))
        assertEquals(SfxCueType.SHATTER, BuiltInSfxSynthesizer.inferSfxCue("豪车失控猛撞护栏", ""))
        assertEquals(SfxCueType.SHATTER, BuiltInSfxSynthesizer.inferSfxCue("实验室突然爆炸", ""))
        assertEquals(SfxCueType.SHATTER, BuiltInSfxSynthesizer.inferSfxCue("高台瞬间崩裂", ""))

        // 3. HEARTBEAT
        assertEquals(SfxCueType.HEARTBEAT, BuiltInSfxSynthesizer.inferSfxCue("黑衣人步步逼近", ""))
        assertEquals(SfxCueType.HEARTBEAT, BuiltInSfxSynthesizer.inferSfxCue("特写心跳加速令人窒息", ""))
        assertEquals(SfxCueType.HEARTBEAT, BuiltInSfxSynthesizer.inferSfxCue("", "别紧张，手别颤抖"))

        // 4. REVERSAL_BOOM
        assertEquals(SfxCueType.REVERSAL_BOOM, BuiltInSfxSynthesizer.inferSfxCue("剧情惊天反转", ""))
        assertEquals(SfxCueType.REVERSAL_BOOM, BuiltInSfxSynthesizer.inferSfxCue("", "不可能！你竟然是龙王身份！"))
        assertEquals(SfxCueType.REVERSAL_BOOM, BuiltInSfxSynthesizer.inferSfxCue("真相大白众人跪下", ""))

        // 5. WHOOSH
        assertEquals(SfxCueType.WHOOSH, BuiltInSfxSynthesizer.inferSfxCue("三年前记忆闪回", ""))
        assertEquals(SfxCueType.WHOOSH, BuiltInSfxSynthesizer.inferSfxCue("镜头急速切换转场", ""))
        assertEquals(SfxCueType.WHOOSH, BuiltInSfxSynthesizer.inferSfxCue("跑车疾驰而过风声呼啸", ""))

        // 6. NONE
        assertEquals(SfxCueType.NONE, BuiltInSfxSynthesizer.inferSfxCue("阳光洒在咖啡馆桌面", "今天天气不错"))
        assertEquals(SfxCueType.NONE, BuiltInSfxSynthesizer.inferSfxCue("", "   "))

        // Enum fromId parsing & safe defaults
        assertEquals(SfxCueType.SLAP, SfxCueType.fromId(" SLAP "))
        assertEquals(SfxCueType.REVERSAL_BOOM, SfxCueType.fromId("boom"))
        assertEquals(SfxCueType.NONE, SfxCueType.fromId("unknown_cue"))
        assertEquals(ShotTransitionType.FLASH_WHITE, ShotTransitionType.fromId(" FLASH_WHITE "))
        assertEquals(ShotTransitionType.FADE_BLACK, ShotTransitionType.fromId("fade_black"))
        assertEquals(ShotTransitionType.CUT, ShotTransitionType.fromId("invalid_transition"))
    }

    // --- generateSfxWav tests ---

    @Test
    fun generateSfxWavReturnsNullForNoneAndValidDistinctWavForAllFiveCues() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val outDir = File(context.cacheDir, "sfx_gen_test_${System.nanoTime()}").apply { mkdirs() }
        val signatures = mutableSetOf<Long>()

        try {
            val noneFile = File(outDir, "sfx_none.wav")
            assertNull(BuiltInSfxSynthesizer.generateSfxWav(SfxCueType.NONE, noneFile))
            assertFalse(noneFile.exists())

            val activeCues = SfxCueType.entries.filter { it != SfxCueType.NONE }
            assertEquals(11, activeCues.size)

            for (cue in activeCues) {
                val outFile = File(outDir, "sfx_${cue.id}.wav")
                val result = BuiltInSfxSynthesizer.generateSfxWav(cue, outFile)

                assertNotNull("Expected WAV file for cue ${cue.id}", result)
                assertEquals(outFile.absolutePath, result!!.absolutePath)
                assertTrue(outFile.exists())
                assertFalse(
                    "Temp file should be removed after atomic replace",
                    File(outDir, ".${outFile.name}.tmp").exists()
                )

                val bytes = outFile.readBytes()
                assertTrue("WAV file too short for ${cue.id}", bytes.size > 44)
                assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
                assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
                assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
                assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))

                val header = ByteBuffer.wrap(bytes, 0, 44).slice().order(ByteOrder.LITTLE_ENDIAN)
                val dataSize = header.getInt(40)
                assertEquals(44 + dataSize, bytes.size)
                assertEquals(36 + dataSize, header.getInt(4))
                assertEquals(16, header.getInt(16))
                assertEquals(1.toShort(), header.getShort(20)) // PCM
                assertEquals(1.toShort(), header.getShort(22)) // Mono
                assertEquals(16_000, header.getInt(24)) // SampleRate
                assertEquals(32_000, header.getInt(28)) // ByteRate
                assertEquals(2.toShort(), header.getShort(32)) // BlockAlign
                assertEquals(16.toShort(), header.getShort(34)) // BitsPerSample

                val durationMs = (dataSize.toLong() * 1000L) / 32_000L
                assertTrue(
                    "Cue ${cue.id} duration ${durationMs}ms out of expected 450..1100ms range",
                    durationMs in 450L..1100L
                )

                val pcmBuf = ByteBuffer.wrap(bytes, 44, dataSize).slice().order(ByteOrder.LITTLE_ENDIAN)
                val sampleCount = dataSize / 2
                var sumSq = 0.0
                var peak = 0
                var signature = 0L
                for (i in 0 until sampleCount) {
                    val sample = pcmBuf.short.toInt()
                    val a = abs(sample)
                    if (a > peak) peak = a
                    sumSq += sample.toDouble() * sample.toDouble()
                    if (i % 53 == 0) {
                        signature = signature * 31L + sample
                    }
                }
                val rms = sqrt(sumSq / sampleCount.toDouble())
                assertTrue("Cue ${cue.id} RMS too low: $rms", rms > 500.0)
                assertTrue("Cue ${cue.id} peak too low: $peak", peak > 3_000)
                signatures += signature
            }

            assertEquals("All 11 SFX cues should produce distinct waveforms", 11, signatures.size)
        } finally {
            outDir.deleteRecursively()
        }
    }

    // --- mixSfxIntoWav tests ---

    @Test
    fun mixSfxIntoWavSuperimposesEnergyAndClampsAgainstClipping() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val outDir = File(context.cacheDir, "sfx_mix_test_${System.nanoTime()}").apply { mkdirs() }

        try {
            // 1. Mix SFX into 2000ms silence WAV
            val baseSilence = File(outDir, "base_silence.wav")
            composer.writeSilenceWav(baseSilence, 2_000L)
            val sfxWav = File(outDir, "sfx_boom.wav")
            BuiltInSfxSynthesizer.generateSfxWav(SfxCueType.REVERSAL_BOOM, sfxWav)
            val mixedOut = File(outDir, "mixed_out.wav")

            val result = BuiltInSfxSynthesizer.mixSfxIntoWav(
                baseWav = baseSilence,
                sfxWav = sfxWav,
                outputFile = mixedOut,
                sfxGain = 0.85f
            )

            assertEquals(mixedOut.absolutePath, result.absolutePath)
            assertEquals(baseSilence.length(), mixedOut.length())
            assertFalse(File(outDir, ".${mixedOut.name}.tmp").exists())

            val mixedBytes = mixedOut.readBytes()
            val sfxDataSize = ByteBuffer.wrap(sfxWav.readBytes(), 0, 44).slice().order(ByteOrder.LITTLE_ENDIAN).getInt(40)
            val sfxSamples = sfxDataSize / 2
            val mixedPcm = ByteBuffer.wrap(mixedBytes, 44, mixedBytes.size - 44).slice().order(ByteOrder.LITTLE_ENDIAN)

            var headSumSq = 0.0
            for (i in 0 until sfxSamples) {
                val s = mixedPcm.getShort(i * 2).toDouble()
                headSumSq += s * s
            }
            val headRms = sqrt(headSumSq / sfxSamples.toDouble())
            assertTrue("Mixed opening RMS should be clearly non-silent, got $headRms", headRms > 400.0)

            // Tail beyond SFX length should remain silent
            var tailMaxAbs = 0
            val totalSamples = (mixedBytes.size - 44) / 2
            for (i in (sfxSamples + 16) until totalSamples) {
                val a = abs(mixedPcm.getShort(i * 2).toInt())
                if (a > tailMaxAbs) tailMaxAbs = a
            }
            assertEquals(0, tailMaxAbs)

            // 2. Verify saturation/clamping prevents 16-bit integer wrap-around
            val hotBase = File(outDir, "hot_base.wav")
            writeConstantPcm16Wav(hotBase, sampleValue = 32_700, sampleCount = 8_000)
            val hotSfx = File(outDir, "hot_sfx.wav")
            writeConstantPcm16Wav(hotSfx, sampleValue = 20_000, sampleCount = 1_000)
            val clampedOut = File(outDir, "clamped_out.wav")

            BuiltInSfxSynthesizer.mixSfxIntoWav(hotBase, hotSfx, clampedOut, sfxGain = 1.0f)
            val clampedBytes = clampedOut.readBytes()
            val clampedPcm = ByteBuffer.wrap(clampedBytes, 44, clampedBytes.size - 44).slice().order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until 1_000) {
                assertEquals(Short.MAX_VALUE, clampedPcm.getShort(i * 2))
            }
        } finally {
            outDir.deleteRecursively()
        }
    }

    @Test
    fun mixSfxIntoWavSafelyCopiesNonStandardWavAndHandlesSamePath() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val outDir = File(context.cacheDir, "sfx_fallback_test_${System.nanoTime()}").apply { mkdirs() }

        try {
            val sfxWav = File(outDir, "sfx_slap.wav")
            BuiltInSfxSynthesizer.generateSfxWav(SfxCueType.SLAP, sfxWav)

            // Non-WAV payload (e.g. MP3/AAC bytes without 44-byte RIFF/WAVE header)
            val fakeAudioPayload = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x10, 0x55, 0x77)
            val nonWavBase = File(outDir, "voice.mp3").apply { writeBytes(fakeAudioPayload) }
            val fallbackOut = File(outDir, "fallback_out.mp3")

            val result = BuiltInSfxSynthesizer.mixSfxIntoWav(nonWavBase, sfxWav, fallbackOut)
            assertEquals(fallbackOut.absolutePath, result.absolutePath)
            assertArrayEquals(fakeAudioPayload, fallbackOut.readBytes())

            // Same-path fallback must preserve original bytes safely
            BuiltInSfxSynthesizer.mixSfxIntoWav(nonWavBase, sfxWav, nonWavBase)
            assertArrayEquals(fakeAudioPayload, nonWavBase.readBytes())
        } finally {
            outDir.deleteRecursively()
        }
    }

    // --- EpisodeMediaComposer.renderTransitionFlashBitmap & ShotRenderSegment tests ---

    @Test
    fun renderTransitionFlashBitmapProduces64x64ArgbBitmapsAndRecyclesCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val whiteBitmap = composer.renderTransitionFlashBitmap(ShotTransitionType.FLASH_WHITE, alpha = 180)
        try {
            assertEquals(64, whiteBitmap.width)
            assertEquals(64, whiteBitmap.height)
            assertEquals(Bitmap.Config.ARGB_8888, whiteBitmap.config)
            assertFalse(whiteBitmap.isRecycled)
            val pixel = whiteBitmap.getPixel(32, 32)
            assertEquals(180, Color.alpha(pixel))
            assertEquals(255, Color.red(pixel))
            assertEquals(255, Color.green(pixel))
            assertEquals(255, Color.blue(pixel))
        } finally {
            whiteBitmap.recycle()
        }
        assertTrue(whiteBitmap.isRecycled)

        val blackBitmap = composer.renderTransitionFlashBitmap(ShotTransitionType.FADE_BLACK, alpha = 220)
        try {
            assertEquals(64, blackBitmap.width)
            assertEquals(64, blackBitmap.height)
            assertEquals(Bitmap.Config.ARGB_8888, blackBitmap.config)
            val pixel = blackBitmap.getPixel(0, 0)
            assertEquals(220, Color.alpha(pixel))
            assertEquals(0, Color.red(pixel))
            assertEquals(0, Color.green(pixel))
            assertEquals(0, Color.blue(pixel))
        } finally {
            blackBitmap.recycle()
        }
        assertTrue(blackBitmap.isRecycled)

        val cutBitmap = composer.renderTransitionFlashBitmap(ShotTransitionType.CUT, alpha = 255)
        try {
            assertEquals(64, cutBitmap.width)
            assertEquals(64, cutBitmap.height)
            assertEquals(Color.TRANSPARENT, cutBitmap.getPixel(16, 16))
        } finally {
            cutBitmap.recycle()
        }

        // Alpha clamping beyond 0..255
        val clampedHigh = composer.renderTransitionFlashBitmap(ShotTransitionType.FLASH_WHITE, alpha = 400)
        val clampedLow = composer.renderTransitionFlashBitmap(ShotTransitionType.FADE_BLACK, alpha = -50)
        try {
            assertEquals(255, Color.alpha(clampedHigh.getPixel(0, 0)))
            assertEquals(0, Color.alpha(clampedLow.getPixel(0, 0)))
        } finally {
            clampedHigh.recycle()
            clampedLow.recycle()
        }

        // Backward-compatible ShotRenderSegment defaults
        val legacySegment = ShotRenderSegment(videoFile = File(context.cacheDir, "dummy.mp4"))
        assertEquals("", legacySegment.sfxCue)
        assertEquals("cut", legacySegment.transitionType)
    }

    private fun writeConstantPcm16Wav(file: File, sampleValue: Short, sampleCount: Int) {
        val dataSize = sampleCount * 2
        val header = ByteBuffer.allocate(44).slice().order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(16_000)
            putInt(32_000)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        val payload = ByteBuffer.allocate(dataSize).slice().order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(sampleCount) { putShort(sampleValue) }
        }.array()
        file.writeBytes(header + payload)
    }
}
