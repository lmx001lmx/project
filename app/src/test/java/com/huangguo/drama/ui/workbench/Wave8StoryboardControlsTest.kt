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
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class Wave8StoryboardControlsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleShot(
        id: String,
        index: Int,
        episodeId: String = "ep_1",
        projectId: String = "proj_1",
        durationSeconds: Int = 5,
        localVideoPath: String = "",
        lipSyncedVideoPath: String = ""
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = episodeId,
        projectId = projectId,
        shotIndex = index,
        visualPrompt = "测试画面 #$index",
        dialogue = "测试台词 #$index",
        durationSeconds = durationSeconds,
        status = ShotStatus.COMPLETED,
        localVideoPath = localVideoPath,
        lipSyncedVideoPath = lipSyncedVideoPath
    )

    // ==================== Wave8StoryboardSelectionState ====================

    @Test
    fun selectionStateToggleSelectAllClearAndCountWorkCorrectly() {
        val initial = Wave8StoryboardSelectionState()
        assertFalse(initial.isSelectionMode)
        assertEquals(0, initial.selectionCount)
        assertFalse(initial.hasSelection)
        assertFalse(initial.isSelected("s1"))

        // 空白 ID 应被忽略
        assertEquals(initial, initial.toggle("   "))

        // toggle 添加并进入多选模式
        val s1 = initial.toggle(" s1 ")
        assertTrue(s1.isSelectionMode)
        assertEquals(1, s1.selectionCount)
        assertTrue(s1.hasSelection)
        assertTrue(s1.isSelected("s1"))

        val s12 = s1.toggle("s2")
        assertEquals(2, s12.selectionCount)
        assertTrue(s12.isSelected("s2"))

        // 再次 toggle 取消选中
        val backToS2 = s12.toggle("s1")
        assertEquals(1, backToS2.selectionCount)
        assertFalse(backToS2.isSelected("s1"))
        assertTrue(backToS2.isSelected("s2"))

        // selectAll 去重并过滤空白
        val all = backToS2.selectAll(listOf("s1", " s2 ", "", "s3", "s2"))
        assertTrue(all.isSelectionMode)
        assertEquals(3, all.selectionCount)
        assertTrue(all.isAllSelected(listOf("s1", "s2", "s3")))
        assertFalse(all.isAllSelected(listOf("s1", "s2", "s3", "s4")))
        assertFalse(all.isAllSelected(emptyList()))

        // orderedSelectedIds 严格遵循输入分镜顺序
        assertEquals(listOf("s3", "s1", "s2"), all.orderedSelectedIds(listOf("s3", "s1", "s2")))

        // clear 清空已选但保留多选模式
        val cleared = all.clear()
        assertTrue(cleared.isSelectionMode)
        assertEquals(0, cleared.selectionCount)
        assertFalse(cleared.hasSelection)

        // exitSelectionMode 完全重置
        val exited = all.exitSelectionMode()
        assertFalse(exited.isSelectionMode)
        assertEquals(0, exited.selectionCount)
    }

    @Test
    fun selectionStatePruneMissingDropsDeletedShots() {
        val state = Wave8StoryboardSelectionState()
            .enterSelectionMode("s1")
            .toggle("s2")
            .toggle("s3")

        val pruned = state.pruneMissing(listOf("s1", "s3", "s4"))
        assertEquals(2, pruned.selectionCount)
        assertTrue(pruned.isSelected("s1"))
        assertFalse(pruned.isSelected("s2"))
        assertTrue(pruned.isSelected("s3"))
        assertTrue(pruned.isSelectionMode)
    }

    // ==================== Move / Merge / Split / LipSync Eligibility ====================

    @Test
    fun moveUpAndMoveDownRespectShotIndexOrderAndBusyFlag() {
        // 故意打乱输入顺序，验证内部按 shotIndex 排序
        val shots = listOf(
            sampleShot("s3", index = 3),
            sampleShot("s1", index = 1),
            sampleShot("s2", index = 2)
        )

        assertFalse(canMoveShotUp(shots, "s1"))
        assertTrue(canMoveShotDown(shots, "s1"))

        assertTrue(canMoveShotUp(shots, "s2"))
        assertTrue(canMoveShotDown(shots, "s2"))

        assertTrue(canMoveShotUp(shots, "s3"))
        assertFalse(canMoveShotDown(shots, "s3"))

        // 忙碌状态与未知/空白 ID 不可移动
        assertFalse(canMoveShotUp(shots, "s2", isBusy = true))
        assertFalse(canMoveShotDown(shots, "s2", isBusy = true))
        assertFalse(canMoveShotUp(shots, "unknown"))
        assertFalse(canMoveShotDown(shots, ""))

        // 单镜不可上下移
        val single = listOf(sampleShot("only", index = 1))
        assertFalse(canMoveShotUp(single, "only"))
        assertFalse(canMoveShotDown(single, "only"))
    }

    @Test
    fun mergeWithNextChecksAdjacencyLockStateEpisodeAndBusyFlag() {
        val shots = listOf(
            sampleShot("s1", index = 1, episodeId = "ep_1"),
            sampleShot("s2", index = 2, episodeId = "ep_1"),
            sampleShot("s3", index = 3, episodeId = "ep_1")
        )

        assertTrue(canMergeShotWithNext(shots, "s1"))
        assertTrue(canMergeShotWithNext(shots, "s2"))
        assertFalse(canMergeShotWithNext(shots, "s3"))

        // 当前镜锁定 -> 不可合并
        assertFalse(canMergeShotWithNext(shots, "s1", lockedShotIds = setOf("s1")))
        // 下一镜锁定 -> 不可合并
        assertFalse(canMergeShotWithNext(shots, "s1", lockedShotIds = setOf("s2")))
        // 无关镜锁定 -> 仍可合并
        assertTrue(canMergeShotWithNext(shots, "s1", lockedShotIds = setOf("s3")))

        // 忙碌时不可合并
        assertFalse(canMergeShotWithNext(shots, "s1", isBusy = true))

        // 跨剧集不可合并
        val crossEpisode = listOf(
            sampleShot("a1", index = 1, episodeId = "ep_1"),
            sampleShot("a2", index = 2, episodeId = "ep_2")
        )
        assertFalse(canMergeShotWithNext(crossEpisode, "a1"))
    }

    @Test
    fun splitAndLipSyncBackupAndCompositeEligibilityWorkCorrectly() {
        val shotWithBackupTake = sampleShot(
            id = "s1",
            index = 1,
            localVideoPath = "/tmp/lipsync_s1.mp4",
            lipSyncedVideoPath = "/tmp/lipsync_s1.mp4"
        )
        val shotWithOriginalLocal = sampleShot(
            id = "s2",
            index = 2,
            localVideoPath = "/tmp/orig_s2.mp4",
            lipSyncedVideoPath = "/tmp/lipsync_s2.mp4"
        )
        val shotWithoutLipSync = sampleShot(
            id = "s3",
            index = 3,
            localVideoPath = "/tmp/orig_s3.mp4",
            lipSyncedVideoPath = ""
        )
        val takes = listOf(
            ShotTake(
                id = "take_pre_lipsync_1",
                shotId = "s1",
                projectId = "proj_1",
                providerId = "local_demo",
                localVideoPath = "/tmp/orig_s1.mp4",
                note = "对口型前备份"
            )
        )

        assertTrue(canSplitShot("s1"))
        assertFalse(canSplitShot("s1", lockedShotIds = setOf("s1")))
        assertFalse(canSplitShot("s1", isBusy = true))
        assertFalse(canSplitShot("  "))

        assertTrue(hasPreLipSyncBackupForShot(shotWithBackupTake, takes))
        assertFalse(hasPreLipSyncBackupForShot(shotWithBackupTake, listOf(takes.single().copy(remoteVideoUrl = "other"))))
        assertFalse(hasPreLipSyncBackupForShot(shotWithBackupTake, listOf(takes.single().copy(id = "old", note = ""))))
        assertFalse(hasPreLipSyncBackupForShot(shotWithBackupTake, emptyList()))
        assertTrue(hasPreLipSyncBackupForShot(shotWithOriginalLocal, emptyList()))
        assertFalse(hasPreLipSyncBackupForShot(shotWithoutLipSync, takes))

        val allShots = listOf(shotWithBackupTake, shotWithOriginalLocal, shotWithoutLipSync)
        val eligibility = resolveWave8ShotActionEligibility(
            shots = allShots,
            shot = shotWithBackupTake,
            lockedShotIds = setOf("s2"),
            takes = takes
        )
        assertTrue(eligibility.canSplit)
        assertFalse(eligibility.canMergeNext) // s2 被锁定
        assertFalse(eligibility.canMoveUp)    // s1 是首镜
        assertTrue(eligibility.canMoveDown)
        assertTrue(eligibility.hasPreLipSyncBackup)
        assertFalse(eligibility.isLocked)
    }

    // ==================== Duration Validation ====================

    @Test
    fun durationValidationRejectsOutOfRangeAndMalformedInputs() {
        assertFalse(validateWave8BatchDuration(0).isValid)
        assertFalse(validateWave8BatchDuration(-3).isValid)
        assertFalse(validateWave8BatchDuration(31).isValid)

        val minValid = validateWave8BatchDuration(1)
        assertTrue(minValid.isValid)
        assertEquals(1, minValid.durationSeconds)
        assertNull(minValid.errorMessage)

        val maxValid = validateWave8BatchDuration(30)
        assertTrue(maxValid.isValid)
        assertEquals(30, maxValid.durationSeconds)

        // 字符串校验
        assertFalse(validateWave8BatchDuration("").isValid)
        assertFalse(validateWave8BatchDuration("   ").isValid)
        assertFalse(validateWave8BatchDuration("abc").isValid)
        assertFalse(validateWave8BatchDuration("4.5").isValid)
        assertFalse(validateWave8BatchDuration("0").isValid)
        assertFalse(validateWave8BatchDuration("31").isValid)

        val parsed = validateWave8BatchDuration(" 12 ")
        assertTrue(parsed.isValid)
        assertEquals(12, parsed.durationSeconds)
        assertNull(parsed.errorMessage)

        // 钳位工具
        assertEquals(1, clampWave8DurationSeconds(-5))
        assertEquals(1, clampWave8DurationSeconds(0))
        assertEquals(8, clampWave8DurationSeconds(8))
        assertEquals(30, clampWave8DurationSeconds(45))
    }

    // ==================== Compose UI Tests ====================

    @Test
    fun batchBarHandlesSelectionLockProviderDurationAndDeleteConfirmation() {
        val allIds = listOf("s1", "s2", "s3")
        var state by mutableStateOf(
            Wave8StoryboardSelectionState(
                isSelectionMode = true,
                selectedShotIds = setOf("s1", "s2")
            )
        )
        val lockCalls = mutableListOf<Pair<List<String>, Boolean>>()
        val providerCalls = mutableListOf<Pair<List<String>, String>>()
        val durationCalls = mutableListOf<Pair<List<String>, Int>>()
        val deleteCalls = mutableListOf<List<String>>()
        var exited = false

        composeRule.setContent {
            HuangguoTheme {
                Wave8StoryboardBatchBar(
                    selectionState = state,
                    allShotIds = allIds,
                    lockedShotIds = setOf("s2"),
                    availableProviders = listOf(VideoProviderType.SEEDANCE, VideoProviderType.KLING),
                    onSelectAll = { state = state.selectAll(allIds) },
                    onClearSelection = { state = state.clear() },
                    onExitSelectionMode = {
                        exited = true
                        state = state.exitSelectionMode()
                    },
                    onBatchLock = { ids, locked -> lockCalls += ids to locked },
                    onBatchChangeProvider = { ids, providerId -> providerCalls += ids to providerId },
                    onBatchChangeDuration = { ids, seconds -> durationCalls += ids to seconds },
                    onBatchDelete = { ids -> deleteCalls += ids }
                )
            }
        }

        composeRule.onNodeWithTag(WAVE8_BATCH_BAR_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("已选 2/3 镜").assertIsDisplayed()
        composeRule.onNodeWithText("含1已锁").assertIsDisplayed()

        // 批量锁定 / 解锁
        composeRule.onNodeWithTag(WAVE8_BATCH_LOCK_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(WAVE8_BATCH_UNLOCK_TAG).performScrollTo().performClick()
        assertEquals(
            listOf(listOf("s1", "s2") to true, listOf("s1", "s2") to false),
            lockCalls
        )

        // 切换厂商 dropdown
        composeRule.onNodeWithTag(WAVE8_BATCH_PROVIDER_TAG).performScrollTo().performClick()
        composeRule.onNodeWithText(VideoProviderType.KLING.shortBadge).performClick()
        assertEquals(listOf(listOf("s1", "s2") to VideoProviderType.KLING.id), providerCalls)

        // 改时长 dialog：非法输入禁用确认，预设 chip 恢复可用并提交
        composeRule.onNodeWithTag(WAVE8_BATCH_DURATION_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(WAVE8_BATCH_DURATION_INPUT_TAG).performTextClearance()
        composeRule.onNodeWithTag(WAVE8_BATCH_DURATION_INPUT_TAG).performTextInput("99")
        composeRule.onNodeWithTag(WAVE8_BATCH_DURATION_CONFIRM_TAG).assertIsNotEnabled()
        composeRule.onNodeWithText("8s").performClick()
        composeRule.onNodeWithTag(WAVE8_BATCH_DURATION_CONFIRM_TAG).assertIsEnabled().performClick()
        assertEquals(listOf(listOf("s1", "s2") to 8), durationCalls)

        // 批量删除确认弹窗
        composeRule.onNodeWithTag(WAVE8_BATCH_DELETE_TAG).performScrollTo().performClick()
        composeRule.onNodeWithText("确认批量删除分镜？").assertIsDisplayed()
        composeRule.onNodeWithTag(WAVE8_BATCH_DELETE_CONFIRM_TAG).performClick()
        assertEquals(listOf(listOf("s1", "s2")), deleteCalls)

        // 全选 -> 清空 -> 完成退出
        composeRule.onNodeWithTag(WAVE8_BATCH_SELECT_ALL_TAG).performClick()
        assertEquals(3, state.selectionCount)
        composeRule.onNodeWithTag(WAVE8_BATCH_CLEAR_TAG).performClick()
        assertEquals(0, state.selectionCount)
        composeRule.onNodeWithTag(WAVE8_BATCH_EXIT_TAG).performClick()
        assertTrue(exited)
        composeRule.onNodeWithTag(WAVE8_BATCH_BAR_TAG).assertDoesNotExist()
    }

    @Test
    fun shotCardActionRowInvokesAllCallbacksAndRespectsDisabledAndBackupVisibility() {
        val events = mutableListOf<String>()
        var hasBackup by mutableStateOf(true)
        var canMerge by mutableStateOf(true)
        var canUp by mutableStateOf(true)
        var canDown by mutableStateOf(false)

        composeRule.setContent {
            HuangguoTheme {
                Wave8ShotCardActionRow(
                    shotId = "shot_8",
                    canMergeNext = canMerge,
                    canMoveUp = canUp,
                    canMoveDown = canDown,
                    hasPreLipSyncBackup = hasBackup,
                    onSplitShot = { events += "split:$it" },
                    onMergeWithNext = { events += "merge:$it" },
                    onMoveUp = { events += "up" },
                    onMoveDown = { events += "down" },
                    onOpenAiRewrite = { events += "rewrite:$it" },
                    onImportCustomAudio = { events += "audio:$it" },
                    onRollbackLipSync = { events += "rollback:$it" }
                )
            }
        }

        composeRule.onNodeWithTag(WAVE8_ACTION_SPLIT_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(WAVE8_ACTION_MERGE_NEXT_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(WAVE8_ACTION_MOVE_UP_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(WAVE8_ACTION_MOVE_DOWN_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(WAVE8_ACTION_AI_REWRITE_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(WAVE8_ACTION_IMPORT_AUDIO_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(WAVE8_ACTION_ROLLBACK_LIPSYNC_TAG).performScrollTo().performClick()

        assertEquals(
            listOf(
                "split:shot_8",
                "merge:shot_8",
                "up",
                "rewrite:shot_8",
                "audio:shot_8",
                "rollback:shot_8"
            ),
            events
        )

        // 关闭回滚备份与合并权限后，按钮应隐藏/禁用
        hasBackup = false
        canMerge = false
        canUp = false
        canDown = true
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(WAVE8_ACTION_ROLLBACK_LIPSYNC_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(WAVE8_ACTION_MERGE_NEXT_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(WAVE8_ACTION_MOVE_UP_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(WAVE8_ACTION_MOVE_DOWN_TAG).assertIsEnabled().performScrollTo().performClick()
        assertEquals("down", events.last())
    }
}
