package com.huangguo.drama.media

import com.huangguo.drama.domain.model.VideoAspectRatio
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Wave-12 媒体合成与拼接稳定性纯 JVM 单元测试：
 * 1. [EpisodeSubtitleWatermarkRenderer] 字幕切拍、时间轴、画幅排版、调色矩阵与淡出数学契约；
 * 2. [EpisodeMediaComposer] 惰性字幕时间窗索引与 IO 线程输出文件落盘契约；
 * 3. [EpisodeVideoAssembler] 混合静音/有声片段音轨策略（含 `forceAudioTrack`）与落盘契约。
 */
class Wave12MediaComposerStabilityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // region EpisodeSubtitleWatermarkRenderer: Color Matrix & Aspect Layout Math

    @Test
    fun buildFilmColorMatrix_returnsValid4x4MatricesForAllPresets() {
        val natural = EpisodeSubtitleWatermarkRenderer.buildFilmColorMatrix(FilmColorGrade.NATURAL)
        assertEquals(16, natural.size)
        assertArrayEquals(
            floatArrayOf(
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                0f, 0f, 0f, 1f
            ),
            natural,
            1e-5f
        )

        val warm = EpisodeSubtitleWatermarkRenderer.buildFilmColorMatrix(FilmColorGrade.WARM_GOLD)
        assertEquals(16, warm.size)
        assertTrue("暖金调色应增强红通道", warm[0] > 1f)
        assertTrue("暖金调色应压低蓝通道", warm[10] < 1f)

        val cold = EpisodeSubtitleWatermarkRenderer.buildFilmColorMatrix(FilmColorGrade.COLD_NOIR)
        assertEquals(16, cold.size)
        assertTrue("冷青调色应压低红通道", cold[0] < 1f)
        assertTrue("冷青调色应增强蓝通道", cold[10] > 1f)

        val cinema = EpisodeSubtitleWatermarkRenderer.buildFilmColorMatrix(FilmColorGrade.CINEMA_CONTRAST)
        assertEquals(16, cinema.size)
        assertTrue("高对比胶片应对角增益 > 1", cinema[0] > 1f && cinema[5] > 1f && cinema[10] > 1f)
    }

    @Test
    fun resolveEndCardCanvasSize_andColdOpenSubtitle_matchPortraitAndLandscapeAspects() {
        assertEquals(720 to 1280, EpisodeSubtitleWatermarkRenderer.resolveEndCardCanvasSize(VideoAspectRatio.PORTRAIT_9_16))
        assertEquals(1280 to 720, EpisodeSubtitleWatermarkRenderer.resolveEndCardCanvasSize(VideoAspectRatio.LANDSCAPE_16_9))
        assertEquals(1280 to 720, EpisodeSubtitleWatermarkRenderer.resolveEndCardCanvasSize(VideoAspectRatio.CINEMA_21_9))

        assertEquals(720 to 1280, EpisodeSubtitleWatermarkRenderer.resolveEndCardCanvasSize("9:16"))
        assertEquals(1280 to 720, EpisodeSubtitleWatermarkRenderer.resolveEndCardCanvasSize("16:9"))
        assertEquals(1280 to 720, EpisodeSubtitleWatermarkRenderer.resolveEndCardCanvasSize("21:9"))

        assertEquals(
            EpisodeSubtitleWatermarkRenderer.PORTRAIT_COLD_OPEN_SUBTITLE,
            EpisodeSubtitleWatermarkRenderer.resolveColdOpenSubtitleText(isLandscape = false)
        )
        assertEquals(
            EpisodeSubtitleWatermarkRenderer.LANDSCAPE_COLD_OPEN_SUBTITLE,
            EpisodeSubtitleWatermarkRenderer.resolveColdOpenSubtitleText(isLandscape = true)
        )
        assertEquals(
            EpisodeSubtitleWatermarkRenderer.PORTRAIT_COLD_OPEN_SUBTITLE,
            EpisodeSubtitleWatermarkRenderer.resolveColdOpenSubtitleText("9:16")
        )
        assertEquals(
            EpisodeSubtitleWatermarkRenderer.LANDSCAPE_COLD_OPEN_SUBTITLE,
            EpisodeSubtitleWatermarkRenderer.resolveColdOpenSubtitleText("16:9")
        )
    }

    @Test
    fun computeSubtitleOverlayScale_scalesProportionallyAndClampsSafely() {
        assertEquals(1.0f, EpisodeSubtitleWatermarkRenderer.computeSubtitleOverlayScale(0, 1080), 1e-4f)
        assertEquals(1.0f, EpisodeSubtitleWatermarkRenderer.computeSubtitleOverlayScale(-100, 1080), 1e-4f)
        assertEquals(1.0f, EpisodeSubtitleWatermarkRenderer.computeSubtitleOverlayScale(1080, 1080), 1e-4f)
        assertEquals(1.0f, EpisodeSubtitleWatermarkRenderer.computeSubtitleOverlayScale(1920, 1080), 1e-4f)
        assertEquals(0.5f, EpisodeSubtitleWatermarkRenderer.computeSubtitleOverlayScale(540, 1080), 1e-4f)
        assertEquals(0.35f, EpisodeSubtitleWatermarkRenderer.computeSubtitleOverlayScale(100, 1080), 1e-4f)
        assertEquals(1.0f, EpisodeSubtitleWatermarkRenderer.computeSubtitleOverlayScale(720, 0), 1e-4f)
    }

    @Test
    fun resolveSubtitleAnchorY_respectsSafeAreaAspectAndClampedOffsets() {
        val portraitSafe = EpisodeSubtitleWatermarkRenderer.resolveSubtitleAnchorY(true)
        val portraitDefault = EpisodeSubtitleWatermarkRenderer.resolveSubtitleAnchorY(false)
        assertTrue("安全区锚点应高于默认底部锚点", portraitSafe > portraitDefault)

        val landscapeY = EpisodeSubtitleWatermarkRenderer.resolveSubtitleAnchorY(
            respectVerticalSafeArea = true,
            aspectRatio = "16:9",
            verticalOffsetNdc = 0f
        )
        assertTrue("横屏字幕应贴近底部", landscapeY < portraitSafe)

        val offsetUp = EpisodeSubtitleWatermarkRenderer.resolveSubtitleAnchorY(
            respectVerticalSafeArea = true,
            aspectRatio = "9:16",
            verticalOffsetNdc = 0.15f
        )
        assertEquals(portraitSafe + 0.15f, offsetUp, 1e-4f)

        val clampedHigh = EpisodeSubtitleWatermarkRenderer.resolveSubtitleAnchorY(
            respectVerticalSafeArea = true,
            aspectRatio = "9:16",
            verticalOffsetNdc = 10f
        )
        assertEquals(portraitSafe + 0.25f, clampedHigh, 1e-4f)

        val nonFinite = EpisodeSubtitleWatermarkRenderer.resolveSubtitleAnchorY(
            respectVerticalSafeArea = true,
            aspectRatio = "9:16",
            verticalOffsetNdc = Float.NaN
        )
        assertEquals(portraitSafe, nonFinite, 1e-4f)
    }

    @Test
    fun resolveWatermarkAnchors_mapsAllFourCornersConsistently() {
        val tl = EpisodeSubtitleWatermarkRenderer.resolveWatermarkAnchors(WatermarkCorner.TOP_LEFT)
        val tr = EpisodeSubtitleWatermarkRenderer.resolveWatermarkAnchors(WatermarkCorner.TOP_RIGHT)
        val bl = EpisodeSubtitleWatermarkRenderer.resolveWatermarkAnchors(WatermarkCorner.BOTTOM_LEFT)
        val br = EpisodeSubtitleWatermarkRenderer.resolveWatermarkAnchors(WatermarkCorner.BOTTOM_RIGHT)

        assertTrue(tl.first.first < 0f && tl.first.second > 0f && tl.second.first < 0f && tl.second.second > 0f)
        assertTrue(tr.first.first > 0f && tr.first.second > 0f && tr.second.first > 0f && tr.second.second > 0f)
        assertTrue(bl.first.first < 0f && bl.first.second < 0f && bl.second.first < 0f && bl.second.second < 0f)
        assertTrue(br.first.first > 0f && br.first.second < 0f && br.second.first > 0f && br.second.second < 0f)
    }

    @Test
    fun computeChapterCardAlpha_andSmoothstep_behaveMonotonicallyAcrossBoundaries() {
        assertEquals(0f, EpisodeSubtitleWatermarkRenderer.smoothstep(0f, 1f, -0.5f), 1e-5f)
        assertEquals(0f, EpisodeSubtitleWatermarkRenderer.smoothstep(0f, 1f, 0f), 1e-5f)
        assertEquals(0.5f, EpisodeSubtitleWatermarkRenderer.smoothstep(0f, 1f, 0.5f), 1e-5f)
        assertEquals(1f, EpisodeSubtitleWatermarkRenderer.smoothstep(0f, 1f, 1f), 1e-5f)
        assertEquals(1f, EpisodeSubtitleWatermarkRenderer.smoothstep(0f, 1f, 2f), 1e-5f)
        assertEquals(1f, EpisodeSubtitleWatermarkRenderer.smoothstep(1f, 1f, 1f), 1e-5f)
        assertEquals(0f, EpisodeSubtitleWatermarkRenderer.smoothstep(1f, 1f, 0.5f), 1e-5f)

        assertEquals(0f, EpisodeSubtitleWatermarkRenderer.computeChapterCardAlpha(-1L, 3000L), 1e-5f)
        assertEquals(1f, EpisodeSubtitleWatermarkRenderer.computeChapterCardAlpha(0L, 3000L), 1e-5f)
        assertEquals(1f, EpisodeSubtitleWatermarkRenderer.computeChapterCardAlpha(2_500_000L, 3000L), 1e-5f)
        val midFade = EpisodeSubtitleWatermarkRenderer.computeChapterCardAlpha(2_800_000L, 3000L)
        assertTrue("淡出中段透明度应在 (0, 1) 内: $midFade", midFade > 0f && midFade < 1f)
        assertEquals(0f, EpisodeSubtitleWatermarkRenderer.computeChapterCardAlpha(3_000_000L, 3000L), 1e-5f)
        assertEquals(0f, EpisodeSubtitleWatermarkRenderer.computeChapterCardAlpha(5_000_000L, 3000L), 1e-5f)
    }

    @Test
    fun computeFittedVideoBounds_computesExactLetterboxAndPillarboxRegions() {
        // 16:9 -> 9:16 (letterbox: full width, centered vertical bars)
        val letterbox = EpisodeSubtitleWatermarkRenderer.computeFittedVideoBounds(1920, 1080, 1080, 1920)
        assertEquals(0f, letterbox.left, 1e-3f)
        assertEquals(1080f, letterbox.right, 1e-3f)
        assertEquals(607.5f, letterbox.height, 1e-2f)
        assertEquals(656.25f, letterbox.top, 1e-2f)
        assertEquals(1920f - 656.25f, letterbox.bottom, 1e-2f)

        // 9:16 -> 16:9 (pillarbox: full height, centered horizontal bars)
        val pillarbox = EpisodeSubtitleWatermarkRenderer.computeFittedVideoBounds(1080, 1920, 1920, 1080)
        assertEquals(0f, pillarbox.top, 1e-3f)
        assertEquals(1080f, pillarbox.bottom, 1e-3f)
        assertEquals(607.5f, pillarbox.width, 1e-2f)
        assertEquals(656.25f, pillarbox.left, 1e-2f)

        // Same aspect -> exact fill
        val exact = EpisodeSubtitleWatermarkRenderer.computeFittedVideoBounds(1280, 720, 1920, 1080)
        assertEquals(0f, exact.left, 1e-3f)
        assertEquals(0f, exact.top, 1e-3f)
        assertEquals(1920f, exact.right, 1e-3f)
        assertEquals(1080f, exact.bottom, 1e-3f)
    }

    @Test
    fun splitDialogueIntoSubtitleBeats_andBuildSegmentSubtitleCues_preserveContiguousTimeline() {
        assertTrue(EpisodeSubtitleWatermarkRenderer.splitDialogueIntoSubtitleBeats("   ", 3000L).isEmpty())

        val single = EpisodeSubtitleWatermarkRenderer.splitDialogueIntoSubtitleBeats("「你终于来了」", 2400L)
        assertEquals(1, single.size)
        assertEquals("你终于来了", single.first().first)
        assertEquals(0L, single.first().second)
        assertEquals(2400L, single.first().third)

        val multi = EpisodeSubtitleWatermarkRenderer.splitDialogueIntoSubtitleBeats(
            "你以为这样就能赢吗？别天真了！真正的底牌现在才揭晓。",
            6000L
        )
        assertTrue("长对白应切分为多拍", multi.size >= 2)
        assertEquals(0L, multi.first().second)
        assertEquals(6000L, multi.last().third)
        for (i in multi.indices) {
            assertTrue("每拍时长应非负", multi[i].third >= multi[i].second)
            if (i > 0) {
                assertEquals("相邻字幕拍时间轴应无缝衔接", multi[i - 1].third, multi[i].second)
            }
        }

        val combined = EpisodeSubtitleWatermarkRenderer.buildSegmentSubtitleCues(
            narration = "暴雨倾盆的午夜，大厅灯光骤灭。",
            dialogue = "「站住，别动！」",
            durationMs = 5000L
        )
        assertTrue(combined.size >= 2)
        assertTrue("前段应标记为旁白", combined.first().isNarration)
        assertFalse("后段应标记为对白", combined.last().isNarration)
        assertEquals(0L, combined.first().startMs)
        assertEquals(5000L, combined.last().endMs)
        for (i in 1 until combined.size) {
            assertTrue("字幕 cue 起点应单调不减", combined[i].startMs >= combined[i - 1].endMs)
        }
    }

    // endregion

    // region EpisodeMediaComposer: Lazy Subtitle Cue Index & IO Finalization Contracts

    @Test
    fun resolveSubtitleCueIndex_handlesSingleMultiNegativeAndPastEndTimestamps() {
        val cues = listOf(
            EpisodeMediaComposer.TimedSubtitleCue("第一句", 0L, 1500L, isNarration = true),
            EpisodeMediaComposer.TimedSubtitleCue("第二句", 1500L, 3200L, isNarration = false),
            EpisodeMediaComposer.TimedSubtitleCue("第三句", 3200L, 5000L, isNarration = false)
        )
        assertEquals(0, EpisodeMediaComposer.resolveSubtitleCueIndex(cues, -500_000L))
        assertEquals(0, EpisodeMediaComposer.resolveSubtitleCueIndex(cues, 0L))
        assertEquals(0, EpisodeMediaComposer.resolveSubtitleCueIndex(cues, 1_499_999L))
        assertEquals(1, EpisodeMediaComposer.resolveSubtitleCueIndex(cues, 1_500_000L))
        assertEquals(1, EpisodeMediaComposer.resolveSubtitleCueIndex(cues, 3_199_999L))
        assertEquals(2, EpisodeMediaComposer.resolveSubtitleCueIndex(cues, 3_200_000L))
        assertEquals(2, EpisodeMediaComposer.resolveSubtitleCueIndex(cues, 5_000_000L))
        assertEquals(2, EpisodeMediaComposer.resolveSubtitleCueIndex(cues, 9_999_999L))

        val single = listOf(EpisodeMediaComposer.TimedSubtitleCue("唯一一句", 0L, 4000L, isNarration = false))
        assertEquals(0, EpisodeMediaComposer.resolveSubtitleCueIndex(single, 2_000_000L))
    }

    @Test
    fun composerFinalizeOutputFile_supportsFastRenameCopyFallbackAndErrorCleanup() {
        // 1. Fast rename path
        val tmp1 = File(tempFolder.root, ".tmp_compose_1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val out1 = File(tempFolder.root, "episode_1.mp4")
        val res1 = EpisodeMediaComposer.finalizeOutputFile(tmp1, out1)
        assertEquals(out1.absolutePath, res1.absolutePath)
        assertTrue(out1.exists())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), out1.readBytes())
        assertFalse(tmp1.exists())

        // 2. Fallback copyTo path (simulates cross-filesystem renameTo failure)
        val tmp2 = File(tempFolder.root, ".tmp_compose_2.mp4").apply { writeBytes(byteArrayOf(9, 8, 7, 6, 5)) }
        val out2 = File(tempFolder.root, "nested/episode_2.mp4")
        val res2 = EpisodeMediaComposer.finalizeOutputFile(
            workingOutputFile = tmp2,
            outputFile = out2,
            renameAction = { _, _ -> false }
        )
        assertEquals(out2.absolutePath, res2.absolutePath)
        assertTrue(out2.exists())
        assertArrayEquals(byteArrayOf(9, 8, 7, 6, 5), out2.readBytes())
        assertFalse("copyTo 回退完成后应清理临时文件", tmp2.exists())

        // 3. Empty working file fails and cleans up temp file
        val emptyTmp = File(tempFolder.root, ".tmp_compose_empty.mp4").apply { writeBytes(ByteArray(0)) }
        val out3 = File(tempFolder.root, "episode_3.mp4")
        try {
            EpisodeMediaComposer.finalizeOutputFile(emptyTmp, out3, missingErrorPrefix = "视频合成输出文件缺失或为空")
            fail("空临时文件应抛出 IllegalStateException")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("视频合成输出文件缺失或为空"))
        }
        assertFalse("失败后应删除空临时文件", emptyTmp.exists())
    }

    // endregion

    // region EpisodeVideoAssembler: Mixed Audio Force-Track Policy & IO Finalization

    @Test
    fun assemblerAudioTrackMergePolicy_forcesAudioTrackWhenFirstSegmentSilentAndLaterVoiced() {
        val mixedSilentFirst = EpisodeVideoAssembler.unifyVideoSpecs(
            listOf(
                VideoFileSpec(width = 1080, height = 1920, fps = 30, hasAudio = false),
                VideoFileSpec(width = 1080, height = 1920, fps = 30, hasAudio = true, audioSampleRate = 48000, audioChannelCount = 2),
                VideoFileSpec(width = 1080, height = 1920, fps = 30, hasAudio = false)
            )
        )
        assertTrue(mixedSilentFirst.anyHasAudio)
        assertFalse(mixedSilentFirst.allHaveAudio)
        assertTrue(mixedSilentFirst.hasHeterogeneousAudio)

        val policy = EpisodeVideoAssembler.resolveAudioTrackMergePolicy(mixedSilentFirst)
        assertFalse("存在有声片段时不得移除音轨", policy.removeAudioOnItems)
        assertTrue("首段静音且后续有声时必须开启 forceAudioTrack 防止 Media3 丢弃音轨", policy.forceAudioTrack)
        assertFalse("混合静音/有声异构片段应关闭 transmuxAudio 统一重编码", policy.transmuxAudio)
    }

    @Test
    fun assemblerAudioTrackMergePolicy_handlesAllSilentAndHomogeneousOrHeterogeneousVoiced() {
        val allSilent = EpisodeVideoAssembler.unifyVideoSpecs(
            listOf(
                VideoFileSpec(1280, 720, 24, hasAudio = false),
                VideoFileSpec(1280, 720, 24, hasAudio = false)
            )
        )
        val silentPolicy = EpisodeVideoAssembler.resolveAudioTrackMergePolicy(allSilent)
        assertTrue(silentPolicy.removeAudioOnItems)
        assertFalse(silentPolicy.forceAudioTrack)
        assertTrue(silentPolicy.transmuxAudio)

        val homogeneousVoiced = EpisodeVideoAssembler.unifyVideoSpecs(
            listOf(
                VideoFileSpec(1280, 720, 30, hasAudio = true, audioSampleRate = 44100, audioChannelCount = 2),
                VideoFileSpec(1280, 720, 30, hasAudio = true, audioSampleRate = 44100, audioChannelCount = 2)
            )
        )
        val homoPolicy = EpisodeVideoAssembler.resolveAudioTrackMergePolicy(homogeneousVoiced)
        assertFalse(homoPolicy.removeAudioOnItems)
        assertFalse(homoPolicy.forceAudioTrack)
        assertTrue(homoPolicy.transmuxAudio)

        val heteroSampleRate = EpisodeVideoAssembler.unifyVideoSpecs(
            listOf(
                VideoFileSpec(1280, 720, 30, hasAudio = true, audioSampleRate = 44100, audioChannelCount = 1),
                VideoFileSpec(1280, 720, 30, hasAudio = true, audioSampleRate = 48000, audioChannelCount = 2)
            )
        )
        val heteroPolicy = EpisodeVideoAssembler.resolveAudioTrackMergePolicy(heteroSampleRate)
        assertFalse(heteroPolicy.removeAudioOnItems)
        assertFalse(heteroPolicy.forceAudioTrack)
        assertFalse(heteroPolicy.transmuxAudio)
    }

    @Test
    fun assemblerUnifyVideoSpecs_picksMajorityResolutionMinFpsAndHandlesEmpty() {
        val empty = EpisodeVideoAssembler.unifyVideoSpecs(emptyList())
        assertEquals(DeviceCodecDiagnostics.FALLBACK_SAFE_WIDTH, empty.targetWidth)
        assertEquals(DeviceCodecDiagnostics.FALLBACK_SAFE_HEIGHT, empty.targetHeight)
        assertEquals(DeviceCodecDiagnostics.FALLBACK_SAFE_FPS, empty.targetFps)
        assertFalse(empty.anyHasAudio)

        val mixed = EpisodeVideoAssembler.unifyVideoSpecs(
            listOf(
                VideoFileSpec(720, 1280, 30, hasAudio = false),
                VideoFileSpec(1080, 1920, 24, hasAudio = true),
                VideoFileSpec(1080, 1920, 60, hasAudio = true)
            )
        )
        assertTrue(mixed.hasHeterogeneousResolution)
        assertTrue(mixed.hasHeterogeneousFps)
        assertTrue(mixed.requiresVideoNormalization)
        assertEquals(1080, mixed.targetWidth)
        assertEquals(1920, mixed.targetHeight)
        assertEquals(24, mixed.targetFps)
    }

    @Test
    fun assemblerFinalizeMergedOutputFile_andSanitizeDisplayName_behaveSafely() {
        val tmp = File(tempFolder.root, ".tmp_merge_1.mp4").apply { writeBytes("MP4DATA".toByteArray()) }
        val out = File(tempFolder.root, "merged_ep.mp4")
        val finalized = EpisodeVideoAssembler.finalizeMergedOutputFile(
            workingOutputFile = tmp,
            outputFile = out,
            renameAction = { _, _ -> false }
        )
        assertEquals(out.absolutePath, finalized.absolutePath)
        assertEquals("MP4DATA", out.readText())
        assertFalse(tmp.exists())

        assertEquals("第1集_高能开场", EpisodeVideoAssembler.sanitizeDisplayName("  第1集 / 高能开场.mp4  "))
        assertFalse(EpisodeVideoAssembler.sanitizeDisplayName("../evil:name?.MP4").contains(".."))
        assertTrue(EpisodeVideoAssembler.sanitizeDisplayName("   ").startsWith("Huangguo_"))
    }

    // endregion
}
