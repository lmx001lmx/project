package com.huangguo.drama.comic

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ComicMotionAndBatchTest {

    // -------------------------------------------------------------------------
    // ComicMotionBridge Tests
    // -------------------------------------------------------------------------

    @Test
    fun buildMotionEpisodeAndShotsSortsPanelsAndMapsPromptsAndKeyframes() {
        val panelSecond = ComicPanel(
            id = "p2",
            panelIndex = 2,
            visualPrompt = "hero drawing glowing sword in rain",
            cameraAngle = "low angle wide shot",
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "b2",
                    speaker = "林墨",
                    text = "今天必须分出胜负！",
                    type = ComicBubbleType.SHOUT
                )
            ),
            imagePath = "/storage/comic/ch1/p2.png",
            status = ComicPanelStatus.READY
        )
        val panelFirst = ComicPanel(
            id = "p0",
            panelIndex = 0,
            visualPrompt = "misty bamboo valley at dawn",
            cameraAngle = "close-up",
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "b0",
                    text = "三年前的那场雨，从未真正停过。",
                    type = ComicBubbleType.NARRATION
                )
            ),
            imagePath = "/storage/comic/ch1/p0.png",
            status = ComicPanelStatus.PENDING
        )
        val panelMiddle = ComicPanel(
            id = "p1",
            panelIndex = 1,
            visualPrompt = "silver blade unsheathing with sparks",
            cameraAngle = "medium shot",
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "b1_speech",
                    speaker = "苏璃",
                    text = "小心背后！",
                    type = ComicBubbleType.SPEECH
                ),
                ComicSpeechBubble(
                    id = "b1_thought",
                    speaker = "",
                    text = "这一招比预想的快。",
                    type = ComicBubbleType.THOUGHT
                ),
                ComicSpeechBubble(
                    id = "b1_sfx",
                    text = "锵——",
                    type = ComicBubbleType.SFX
                ),
                ComicSpeechBubble(
                    id = "b1_narr",
                    text = "剑气瞬间撕裂夜幕。",
                    type = ComicBubbleType.NARRATION
                )
            ),
            imagePath = "/storage/comic/ch1/p1.png",
            status = ComicPanelStatus.READY
        )

        val chapter = ComicChapter(
            id = "ch_001",
            projectId = "proj_99",
            chapterNumber = 1,
            title = "雨夜断剑",
            artStyle = ComicArtStyle.GUOFENG_INK,
            panels = listOf(panelSecond, panelFirst, panelMiddle)
        )

        val (episode, shots) = ComicMotionBridge.buildMotionEpisodeAndShots(
            chapter = chapter,
            projectId = "proj_99",
            episodeNumber = 3
        )

        assertEquals("motion_ch_001", episode.id)
        assertEquals("proj_99", episode.projectId)
        assertEquals(3, episode.episodeNumber)
        assertEquals("雨夜断剑", episode.title)
        assertTrue(episode.synopsis.contains("雨夜断剑"))

        assertEquals(3, shots.size)

        // Panel 0 (PENDING -> keyframeLocalPath should remain empty)
        val shot0 = shots[0]
        assertEquals(0, shot0.shotIndex)
        assertEquals("motion_ch_001_p0", shot0.id)
        assertEquals("close-up，轻微推镜动态漫镜头：misty bamboo valley at dawn", shot0.visualPrompt)
        assertEquals("", shot0.dialogue)
        assertEquals("三年前的那场雨，从未真正停过。", shot0.narration)
        assertEquals("", shot0.keyframeLocalPath)
        assertEquals(ShotScale.CU, shot0.scale)
        assertEquals(CameraMovement.PUSH_IN, shot0.cameraMovement)
        assertEquals(ShotStatus.DRAFT, shot0.status)

        // Panel 1 (READY -> keyframeLocalPath mapped; SFX excluded from dialogue)
        val shot1 = shots[1]
        assertEquals(1, shot1.shotIndex)
        assertEquals("medium shot，轻微推镜动态漫镜头：silver blade unsheathing with sparks", shot1.visualPrompt)
        assertEquals("苏璃：小心背后！\n这一招比预想的快。", shot1.dialogue)
        assertFalse(shot1.dialogue.contains("锵——"))
        assertEquals("剑气瞬间撕裂夜幕。", shot1.narration)
        assertEquals("锵——", shot1.sfxCue)
        assertEquals("/storage/comic/ch1/p1.png", shot1.keyframeLocalPath)
        assertEquals(ShotScale.MS, shot1.scale)

        // Panel 2 (READY -> keyframeLocalPath mapped; wide shot scale)
        val shot2 = shots[2]
        assertEquals(2, shot2.shotIndex)
        assertEquals("low angle wide shot，轻微推镜动态漫镜头：hero drawing glowing sword in rain", shot2.visualPrompt)
        assertEquals("林墨：今天必须分出胜负！", shot2.dialogue)
        assertEquals("", shot2.narration)
        assertEquals("/storage/comic/ch1/p2.png", shot2.keyframeLocalPath)
        assertEquals(ShotScale.WS, shot2.scale)
    }

    @Test
    fun buildMotionEpisodeAndShotsClampsDurationBetweenThreeAndEightSeconds() {
        val noBubblePanel = ComicPanel(
            id = "p_empty",
            panelIndex = 0,
            visualPrompt = "silent cliffside",
            bubbles = emptyList()
        )
        val shortBubblePanel = ComicPanel(
            id = "p_short",
            panelIndex = 1,
            visualPrompt = "quick glance",
            bubbles = listOf(
                ComicSpeechBubble(id = "b_s", speaker = "甲", text = "嗯。", type = ComicBubbleType.SPEECH)
            )
        )
        val mediumBubblePanel = ComicPanel(
            id = "p_med",
            panelIndex = 2,
            visualPrompt = "hallway conversation",
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "b_m",
                    speaker = "乙",
                    text = "我们必须在天亮之前赶回城门，否则一切都晚了。",
                    type = ComicBubbleType.SPEECH
                )
            )
        )
        val longBubblePanel = ComicPanel(
            id = "p_long",
            panelIndex = 3,
            visualPrompt = "ancient scroll reveal",
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "b_l",
                    text = "这是一段非常漫长的旁白与台词内容，用来验证当单格漫画气泡文本超过一百字时，动态漫镜头时长依然被严格限制在八秒上限之内，不会因为文字过长而破坏节奏。",
                    type = ComicBubbleType.NARRATION
                )
            )
        )

        val chapter = ComicChapter(
            id = "ch_dur",
            projectId = "proj_1",
            chapterNumber = 2,
            title = "节奏测试",
            panels = listOf(noBubblePanel, shortBubblePanel, mediumBubblePanel, longBubblePanel)
        )

        val (_, shotsWithDefault2) = ComicMotionBridge.buildMotionEpisodeAndShots(
            chapter = chapter,
            projectId = "proj_1",
            episodeNumber = 2,
            defaultShotDurationSec = 2 // below min 3 -> clamped to 3
        )
        assertEquals(3, shotsWithDefault2[0].durationSeconds)
        assertEquals(3, shotsWithDefault2[1].durationSeconds)
        assertTrue(shotsWithDefault2[2].durationSeconds in 3..8)
        assertEquals(8, shotsWithDefault2[3].durationSeconds)

        val (_, shotsWithDefault12) = ComicMotionBridge.buildMotionEpisodeAndShots(
            chapter = chapter,
            projectId = "proj_1",
            episodeNumber = 2,
            defaultShotDurationSec = 12 // above max 8 -> clamped to 8
        )
        assertEquals(8, shotsWithDefault12[0].durationSeconds)
    }

    // -------------------------------------------------------------------------
    // ComicBatchCoordinator Tests
    // -------------------------------------------------------------------------

    @Test
    fun runBatchChaptersExecutesAllChaptersAndReportsProgress() = runTest {
        val coordinator = ComicBatchCoordinator()
        val inputs = listOf(
            ComicBatchChapterInput(chapterNumber = 1, title = "第一章", text = "内容1"),
            ComicBatchChapterInput(chapterNumber = 2, title = "第二章", text = "内容2"),
            ComicBatchChapterInput(chapterNumber = 3, title = "第三章", text = "内容3")
        )
        val observedStages = mutableListOf<Pair<Int, String>>()

        val result = coordinator.runBatchChapters(
            chapters = inputs,
            onStageUpdate = { chapterNo, stage -> observedStages += chapterNo to stage }
        ) { input, reportStage ->
            reportStage("分镜改编")
            reportStage("逐格绘制")
            "comic_ch_${input.chapterNumber}"
        }

        assertFalse(result.isRunning)
        assertEquals(3, result.totalChapters)
        assertEquals(3, result.completedChapters)
        assertEquals(3, result.currentChapterNumber)
        assertEquals(listOf("comic_ch_1", "comic_ch_2", "comic_ch_3"), result.completedChapterIds)
        assertTrue(result.failedChapterNumbers.isEmpty())
        assertEquals(result, coordinator.progress.value)
        assertTrue(observedStages.contains(1 to "分镜改编"))
        assertTrue(observedStages.contains(3 to "逐格绘制"))
    }

    @Test
    fun runBatchChaptersContinuesAfterSingleChapterFailure() = runTest {
        val coordinator = ComicBatchCoordinator()
        val inputs = listOf(
            ComicBatchChapterInput(chapterNumber = 1, title = "第一章", text = "内容1"),
            ComicBatchChapterInput(chapterNumber = 2, title = "第二章", text = "内容2"),
            ComicBatchChapterInput(chapterNumber = 3, title = "第三章", text = "内容3")
        )

        val result = coordinator.runBatchChapters(inputs) { input, _ ->
            if (input.chapterNumber == 2) {
                throw IllegalStateException("网络超时")
            }
            "comic_ch_${input.chapterNumber}"
        }

        assertFalse(result.isRunning)
        assertEquals(3, result.totalChapters)
        assertEquals(2, result.completedChapters)
        assertEquals(listOf("comic_ch_1", "comic_ch_3"), result.completedChapterIds)
        assertEquals(listOf(2), result.failedChapterNumbers)
        assertEquals(result, coordinator.progress.value)
    }

    @Test
    fun runBatchChaptersStrictlyRethrowsCancellationException() = runTest {
        val coordinator = ComicBatchCoordinator()
        val inputs = listOf(
            ComicBatchChapterInput(chapterNumber = 1, title = "第一章", text = "内容1"),
            ComicBatchChapterInput(chapterNumber = 2, title = "第二章", text = "内容2")
        )
        var chapter2Visited = false

        try {
            coordinator.runBatchChapters(inputs) { input, _ ->
                if (input.chapterNumber == 1) {
                    throw CancellationException("外部协程已取消")
                }
                chapter2Visited = true
                "comic_ch_${input.chapterNumber}"
            }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }

        assertFalse(chapter2Visited)
        val snapshot = coordinator.progress.value
        assertFalse(snapshot.isRunning)
        assertTrue(snapshot.failedChapterNumbers.isEmpty())
        assertTrue(snapshot.completedChapterIds.isEmpty())
        assertEquals("已取消", snapshot.currentStage)
    }

    @Test
    fun cancelCurrentBatchCancelsActiveBatchJobCleanly() = runTest {
        val coordinator = ComicBatchCoordinator()
        val inputs = listOf(
            ComicBatchChapterInput(chapterNumber = 1, title = "第一章", text = "内容1"),
            ComicBatchChapterInput(chapterNumber = 2, title = "第二章", text = "内容2")
        )
        val chapter2Started = CompletableDeferred<Unit>()
        val neverCompletes = CompletableDeferred<String>()

        val deferred = async {
            coordinator.runBatchChapters(inputs) { input, _ ->
                if (input.chapterNumber == 1) {
                    "comic_ch_1"
                } else {
                    chapter2Started.complete(Unit)
                    neverCompletes.await()
                }
            }
        }

        chapter2Started.await()
        assertTrue(coordinator.progress.value.isRunning)
        assertEquals(1, coordinator.progress.value.completedChapters)

        coordinator.cancelCurrentBatch()

        try {
            deferred.await()
            fail("Expected CancellationException after cancelCurrentBatch()")
        } catch (_: CancellationException) {
            // expected
        }

        val finalState = coordinator.progress.value
        assertFalse(finalState.isRunning)
        assertEquals(listOf("comic_ch_1"), finalState.completedChapterIds)
        assertTrue(finalState.failedChapterNumbers.isEmpty())
        assertEquals("已取消", finalState.currentStage)
    }
}
