package com.huangguo.drama.media

import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.InlineCinemaPreviewPlayer
import com.huangguo.drama.ui.workbench.PreviewClip
import com.huangguo.drama.ui.workbench.VisualTimelineCard
import com.huangguo.drama.ui.workbench.formatPlayerTimeMmSs
import com.huangguo.drama.ui.workbench.resolvePreviewAudioTiming
import com.huangguo.drama.ui.workbench.resolvePreviewBgmGain
import com.huangguo.drama.ui.workbench.formatTimelineDurationMmSs
import com.huangguo.drama.ui.workbench.shotBlockWidth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class MultiChapterJianyingWatermarkAndPlayerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private val pngSignature = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun exportQualityPresetAndComposerWatermarkAndBackwardCompatWork() = runTest {
        assertEquals("720p", ExportQualityPreset.DRAFT_720P.id)
        assertEquals("720p 快速审片", ExportQualityPreset.DRAFT_720P.label)
        assertEquals(720, ExportQualityPreset.DRAFT_720P.targetShortSide)

        assertEquals("1080p", ExportQualityPreset.CINEMA_1080P.id)
        assertEquals("1080p 电影正式版", ExportQualityPreset.CINEMA_1080P.label)
        assertEquals(1080, ExportQualityPreset.CINEMA_1080P.targetShortSide)

        assertEquals(ExportQualityPreset.DRAFT_720P, ExportQualityPreset.fromId("720p"))
        assertEquals(ExportQualityPreset.CINEMA_1080P, ExportQualityPreset.fromId("1080p"))
        assertEquals(ExportQualityPreset.CINEMA_1080P, ExportQualityPreset.fromId("unknown"))

        val composer = EpisodeMediaComposer(RuntimeEnvironment.getApplication())

        // Quality preset resolution calculations across aspect ratios
        assertEquals(
            1280 to 720,
            composer.resolveTargetResolution(VideoAspectRatio.LANDSCAPE_16_9.ratio, ExportQualityPreset.DRAFT_720P)
        )
        assertEquals(
            1920 to 1080,
            composer.resolveTargetResolution(VideoAspectRatio.LANDSCAPE_16_9.ratio, ExportQualityPreset.CINEMA_1080P)
        )
        assertEquals(
            1680 to 720,
            composer.resolveTargetResolution(VideoAspectRatio.CINEMA_21_9.ratio, ExportQualityPreset.DRAFT_720P)
        )
        assertEquals(
            2560 to 1080,
            composer.resolveTargetResolution(VideoAspectRatio.CINEMA_21_9.ratio, ExportQualityPreset.CINEMA_1080P)
        )
        assertEquals(
            720 to 1280,
            composer.resolveTargetResolution(VideoAspectRatio.PORTRAIT_9_16.ratio, ExportQualityPreset.DRAFT_720P)
        )
        assertEquals(
            1080 to 1920,
            composer.resolveTargetResolution(VideoAspectRatio.PORTRAIT_9_16.ratio, ExportQualityPreset.CINEMA_1080P)
        )

        // Watermark bitmap rendering (Robolectric legacy Canvas does not rasterize pixels to getPixel)
        val watermarkBitmap = composer.renderWatermarkBitmap("原著影视化 · 审片水印")
        try {
            assertTrue(watermarkBitmap.width > 0)
            assertTrue(watermarkBitmap.height > 0)
            assertEquals(android.graphics.Bitmap.Config.ARGB_8888, watermarkBitmap.config)
            assertTrue(!watermarkBitmap.isRecycled)
        } finally {
            watermarkBitmap.recycle()
        }

        // Cold open empty title fallback ("原著影视化") renders cleanly
        val coldOpenBitmap = composer.renderColdOpenTitleBitmap("   ")
        try {
            assertTrue(coldOpenBitmap.width > 0 && coldOpenBitmap.height > 0)
        } finally {
            coldOpenBitmap.recycle()
        }

        // Backward-compatible single-clip short-path copy with explicit new default parameters
        val sourceMp4 = tempFolder.newFile("single_clip.mp4").apply {
            writeBytes(ByteArray(2048) { (it % 127).toByte() })
        }
        val outputMp4 = File(tempFolder.newFolder("short_path_out"), "composed.mp4")
        val progressValues = mutableListOf<Int>()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val result = try {
            composer.composeEpisode(
                segments = listOf(ShotRenderSegment(videoFile = sourceMp4, durationMs = 4000L)),
                outputFile = outputMp4,
                burnSubtitles = false,
                watermarkText = "",
                qualityPreset = ExportQualityPreset.CINEMA_1080P,
                introVideoFile = null,
                outroVideoFile = null,
                onProgress = { progressValues += it }
            )
        } finally {
            Dispatchers.resetMain()
        }
        assertEquals(outputMp4.canonicalFile, result.canonicalFile)
        assertTrue(outputMp4.exists() && outputMp4.length() == sourceMp4.length())
        assertEquals(100, progressValues.lastOrNull())
    }

    @Test
    fun exportMultiChapterJianyingDraftCreatesValidZipWithContinuousTimelineAndMarkers() {
        val mediaDir = tempFolder.newFolder("source_media")
        val v1 = File(mediaDir, "ch1_s1.mp4").apply { writeBytes(ByteArray(1024) { 1 }) }
        val a1 = File(mediaDir, "ch1_s1.mp3").apply { writeBytes(ByteArray(512) { 2 }) }
        val v2 = File(mediaDir, "ch2_s1.mp4").apply { writeBytes(ByteArray(1024) { 3 }) }
        val v3 = File(mediaDir, "ch2_s2.mp4").apply { writeBytes(ByteArray(1024) { 4 }) }

        val project = DramaProject(
            id = "proj_multi_1",
            title = "风雪长安录",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "少年入长安，步步惊心",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio
        )
        val characters = listOf(
            CharacterAsset(
                id = "char_gu",
                projectId = project.id,
                name = "顾清晏",
                roleTag = "男主",
                appearancePrompt = "剑眉星目",
                wardrobePrompt = "玄色披风"
            )
        )
        val ep1 = Episode(
            id = "ep_ch_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "雪夜入城",
            synopsis = "第一章"
        )
        val ep2 = Episode(
            id = "ep_ch_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "暗阁密令",
            synopsis = "第二章"
        )
        val ch1Shots = listOf(
            StoryboardShot(
                id = "s_1_1",
                episodeId = ep1.id,
                projectId = project.id,
                shotIndex = 1,
                characterIds = listOf("char_gu"),
                visualPrompt = "风雪城门特写",
                dialogue = "今夜必须进城。",
                narration = "大雪封城，城头灯火微弱。",
                durationSeconds = 5,
                localVideoPath = v1.absolutePath,
                localAudioPath = a1.absolutePath,
                audioDurationMs = 4500L
            )
        )
        val ch2Shots = listOf(
            StoryboardShot(
                id = "s_2_1",
                episodeId = ep2.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "密室烛火摇曳",
                dialogue = "密令就在这里。",
                durationSeconds = 4,
                localVideoPath = v2.absolutePath
            ),
            StoryboardShot(
                id = "s_2_2",
                episodeId = ep2.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "拔剑对峙",
                dialogue = "退后！",
                durationSeconds = 6,
                localVideoPath = v3.absolutePath
            )
        )

        val outDir = tempFolder.newFolder("multi_draft_out")
        val outputZip = File(outDir, "multi_chapters_draft.zip")
        val exporter = JianyingDraftExporter()
        val exported = exporter.exportMultiChapterJianyingDraft(
            project = project,
            chapters = listOf(ep1 to ch1Shots, ep2 to ch2Shots),
            outputZipFile = outputZip,
            characters = characters
        )

        assertEquals(outputZip.canonicalFile, exported.canonicalFile)
        assertTrue(outputZip.exists() && outputZip.length() > 200L)
        val leftoverTmp = outDir.listFiles()?.filter { it.name.endsWith(".tmp") || it.isDirectory }.orEmpty()
        assertTrue("No temporary .tmp files or staging dirs should remain", leftoverTmp.isEmpty())

        ZipFile(outputZip).use { zip ->
            val contentEntry = zip.getEntry("draft_content.json")
            val metaEntry = zip.getEntry("draft_meta_info.json")
            assertNotNull("draft_content.json should exist in zip", contentEntry)
            assertNotNull("draft_meta_info.json should exist in zip", metaEntry)

            val contentJson = Json.parseToJsonElement(
                zip.getInputStream(contentEntry).bufferedReader(Charsets.UTF_8).readText()
            ).jsonObject

            // Total duration: 5s + 4s + 6s = 15s = 15_000_000us
            assertEquals(15_000_000L, contentJson["duration"]!!.jsonPrimitive.long)

            val markers = contentJson["markers"]!!.jsonArray
            assertEquals(2, markers.size)
            assertEquals(0L, markers[0].jsonObject["start"]!!.jsonPrimitive.long)
            assertEquals(5_000_000L, markers[0].jsonObject["duration"]!!.jsonPrimitive.long)
            assertEquals("雪夜入城", markers[0].jsonObject["title"]!!.jsonPrimitive.content)

            assertEquals(5_000_000L, markers[1].jsonObject["start"]!!.jsonPrimitive.long)
            assertEquals(10_000_000L, markers[1].jsonObject["duration"]!!.jsonPrimitive.long)
            assertEquals("暗阁密令", markers[1].jsonObject["title"]!!.jsonPrimitive.content)

            val tracks = contentJson["tracks"]!!.jsonArray
            val videoTrack = tracks.first { it.jsonObject["id"]!!.jsonPrimitive.content == "track_video_0" }.jsonObject
            val videoSegments = videoTrack["segments"]!!.jsonArray
            assertEquals(3, videoSegments.size)
            assertEquals(0L, videoSegments[0].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
            assertEquals(5_000_000L, videoSegments[1].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
            assertEquals(9_000_000L, videoSegments[2].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)

            val audioTrack = tracks.first { it.jsonObject["id"]!!.jsonPrimitive.content == "track_audio_0" }.jsonObject
            assertEquals(1, audioTrack["segments"]!!.jsonArray.size)

            val textTrack = tracks.first { it.jsonObject["id"]!!.jsonPrimitive.content == "track_text_0" }.jsonObject
            // ch1 shot1 has narration+dialogue (2 segments), ch2 has 2 dialogue segments => 4 total
            assertEquals(4, textTrack["segments"]!!.jsonArray.size)

            val textMaterials = contentJson["materials"]!!.jsonObject["texts"]!!.jsonArray
            val hasSpeakerPrefixedDialogue = textMaterials.any {
                it.jsonObject["content"]!!.jsonPrimitive.content.contains("顾清晏：今夜必须进城。")
            }
            assertTrue("Character speaker prefix should be included in dialogue material", hasSpeakerPrefixedDialogue)
        }
    }

    @Test
    fun dramaCoverPosterGeneratorSupportsCustomTitleSubtitleAndBadgeAt1920x1080() {
        val outDir = tempFolder.newFolder("custom_posters")
        val project = DramaProject(
            id = "proj_cover_custom",
            title = "默认片名",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "千里赴约，真相浮现",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio
        )
        val episode = Episode(
            id = "ep_cover_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "默认副标题",
            synopsis = "简介",
            hookEnding = "长篇电影感合集震撼上线"
        )
        val outFile = File(outDir, "collection_cover_16_9.png")
        val generated = DramaCoverPosterGenerator.generateCoverPoster(
            project = project,
            episode = episode,
            outputFile = outFile,
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            customTitle = "雪夜长安 · 第一季合集",
            customSubtitle = "第1~6章 电影级连播典藏版",
            badgeText = "原著影视化 · 典藏合集"
        )

        assertEquals(outFile.canonicalFile, generated.canonicalFile)
        assertTrue(outFile.exists() && outFile.length() > 100L)
        assertArrayEquals(pngSignature, outFile.readBytes().copyOfRange(0, 8))

        val decoded = BitmapFactory.decodeFile(outFile.absolutePath)
        assertNotNull(decoded)
        try {
            assertEquals(1920, decoded!!.width)
            assertEquals(1080, decoded.height)
        } finally {
            decoded?.recycle()
        }

        val leftoverTmp = outDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("No temporary .tmp files should remain", leftoverTmp.isEmpty())
    }

    @Test
    fun inlineCinemaPreviewPlayerRendersSeekTimeAndSpeedControlsInRobolectric() {
        assertEquals("00:00", formatPlayerTimeMmSs(0L))
        assertEquals("00:05", formatPlayerTimeMmSs(5_000L))
        assertEquals("02:05", formatPlayerTimeMmSs(125_400L))

        val localMp4 = tempFolder.newFile("cinema_speed_test.mp4").apply {
            writeBytes(ByteArray(4096) { 0x2A })
        }

        composeRule.setContent {
            HuangguoTheme {
                InlineCinemaPreviewPlayer(
                    videoPath = localMp4.absolutePath,
                    aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
                    title = "合集审片测试"
                )
            }
        }

        composeRule.onNodeWithText("00:00.000 / 00:00").assertIsDisplayed()
        composeRule.onNodeWithText("-5s").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("+5s").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("0.75x").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("1.5x").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("2.0x").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("1.0x").assertIsDisplayed().performClick()
    }

    @Test
    fun previewAudioTimingHonorsTrimOffsetAndPadsShortVoiceWithSilence() {
        val voice = tempFolder.newFile("preview_voice.wav").apply {
            writeBytes(ByteArray(128) { 0x01 })
        }
        val baseClip = PreviewClip(
            shotId = "shot_preview_timing",
            shotNumber = 1,
            videoPath = "video.mp4",
            audioPath = voice.absolutePath,
            trimStartMs = 1_000L,
            trimEndMs = 6_000L,
            durationMs = 8_000L,
            audioDurationMs = 7_000L
        )

        val delayed = resolvePreviewAudioTiming(baseClip.copy(audioOffsetMs = 500L))
        assertTrue(delayed.hasVoiceAudio)
        assertEquals(500L, delayed.leadingSilenceMs)
        assertEquals(0L, delayed.audioStartMs)
        assertEquals(4_500L, delayed.audioEndMs)
        assertEquals(0L, delayed.trailingSilenceMs)

        val advanced = resolvePreviewAudioTiming(baseClip.copy(audioOffsetMs = -500L))
        assertEquals(0L, advanced.leadingSilenceMs)
        assertEquals(500L, advanced.audioStartMs)
        assertEquals(5_500L, advanced.audioEndMs)

        val shortVoice = resolvePreviewAudioTiming(
            baseClip.copy(audioOffsetMs = 0L, audioDurationMs = 2_000L)
        )
        assertEquals(2_000L, shortVoice.audioEndMs)
        assertEquals(3_000L, shortVoice.trailingSilenceMs)

        val noVoiceAfterOffset = resolvePreviewAudioTiming(baseClip.copy(audioOffsetMs = 6_000L))
        assertTrue(!noVoiceAfterOffset.hasVoiceAudio)
        assertEquals(5_000L, noVoiceAfterOffset.leadingSilenceMs)
        assertEquals(0L, noVoiceAfterOffset.trailingSilenceMs)

        assertEquals(0.30f, resolvePreviewBgmGain(0.30f, hasVoice = false), 0.0001f)
        assertEquals(0.135f, resolvePreviewBgmGain(0.30f, hasVoice = true), 0.0001f)
        assertEquals(0f, resolvePreviewBgmGain(0f, hasVoice = true), 0.0001f)
    }

    @Test
    fun visualTimelineEditorSupportsZoomPresetsSummaryAndLockedShots() {
        assertEquals("00:12", formatTimelineDurationMmSs(12_000L))
        assertEquals("01:05", formatTimelineDurationMmSs(65_900L))
        assertTrue(shotBlockWidth(5000L, 0.5f) < shotBlockWidth(5000L, 1.0f))
        assertTrue(shotBlockWidth(5000L, 1.0f) < shotBlockWidth(5000L, 2.0f))

        val shots = listOf(
            StoryboardShot(
                id = "shot_lock_1",
                episodeId = "ep_1",
                projectId = "proj_1",
                shotIndex = 1,
                visualPrompt = "城门雪景",
                dialogue = "风雪将至。",
                durationSeconds = 5,
                status = ShotStatus.COMPLETED
            ),
            StoryboardShot(
                id = "shot_lock_2",
                episodeId = "ep_1",
                projectId = "proj_1",
                shotIndex = 2,
                visualPrompt = "长街对峙",
                dialogue = "准备迎战。",
                durationSeconds = 7,
                status = ShotStatus.COMPLETED
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = shots,
                    selectedShotId = "shot_lock_1",
                    hasBgm = false,
                    onSelectShot = {},
                    onUpdateTrimAndOffset = { _, _, _, _ -> },
                    onMoveShot = { _, _ -> },
                    lockedShotIds = setOf("shot_lock_1")
                )
            }
        }

        composeRule.onNodeWithText("总时长 00:12 · 共 2 镜").assertIsDisplayed()
        composeRule.onNodeWithText("已锁 1 镜").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("已锁定分镜#1").assertIsDisplayed()

        // Switch zoom presets 0.5x -> 2.0x -> 1.0x without crash
        composeRule.onNodeWithText("0.5x").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2.0x").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1.0x").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("#1").assertIsDisplayed()
    }
}
