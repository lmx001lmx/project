package com.huangguo.drama.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DeviceCodecDiagnosticsTest {

    @Test
    fun probeDeviceCodecs_inRobolectricDoesNotCrashAndReturnsValidReport() {
        val report = DeviceCodecDiagnostics.probeDeviceCodecs()

        assertTrue("maxSafeWidth 应大于 0", report.maxSafeWidth > 0)
        assertTrue("maxSafeHeight 应大于 0", report.maxSafeHeight > 0)
        assertTrue("maxSafeFps 应大于 0", report.maxSafeFps > 0)
        assertTrue("summaryText 不应为空", report.summaryText.isNotBlank())
        assertTrue("至少应包含 H.264 或 HEVC 编码器（含兜底软编）", report.h264Encoders.isNotEmpty() || report.hevcEncoders.isNotEmpty())
    }

    @Test
    fun recommendSafeExportSpec_highEndHardware4k60DoesNotDowngrade() {
        val report = DeviceCodecDiagnostics.buildReportFromCapabilities(
            h264 = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_H264,
                    codecName = "c2.qti.avc.encoder",
                    isHardwareAccelerated = true,
                    maxWidth = 3840,
                    maxHeight = 2160,
                    maxFrameRate = 60,
                    maxBitrateBps = 100_000_000
                )
            ),
            hevc = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_HEVC,
                    codecName = "c2.qti.hevc.encoder",
                    isHardwareAccelerated = true,
                    maxWidth = 3840,
                    maxHeight = 2160,
                    maxFrameRate = 60,
                    maxBitrateBps = 100_000_000
                )
            ),
            aac = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_AAC,
                    codecName = "c2.android.aac.encoder",
                    isHardwareAccelerated = false,
                    maxWidth = 0,
                    maxHeight = 0,
                    maxFrameRate = 0,
                    maxBitrateBps = 512_000
                )
            )
        )

        assertTrue(report.hasHardwareH264)
        assertTrue(report.hasHardwareHevc)
        assertEquals(3840, report.maxSafeWidth)
        assertEquals(2160, report.maxSafeHeight)
        assertEquals(60, report.maxSafeFps)

        val rec1080p60 = DeviceCodecDiagnostics.recommendSafeExportSpec(
            report = report,
            requestedWidth = 1920,
            requestedHeight = 1080,
            requestedFps = 60
        )
        assertFalse(rec1080p60.downgraded)
        assertEquals(1920, rec1080p60.recommendedWidth)
        assertEquals(1080, rec1080p60.recommendedHeight)
        assertEquals(60, rec1080p60.recommendedFps)
        assertTrue(rec1080p60.reason.contains("无需降级"))

        val rec4k60 = DeviceCodecDiagnostics.recommendSafeExportSpec(
            report = report,
            requestedWidth = 3840,
            requestedHeight = 2160,
            requestedFps = 60
        )
        assertFalse(rec4k60.downgraded)
        assertEquals(3840, rec4k60.recommendedWidth)
        assertEquals(2160, rec4k60.recommendedHeight)
        assertEquals(60, rec4k60.recommendedFps)
    }

    @Test
    fun recommendSafeExportSpec_lowEnd720p30Downgrades1080p60To720p30() {
        val report = DeviceCodecDiagnostics.buildReportFromCapabilities(
            h264 = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_H264,
                    codecName = "c2.android.avc.encoder",
                    isHardwareAccelerated = false,
                    maxWidth = 1280,
                    maxHeight = 720,
                    maxFrameRate = 30,
                    maxBitrateBps = 4_000_000
                )
            ),
            hevc = emptyList(),
            aac = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_AAC,
                    codecName = "c2.android.aac.encoder",
                    isHardwareAccelerated = false,
                    maxWidth = 0,
                    maxHeight = 0,
                    maxFrameRate = 0,
                    maxBitrateBps = 128_000
                )
            )
        )

        assertFalse(report.hasHardwareH264)
        assertFalse(report.hasHardwareHevc)
        assertEquals(1280, report.maxSafeWidth)
        assertEquals(720, report.maxSafeHeight)
        assertEquals(30, report.maxSafeFps)

        val rec = DeviceCodecDiagnostics.recommendSafeExportSpec(
            report = report,
            requestedWidth = 1920,
            requestedHeight = 1080,
            requestedFps = 60
        )

        assertTrue(rec.downgraded)
        assertEquals(1920, rec.requestedWidth)
        assertEquals(1080, rec.requestedHeight)
        assertEquals(60, rec.requestedFps)
        assertEquals(1280, rec.recommendedWidth)
        assertEquals(720, rec.recommendedHeight)
        assertEquals(30, rec.recommendedFps)
        assertTrue(rec.reason.contains("降级"))
        assertTrue(rec.reason.contains("1280x720"))
        assertTrue(rec.reason.contains("30fps"))
    }

    @Test
    fun recommendSafeExportSpec_portraitAnd540pLadderDowngradeProperly() {
        val report = DeviceCodecDiagnostics.buildReportFromCapabilities(
            h264 = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_H264,
                    codecName = "OMX.mtk.video.encoder.avc",
                    isHardwareAccelerated = true,
                    maxWidth = 960,
                    maxHeight = 540,
                    maxFrameRate = 30,
                    maxBitrateBps = 2_500_000
                )
            ),
            hevc = emptyList(),
            aac = emptyList()
        )

        val recPortrait = DeviceCodecDiagnostics.recommendSafeExportSpec(
            report = report,
            requestedWidth = 1080,
            requestedHeight = 1920,
            requestedFps = 60
        )

        assertTrue(recPortrait.downgraded)
        assertEquals(540, recPortrait.recommendedWidth)
        assertEquals(960, recPortrait.recommendedHeight)
        assertEquals(30, recPortrait.recommendedFps)
    }
}
