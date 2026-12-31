package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave8StudioActionsTest {

    private fun sampleShot(id: String = "shot_1") = StoryboardShot(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = 1,
        dialogue = "测试台词",
        visualPrompt = "测试画面提示词"
    )

    @Test
    fun noopAndDefaultInstanceReportNoCustomHandlers() = runTest {
        val noop = StudioWave8Actions.noop()
        val defaultInstance = StudioWave8Actions()

        assertEquals(noop, defaultInstance)
        assertFalse(noop.hasAnyCustomHandler())
        assertFalse(defaultInstance.hasAnyCustomHandler())

        assertTrue(noop.onSplitShot("shot_1").isFailure)
        assertTrue(noop.onMergeWithNextShot("shot_1", "shot_2").isFailure)
        assertTrue(noop.onMoveShot("ep_1", "shot_1", 2).isFailure)
        assertEquals(Result.success(0), noop.onBatchLockShots(listOf("shot_1"), true))
        assertEquals(Result.success(0), noop.onBatchDeleteShots("ep_1", listOf("shot_1")))
        noop.onOpenGlobalSearch()
        noop.onOpenSingleShotRewrite("shot_1")
        noop.onOpenProjectModelRouting("proj_1")
    }

    @Test
    fun hasAnyCustomHandlerDetectsEverySingleOverriddenCallback() {
        val shot = sampleShot()

        val singleOverrides = listOf(
            StudioWave8Actions(onSplitShot = { Result.success(shot to shot.copy(id = "shot_2")) }),
            StudioWave8Actions(onMergeWithNextShot = { _, _ -> Result.success(shot) }),
            StudioWave8Actions(onMoveShot = { _, _, _ -> Result.success(Unit) }),
            StudioWave8Actions(shotModels = ShotModelActions(emptyList(), { Result.success("") },
                { _, id -> Result.success(id) }, {}, { _, _, _, id, _ -> Result.success(id) })),
            StudioWave8Actions(onSetChapterImagePrompt = { _, ids, locked, _, _, _ -> Result.success(ids.size - locked.size) }),
            StudioWave8Actions(onSaveShotImage = { _, _ -> Result.success(Unit) }),
            StudioWave8Actions(onSetChapterLocked = { _, ids, _ -> Result.success(ids.size) }),
            StudioWave8Actions(onBatchLockShots = { ids, _ -> Result.success(ids.size) }),
            StudioWave8Actions(onBatchDeleteShots = { _, ids -> Result.success(ids.size) }),
            StudioWave8Actions(onOpenGlobalSearch = { }),
            StudioWave8Actions(onOpenSingleShotRewrite = { _ -> }),
            StudioWave8Actions(onOpenProjectModelRouting = { _ -> }),
        )

        assertEquals(12, singleOverrides.size)
        singleOverrides.forEachIndexed { index, actions ->
            assertTrue("Expected custom handler at index $index to be detected", actions.hasAnyCustomHandler())
        }
    }

    @Test
    fun customHandlersReceiveArgumentsAndReturnExpectedResults() = runTest {
        var openedSearch = false
        var rewriteShotId = ""
        var routingProjectId = ""
        val first = sampleShot("shot_a")
        val second = sampleShot("shot_b")

        val actions = StudioWave8Actions(
            onSplitShot = { Result.success(first to second) },
            onMergeWithNextShot = { _, _ -> Result.success(first) },
            onMoveShot = { _, _, _ -> Result.success(Unit) },
            onBatchLockShots = { ids, locked -> Result.success(if (locked) ids.size else 0) },
            onBatchDeleteShots = { _, ids -> Result.success(ids.size) },
            onOpenGlobalSearch = { openedSearch = true },
            onOpenSingleShotRewrite = { rewriteShotId = it },
            onOpenProjectModelRouting = { routingProjectId = it },
        )

        assertTrue(actions.hasAnyCustomHandler())
        assertEquals(Result.success(first to second), actions.onSplitShot("shot_a"))
        assertEquals(Result.success(first), actions.onMergeWithNextShot("shot_a", "shot_b"))
        assertEquals(Result.success(Unit), actions.onMoveShot("ep_1", "shot_a", 0))
        assertEquals(Result.success(2), actions.onBatchLockShots(listOf("shot_a", "shot_b"), true))
        assertEquals(Result.success(1), actions.onBatchDeleteShots("ep_1", listOf("shot_b")))
        actions.onOpenGlobalSearch()
        actions.onOpenSingleShotRewrite("shot_a")
        actions.onOpenProjectModelRouting("proj_1")
        assertTrue(openedSearch)
        assertEquals("shot_a", rewriteShotId)
        assertEquals("proj_1", routingProjectId)
    }
}
