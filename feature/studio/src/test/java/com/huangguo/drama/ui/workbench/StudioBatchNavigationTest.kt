package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.local.ShotImageModel
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioBatchNavigationTest {
    @Test fun foregroundProgressIsMonotonicAndCancellationReleasesOnlyTheSelectedEpisodes() = runBlocking {
        val session = ProjectStudioSessionState()
        var calls = 0
        val stopped = CompletableDeferred<Unit>()
        val adapt: ForegroundChapterBatch = { _, ids, _, _, progress ->
            calls++
            assertEquals(listOf("a", "b"), ids)
            progress(1, 2, "第一章已完成")
            progress(0, 2, "过时消息")
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        startForegroundBatch(session, adapt, "p", listOf("a", "a", "b"), 10, 2)
        startForegroundBatch(session, adapt, "p", listOf("a"), 10, 1)
        val active = checkNotNull(session.foregroundBatch)
        yield()
        assertEquals(1, calls)
        assertEquals("第一章已完成", active.message)
        assertFalse(session.canAdaptEpisode("a"))
        assertTrue(session.canAdaptEpisode("c"))
        active.cancel()
        stopped.await()
        yield()
        active.progress(2, "取消后回调")
        assertEquals("第一章已完成", active.message)
        assertNull(session.foregroundBatch)
        assertTrue(session.canAdaptEpisode("a"))
        assertTrue(session.statusBanner.orEmpty().contains("已取消"))
    }

    @Test fun emptySelectionCannotWidenToTheEntireBookAndFailureCanBeRetried() = runBlocking {
        val session = ProjectStudioSessionState()
        var calls = 0
        val adapt: ForegroundChapterBatch = { _, _, _, _, _ ->
            calls++
            if (calls == 1) Result.failure(IllegalStateException("第二章失败")) else Result.success(1)
        }
        startForegroundBatch(session, adapt, "p", listOf(" "), 10, 1)
        assertEquals(0, calls)
        startForegroundBatch(session, adapt, "p", listOf("b"), 10, 1)
        assertEquals("第二章失败", session.batchDetails)
        startForegroundBatch(session, adapt, "p", listOf("b"), 10, 1)
        assertNull(session.batchDetails)
        assertEquals(2, calls)
    }

    @Test fun bookFiltersDistinguishActualOutputFromOverridesAndSortByChapter() {
        val a = StoryboardShot("a", "first", "p", 3, visualPrompt = "港口", dialogue = "", status = ShotStatus.FAILED)
        val b = a.copy(id = "b", episodeId = "last", shotIndex = 1, modelName = "provider/agnes", keyframeLocalPath = "a.png")
        val c = b.copy(id = "c", status = ShotStatus.DRAFT, keyframeLocalPath = "")
        val shots = listOf(c, b, a, a.copy(id = "deleted", episodeId = "missing"))
        val numbers = mapOf("first" to 1, "last" to 31)
        val matches = bookShotMatches(shots, numbers, true, setOf("a"))
        assertEquals(listOf("a", "b"), matches.map { it.shot.id })
        assertTrue(matches.first().label.contains("已指定"))
        assertTrue(matches.last().label.contains("成图使用"))
        assertEquals(listOf("a", "b"), bookShotMatches(shots, numbers, false, emptySet()).map { it.shot.id })
    }

    @Test fun batchModelSelectionAndFiltersUseTheProfileIdentity() {
        val first = ShotImageModel("id-a", "甲", "custom-image", "A", true, false, 4, true, isAgnes = true)
        val second = first.copy(id = "id-b", name = "乙", isAgnes = false)
        val models = listOf(first, second)
        assertEquals("id-a", batchImageProfileId(models, " 甲 "))
        assertEquals("id-b", batchImageProfileId(models, "id-b"))
        assertEquals("", batchImageProfileId(models, ""))
        assertTrue(runCatching { batchImageProfileId(models, "CUSTOM-IMAGE") }.isFailure)
        assertTrue(runCatching { batchImageProfileId(models, "deleted") }.isFailure)
        val shot = StoryboardShot("a", "e", "p", 1, visualPrompt = "港口", dialogue = "")
        val shots = listOf(shot, shot.copy(id = "b"), shot.copy(id = "c", modelName = "gemini-2.5-flash",
            keyframeLocalPath = "c.png"), shot.copy(id = "d", modelName = "provider/agnes", keyframeLocalPath = "d.png"))
        val directions = mapOf("a" to ShotImageSettings(profileId = "id-a"), "b" to ShotImageSettings(profileId = "id-b"))
        val matches = filterShotsForReview(shots, StoryboardReviewQuickFilter.MODEL_FLASH, null, directions,
            profiles = models.associateBy { it.id })
        assertEquals(listOf("a", "d"), matches.map { it.id })
    }
}
