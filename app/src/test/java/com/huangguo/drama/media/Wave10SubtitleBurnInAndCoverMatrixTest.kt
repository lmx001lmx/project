package com.huangguo.drama.media

import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Wave10SubtitleBurnInAndCoverMatrixTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun subtitleBurnInConfig_normalizesOutOfRangeAndNonFiniteValues() {
        val clampedHigh = SubtitleBurnInConfig(
            fontScale = 3.0f,
            strokeWidthScale = 5.0f,
            respectVerticalSafeArea = true,
            showSpeakerBadge = false,
            verticalOffsetNdc = 0.9f
        ).normalized()
        assertEquals(1.35f, clampedHigh.fontScale, 1e-4f)
        assertEquals(1.8f, clampedHigh.strokeWidthScale, 1e-4f)
        assertEquals(0.25f, clampedHigh.verticalOffsetNdc, 1e-4f)
        assertFalse(clampedHigh.showSpeakerBadge)

        val clampedLow = SubtitleBurnInConfig(
            fontScale = 0.1f,
            strokeWidthScale = 0.1f,
            verticalOffsetNdc = -0.9f
        ).normalized()
        assertEquals(0.75f, clampedLow.fontScale, 1e-4f)
        assertEquals(0.5f, clampedLow.strokeWidthScale, 1e-4f)
        assertEquals(-0.18f, clampedLow.verticalOffsetNdc, 1e-4f)

        val nonFinite = SubtitleBurnInConfig(
            fontScale = Float.NaN,
            strokeWidthScale = Float.POSITIVE_INFINITY,
            verticalOffsetNdc = Float.NEGATIVE_INFINITY
        ).normalized()
        assertEquals(1.0f, nonFinite.fontScale, 1e-4f)
        assertEquals(1.0f, nonFinite.strokeWidthScale, 1e-4f)
        assertEquals(0f, nonFinite.verticalOffsetNdc, 1e-4f)
    }

    @Test
    fun assStyleConfig_fromBurnInConfig_scalesFontOutlineAndMarginAndExportsValidAss() {
        val base = AssStyleConfig(
            playResX = 1920,
            playResY = 1080,
            fontSize = 52,
            bilingualFontSize = 36,
            outlineWidth = 2.0f,
            marginVOffsetRatio = 0f
        )
        val burnIn = SubtitleBurnInConfig(
            fontScale = 1.25f,
            strokeWidthScale = 1.5f,
            verticalOffsetNdc = 0.20f
        )
        val mapped = AssStyleConfig.fromBurnInConfig(base, burnIn)
        assertEquals(65, mapped.fontSize)
        assertEquals(45, mapped.bilingualFontSize)
        assertEquals(3.0f, mapped.outlineWidth, 1e-4f)
        assertEquals(0.10f, mapped.marginVOffsetRatio, 1e-4f)

        val outFile = File(tempFolder.root, "mapped.ass")
        val shots = listOf(
            makeShot(id = "s1", episodeId = "ep1", index = 1, durationSec = 4)
        )
        AssSubtitleExporter.exportAss(
            episodeTitle = "第1集 测试",
            shots = shots,
            outputFile = outFile,
            config = mapped
        )
        val content = outFile.readText(Charsets.UTF_8)
        assertTrue(content.contains("Style: Dialogue,Noto Sans CJK SC,65,"))
        assertTrue(content.contains(",1,3,1.5,2,96,96,181,1"))
        assertTrue(content.contains("Style: BilingualSub,Noto Sans CJK SC,45,"))
    }

    @Test
    fun transitionDurationPreset_andWatermarkChapterModels_haveExpectedContractValues() {
        assertEquals(3, TransitionDurationPreset.entries.size)
        assertEquals("snappy", TransitionDurationPreset.SNAPPY.id)
        assertEquals(120_000L, TransitionDurationPreset.SNAPPY.halfDurationUs)
        assertEquals("standard", TransitionDurationPreset.STANDARD.id)
        assertEquals(250_000L, TransitionDurationPreset.STANDARD.halfDurationUs)
        assertEquals("cinematic", TransitionDurationPreset.CINEMATIC.id)
        assertEquals(400_000L, TransitionDurationPreset.CINEMATIC.halfDurationUs)
        assertEquals(TransitionDurationPreset.CINEMATIC, TransitionDurationPreset.fromId("CINEMATIC"))
        assertEquals(TransitionDurationPreset.STANDARD, TransitionDurationPreset.fromId("unknown"))

        assertEquals(4, WatermarkCorner.entries.size)
        assertEquals("右下", WatermarkCorner.BOTTOM_RIGHT.label)
        val wm = WatermarkConfig()
        assertEquals("", wm.text)
        assertEquals(WatermarkCorner.BOTTOM_RIGHT, wm.corner)
        assertEquals(0.65f, wm.opacity, 1e-4f)

        val card = ChapterTitleCardConfig()
        assertTrue(card.enabled)
        assertEquals(3_000L, card.displayDurationMs)

        val dummyVideo = File(tempFolder.root, "shot.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val seg = ShotRenderSegment(videoFile = dummyVideo)
        assertEquals(0L, seg.sfxOffsetMs)
        assertEquals(0.85f, seg.sfxGain, 1e-4f)
    }

    @Test
    fun renderFingerprintCache_invalidatesOnBurnInTransitionWatermarkChapterCardAndSfxChanges() {
        val videoFile = File(tempFolder.root, "seg1.mp4").apply { writeBytes(ByteArray(128) { 7 }) }
        val baseSegs = listOf(ShotRenderSegment(videoFile = videoFile, dialogue = "你好", sfxCue = "slap"))

        val baseFp = RenderFingerprintCache.computeFingerprint(segments = baseSegs)
        val sameFp = RenderFingerprintCache.computeFingerprint(segments = baseSegs)
        assertEquals(baseFp, sameFp)

        val burnInFontFp = RenderFingerprintCache.computeFingerprint(
            segments = baseSegs,
            subtitleBurnInConfig = SubtitleBurnInConfig(fontScale = 1.2f)
        )
        assertNotEquals(baseFp, burnInFontFp)

        val burnInBadgeFp = RenderFingerprintCache.computeFingerprint(
            segments = baseSegs,
            subtitleBurnInConfig = SubtitleBurnInConfig(showSpeakerBadge = false)
        )
        assertNotEquals(baseFp, burnInBadgeFp)

        val defaultTransFp = RenderFingerprintCache.computeFingerprint(
            segments = baseSegs,
            defaultTransitionType = "fade_black"
        )
        assertNotEquals(baseFp, defaultTransFp)

        val transPresetFp = RenderFingerprintCache.computeFingerprint(
            segments = baseSegs,
            transitionDurationPresetId = TransitionDurationPreset.CINEMATIC.id
        )
        assertNotEquals(baseFp, transPresetFp)

        val watermarkSigFp = RenderFingerprintCache.computeFingerprint(
            segments = baseSegs,
            watermarkSignature = "Studio|TOP_LEFT|0.80"
        )
        assertNotEquals(baseFp, watermarkSigFp)

        val chapterSigFp = RenderFingerprintCache.computeFingerprint(
            segments = baseSegs,
            chapterCardSignature = "第1章|高能开场|4000"
        )
        assertNotEquals(baseFp, chapterSigFp)

        val sfxOffsetSegs = listOf(
            ShotRenderSegment(videoFile = videoFile, dialogue = "你好", sfxCue = "slap", sfxOffsetMs = 350L)
        )
        assertNotEquals(baseFp, RenderFingerprintCache.computeFingerprint(segments = sfxOffsetSegs))

        val sfxGainSegs = listOf(
            ShotRenderSegment(videoFile = videoFile, dialogue = "你好", sfxCue = "slap", sfxGain = 0.5f)
        )
        assertNotEquals(baseFp, RenderFingerprintCache.computeFingerprint(segments = sfxGainSegs))
    }

    @Test
    fun coverAspectPreset_exposesExactThreeAspectDimensionsAndLabels() {
        assertEquals(3, CoverAspectPreset.entries.size)

        assertEquals("16:9", CoverAspectPreset.LANDSCAPE_16_9.ratio)
        assertEquals(1920, CoverAspectPreset.LANDSCAPE_16_9.width)
        assertEquals(1080, CoverAspectPreset.LANDSCAPE_16_9.height)
        assertEquals("AI影视 · 16:9", CoverAspectPreset.LANDSCAPE_16_9.cornerLabel)

        assertEquals("9:16", CoverAspectPreset.PORTRAIT_9_16.ratio)
        assertEquals(1080, CoverAspectPreset.PORTRAIT_9_16.width)
        assertEquals(1920, CoverAspectPreset.PORTRAIT_9_16.height)
        assertEquals("AI短剧 · 9:16", CoverAspectPreset.PORTRAIT_9_16.cornerLabel)

        assertEquals("3:4", CoverAspectPreset.PORTRAIT_3_4.ratio)
        assertEquals(1080, CoverAspectPreset.PORTRAIT_3_4.width)
        assertEquals(1440, CoverAspectPreset.PORTRAIT_3_4.height)
        assertEquals("AI封面 · 3:4", CoverAspectPreset.PORTRAIT_3_4.cornerLabel)

        assertEquals(CoverAspectPreset.PORTRAIT_3_4, CoverAspectPreset.fromRatio("3:4"))
        assertEquals(CoverAspectPreset.PORTRAIT_9_16, CoverAspectPreset.fromRatio("9:16"))
        assertEquals(CoverAspectPreset.LANDSCAPE_16_9, CoverAspectPreset.fromRatio("16:9"))
    }

    @Test
    fun publishPackageGenerator_prefersNativePreRenderedCoversByAspectBeforeFallbackCrop() {
        val fallbackCover = File(tempFolder.root, "fallback_cover.png").apply {
            writeBytes("FALLBACK-COVER-BYTES".toByteArray(Charsets.UTF_8))
        }
        val native16x9 = File(tempFolder.root, "cover_16x9.png").apply {
            writeBytes("NATIVE-16x9-COVER-BYTES".toByteArray(Charsets.UTF_8))
        }
        val native3x4 = File(tempFolder.root, "cover_3x4.png").apply {
            writeBytes("NATIVE-3x4-COVER-BYTES".toByteArray(Charsets.UTF_8))
        }
        val native9x16 = File(tempFolder.root, "cover_9x16.png").apply {
            writeBytes("NATIVE-9x16-COVER-BYTES".toByteArray(Charsets.UTF_8))
        }

        val coversByAspect = mapOf(
            "16:9" to native16x9,
            "3:4" to native3x4,
            "9:16" to native9x16
        )

        val project = makeProject()
        val episodes = listOf(makeEpisode(id = "ep_1", number = 1, title = "风云初起"))
        val shots = mapOf("ep_1" to listOf(makeShot(id = "s1", episodeId = "ep_1", index = 1, durationSec = 5)))

        // 1. Xiaohongshu (3:4) selects native 3:4 cover verbatim
        val xhsOutDir = File(tempFolder.root, "out_xhs")
        val xhsReq = PublishPackageRequest(
            project = project,
            episodes = episodes,
            shotsByEpisode = shots,
            videoFile = null,
            coverFile = fallbackCover,
            platform = PublishPlatformPreset.XIAOHONGSHU_PORTRAIT
        )
        val xhsResult = PublishPackageGenerator.generatePublishPackage(
            request = xhsReq,
            outputRootDir = xhsOutDir,
            createZip = false,
            coverFilesByAspect = coversByAspect
        )
        val copiedXhsCover = File(xhsResult.packageDir, "cover/cover_3x4.png")
        assertTrue(copiedXhsCover.exists())
        assertArrayEquals(native3x4.readBytes(), copiedXhsCover.readBytes())
        val xhsMeta = Json.parseToJsonElement(xhsResult.metadataJsonFile.readText(Charsets.UTF_8)).jsonObject
        assertEquals("cover_3x4.png", xhsMeta["assets"]?.jsonObject?.get("cover")?.jsonPrimitive?.content)

        // 2. Bilibili (16:10 / 16:9) selects native 16:9 cover verbatim
        val biliOutDir = File(tempFolder.root, "out_bili")
        val biliReq = PublishPackageRequest(
            project = project,
            episodes = episodes,
            shotsByEpisode = shots,
            videoFile = null,
            coverFile = fallbackCover,
            platform = PublishPlatformPreset.BILIBILI_1080P,
            coverFilesByAspect = coversByAspect
        )
        val biliResult = PublishPackageGenerator.generatePublishPackage(
            request = biliReq,
            outputRootDir = biliOutDir,
            createZip = false
        )
        val copiedBiliCover = File(biliResult.packageDir, "cover/cover_16x9.png")
        assertTrue(copiedBiliCover.exists())
        assertArrayEquals(native16x9.readBytes(), copiedBiliCover.readBytes())

        // 3. When only 9:16 is provided for Douyin (3:4 / 9:16), selects native 9:16
        val (douyinResolved, douyinIsNative) = PublishPackageGenerator.resolvePreferredCoverFile(
            platform = PublishPlatformPreset.DOUYIN_VERTICAL,
            fallbackCoverFile = fallbackCover,
            coverFilesByAspect = mapOf("9:16" to native9x16)
        )
        assertNotNull(douyinResolved)
        assertTrue(douyinIsNative)
        assertEquals(native9x16.absolutePath, douyinResolved!!.absolutePath)

        // 4. When no matching aspect exists, falls back to coverFile (isNative = false)
        val (fallbackResolved, fallbackIsNative) = PublishPackageGenerator.resolvePreferredCoverFile(
            platform = PublishPlatformPreset.YOUTUBE_4K_READY,
            fallbackCoverFile = fallbackCover,
            coverFilesByAspect = mapOf("3:4" to native3x4)
        )
        assertNotNull(fallbackResolved)
        assertFalse(fallbackIsNative)
        assertEquals(fallbackCover.absolutePath, fallbackResolved!!.absolutePath)
    }

    private fun makeProject(): DramaProjectEntity = DramaProjectEntity(
        id = "proj_w10",
        title = "长夜破晓",
        genreName = "GOD_OF_WAR",
        logline = "暗夜潜行，终见黎明。",
        visualStyle = "电影写实",
        aspectRatio = "16:9",
        defaultProviderId = "mock_provider",
        coverColorStart = 0xFFFFB800,
        coverColorEnd = 0xFFEA580C,
        isPublishedToTheater = false,
        updatedAt = 1_700_000_000_000L
    )

    private fun makeEpisode(
        id: String,
        number: Int,
        title: String
    ): EpisodeEntity = EpisodeEntity(
        id = id,
        projectId = "proj_w10",
        episodeNumber = number,
        title = title,
        synopsis = "第${number}集剧情简介。",
        hookEnding = "下一秒全场寂静！",
        exportedVideoPath = "",
        exportedAt = 0L
    )

    private fun makeShot(
        id: String,
        episodeId: String,
        index: Int,
        durationSec: Int,
        audioMs: Long = 0L
    ): StoryboardShotEntity = StoryboardShotEntity(
        id = id,
        episodeId = episodeId,
        projectId = "proj_w10",
        shotIndex = index,
        scaleName = "MS",
        cameraMovementName = "PUSH_IN",
        characterIdsJson = "[]",
        visualPrompt = "dramatic scene",
        dialogue = "你终于来了。",
        emotionMood = "tense",
        durationSeconds = durationSec,
        firstFrameUrl = "",
        lastFrameUrl = "",
        providerId = "mock_provider",
        modelName = "mock-v1",
        statusName = "COMPLETED",
        progressPercent = 100,
        remoteTaskId = "",
        remoteVideoUrl = "",
        localVideoPath = "",
        errorMessage = "",
        updatedAt = 1_700_000_000_000L,
        audioDurationMs = audioMs
    )
}
