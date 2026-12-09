package com.huangguo.drama.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.VisualTimelineCard
import com.huangguo.drama.ui.workbench.effectiveShotDurationMs
import com.huangguo.drama.ui.workbench.formatTimelineDuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class VisualTimelineEditorTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleShot(
        id: String,
        index: Int,
        durationSeconds: Int = 5,
        status: ShotStatus = ShotStatus.COMPLETED,
        dialogue: String = "台词$index",
        localAudioPath: String = "",
        audioDurationMs: Long = 0L,
        sfxCue: String = "",
        transitionType: String = "cut",
        trimStartMs: Long = 0L,
        trimEndMs: Long = 0L,
        audioOffsetMs: Long = 0L
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = index,
        visualPrompt = "测试分镜画面$index",
        dialogue = dialogue,
        durationSeconds = durationSeconds,
        status = status,
        localAudioPath = localAudioPath,
        audioDurationMs = audioDurationMs,
        sfxCue = sfxCue,
        transitionType = transitionType,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        audioOffsetMs = audioOffsetMs
    )

    @Test
    fun effectiveShotDurationMsHandlesNormalAndBoundaryCases() {
        // Default untrimmed shot
        assertEquals(5000L, effectiveShotDurationMs(sampleShot("s1", 1, durationSeconds = 5)))

        // Standard trim range
        assertEquals(
            3000L,
            effectiveShotDurationMs(sampleShot("s2", 2, durationSeconds = 5, trimStartMs = 500L, trimEndMs = 3500L))
        )

        // Start-only trim (trimEndMs == 0 means full clip end)
        assertEquals(
            3500L,
            effectiveShotDurationMs(sampleShot("s3", 3, durationSeconds = 5, trimStartMs = 1500L, trimEndMs = 0L))
        )

        // End-only trim
        assertEquals(
            2500L,
            effectiveShotDurationMs(sampleShot("s4", 4, durationSeconds = 5, trimStartMs = 0L, trimEndMs = 2500L))
        )

        // Inverted range clamps to minimum 200ms
        assertEquals(
            200L,
            effectiveShotDurationMs(sampleShot("s5", 5, durationSeconds = 5, trimStartMs = 4000L, trimEndMs = 1000L))
        )

        // Negative trim values and out-of-bounds trimEndMs clamp safely
        assertEquals(
            5000L,
            effectiveShotDurationMs(sampleShot("s6", 6, durationSeconds = 5, trimStartMs = -500L, trimEndMs = 99999L))
        )

        // Non-positive durationSeconds falls back to at least 1s
        assertEquals(
            1000L,
            effectiveShotDurationMs(sampleShot("s7", 7, durationSeconds = 0))
        )
        assertEquals(
            1000L,
            effectiveShotDurationMs(sampleShot("s8", 8, durationSeconds = -3))
        )

        // Longer audioDurationMs expands raw clip duration
        assertEquals(
            6200L,
            effectiveShotDurationMs(sampleShot("s9", 9, durationSeconds = 4, audioDurationMs = 6200L))
        )
    }

    @Test
    fun formatTimelineDurationHandlesZeroNegativeAndMultiMinuteValues() {
        assertEquals("00:00.0", formatTimelineDuration(0L))
        assertEquals("00:00.0", formatTimelineDuration(-1200L))
        assertEquals("00:00.5", formatTimelineDuration(500L))
        assertEquals("00:00.9", formatTimelineDuration(950L))
        assertEquals("00:05.5", formatTimelineDuration(5500L))
        assertEquals("00:59.9", formatTimelineDuration(59_990L))
        assertEquals("01:00.0", formatTimelineDuration(60_000L))
        assertEquals("02:05.4", formatTimelineDuration(125_400L))
    }

    @Test
    fun emptyShotsRendersFriendlyEmptyStateSafely() {
        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = emptyList(),
                    selectedShotId = null,
                    hasBgm = false,
                    onSelectShot = {},
                    onUpdateTrimAndOffset = { _, _, _, _ -> },
                    onMoveShot = { _, _ -> }
                )
            }
        }

        composeRule.onNodeWithText("可视化多轨时间轴").assertIsDisplayed()
        composeRule.onNodeWithText("00:00.0").assertIsDisplayed()
        composeRule.onNodeWithText("共 0 镜").assertIsDisplayed()
        composeRule.onNodeWithText("暂无分镜轨道数据，生成或添加分镜后可在此进行多轨精剪").assertIsDisplayed()
        composeRule.onNodeWithText("入点+0.5s").assertDoesNotExist()
    }

    @Test
    fun multiShotRendersFourTracksBgmAndTriggersSelectShot() {
        val shots = listOf(
            sampleShot(
                id = "shot_1",
                index = 1,
                durationSeconds = 5,
                status = ShotStatus.COMPLETED,
                dialogue = "雨夜归来，好戏开场。",
                localAudioPath = "/tmp/voice_1.wav",
                sfxCue = "slap",
                transitionType = "cut",
                audioOffsetMs = 200L
            ),
            sampleShot(
                id = "shot_2",
                index = 2,
                durationSeconds = 3,
                status = ShotStatus.POLLING,
                dialogue = "你以为我还是当年那个废物？",
                localAudioPath = "",
                sfxCue = "boom",
                transitionType = "flash_white"
            ),
            sampleShot(
                id = "shot_3",
                index = 3,
                durationSeconds = 4,
                status = ShotStatus.FAILED,
                dialogue = "",
                localAudioPath = "/tmp/voice_3.wav",
                sfxCue = "",
                transitionType = "fade_black",
                audioOffsetMs = -200L
            )
        )
        var selectedId by mutableStateOf<String?>("shot_1")
        val selectCalls = mutableListOf<String>()

        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = shots,
                    selectedShotId = selectedId,
                    hasBgm = true,
                    onSelectShot = {
                        selectCalls += it
                        selectedId = it
                    },
                    onUpdateTrimAndOffset = { _, _, _, _ -> },
                    onMoveShot = { _, _ -> }
                )
            }
        }

        // Top ruler: 5s + 3s + 4s = 12.0s -> 00:12.0, 3 shots
        composeRule.onNodeWithText("00:12.0").assertIsDisplayed()
        composeRule.onNodeWithText("共 3 镜").assertIsDisplayed()

        // 4 track headers
        composeRule.onNodeWithText("V1").assertIsDisplayed()
        composeRule.onNodeWithText("A1").assertIsDisplayed()
        composeRule.onNodeWithText("T1").assertIsDisplayed()
        composeRule.onNodeWithText("FX").assertIsDisplayed()

        // Track contents
        composeRule.onNodeWithText("#1").assertIsDisplayed()
        composeRule.onNodeWithText("#2").assertIsDisplayed()
        composeRule.onNodeWithText("硬切").assertIsDisplayed()
        composeRule.onNodeWithText("闪白").assertIsDisplayed()
        composeRule.onNodeWithText("+200ms").assertIsDisplayed()
        composeRule.onNodeWithText("雨夜归来，好戏开场。").assertIsDisplayed()
        composeRule.onNodeWithText("耳光脆响").assertIsDisplayed()
        composeRule.onNodeWithText("BGM 铺底音轨（贯通全集）").assertIsDisplayed()

        // Clicking shot #2 selects it
        composeRule.onNodeWithContentDescription("视频轨分镜#2").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("shot_2"), selectCalls)
        composeRule.onNodeWithText("精剪镜 #2", substring = true).assertIsDisplayed()
    }

    @Test
    fun trimAndAudioOffsetChipsInvokeCallbackWithSafeBounds() {
        var shots by mutableStateOf(
            listOf(
                sampleShot(
                    id = "shot_trim",
                    index = 1,
                    durationSeconds = 5,
                    trimStartMs = 0L,
                    trimEndMs = 0L,
                    audioOffsetMs = 0L
                )
            )
        )
        val updates = mutableListOf<List<Any>>()

        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = shots,
                    selectedShotId = "shot_trim",
                    hasBgm = false,
                    onSelectShot = {},
                    onUpdateTrimAndOffset = { shotId, trimStart, trimEnd, audioOffset ->
                        updates += listOf(shotId, trimStart, trimEnd, audioOffset)
                        shots = shots.map {
                            if (it.id == shotId) {
                                it.copy(
                                    trimStartMs = trimStart,
                                    trimEndMs = trimEnd,
                                    audioOffsetMs = audioOffset
                                )
                            } else {
                                it
                            }
                        }
                    },
                    onMoveShot = { _, _ -> }
                )
            }
        }

        // BGM bar hidden when hasBgm == false
        composeRule.onNodeWithText("BGM 铺底音轨（贯通全集）").assertDoesNotExist()

        // Trim start +0.5s
        composeRule.onNodeWithText("入点+0.5s").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("shot_trim", 500L, 0L, 0L), updates.last())

        // Trim end -0.5s (from 5000ms -> 4500ms)
        composeRule.onNodeWithText("出点-0.5s").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("shot_trim", 500L, 4500L, 0L), updates.last())

        // Audio offset +0.2s
        composeRule.onNodeWithText("音画+0.2s").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("shot_trim", 500L, 4500L, 200L), updates.last())

        // Audio offset -0.2s back to 0ms
        composeRule.onNodeWithText("音画-0.2s").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("shot_trim", 500L, 4500L, 0L), updates.last())

        // Reset trim restores 0L..0L while keeping audioOffsetMs
        composeRule.onNodeWithText("重置裁剪").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("shot_trim", 0L, 0L, 0L), updates.last())

        // Verify safe clamp near trimEndMs (4700ms -> 4800ms, never >= 5000ms)
        shots = listOf(
            sampleShot(
                id = "shot_trim",
                index = 1,
                durationSeconds = 5,
                trimStartMs = 4700L,
                trimEndMs = 5000L,
                audioOffsetMs = 1900L
            )
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText("入点+0.5s").performClick()
        composeRule.waitForIdle()
        val clampedTrim = updates.last()
        assertEquals(4800L, clampedTrim[1])
        assertTrue((clampedTrim[1] as Long) < (clampedTrim[2] as Long))

        // Audio offset +0.2s clamps at +2000ms
        composeRule.onNodeWithText("音画+0.2s").performClick()
        composeRule.waitForIdle()
        assertEquals(2000L, updates.last()[3])
    }

    @Test
    fun moveShotChipsTriggerOnMoveShotAndDisableAtBoundaries() {
        val shots = listOf(
            sampleShot(id = "s1", index = 1),
            sampleShot(id = "s2", index = 2),
            sampleShot(id = "s3", index = 3)
        )
        var selectedId by mutableStateOf("s1")
        val moveCalls = mutableListOf<Pair<Int, Int>>()

        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = shots,
                    selectedShotId = selectedId,
                    hasBgm = false,
                    onSelectShot = { selectedId = it },
                    onUpdateTrimAndOffset = { _, _, _, _ -> },
                    onMoveShot = { from, to -> moveCalls += from to to }
                )
            }
        }

        // First shot: 前移 disabled, 后移 enabled -> (0, 1)
        composeRule.onNodeWithText("前移").assertIsNotEnabled()
        composeRule.onNodeWithText("后移").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(0 to 1), moveCalls)

        // Middle shot: both enabled -> (1, 0) and (1, 2)
        selectedId = "s2"
        composeRule.waitForIdle()
        composeRule.onNodeWithText("前移").assertIsEnabled().performClick()
        composeRule.onNodeWithText("后移").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(0 to 1, 1 to 0, 1 to 2), moveCalls)

        // Last shot: 前移 enabled -> (2, 1), 后移 disabled
        selectedId = "s3"
        composeRule.waitForIdle()
        composeRule.onNodeWithText("后移").assertIsNotEnabled()
        composeRule.onNodeWithText("前移").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(0 to 1, 1 to 0, 1 to 2, 2 to 1), moveCalls)
    }
}
