package com.huangguo.drama.ui.comic

import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicWorksHubScopeTest {

    @Test
    fun selectedAndPrimaryExportScopesDoNotLeakUnselectedEditions() {
        val first = chapter("one", 1).copy(isPrimaryEdition = true, editionGroupId = "episode-1")
        val firstAlternate = chapter("alternate", 1).copy(isPrimaryEdition = false, editionGroupId = "episode-1")
        val second = chapter("two", 2).copy(isPrimaryEdition = true, editionGroupId = "episode-2")

        val selected = comicWorksPublishScopeForSelected(listOf(second, firstAlternate))
        assertEquals(listOf("alternate", "two"), selected.chapters.map { it.id })
        assertFalse(selected.allPrimaries)
        assertFalse(selected.chapters.contains(first))

        val allPrimaries = comicWorksPublishScopeForAllPrimaries(listOf(second, firstAlternate, first))
        assertEquals(listOf("one", "two"), allPrimaries.chapters.map { it.id })
        assertTrue(allPrimaries.allPrimaries)
        assertFalse(allPrimaries.chapters.contains(firstAlternate))
    }

    @Test
    fun draftAndFailedSnapshotsExposeTheNextProductionAction() {
        val draft = chapter("draft", 1).copy(
            panels = listOf(ComicPanel(id = "panel", panelIndex = 0, visualPrompt = "草稿分镜"))
        ).toComicWorksSnapshot(readyCount = 0, versionCount = 0)
        assertEquals(ComicWorksChapterStage.STORYBOARD, draft.stage)
        assertEquals("就绪 0/1 · 待出图 1 格", draft.progressSummary())
        assertEquals(1, draft.versionCount)

        val failed = chapter("failed", 2).copy(
            panels = listOf(ComicPanel(
                id = "panel", panelIndex = 0, visualPrompt = "待修分镜", needsRedraw = true
            ))
        ).toComicWorksSnapshot(readyCount = 1, versionCount = 2)
        assertEquals(ComicWorksChapterStage.NEEDS_ATTENTION, failed.stage)
        assertTrue(failed.progressSummary().contains("待修 1 格"))
    }

    private fun chapter(id: String, number: Int) = ComicChapter(
        id = id,
        projectId = "project",
        chapterNumber = number,
        title = "第 $number 话"
    )
}
