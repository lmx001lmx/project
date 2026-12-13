package com.huangguo.drama.media

import android.content.Context
import android.graphics.Color
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FinishingAndVoicePreviewRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun shortWatermarkPaintsAtTheRequestedSideOfTheOverlay() {
        for (corner in WatermarkCorner.entries) {
            val bitmap = EpisodeSubtitleWatermarkRenderer.renderWatermarkBitmap("A", corner)
            try {
                val left = corner == WatermarkCorner.TOP_LEFT || corner == WatermarkCorner.BOTTOM_LEFT
                val center = bitmap.height / 2
                assertEquals(left, Color.alpha(bitmap.getPixel(12, center)) > 0)
                assertEquals(!left, Color.alpha(bitmap.getPixel(bitmap.width - 12, center)) > 0)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test fun composerRecognizesCachedOutputWithAdvancedFinishingOptions() = runTest {
        val video = temp.newFile("shot.mp4").apply { writeBytes(byteArrayOf(1, 2)) }
        val segments = listOf(ShotRenderSegment(videoFile = video, dialogue = "测试"))
        val subtitles = SubtitleBurnInConfig(fontScale = 1.2f, showSpeakerBadge = false, verticalOffsetNdc = 0.1f)
        val watermark = WatermarkConfig("样片", WatermarkCorner.TOP_LEFT, 0.5f)
        val preset = TransitionDurationPreset.CINEMATIC
        val output = temp.newFile("rendered.mp4").apply { writeBytes(byteArrayOf(3, 4)) }
        val key = RenderFingerprintCache.computeFingerprint(
            segments = segments, subtitleBurnInConfig = subtitles, transitionDurationPresetId = preset.id,
            watermarkText = watermark.text, watermarkSignature = EpisodeMediaComposer.buildWatermarkSignature(
                watermark.text, watermark.corner, watermark.opacity
            )
        )
        assertTrue(RenderFingerprintCache.recordRenderedOutput(key, output))
        val progress = mutableListOf<Int>()
        val composer = EpisodeMediaComposer(ApplicationProvider.getApplicationContext<Context>())
        val result = composer.composeEpisode(
            segments = segments, outputFile = output, reuseCachedIfUnchanged = true,
            subtitleBurnInConfig = subtitles, transitionDurationPreset = preset,
            watermarkConfig = watermark, onProgress = { progress += it }
        )
        assertEquals(output, result)
        assertEquals(listOf(100), progress)
        assertTrue(result.readBytes().contentEquals(byteArrayOf(3, 4)))
    }

    @Test fun narratorPreviewReportsEmptyAndUnavailableSpeechInsteadOfClaimingSuccess() {
        val helper = DramaTtsHelper(ApplicationProvider.getApplicationContext<Context>())
        helper.release()
        assertTrue(helper.previewNarratorVoice("「\u200B」", "zh_male_calm").contains("没有可试听"))
        assertTrue(helper.previewNarratorVoice("示例旁白", "zh_male_calm").contains("尚不可用"))
    }
}
