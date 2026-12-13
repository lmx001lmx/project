package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
class QualityAndBgmSynthesizerTest {

    // --- VideoQualityInspector tests ---

    @Test
    fun inspectRejectsMissingEmptyDirectoryAndUndersizedFiles() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "vqi_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val missing = File(tempDir, "missing.mp4")
            val missingReport = VideoQualityInspector.inspect(missing)
            assertFalse(missingReport.passed)
            assertTrue(missingReport.reason.isNotBlank())

            val dirReport = VideoQualityInspector.inspect(tempDir)
            assertFalse(dirReport.passed)

            val emptyFile = File(tempDir, "empty.mp4").apply { writeBytes(ByteArray(0)) }
            val emptyReport = VideoQualityInspector.inspect(emptyFile)
            assertFalse(emptyReport.passed)

            val smallFile = File(tempDir, "small.mp4").apply { writeBytes(ByteArray(8) { 1 }) }
            val smallReport = VideoQualityInspector.inspect(smallFile, minBytes = 16L)
            assertFalse(smallReport.passed)
            assertTrue(smallReport.reason.contains("体积过小"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun inspectRejectsNonVideoContainerEvenWhenFileMeetsMinBytes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // 旧行为：任意 64 字节都被当作“基础文件校验通过”。现在必须是明确失败。
        val dummyVideo = File(context.cacheDir, "vqi_dummy_${System.nanoTime()}.mp4").apply {
            writeBytes(ByteArray(64) { it.toByte() })
        }
        try {
            val report = VideoQualityInspector.inspect(dummyVideo, minBytes = 16L, minDurationMs = 800L)
            assertFalse("非视频容器文件不得通过质检", report.passed)
            assertEquals(QaVerdict.FAILED, report.verdict)
            assertTrue(report.reason.contains("容器"))
        } finally {
            dummyVideo.delete()
        }
    }

    @Test
    fun inspectMarksValidContainerWithoutDecoderAsUnverified() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val headerVideo = File(context.cacheDir, "vqi_header_${System.nanoTime()}.mp4").apply {
            writeBytes(
                byteArrayOf(
                    0x00, 0x00, 0x00, 0x18,
                    0x66, 0x74, 0x79, 0x70,
                    0x69, 0x73, 0x6F, 0x6D,
                    0x00, 0x00, 0x02, 0x00,
                    0x69, 0x73, 0x6F, 0x6D,
                    0x6D, 0x70, 0x34, 0x31
                )
            )
        }
        try {
            val report = VideoQualityInspector.inspect(headerVideo, minBytes = 16L, minDurationMs = 800L)
            assertFalse(report.passed)
            assertEquals(QaVerdict.UNKNOWN, report.verdict)
            assertFalse("UNKNOWN 不得被当作已验证通过", report.verified)
        } finally {
            headerVideo.delete()
        }
    }

    @Test
    fun analyzeFrameMetricsDetectsBlackOverexposedFrozenAndDynamicFrames() {
        val emptyMetrics = VideoQualityInspector.analyzeFrameMetrics(emptyList())
        assertEquals(0.0, emptyMetrics.first, 1e-6)
        assertEquals(0.0, emptyMetrics.second, 1e-6)

        // Pure black frames: avgLuma < 8.0
        val blackFrames = List(3) { DoubleArray(1024) { 2.0 } }
        val (blackLuma, blackMotion) = VideoQualityInspector.analyzeFrameMetrics(blackFrames)
        assertTrue("Expected avgLuma < 8.0, got $blackLuma", blackLuma < 8.0)
        assertEquals(0.0, blackMotion, 1e-6)

        // Pure white / overexposed frames: avgLuma > 248.0
        val whiteFrames = List(3) { DoubleArray(1024) { 252.0 } }
        val (whiteLuma, whiteMotion) = VideoQualityInspector.analyzeFrameMetrics(whiteFrames)
        assertTrue("Expected avgLuma > 248.0, got $whiteLuma", whiteLuma > 248.0)
        assertEquals(0.0, whiteMotion, 1e-6)

        // Frozen static frames: normal luma but motionDelta < 0.8
        val frozenFrame = DoubleArray(1024) { idx -> (idx % 200).toDouble() }
        val frozenFrames = listOf(frozenFrame.copyOf(), frozenFrame.copyOf(), frozenFrame.copyOf())
        val (frozenLuma, frozenMotion) = VideoQualityInspector.analyzeFrameMetrics(frozenFrames)
        assertTrue(frozenLuma in 8.0..248.0)
        assertTrue("Expected motionDelta < 0.8, got $frozenMotion", frozenMotion < 0.8)

        // Normal dynamic frames: luma changes cleanly between frames (60 -> 110 -> 170)
        val frame1 = DoubleArray(1024) { 60.0 }
        val frame2 = DoubleArray(1024) { 110.0 }
        val frame3 = DoubleArray(1024) { 170.0 }
        val (dynLuma, dynMotion) = VideoQualityInspector.analyzeFrameMetrics(listOf(frame1, frame2, frame3))
        assertEquals((60.0 + 110.0 + 170.0) / 3.0, dynLuma, 1e-4)
        // Adjacent MADs: |110 - 60| = 50, |170 - 110| = 60 => average = 55.0
        assertEquals(55.0, dynMotion, 1e-4)
        assertTrue(dynLuma in 8.0..248.0)
        assertTrue(dynMotion >= 0.8)
    }

    // --- BuiltInBgmSynthesizer tests ---

    @Test
    fun generatePresetWavProducesValidPcmHeaderExactLengthAndNonSilentEnergyForAllPresets() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val outDir = File(context.cacheDir, "bgm_synth_test_${System.nanoTime()}").apply { mkdirs() }
        val durationMs = 4_000L
        val expectedDataBytes = ((16_000L * durationMs) / 1000L * 2L).toInt()
        val presetSignatures = mutableSetOf<Long>()

        try {
            for (preset in BgmMoodPreset.values()) {
                val outFile = File(outDir, "bgm_${preset.id}.wav")
                val result = BuiltInBgmSynthesizer.generatePresetWav(
                    preset = preset,
                    durationMs = durationMs,
                    outputFile = outFile
                )

                assertEquals(outFile.absolutePath, result.absolutePath)
                assertTrue(outFile.exists())
                val tmpFile = File(outDir, ".${outFile.name}.tmp")
                assertFalse("Temporary file should be cleaned up after atomic replace", tmpFile.exists())

                val bytes = outFile.readBytes()
                assertEquals(44 + expectedDataBytes, bytes.size)

                // Verify RIFF/WAVE header fields
                assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
                assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
                assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
                assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))

                val header = ByteBuffer.wrap(bytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(36 + expectedDataBytes, header.getInt(4))
                assertEquals(16, header.getInt(16))
                assertEquals(1.toShort(), header.getShort(20)) // PCM
                assertEquals(1.toShort(), header.getShort(22)) // Mono
                assertEquals(16_000, header.getInt(24)) // SampleRate
                assertEquals(32_000, header.getInt(28)) // ByteRate
                assertEquals(2.toShort(), header.getShort(32)) // BlockAlign
                assertEquals(16.toShort(), header.getShort(34)) // BitsPerSample
                assertEquals(expectedDataBytes, header.getInt(40))

                // Verify non-silent RMS energy and distinct waveform signature
                val pcmBuf = ByteBuffer.wrap(bytes, 44, expectedDataBytes).order(ByteOrder.LITTLE_ENDIAN)
                val sampleCount = expectedDataBytes / 2
                var sumSquares = 0.0
                var maxAbs = 0
                var signature = 0L
                for (i in 0 until sampleCount) {
                    val sample = pcmBuf.short.toInt()
                    val absSample = kotlin.math.abs(sample)
                    if (absSample > maxAbs) maxAbs = absSample
                    sumSquares += sample.toDouble() * sample.toDouble()
                    if (i % 97 == 0) {
                        signature = signature * 31L + sample
                    }
                }
                val rms = sqrt(sumSquares / sampleCount.toDouble())
                assertTrue("Preset ${preset.id} RMS too low: $rms", rms > 500.0)
                assertTrue("Preset ${preset.id} peak must be non-zero", maxAbs > 2_000)
                presetSignatures += signature
            }

            // Ensure all 4 presets produce distinct audio waveforms
            assertEquals(BgmMoodPreset.values().size, presetSignatures.size)
        } finally {
            outDir.deleteRecursively()
        }
    }

    @Test
    fun generatePresetWavClampsDurationToMinAndMaxBounds() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val outDir = File(context.cacheDir, "bgm_clamp_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val shortFile = File(outDir, "short.wav")
            BuiltInBgmSynthesizer.generatePresetWav(
                preset = BgmMoodPreset.SWEET_ROMANCE,
                durationMs = 500L,
                outputFile = shortFile
            )
            // Clamped to 3_000ms => 48_000 samples => 96_000 data bytes + 44 header
            val expectedMinBytes = 44 + 16_000 * 3 * 2
            assertEquals(expectedMinBytes.toLong(), shortFile.length())

            val longFile = File(outDir, "long.wav")
            BuiltInBgmSynthesizer.generatePresetWav(
                preset = BgmMoodPreset.CYBER_PULSE,
                durationMs = 180_000L,
                outputFile = longFile
            )
            // Clamped to 120_000ms => 1_920_000 samples => 3_840_000 data bytes + 44 header
            val expectedMaxBytes = 44 + 16_000 * 120 * 2
            assertEquals(expectedMaxBytes.toLong(), longFile.length())
        } finally {
            outDir.deleteRecursively()
        }
    }

    // --- EpisodeMediaComposer.renderEpisodeBadgeBitmap tests ---

    @Test
    fun renderEpisodeBadgeBitmapProducesCompactGoldenBadgeDimensions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val badgeBitmap = composer.renderEpisodeBadgeBitmap("第1集 · 龙王归来")
        try {
            assertEquals(420, badgeBitmap.width)
            assertEquals(92, badgeBitmap.height)
            assertEquals(Bitmap.Config.ARGB_8888, badgeBitmap.config)
            assertFalse(badgeBitmap.isRecycled)
        } finally {
            badgeBitmap.recycle()
        }

        val longBadgeBitmap = composer.renderEpisodeBadgeBitmap(
            "第99集 · 超长爆款短剧片头剧集角标文案自动缩放与截断验证"
        )
        try {
            assertEquals(420, longBadgeBitmap.width)
            assertEquals(92, longBadgeBitmap.height)
            assertNotEquals(0, longBadgeBitmap.byteCount)
        } finally {
            longBadgeBitmap.recycle()
        }

        val blankBadgeBitmap = composer.renderEpisodeBadgeBitmap("   ")
        try {
            assertEquals(420, blankBadgeBitmap.width)
            assertEquals(92, blankBadgeBitmap.height)
        } finally {
            blankBadgeBitmap.recycle()
        }
    }
}
