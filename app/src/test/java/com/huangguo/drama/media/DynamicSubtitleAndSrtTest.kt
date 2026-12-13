package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class DynamicSubtitleAndSrtTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- 1. splitDialogueIntoSubtitleBeats ---

    @Test
    fun splitDialogueIntoSubtitleBeatsReturnsEmptyForBlankOrQuoteOnlyInput() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        assertTrue(composer.splitDialogueIntoSubtitleBeats("", 4000L).isEmpty())
        assertTrue(composer.splitDialogueIntoSubtitleBeats("   \n\t  ", 4000L).isEmpty())
        assertTrue(composer.splitDialogueIntoSubtitleBeats("「   」", 4000L).isEmpty())
    }

    @Test
    fun splitDialogueIntoSubtitleBeatsKeepsShortSentenceSingleBeat() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val beats = composer.splitDialogueIntoSubtitleBeats("「终于等到这一天了。」", 3200L)
        assertEquals(1, beats.size)
        assertEquals("终于等到这一天了。", beats[0].first)
        assertEquals(0L, beats[0].second)
        assertEquals(3200L, beats[0].third)
    }

    @Test
    fun splitDialogueIntoSubtitleBeatsSplitsLongMultiPunctuationWithSeamlessTiming() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val dialogue = "「三年之前你把我逐出家门，三年之后我带着天穹集团归来！今晚谁也别想轻易离开！」"
        val durationMs = 6000L
        val beats = composer.splitDialogueIntoSubtitleBeats(dialogue, durationMs)

        assertTrue("Expected at least 3 beats, got ${beats.size}", beats.size >= 3)
        assertEquals(0L, beats.first().second)
        assertEquals(durationMs, beats.last().third)

        for (i in beats.indices) {
            val (text, startMs, endMs) = beats[i]
            assertTrue("Beat $i text should be <= 16 chars: '$text' (${text.length})", text.length <= 16)
            assertTrue("Beat $i duration should be >= 450ms, was ${endMs - startMs}", endMs - startMs >= 450L)
            if (i > 0) {
                assertEquals(
                    "Beat $i start must seamlessly match previous beat end",
                    beats[i - 1].third,
                    startMs
                )
            }
        }
    }

    @Test
    fun splitDialogueIntoSubtitleBeatsMergesShortFragmentsAndSplitsInternalStrongPause() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        // 短碎片 "啊！" 应被合并进 "这不可能！"，避免出现 2 字孤立闪现字幕
        val mergedBeats = composer.splitDialogueIntoSubtitleBeats(
            "啊！这不可能！你竟然还活着，而且成为了战神！",
            5000L
        )
        assertEquals(3, mergedBeats.size)
        assertEquals("啊！这不可能！", mergedBeats[0].first)
        assertEquals("你竟然还活着，", mergedBeats[1].first)
        assertEquals("而且成为了战神！", mergedBeats[2].first)
        assertEquals(0L, mergedBeats.first().second)
        assertEquals(5000L, mergedBeats.last().third)
        for (i in 1 until mergedBeats.size) {
            assertEquals(mergedBeats[i - 1].third, mergedBeats[i].second)
        }

        // <= 16 字但含句中强停顿标点，应按强停顿拆为 2 段
        val shortStrongPause = composer.splitDialogueIntoSubtitleBeats(
            "你给我住手！否则别怪我不客气！",
            3000L
        )
        assertEquals(2, shortStrongPause.size)
        assertEquals("你给我住手！", shortStrongPause[0].first)
        assertEquals("否则别怪我不客气！", shortStrongPause[1].first)
        assertEquals(0L, shortStrongPause[0].second)
        assertEquals(shortStrongPause[0].third, shortStrongPause[1].second)
        assertEquals(3000L, shortStrongPause[1].third)
    }

    // --- 2. renderSubtitleBitmap with speakerName & speakerColorHex ---

    @Test
    fun renderSubtitleBitmapWithSpeakerNameAndCustomColorRenders1080x260Badge() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val customColor = 0xFFE11D48L

        val bitmap = composer.renderSubtitleBitmap(
            dialogue = "今晚在场的所有人，一个都别想走！",
            subtitleStyle = SubtitleStylePreset.HONGGUO_GOLD,
            speakerName = "林默",
            speakerColorHex = customColor
        )
        try {
            assertFalse(bitmap.isRecycled)
            assertEquals(1080, bitmap.width)
            assertEquals(260, bitmap.height)
            assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)

            // 顶部说话人徽章区域 (y in 12..48) 应包含自定义徽章颜色像素
            var customColorPixels = 0
            for (x in 460..620 step 4) {
                for (y in 14..46 step 4) {
                    if (bitmap.getPixel(x, y) == customColor.toInt()) {
                        customColorPixels++
                    }
                }
            }
            assertTrue(
                "Expected speaker badge pixels with custom color 0xFFE11D48, found $customColorPixels",
                customColorPixels > 0
            )
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun renderSubtitleBitmapWithDefaultSpeakerColorUsesAmberGoldAndBlankSpeakerSkipsBadge() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val amberBitmap = composer.renderSubtitleBitmap(
            dialogue = "你终于还是回来了。",
            subtitleStyle = SubtitleStylePreset.CLEAN_WHITE,
            speakerName = "苏清颜",
            speakerColorHex = 0L
        )
        try {
            assertEquals(1080, amberBitmap.width)
            assertEquals(260, amberBitmap.height)

            val expectedAmber = 0xFFFFB800.toInt()
            var amberPixels = 0
            for (x in 460..620 step 4) {
                for (y in 14..46 step 4) {
                    if (amberBitmap.getPixel(x, y) == expectedAmber) {
                        amberPixels++
                    }
                }
            }
            assertTrue(
                "Expected default amber gold badge pixels, found $amberPixels",
                amberPixels > 0
            )
        } finally {
            amberBitmap.recycle()
        }

        // 无说话人时顶部徽章位置应保持透明
        val plainBitmap = composer.renderSubtitleBitmap(
            dialogue = "短句字幕测试",
            subtitleStyle = SubtitleStylePreset.HONGGUO_GOLD,
            speakerName = ""
        )
        try {
            assertEquals(1080, plainBitmap.width)
            assertEquals(260, plainBitmap.height)
            assertEquals(0, Color.alpha(plainBitmap.getPixel(540, 20)))
        } finally {
            plainBitmap.recycle()
        }
    }

    // --- 3. SrtSubtitleExporter ---

    @Test
    fun exportEpisodeToSrtSplitsLongDialogueIntoOrderedIncrementalCues() {
        val shots = listOf(
            StoryboardShot(
                id = "s1",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 1,
                visualPrompt = "v1",
                dialogue = "「三年之前你把我逐出家门，三年之后我带着天穹集团归来！今晚谁也别想离开！」",
                durationSeconds = 6
            ),
            StoryboardShot(
                id = "s2",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 2,
                visualPrompt = "v2",
                dialogue = "   ",
                durationSeconds = 2
            ),
            StoryboardShot(
                id = "s3",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 3,
                visualPrompt = "v3",
                dialogue = "一切都结束了。",
                durationSeconds = 3
            )
        )

        val outFile = File(tempFolder.root, "episode_beats.srt")
        SrtSubtitleExporter.exportEpisodeToSrt(
            shots = shots,
            speakerResolver = { shot -> if (shot.shotIndex == 1) "林默" else "" },
            outputFile = outFile
        )

        assertTrue(outFile.exists())
        val raw = outFile.readText(Charsets.UTF_8).trim()
        val blocks = raw.split(Regex("\\n\\n+"))
        assertTrue("Expected at least 4 SRT cues (3+ from shot 1 and 1 from shot 3), got ${blocks.size}", blocks.size >= 4)

        var previousEndMs = -1L
        for ((idx, block) in blocks.withIndex()) {
            val lines = block.lines()
            assertTrue("Cue block should have 3 lines: $block", lines.size >= 3)
            assertEquals((idx + 1).toString(), lines[0].trim())

            val timeParts = lines[1].split(" --> ")
            assertEquals(2, timeParts.size)
            val startMs = parseSrtTimestampMs(timeParts[0].trim())
            val endMs = parseSrtTimestampMs(timeParts[1].trim())
            assertTrue("Start ($startMs) must be < End ($endMs)", startMs < endMs)
            assertTrue(
                "Cue start ($startMs) must be >= previous cue end ($previousEndMs)",
                startMs >= previousEndMs
            )
            previousEndMs = endMs

            val textLine = lines.drop(2).joinToString("\n")
            val strippedSpeaker = textLine.removePrefix("【林默】")
            assertTrue(
                "Each SRT cue body should be <= 16 chars, was '${strippedSpeaker}' (${strippedSpeaker.length})",
                strippedSpeaker.length <= 16
            )
        }

        // Shot 1 结束于 6000ms，Shot 2 空台词占 2000ms，因此 Shot 3 应从 00:00:08,000 开始到 00:00:11,000
        val lastLines = blocks.last().lines()
        assertEquals("00:00:08,000 --> 00:00:11,000", lastLines[1].trim())
        assertEquals("一切都结束了。", lastLines[2].trim())
        assertTrue(blocks.first().contains("【林默】"))
    }

    @Test
    fun shotRenderSegmentDefaultsRemainBackwardCompatible() {
        val dummyVideo = File(tempFolder.root, "dummy.mp4")
        val segment = ShotRenderSegment(videoFile = dummyVideo, dialogue = "测试台词")
        assertEquals("", segment.speakerName)
        assertEquals(0L, segment.speakerColorHex)
    }

    private fun parseSrtTimestampMs(ts: String): Long {
        val parts = ts.split(":", ",")
        require(parts.size == 4) { "Invalid SRT timestamp: $ts" }
        val h = parts[0].toLong()
        val m = parts[1].toLong()
        val s = parts[2].toLong()
        val ms = parts[3].toLong()
        return h * 3_600_000L + m * 60_000L + s * 1_000L + ms
    }

    @Test
    fun buildSegmentSubtitleCuesAttributesEachSpeakerInMultiSpeakerDialogue() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val cues = composer.buildSegmentSubtitleCues(
            narration = "",
            dialogue = "林默：你终于来了。\n苏清颜：我等了你三年。",
            durationMs = 6000L,
            defaultSpeakerName = "林默",
            defaultSpeakerColorHex = 0xFF38BDF8L,
            speakerColorByName = mapOf("林默" to 0xFF38BDF8L, "苏清颜" to 0xFFE11D48L)
        )

        assertEquals(2, cues.size)
        assertEquals("林默", cues[0].speakerName)
        assertEquals(0xFF38BDF8L, cues[0].speakerColorHex)
        assertEquals("你终于来了。", cues[0].text)
        assertEquals("苏清颜", cues[1].speakerName)
        assertEquals(0xFFE11D48L, cues[1].speakerColorHex)
        assertEquals("我等了你三年。", cues[1].text)
        assertTrue(cues[0].endMs <= cues[1].startMs)
    }

    @Test
    fun effectiveShotDurationAndExtendedClipPlanPreventVoiceoverTruncation() {
        val extendedMs = EpisodeAudioMixPipeline.computeEffectiveShotDurationMs(
            videoDurationMs = 5000L,
            audioDurationMs = 8400L
        )
        assertEquals(8650L, extendedMs)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val plan = composer.buildExtendedVideoClipPlan(
            trimStartMs = 0L,
            trimEndMs = 5000L,
            targetDurationMs = extendedMs
        )
        // 循环计划不再丢弃不足最小裁剪时长的尾段：总时长必须严格等于可实现目标时长，
        // 且每一段都落在 [MIN_TRIM_DURATION_MS, base] 内。
        val achievableMs = composer.resolveAchievableClipTargetMs(
            trimStartMs = 0L,
            trimEndMs = 5000L,
            targetDurationMs = extendedMs
        )
        assertEquals(extendedMs, achievableMs)
        assertEquals(2, plan.size)
        assertEquals(achievableMs, plan.sumOf { (s, e) -> e - s })
        plan.forEach { (start, end) ->
            val durationMs = end - start
            assertTrue("段时长 $durationMs 应不小于最小裁剪时长", durationMs >= EpisodeTimelinePlanner.MIN_TRIM_DURATION_MS)
            assertTrue("段时长 $durationMs 不应超过源裁剪区间", durationMs <= 5000L)
            assertEquals(0L, start)
        }
    }

    @Test
    fun extendedClipPlanKeepsTailSegmentThatWasPreviouslyDropped() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        // 旧实现会把最后不足 200ms 的尾段丢掉，导致视频轨比音频轨短 150ms。
        val plan = composer.buildExtendedVideoClipPlan(
            trimStartMs = 0L,
            trimEndMs = 5000L,
            targetDurationMs = 10150L
        )
        assertEquals(3, plan.size)
        assertEquals(10150L, plan.sumOf { (s, e) -> e - s })
        plan.forEach { (start, end) ->
            val durationMs = end - start
            assertTrue(durationMs >= EpisodeTimelinePlanner.MIN_TRIM_DURATION_MS)
            assertTrue(durationMs <= 5000L)
            assertEquals(0L, start)
        }

        // 目标只比源区间多 50ms：旧实现同样会丢弃尾段。
        val tinyTailPlan = composer.buildExtendedVideoClipPlan(
            trimStartMs = 0L,
            trimEndMs = 5000L,
            targetDurationMs = 5050L
        )
        assertEquals(2, tinyTailPlan.size)
        assertEquals(5050L, tinyTailPlan.sumOf { (s, e) -> e - s })
        tinyTailPlan.forEach { (start, end) ->
            assertTrue(end - start >= EpisodeTimelinePlanner.MIN_TRIM_DURATION_MS)
            assertEquals(0L, start)
        }
    }

    @Test
    fun mergeChapterSrtFilesAccountsForIntroOutroAndExtendedAudioDuration() {
        val ep1 = Episode(id = "ep1", projectId = "p1", episodeNumber = 1, title = "第一章", synopsis = "第一章简介")
        val ep2 = Episode(id = "ep2", projectId = "p1", episodeNumber = 2, title = "第二章", synopsis = "第二章简介")
        val shot1 = StoryboardShot(
            id = "s1",
            episodeId = "ep1",
            projectId = "p1",
            shotIndex = 1,
            visualPrompt = "v1",
            dialogue = "第一句对白。",
            durationSeconds = 5,
            audioDurationMs = 7000L
        )
        val shot2 = StoryboardShot(
            id = "s2",
            episodeId = "ep2",
            projectId = "p1",
            shotIndex = 1,
            visualPrompt = "v2",
            dialogue = "第二章对白。",
            durationSeconds = 4
        )
        val outSrt = File(tempFolder.root, "merged_intro_outro.srt")
        SrtSubtitleExporter.mergeChapterSrtFiles(
            chapterItems = listOf(
                Triple(ep1, listOf(shot1), 0L),
                Triple(ep2, listOf(shot2), 0L)
            ),
            outputFile = outSrt,
            introDurationMs = 2000L,
            outroDurationMs = 1000L
        )
        val entries = SrtSubtitleExporter.parseSrtEntries(outSrt.readText(Charsets.UTF_8))
        assertEquals(2, entries.size)
        // Chapter 1: intro 2000ms + extended shot1 (7000 + 250 = 7250ms) + outro 1000ms = 10250ms
        assertEquals(2000L, entries[0].startMs)
        assertEquals(9250L, entries[0].endMs)
        // Chapter 2 starts at 10250ms + 2000ms intro = 12250ms
        assertEquals(12250L, entries[1].startMs)
        assertEquals(16250L, entries[1].endMs)
    }

    @Test
    fun buildExtendedVideoClipPlanAbsorbsSub200msTrailingChunkAndMergeSrtUsesProbedShotDurations() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        // 5050ms target on a 5000ms clip should absorb the 50ms tail instead of emitting a sub-frame clip
        val shortTailPlan = composer.buildExtendedVideoClipPlan(0L, 5000L, 5050L)
        assertEquals(listOf(0L to 5000L), shortTailPlan)

        // 10150ms target on a 5000ms clip should emit two 5000ms chunks and absorb the 150ms tail
        val multiTailPlan = composer.buildExtendedVideoClipPlan(0L, 5000L, 10150L)
        assertEquals(listOf(0L to 5000L, 0L to 5000L), multiTailPlan)

        // mergeChapterSrtFiles respects custom probed/trimmed shotDurationResolverMs
        val ep1 = Episode(id = "ep_p", projectId = "p1", episodeNumber = 1, title = "第一章", synopsis = "")
        val s1 = StoryboardShot(id = "sp1", episodeId = "ep_p", projectId = "p1", shotIndex = 1, visualPrompt = "v1", dialogue = "第一句。", durationSeconds = 5)
        val s2 = StoryboardShot(id = "sp2", episodeId = "ep_p", projectId = "p1", shotIndex = 2, visualPrompt = "v2", dialogue = "第二句。", durationSeconds = 5)
        val outSrt = File(tempFolder.root, "probed_merge.srt")
        SrtSubtitleExporter.mergeChapterSrtFiles(
            chapterItems = listOf(Triple(ep1, listOf(s1, s2), 0L)),
            outputFile = outSrt,
            shotDurationResolverMs = { shot -> if (shot.id == "sp1") 3200L else 6400L }
        )
        val entries = SrtSubtitleExporter.parseSrtEntries(outSrt.readText(Charsets.UTF_8))
        assertEquals(2, entries.size)
        assertEquals(0L, entries[0].startMs)
        assertEquals(3200L, entries[0].endMs)
        assertEquals(3200L, entries[1].startMs)
        assertEquals(9600L, entries[1].endMs)
    }
}
