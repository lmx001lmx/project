package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.domain.model.VideoAspectRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Wave6CodecFallbackAndComposerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun composerResolveCodecSafeExportSpec_clampsOnLowEndAndRobolectricFallback() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        // Robolectric 下无硬件编解码器时，probeDeviceCodecs 返回兜底 1280x720@30fps，绝不崩溃
        val robo1080p = composer.resolveCodecSafeExportSpec(
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            qualityPreset = ExportQualityPreset.CINEMA_1080P,
            requestedFps = 60
        )
        assertTrue(robo1080p.downgraded)
        assertEquals(1280, robo1080p.recommendedWidth)
        assertEquals(720, robo1080p.recommendedHeight)
        assertEquals(30, robo1080p.recommendedFps)

        val robo720p = composer.resolveCodecSafeExportSpec(
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            qualityPreset = ExportQualityPreset.DRAFT_720P,
            requestedFps = 30
        )
        assertFalse(robo720p.downgraded)
        assertEquals(1280, robo720p.recommendedWidth)
        assertEquals(720, robo720p.recommendedHeight)
        assertEquals(30, robo720p.recommendedFps)

        // 低端机 540p@30fps 钳位竖屏 1080p@60fps
        val lowEndReport = DeviceCodecDiagnostics.buildReportFromCapabilities(
            h264 = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_H264,
                    codecName = "OMX.lowend.avc.encoder",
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
        val clampedPortrait = composer.resolveCodecSafeExportSpec(
            aspectRatio = VideoAspectRatio.PORTRAIT_9_16.ratio,
            qualityPreset = ExportQualityPreset.CINEMA_1080P,
            requestedFps = 60,
            codecReport = lowEndReport
        )
        assertTrue(clampedPortrait.downgraded)
        assertEquals(540, clampedPortrait.recommendedWidth)
        assertEquals(960, clampedPortrait.recommendedHeight)
        assertEquals(30, clampedPortrait.recommendedFps)

        // 高端机 4K@60fps 保持 1080p@60fps 不降级
        val highEndReport = DeviceCodecDiagnostics.buildReportFromCapabilities(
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
            hevc = emptyList(),
            aac = emptyList()
        )
        val preserved1080p = composer.resolveCodecSafeExportSpec(
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            qualityPreset = ExportQualityPreset.CINEMA_1080P,
            requestedFps = 60,
            codecReport = highEndReport
        )
        assertFalse(preserved1080p.downgraded)
        assertEquals(1920, preserved1080p.recommendedWidth)
        assertEquals(1080, preserved1080p.recommendedHeight)
        assertEquals(60, preserved1080p.recommendedFps)
    }

    @Test
    fun assemblerResolveCodecSafeMergeSpec_protectsLowEndMultiChapterMerge() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val assembler = EpisodeVideoAssembler(context)

        // Robolectric 兜底探测不崩溃并安全钳位
        val roboMergeSpec = assembler.resolveCodecSafeMergeSpec(
            requestedWidth = 1920,
            requestedHeight = 1080,
            requestedFps = 60
        )
        assertTrue(roboMergeSpec.downgraded)
        assertEquals(1280, roboMergeSpec.recommendedWidth)
        assertEquals(720, roboMergeSpec.recommendedHeight)
        assertEquals(30, roboMergeSpec.recommendedFps)

        // 高端机允许原规格直出
        val flagshipReport = DeviceCodecDiagnostics.buildReportFromCapabilities(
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
            hevc = emptyList(),
            aac = emptyList()
        )
        val highEndSpec = assembler.resolveCodecSafeMergeSpec(
            requestedWidth = 1920,
            requestedHeight = 1080,
            requestedFps = 60,
            codecReport = flagshipReport
        )
        assertFalse(highEndSpec.downgraded)
        assertEquals(1920, highEndSpec.recommendedWidth)
        assertEquals(1080, highEndSpec.recommendedHeight)
        assertEquals(60, highEndSpec.recommendedFps)
    }

    @Test
    fun prepareSegmentAudioForWavPipeline_decodesMp3AndFallsBackSafelyOnFailure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        // 1. WAV 文件直接透传，不触发解码器
        val existingWav = File(tempFolder.root, "voice.wav")
        composer.writeSilenceWav(existingWav, 500L)
        var decoderInvoked = false
        val wavResult = composer.prepareSegmentAudioForWavPipeline(
            audio = existingWav,
            tmpWav = File(tempFolder.root, "unused.wav"),
            decoder = { _, _ ->
                decoderInvoked = true
                error("should not invoke decoder for wav")
            }
        )
        assertFalse(decoderInvoked)
        assertEquals(existingWav.absolutePath, wavResult.absolutePath)

        // 2. MP3 文件解码成功时返回临时 WAV（可继续走响度归一化/偏移/SFX 混音）
        val mp3File = File(tempFolder.root, "cloud_tts.mp3").apply { writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x03)) }
        val decodedTarget = File(tempFolder.root, "decoded_cloud_tts.wav")
        val mp3Decoded = composer.prepareSegmentAudioForWavPipeline(
            audio = mp3File,
            tmpWav = decodedTarget,
            decoder = { _, outWav ->
                composer.writeSilenceWav(outWav, 800L)
                outWav
            }
        )
        assertEquals(decodedTarget.absolutePath, mp3Decoded.absolutePath)
        assertTrue(mp3Decoded.exists() && mp3Decoded.length() >= 44L)

        // 3. MP3 解码失败时平滑回退原文件，绝不崩溃
        val m4aFile = File(tempFolder.root, "corrupt_tts.m4a").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val failedTarget = File(tempFolder.root, "failed_decode.wav")
        val fallbackResult = composer.prepareSegmentAudioForWavPipeline(
            audio = m4aFile,
            tmpWav = failedTarget,
            decoder = { _, _ -> throw IllegalStateException("mock codec failure") }
        )
        assertEquals(m4aFile.absolutePath, fallbackResult.absolutePath)
    }

    @Test
    fun probeHasAudioTrack_returnsFalseSafelyForInvalidOrMissingFiles() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val missingFile = File(tempFolder.root, "missing_intro.mp4")
        assertFalse(composer.probeHasAudioTrack(missingFile))

        val dummyFile = File(tempFolder.root, "dummy_outro.mp4").apply { writeBytes(byteArrayOf(0, 0, 0, 16)) }
        assertFalse(composer.probeHasAudioTrack(dummyFile))
    }

    @Test
    fun adaptiveEndCardAndColdOpenCopy_matchLandscapeAndPortraitAspectRatios() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        // 画布尺寸：横屏 1280x720，竖屏 720x1280
        assertEquals(1280 to 720, composer.resolveEndCardCanvasSize(VideoAspectRatio.LANDSCAPE_16_9))
        assertEquals(1280 to 720, composer.resolveEndCardCanvasSize(VideoAspectRatio.CINEMA_21_9))
        assertEquals(720 to 1280, composer.resolveEndCardCanvasSize(VideoAspectRatio.PORTRAIT_9_16))
        assertEquals(1280 to 720, composer.resolveEndCardCanvasSize("16:9"))
        assertEquals(720 to 1280, composer.resolveEndCardCanvasSize("9:16"))

        // 片头副标题文案：横屏不再硬编码“竖屏直拍”
        assertEquals("长篇影视 · 宽屏影院", composer.resolveColdOpenSubtitleText(isLandscape = true))
        assertEquals("高能短剧 · 竖屏直拍", composer.resolveColdOpenSubtitleText(isLandscape = false))
        assertEquals("长篇影视 · 宽屏影院", composer.resolveColdOpenSubtitleText(VideoAspectRatio.LANDSCAPE_16_9.ratio))
        assertEquals("长篇影视 · 宽屏影院", composer.resolveColdOpenSubtitleText(VideoAspectRatio.CINEMA_21_9.ratio))
        assertEquals("高能短剧 · 竖屏直拍", composer.resolveColdOpenSubtitleText(VideoAspectRatio.PORTRAIT_9_16.ratio))

        // 渲染横屏 1280x720 追更尾卡
        val (landW, landH) = composer.resolveEndCardCanvasSize(VideoAspectRatio.LANDSCAPE_16_9)
        val landscapeEndCard = composer.renderCliffhangerEndCardBitmap(
            hookText = "暗潮涌动，真相将在下一章全面揭晓！",
            width = landW,
            height = landH
        )
        try {
            assertEquals(1280, landscapeEndCard.width)
            assertEquals(720, landscapeEndCard.height)
            assertEquals(Bitmap.Config.ARGB_8888, landscapeEndCard.config)
            assertFalse(landscapeEndCard.isRecycled)

            val pixels = IntArray(landscapeEndCard.width * landscapeEndCard.height)
            landscapeEndCard.getPixels(pixels, 0, landscapeEndCard.width, 0, 0, landscapeEndCard.width, landscapeEndCard.height)
            val hasDarkBg = pixels.any { px ->
                Color.alpha(px) > 200 && Color.red(px) < 40 && Color.green(px) < 35 && Color.blue(px) < 40
            }
            val hasGoldAccent = pixels.any { px ->
                Color.alpha(px) > 200 && Color.red(px) >= 210 && Color.green(px) >= 165 && Color.red(px) > Color.blue(px) + 60
            }
            assertTrue("横屏尾卡应包含深色背景像素", hasDarkBg)
            assertTrue("横屏尾卡应包含金色高亮像素", hasGoldAccent)
        } finally {
            landscapeEndCard.recycle()
        }

        // 渲染横竖屏片头标题卡，确认两者均有效且副标题文案差异反映到渲染像素
        val portraitColdOpen = composer.renderColdOpenTitleBitmap("苍穹纪元", isLandscape = false)
        val landscapeColdOpen = composer.renderColdOpenTitleBitmap("苍穹纪元", isLandscape = true)
        try {
            assertEquals(760, portraitColdOpen.width)
            assertEquals(130, portraitColdOpen.height)
            assertEquals(760, landscapeColdOpen.width)
            assertEquals(130, landscapeColdOpen.height)

            val pPixels = IntArray(portraitColdOpen.width * portraitColdOpen.height)
            val lPixels = IntArray(landscapeColdOpen.width * landscapeColdOpen.height)
            portraitColdOpen.getPixels(pPixels, 0, portraitColdOpen.width, 0, 0, portraitColdOpen.width, portraitColdOpen.height)
            landscapeColdOpen.getPixels(lPixels, 0, landscapeColdOpen.width, 0, 0, landscapeColdOpen.width, landscapeColdOpen.height)

            assertTrue(pPixels.any { Color.alpha(it) > 0 })
            assertTrue(lPixels.any { Color.alpha(it) > 0 })
            assertNotEquals(
                "横屏与竖屏片头卡因副标题文案不同应产出不同的位图内容",
                pPixels.contentHashCode(),
                lPixels.contentHashCode()
            )
        } finally {
            portraitColdOpen.recycle()
            landscapeColdOpen.recycle()
        }
    }
}
