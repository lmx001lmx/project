package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.model.Episode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterAdaptationTargetsTest {
    private val episodes = (1..5).map { number ->
        Episode("ep$number", "book", number, "同名章节", "简介", sourceNovelText = if (number == 4) " " else "正文$number")
    }
    private val progress = mapOf("ep2" to EpisodeShotProgressRow("ep2", 8, 0, 0))

    private fun targets(vararg ids: String) = chapterAdaptationTargets(episodes, "ep1", ids.toSet(), progress)

    @Test fun customShotCountsRejectInvalidValuesInsteadOfUsingThePreviousPreset() {
        for (n in listOf(1, 2, 3, 13, 41, 120)) assertEquals(n, parseShotTarget(n.toString()))
        for (bad in listOf("", "0", "121", "10000", "1.5", "-1", "12镜")) assertNull(parseShotTarget(bad))
        assertEquals(0, parseShotTarget("", allowAuto = true))
        assertNull(parseShotTarget("0", allowAuto = true))
    }

    @Test fun oneCheckedChapterOverridesTheOpenChapterById() {
        val selected = targets("ep3")
        assertEquals("正文3", selected.single?.sourceNovelText)
        assertEquals(listOf("ep3"), selected.pendingIds)
    }

    @Test fun checkedBatchOnlyIncludesEligibleIdsInChapterOrder() {
        val selected = targets("ep5", "ep4", "ep2", "ep3")
        assertNull(selected.single)
        assertEquals(listOf("ep3", "ep5"), selected.pendingIds)
    }

    @Test fun populatedChapterOnlyAllowsSingleReplacementAndBlankSourceNeverWidensScope() {
        assertEquals("ep2", targets("ep2").single?.id)
        assertTrue(targets("ep2").pendingIds.isEmpty())
        assertTrue(targets("ep4").pendingIds.isEmpty())
        assertTrue(targets("ep2", "ep4").pendingIds.isEmpty())
    }

    @Test fun removedSelectionCannotFallBackToOpenChapterOrWholeBook() {
        val selected = targets("ep3", "removed")
        assertTrue(selected.stale)
        assertNull(selected.single)
        assertTrue(selected.pendingIds.isEmpty())
    }

    @Test fun refreshingProgressKeepsRemainingSelectionAndDoesNotMutateSubmittedIds() {
        val checked = mutableSetOf("ep3", "ep5")
        val submitted = chapterAdaptationTargets(episodes, "ep1", checked, progress)
        val updated = chapterAdaptationTargets(episodes.map { it.copy(title = "新标题") }, "ep1", checked,
            progress + ("ep3" to EpisodeShotProgressRow("ep3", 12, 0, 0)))
        checked.clear()
        assertEquals(listOf("ep3", "ep5"), submitted.pendingIds)
        assertEquals(listOf("ep5"), updated.pendingIds)
    }

    @Test fun noSelectionUsesOpenChapterAndExplicitListOfAllPendingChapters() {
        assertEquals("ep1", targets().single?.id)
        assertEquals(listOf("ep1", "ep3", "ep5"), targets().pendingIds)
        assertNull(chapterAdaptationTargets(episodes, "missing", emptySet(), progress).single)
    }
}
