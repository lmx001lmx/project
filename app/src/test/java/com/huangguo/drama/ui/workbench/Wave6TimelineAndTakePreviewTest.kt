package com.huangguo.drama.ui.workbench

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class Wave6TimelineAndTakePreviewTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleShot(
        id: String,
        index: Int,
        durationSeconds: Int = 5,
        trimStartMs: Long = 0L,
        trimEndMs: Long = 0L,
        audioOffsetMs: Long = 0L
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = "ep_wave6",
        projectId = "proj_wave6",
        shotIndex = index,
        visualPrompt = "测试分镜画面#$index",
        dialogue = "测试对白#$index",
        durationSeconds = durationSeconds,
        status = ShotStatus.COMPLETED,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        audioOffsetMs = audioOffsetMs
    )

    @Test
    fun bidirectionalTrimButtonsAdjustAndClampSafely() {
        var shots by mutableStateOf(
            listOf(
                sampleShot(
                    id = "shot_bi",
                    index = 1,
                    durationSeconds = 5,
                    trimStartMs = 0L,
                    trimEndMs = 0L
                )
            )
        )
        val updates = mutableListOf<Triple<Long, Long, Long>>()

        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = shots,
                    selectedShotId = "shot_bi",
                    hasBgm = false,
                    onSelectShot = {},
                    onUpdateTrimAndOffset = { shotId, trimStart, trimEnd, audioOffset ->
                        updates += Triple(trimStart, trimEnd, audioOffset)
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

        // Initial unclipped state: 入点-0.5s and 出点+0.5s disabled
        composeRule.onNodeWithText("入点-0.5s").assertIsNotEnabled()
        composeRule.onNodeWithText("出点+0.5s").assertIsNotEnabled()
        composeRule.onNodeWithText("入点+0.5s").assertIsEnabled()
        composeRule.onNodeWithText("出点-0.5s").assertIsEnabled()

        // 入点+0.5s -> 500ms, enables 入点-0.5s
        composeRule.onNodeWithText("入点+0.5s").performClick()
        composeRule.waitForIdle()
        assertEquals(Triple(500L, 0L, 0L), updates.last())
        composeRule.onNodeWithText("入点-0.5s").assertIsEnabled()

        // 入点-0.5s -> back to 0ms, disables 入点-0.5s
        composeRule.onNodeWithText("入点-0.5s").performClick()
        composeRule.waitForIdle()
        assertEquals(Triple(0L, 0L, 0L), updates.last())
        composeRule.onNodeWithText("入点-0.5s").assertIsNotEnabled()

        // Partial start trim (300ms): 入点-0.5s clamps cleanly to 0L (never negative)
        shots = listOf(sampleShot(id = "shot_bi", index = 1, durationSeconds = 5, trimStartMs = 300L, trimEndMs = 0L))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("入点-0.5s").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(0L, updates.last().first)

        // 出点-0.5s twice: 5000 -> 4500 -> 4000, enables 出点+0.5s
        composeRule.onNodeWithText("出点-0.5s").performClick()
        composeRule.waitForIdle()
        assertEquals(4500L, updates.last().second)
        composeRule.onNodeWithText("出点-0.5s").performClick()
        composeRule.waitForIdle()
        assertEquals(4000L, updates.last().second)

        // 出点+0.5s: 4000 -> 4500 -> 0L (full clip)
        composeRule.onNodeWithText("出点+0.5s").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(4500L, updates.last().second)

        composeRule.onNodeWithText("出点+0.5s").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(0L, updates.last().second)
        composeRule.onNodeWithText("出点+0.5s").assertIsNotEnabled()
    }

    @Test
    fun lockedShotDisablesMoveButtonsAndShowsLockHint() {
        val shots = listOf(
            sampleShot(id = "s1", index = 1),
            sampleShot(id = "s2", index = 2),
            sampleShot(id = "s3", index = 3)
        )
        var lockedIds by mutableStateOf(setOf("s2"))
        val moveCalls = mutableListOf<Pair<Int, Int>>()

        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = shots,
                    selectedShotId = "s2",
                    hasBgm = false,
                    onSelectShot = {},
                    onUpdateTrimAndOffset = { _, _, _, _ -> },
                    onMoveShot = { from, to -> moveCalls += from to to },
                    lockedShotIds = lockedIds
                )
            }
        }

        // Middle shot is locked: lock hint visible, 前移 and 后移 disabled
        composeRule.onNodeWithText("🔒 当前分镜已锁定，前移/后移已禁用").assertIsDisplayed()
        composeRule.onNodeWithText("前移").assertIsNotEnabled()
        composeRule.onNodeWithText("后移").assertIsNotEnabled()
        assertTrue(moveCalls.isEmpty())

        // Unlocking restores move buttons and hides lock hint
        lockedIds = emptySet()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("🔒 当前分镜已锁定，前移/后移已禁用").assertDoesNotExist()
        composeRule.onNodeWithText("前移").assertIsEnabled().performClick()
        composeRule.onNodeWithText("后移").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(1 to 0, 1 to 2), moveCalls)
    }

    @Test
    fun shotTakeComparisonDialogRendersSafelyForExistingAndMissingFilesAndTriggersPreview() {
        val existingFile = tempFolder.newFile("take_existing.mp4").apply {
            writeBytes(ByteArray(2048) { (it % 127).toByte() })
        }
        val missingPath = tempFolder.root.absolutePath + "/take_missing.mp4"

        val candidates = listOf(
            TakeCandidateInfo(
                takeId = "take_existing",
                videoPath = existingFile.absolutePath,
                providerName = "Seedance 2.0",
                seed = 1001L,
                durationSec = 5,
                costCny = 1.20,
                qaScore = 92,
                fileSizeBytes = existingFile.length(),
                isCurrentFinal = true,
                createdAtMs = 1_700_000_200_000L
            ),
            TakeCandidateInfo(
                takeId = "take_missing",
                videoPath = missingPath,
                providerName = "Kling v2",
                seed = 2002L,
                durationSec = 5,
                costCny = 1.50,
                qaScore = 80,
                fileSizeBytes = 0L,
                isCurrentFinal = false,
                createdAtMs = 1_700_000_100_000L
            )
        )

        val previewedTakes = mutableListOf<ShotTake>()

        composeRule.setContent {
            HuangguoTheme {
                ShotTakeComparisonDialog(
                    shotTitle = "分镜 #1 · 首帧预览验证",
                    candidates = candidates,
                    onDismiss = {},
                    onSelectFinalTake = {},
                    onCleanupObsoleteTakes = {},
                    onPreviewTake = { previewedTakes += it }
                )
            }
        }

        composeRule.waitForIdle()

        // Both existing and missing candidates render safely with clear statuses
        composeRule.onNodeWithTag("shot_take_comparison_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("本地就绪").assertIsDisplayed()
        composeRule.onNodeWithText("本地文件缺失").assertIsDisplayed()
        composeRule.onNodeWithTag("take_preview_take_existing").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, previewedTakes.size)
        assertEquals("take_existing", previewedTakes.first().id)
        assertEquals(existingFile.absolutePath, previewedTakes.first().localVideoPath)
    }

    @Test
    fun shotTakeComparisonDialogRemainsBackwardCompatibleWithoutPreviewCallback() {
        val candidates = listOf(
            TakeCandidateInfo(
                takeId = "take_compat",
                videoPath = "",
                providerName = "Wan 2.1",
                seed = null,
                durationSec = 4,
                costCny = 0.80,
                qaScore = null,
                fileSizeBytes = 0L,
                isCurrentFinal = true,
                createdAtMs = 1_700_000_000_000L
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                ShotTakeComparisonDialog(
                    shotTitle = "分镜 #2 · 兼容验证",
                    candidates = candidates,
                    onDismiss = {},
                    onSelectFinalTake = {},
                    onCleanupObsoleteTakes = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shot_take_comparison_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("路径为空").assertIsDisplayed()
        composeRule.onNodeWithTag("take_preview_take_compat").assertIsDisplayed()
    }
}
