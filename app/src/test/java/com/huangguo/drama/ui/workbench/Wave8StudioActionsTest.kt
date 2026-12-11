package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.ReframeMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
        assertEquals(Result.success(0), noop.onBatchChangeProvider("ep_1", listOf("shot_1"), "kling", "v1"))
        assertEquals(Result.success(0), noop.onBatchChangeDuration("ep_1", listOf("shot_1"), 6))
        assertEquals(Result.success(0), noop.onBatchDeleteShots("ep_1", listOf("shot_1")))
        assertTrue(noop.onRollbackLipSync("shot_1").isFailure)
        assertTrue(noop.onImportShotAudio("shot_1", File("voice.wav")).isFailure)
        noop.onOpenGlobalSearch()
        noop.onOpenSingleShotRewrite("shot_1")
        noop.onOpenProjectModelRouting("proj_1")
        assertTrue(noop.onReframeEpisodeVideo("ep_1", 1080, 1920, ReframeMode.BLUR_PILLARBOX, 0f).isFailure)
        assertTrue(noop.onExportFcpXmlZip("ep_1").isFailure)
        assertEquals("", noop.onEnqueueBackgroundAssemble("ep_1", true))
        assertEquals("", noop.onEnqueueBackgroundMergeLongFilm("proj_1", listOf("ep_1")))
        assertTrue(noop.onBatchArchiveEpisodes("proj_1", listOf("ep_1"), "zip").isFailure)
    }

    @Test
    fun hasAnyCustomHandlerDetectsEverySingleOverriddenCallback() {
        val shot = sampleShot()
        val dummyFile = File("out.zip")

        val singleOverrides = listOf(
            StudioWave8Actions(onSplitShot = { Result.success(shot to shot.copy(id = "shot_2")) }),
            StudioWave8Actions(onMergeWithNextShot = { _, _ -> Result.success(shot) }),
            StudioWave8Actions(onMoveShot = { _, _, _ -> Result.success(Unit) }),
            StudioWave8Actions(onBatchLockShots = { ids, _ -> Result.success(ids.size) }),
            StudioWave8Actions(onBatchChangeProvider = { _, ids, _, _ -> Result.success(ids.size) }),
            StudioWave8Actions(onBatchChangeDuration = { _, ids, _ -> Result.success(ids.size) }),
            StudioWave8Actions(onBatchDeleteShots = { _, ids -> Result.success(ids.size) }),
            StudioWave8Actions(onRollbackLipSync = { Result.success(shot) }),
            StudioWave8Actions(onImportShotAudio = { _, _ -> Result.success(shot) }),
            StudioWave8Actions(onOpenGlobalSearch = { }),
            StudioWave8Actions(onOpenSingleShotRewrite = { _ -> }),
            StudioWave8Actions(onOpenProjectModelRouting = { _ -> }),
            StudioWave8Actions(onReframeEpisodeVideo = { _, _, _, _, _ -> Result.success(dummyFile) }),
            StudioWave8Actions(onExportFcpXmlZip = { Result.success(dummyFile) }),
            StudioWave8Actions(onEnqueueBackgroundAssemble = { _, _ -> "work_assemble_1" }),
            StudioWave8Actions(onEnqueueBackgroundMergeLongFilm = { _, _ -> "work_merge_1" }),
            StudioWave8Actions(onBatchArchiveEpisodes = { _, _, _ -> Result.success(dummyFile) })
        )

        assertEquals(17, singleOverrides.size)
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
        val outputFile = File("archive.zip")

        val actions = StudioWave8Actions(
            onSplitShot = { Result.success(first to second) },
            onMergeWithNextShot = { _, _ -> Result.success(first) },
            onMoveShot = { _, _, _ -> Result.success(Unit) },
            onBatchLockShots = { ids, locked -> Result.success(if (locked) ids.size else 0) },
            onBatchChangeProvider = { _, ids, _, _ -> Result.success(ids.size) },
            onBatchChangeDuration = { _, ids, _ -> Result.success(ids.size) },
            onBatchDeleteShots = { _, ids -> Result.success(ids.size) },
            onRollbackLipSync = { Result.success(first) },
            onImportShotAudio = { _, _ -> Result.success(first) },
            onOpenGlobalSearch = { openedSearch = true },
            onOpenSingleShotRewrite = { rewriteShotId = it },
            onOpenProjectModelRouting = { routingProjectId = it },
            onReframeEpisodeVideo = { _, _, _, _, _ -> Result.success(outputFile) },
            onExportFcpXmlZip = { Result.success(outputFile) },
            onEnqueueBackgroundAssemble = { epId, burn -> "assemble:$epId:$burn" },
            onEnqueueBackgroundMergeLongFilm = { projId, eps -> "merge:$projId:${eps.size}" },
            onBatchArchiveEpisodes = { _, _, _ -> Result.success(outputFile) }
        )

        assertTrue(actions.hasAnyCustomHandler())
        assertEquals(Result.success(first to second), actions.onSplitShot("shot_a"))
        assertEquals(Result.success(first), actions.onMergeWithNextShot("shot_a", "shot_b"))
        assertEquals(Result.success(Unit), actions.onMoveShot("ep_1", "shot_a", 0))
        assertEquals(Result.success(2), actions.onBatchLockShots(listOf("shot_a", "shot_b"), true))
        assertEquals(Result.success(2), actions.onBatchChangeProvider("ep_1", listOf("shot_a", "shot_b"), "kling", "v2"))
        assertEquals(Result.success(1), actions.onBatchChangeDuration("ep_1", listOf("shot_a"), 5))
        assertEquals(Result.success(1), actions.onBatchDeleteShots("ep_1", listOf("shot_b")))
        assertEquals(Result.success(first), actions.onRollbackLipSync("shot_a"))
        assertEquals(Result.success(first), actions.onImportShotAudio("shot_a", File("custom.wav")))
        actions.onOpenGlobalSearch()
        actions.onOpenSingleShotRewrite("shot_a")
        actions.onOpenProjectModelRouting("proj_1")
        assertTrue(openedSearch)
        assertEquals("shot_a", rewriteShotId)
        assertEquals("proj_1", routingProjectId)
        assertEquals(Result.success(outputFile), actions.onReframeEpisodeVideo("ep_1", 1080, 1920, ReframeMode.CENTER_CROP, 0.25f))
        assertEquals(Result.success(outputFile), actions.onExportFcpXmlZip("ep_1"))
        assertEquals("assemble:ep_1:true", actions.onEnqueueBackgroundAssemble("ep_1", true))
        assertEquals("merge:proj_1:2", actions.onEnqueueBackgroundMergeLongFilm("proj_1", listOf("ep_1", "ep_2")))
        assertEquals(Result.success(outputFile), actions.onBatchArchiveEpisodes("proj_1", listOf("ep_1", "ep_2"), "zip"))
    }
}
