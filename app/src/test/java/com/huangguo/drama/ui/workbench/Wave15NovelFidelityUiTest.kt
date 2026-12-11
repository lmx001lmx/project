package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave15NovelFidelityUiTest {

    @Test
    fun dramaGenre_includesLongFormNovelGenresAndPreservesLegacyEntries() {
        val names = DramaGenre.entries.map { it.name }.toSet()
        // New long-form novel genres
        assertTrue(names.contains("NOVEL_GENERAL"))
        assertTrue(names.contains("XIANXIA_FANTASY"))
        assertTrue(names.contains("HISTORICAL_EPIC"))
        assertTrue(names.contains("SCI_FI_EPIC"))
        assertTrue(names.contains("SUSPENSE_MYSTERY"))
        // Backward-compatible legacy entries
        assertTrue(names.contains("ALL"))
        assertTrue(names.contains("AI_COMIC"))
        assertTrue(names.contains("DOMINEERING_CEO"))
        assertTrue(names.contains("GOD_OF_WAR"))
        assertTrue(names.contains("ANCIENT_MYSTERY"))
        assertTrue(names.contains("CYBER_SCI_FI"))
        assertTrue(names.contains("MY_WORKS"))
        assertEquals("长篇小说", DramaGenre.NOVEL_GENERAL.label)
    }

    @Test
    fun assembleFinishingUiState_defaultsSuspenseEndCardToFalse() {
        val defaultState = AssembleFinishingUiState()
        assertFalse(defaultState.enableSuspenseEndCard)

        val restoredShortList = AssembleFinishingUiState.fromPersistableList(emptyList())
        assertFalse(restoredShortList.enableSuspenseEndCard)

        val roundTripped = AssembleFinishingUiState.fromPersistableList(defaultState.toPersistableList())
        assertFalse(roundTripped.enableSuspenseEndCard)
    }

    @Test
    fun filterEpisodesByFidelity_filtersAllLowFidelityAndPendingAdapt() {
        val ep1 = Episode(id = "ep_1", projectId = "p1", episodeNumber = 1, title = "第一章", synopsis = "s1")
        val ep2 = Episode(id = "ep_2", projectId = "p1", episodeNumber = 2, title = "第二章", synopsis = "s2")
        val ep3 = Episode(id = "ep_3", projectId = "p1", episodeNumber = 3, title = "第三章", synopsis = "s3")
        val episodes = listOf(ep1, ep2, ep3)

        val reports = mapOf(
            "ep_1" to NovelFidelityReport(
                dialogueCoveragePercent = 92,
                missingCharacterNames = emptyList(),
                estimatedTotalDurationSec = 60,
                shotCount = 8,
                suggestions = emptyList(),
                summary = "忠实度优秀"
            ),
            "ep_2" to NovelFidelityReport(
                dialogueCoveragePercent = 70,
                missingCharacterNames = listOf("林墨"),
                estimatedTotalDurationSec = 45,
                shotCount = 6,
                suggestions = listOf("补齐遗漏对白"),
                summary = "存在遗漏"
            )
        )
        val progress = mapOf(
            "ep_1" to EpisodeShotProgressRow("ep_1", totalShots = 8, completedShots = 8, failedShots = 0),
            "ep_2" to EpisodeShotProgressRow("ep_2", totalShots = 6, completedShots = 4, failedShots = 0)
        )

        assertEquals(
            listOf("ep_1", "ep_2", "ep_3"),
            filterEpisodesByFidelity(episodes, ChapterFidelityFilter.ALL, reports, progress).map { it.id }
        )
        assertEquals(
            listOf("ep_2"),
            filterEpisodesByFidelity(episodes, ChapterFidelityFilter.LOW_FIDELITY, reports, progress).map { it.id }
        )
        assertEquals(
            listOf("ep_3"),
            filterEpisodesByFidelity(episodes, ChapterFidelityFilter.PENDING_ADAPT, reports, progress).map { it.id }
        )
    }
}
