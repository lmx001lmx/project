package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.VideoAspectRatio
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
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LongFormCinemaMediaTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // --- 1. SrtSubtitleExporter: narration + dialogue split & narration-only ---

    @Test
    fun exportSrtSplitsNarrationAndDialogueProportionallyAndSupportsNarrationOnly() {
        val shots = listOf(
            StoryboardShot(
                id = "shot_both",
                episodeId = "ep_cinema",
                projectId = "proj_cinema",
                shotIndex = 1,
                visualPrompt = "风雪夜归人，长镜头推进古城门",
                narration = "那一夜风雪漫天，城门早已紧闭。",
                dialogue = "开门，我回来了！",
                durationSeconds = 6
            ),
            StoryboardShot(
                id = "shot_narration_only",
                episodeId = "ep_cinema",
                projectId = "proj_cinema",
                shotIndex = 2,
                visualPrompt = "城墙灯火摇曳，空镜俯拍",
                narration = "十年光阴如流水，旧人已非当年模样。",
                dialogue = "",
                durationSeconds = 4
            ),
            StoryboardShot(
                id = "shot_dialogue_only",
                episodeId = "ep_cinema",
                projectId = "proj_cinema",
                shotIndex = 3,
                visualPrompt = "人物中景特写",
                narration = "",
                dialogue = "「终于等到你了。」",
                durationSeconds = 3
            )
        )

        val outFile = File(tempFolder.root, "longform_basic.srt")
        SrtSubtitleExporter.exportSrt(shots = shots, outputFile = outFile)

        assertTrue(outFile.exists())
        val blocks = outFile.readText(Charsets.UTF_8).trim().split(Regex("\\n\\n+"))
        assertEquals("Expected 4 cues (2 from shot1 + 1 from shot2 + 1 from shot3)", 4, blocks.size)

        // Cue 1: shot 1 narration
        val cue1Lines = blocks[0].lines()
        val (c1Start, c1End) = parseSrtRangeMs(cue1Lines[1])
        assertEquals(0L, c1Start)
        assertTrue(cue1Lines.drop(2).joinToString("\n").contains("【旁白】那一夜风雪漫天"))

        // Cue 2: shot 1 dialogue seamlessly follows narration and ends at 6000ms
        val cue2Lines = blocks[1].lines()
        val (c2Start, c2End) = parseSrtRangeMs(cue2Lines[1])
        assertEquals(c1End, c2Start)
        assertEquals(6_000L, c2End)
        assertTrue(c1End in 450L..5_550L)
        assertEquals("开门，我回来了！", cue2Lines.drop(2).joinToString("\n"))

        // Cue 3: shot 2 narration-only spans 6000..10000ms
        val cue3Lines = blocks[2].lines()
        val (c3Start, c3End) = parseSrtRangeMs(cue3Lines[1])
        assertEquals(6_000L, c3Start)
        assertEquals(10_000L, c3End)
        assertTrue(cue3Lines.drop(2).joinToString("\n").contains("【旁白】"))
        assertTrue(cue3Lines.drop(2).joinToString("\n").contains("十年光阴如流水"))

        // Cue 4: shot 3 dialogue-only preserves exact legacy format
        val cue4Lines = blocks[3].lines()
        val (c4Start, c4End) = parseSrtRangeMs(cue4Lines[1])
        assertEquals(10_000L, c4Start)
        assertEquals(13_000L, c4End)
        assertEquals("终于等到你了。", cue4Lines.drop(2).joinToString("\n"))
    }

    @Test
    fun exportEpisodeToSrtPreservesNarrationPrefixAndSpeakerTagForDialogue() {
        val shots = listOf(
            StoryboardShot(
                id = "s1",
                episodeId = "ep_1",
                projectId = "p_1",
                shotIndex = 1,
                visualPrompt = "雨夜长街远景",
                narration = "雨点敲打青石板路。",
                dialogue = "你真的决定离开了吗？",
                durationSeconds = 5
            ),
            StoryboardShot(
                id = "s2",
                episodeId = "ep_1",
                projectId = "p_1",
                shotIndex = 2,
                visualPrompt = "背影拉远",
                narration = "他没有回头，消失在夜色尽头。",
                dialogue = "",
                durationSeconds = 4
            )
        )

        val outFile = File(tempFolder.root, "longform_episode.srt")
        SrtSubtitleExporter.exportEpisodeToSrt(
            shots = shots,
            speakerResolver = { shot -> if (shot.shotIndex == 1) "沈清秋" else "" },
            outputFile = outFile
        )

        assertTrue(outFile.exists())
        val content = outFile.readText(Charsets.UTF_8).trim()
        val blocks = content.split(Regex("\\n\\n+"))
        assertTrue("Expected at least 3 cues, got ${blocks.size}", blocks.size >= 3)

        assertTrue(content.contains("【旁白】雨点敲打青石板路。"))
        assertTrue(content.contains("【沈清秋】你真的决定离开了吗？"))
        assertTrue(content.contains("【旁白】他没有回头，消失在夜色尽头。"))

        var prevEnd = 0L
        for (block in blocks) {
            val (start, end) = parseSrtRangeMs(block.lines()[1])
            assertTrue("Expected start ($start) < end ($end)", start < end)
            assertTrue("Expected monotonic cues ($start >= $prevEnd)", start >= prevEnd)
            prevEnd = end
        }
        assertEquals(9_000L, prevEnd)
    }

    // --- 2. JianyingDraftExporter: 16:9 canvas & narration + dialogue subtitle track ---

    @Test
    fun exportDraftBundle16x9WritesLandscapeCanvasAndNarrationDialogueSubtitles() {
        val mediaSourceDir = tempFolder.newFolder("cinema_sources")
        val video1 = File(mediaSourceDir, "shot1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val video2 = File(mediaSourceDir, "shot2.mp4").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }

        val project = DramaProject(
            id = "proj_novel",
            title = "雪中悍刀行",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "千里江湖路，一剑入长安",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio
        )
        val episode = Episode(
            id = "ep_novel_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "风雪初逢",
            synopsis = "长篇小说第一章电影化改编"
        )
        val shots = listOf(
            StoryboardShot(
                id = "shot_1",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "16:9 雪原远景长镜头",
                narration = "北凉的雪，总是比江南来得更早一些。",
                dialogue = "世子，前方就是清凉山了。",
                durationSeconds = 6,
                localVideoPath = video1.absolutePath
            ),
            StoryboardShot(
                id = "shot_2",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "马车驶入风雪山门",
                narration = "这一去，便是江湖十年。",
                dialogue = "",
                durationSeconds = 4,
                localVideoPath = video2.absolutePath
            )
        )

        val outputDir = tempFolder.newFolder("jianying_16_9_out")
        val exporter = JianyingDraftExporter()
        val draftDir = exporter.exportDraftBundle(
            project = project,
            episode = episode,
            shots = shots,
            outputDir = outputDir,
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio
        )

        val contentJson = Json.parseToJsonElement(
            File(draftDir, "draft_content.json").readText(Charsets.UTF_8)
        ).jsonObject

        val canvasConfig = contentJson["canvas_config"]!!.jsonObject
        assertEquals(1920L, canvasConfig["width"]!!.jsonPrimitive.long)
        assertEquals(1080L, canvasConfig["height"]!!.jsonPrimitive.long)
        assertEquals("16:9", canvasConfig["ratio"]!!.jsonPrimitive.content)

        val texts = contentJson["materials"]!!.jsonObject["texts"]!!.jsonArray
        assertEquals(3, texts.size)
        assertTrue(texts[0].jsonObject["content"]!!.jsonPrimitive.content.contains("【旁白】北凉的雪"))
        assertEquals("narration", texts[0].jsonObject["subtitle_role"]!!.jsonPrimitive.content)
        assertEquals("世子，前方就是清凉山了。", Json.parseToJsonElement(texts[1].jsonObject["content"]!!.jsonPrimitive.content).jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("dialogue", texts[1].jsonObject["subtitle_role"]!!.jsonPrimitive.content)
        assertTrue(texts[2].jsonObject["content"]!!.jsonPrimitive.content.contains("【旁白】这一去，便是江湖十年。"))

        val tracks = contentJson["tracks"]!!.jsonArray
        val textTrack = tracks.first { it.jsonObject["type"]!!.jsonPrimitive.content == "text" }.jsonObject
        val textSegments = textTrack["segments"]!!.jsonArray
        assertEquals(3, textSegments.size)

        val seg0Range = textSegments[0].jsonObject["target_timerange"]!!.jsonObject
        val seg1Range = textSegments[1].jsonObject["target_timerange"]!!.jsonObject
        val seg2Range = textSegments[2].jsonObject["target_timerange"]!!.jsonObject

        assertEquals(0L, seg0Range["start"]!!.jsonPrimitive.long)
        val seg0Dur = seg0Range["duration"]!!.jsonPrimitive.long
        val seg1Start = seg1Range["start"]!!.jsonPrimitive.long
        val seg1Dur = seg1Range["duration"]!!.jsonPrimitive.long
        assertEquals(seg0Dur, seg1Start)
        assertEquals(6_000_000L, seg0Dur + seg1Dur)
        assertEquals(6_000_000L, seg2Range["start"]!!.jsonPrimitive.long)
        assertEquals(4_000_000L, seg2Range["duration"]!!.jsonPrimitive.long)

        // Verify 9:16 and 21:9 aspectRatio overrides
        val portraitDir = exporter.exportDraftBundle(
            project = project,
            episode = episode,
            shots = shots.take(1),
            outputDir = tempFolder.newFolder("jianying_9_16_out"),
            aspectRatio = VideoAspectRatio.PORTRAIT_9_16.ratio
        )
        val portraitCanvas = Json.parseToJsonElement(
            File(portraitDir, "draft_content.json").readText(Charsets.UTF_8)
        ).jsonObject["canvas_config"]!!.jsonObject
        assertEquals(1080L, portraitCanvas["width"]!!.jsonPrimitive.long)
        assertEquals(1920L, portraitCanvas["height"]!!.jsonPrimitive.long)
        assertEquals("9:16", portraitCanvas["ratio"]!!.jsonPrimitive.content)

        val cinema21Dir = exporter.exportDraftBundle(
            project = project,
            episode = episode,
            shots = shots.take(1),
            outputDir = tempFolder.newFolder("jianying_21_9_out"),
            aspectRatio = VideoAspectRatio.CINEMA_21_9.ratio
        )
        val cinema21Canvas = Json.parseToJsonElement(
            File(cinema21Dir, "draft_content.json").readText(Charsets.UTF_8)
        ).jsonObject["canvas_config"]!!.jsonObject
        assertEquals(2560L, cinema21Canvas["width"]!!.jsonPrimitive.long)
        assertEquals(1080L, cinema21Canvas["height"]!!.jsonPrimitive.long)
        assertEquals("21:9", cinema21Canvas["ratio"]!!.jsonPrimitive.content)
    }

    // --- 3. EpisodeMediaComposer: 16:9 resolution, cinema subtitle layout & narration ---

    @Test
    fun episodeMediaComposerResolvesAspectRatiosAndLandscapeSubtitleLayout() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        assertEquals(1280 to 720, composer.resolveTargetResolution(VideoAspectRatio.LANDSCAPE_16_9.ratio))
        assertEquals(1280 to 540, composer.resolveTargetResolution(VideoAspectRatio.CINEMA_21_9.ratio))
        assertEquals(1080 to 1920, composer.resolveTargetResolution(VideoAspectRatio.PORTRAIT_9_16.ratio))

        // 16:9 cinema subtitle sits lower in bottom safe area than 9:16 vertical safe area
        val landscapeAnchorY = composer.resolveSubtitleAnchorY(true, VideoAspectRatio.LANDSCAPE_16_9.ratio)
        val portraitAnchorY = composer.resolveSubtitleAnchorY(true, VideoAspectRatio.PORTRAIT_9_16.ratio)
        assertEquals(-0.84f, landscapeAnchorY, 0.0001f)
        assertEquals(-0.58f, portraitAnchorY, 0.0001f)

        // Narration + dialogue cues split cleanly across shot duration
        val cues = composer.buildSegmentSubtitleCues(
            narration = "夜色如墨，古寺钟声远去。",
            dialogue = "施主，请留步。",
            durationMs = 5_000L
        )
        assertEquals(2, cues.size)
        assertTrue(cues[0].isNarration)
        assertFalse(cues[1].isNarration)
        assertEquals(0L, cues[0].startMs)
        assertEquals(cues[0].endMs, cues[1].startMs)
        assertEquals(5_000L, cues[1].endMs)

        // Landscape cinema subtitle bitmap renders 1280x180 for both narration & dialogue
        val narrationBmp = composer.renderSubtitleBitmap(
            dialogue = "那一夜风雪漫天，城门早已紧闭。",
            subtitleStyle = SubtitleStylePreset.CLEAN_WHITE,
            isLandscape = true,
            isNarration = true
        )
        try {
            assertEquals(1280, narrationBmp.width)
            assertEquals(180, narrationBmp.height)
            assertEquals(Bitmap.Config.ARGB_8888, narrationBmp.config)
            assertFalse(narrationBmp.isRecycled)
            assertTrue(hasVisiblePixels(narrationBmp))
        } finally {
            narrationBmp.recycle()
        }

        // Fast-copy compatibility with default 16:9 aspectRatio & includeCliffhangerEndCard = false
        val payload = byteArrayOf(0, 0, 0, 24, 102, 116, 121, 112)
        val source = File(tempFolder.root, "cinema_fast_src.mp4").apply { writeBytes(payload) }
        val output = File(tempFolder.root, "cinema_fast_out.mp4")

        var finalProgress = 0
        val result = composer.composeEpisode(
            segments = listOf(ShotRenderSegment(videoFile = source, dialogue = "", narration = "")),
            outputFile = output,
            burnSubtitles = false,
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            onProgress = { finalProgress = it }
        )
        assertEquals(output.absolutePath, result.absolutePath)
        assertEquals(100, finalProgress)
        assertArrayEquals(payload, output.readBytes())
    }

    private fun parseSrtRangeMs(rangeLine: String): Pair<Long, Long> {
        val parts = rangeLine.trim().split(" --> ")
        require(parts.size == 2) { "Invalid SRT range line: $rangeLine" }
        return parseSrtTimestampMs(parts[0].trim()) to parseSrtTimestampMs(parts[1].trim())
    }

    private fun parseSrtTimestampMs(ts: String): Long {
        val parts = ts.split(":", ",")
        require(parts.size == 4) { "Invalid SRT timestamp: $ts" }
        return parts[0].toLong() * 3_600_000L +
            parts[1].toLong() * 60_000L +
            parts[2].toLong() * 1_000L +
            parts[3].toLong()
    }

    private fun hasVisiblePixels(bitmap: Bitmap): Boolean {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.any { Color.alpha(it) > 0 }
    }
}
