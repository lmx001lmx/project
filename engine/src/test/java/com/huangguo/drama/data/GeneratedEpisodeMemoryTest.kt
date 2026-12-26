package com.huangguo.drama.data

import com.huangguo.drama.domain.model.Episode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneratedEpisodeMemoryTest {
    @Test
    fun summariesSurviveRenumberingAndFallbackIncludesOnlyHistoryThroughCurrentEpisode() {
        val first = Episode("a", "p", 1, "渡口", "登船", storyMemorySummary = "已取得船票")
        val second = Episode("b", "p", 2, "夜航", "起雾")
        val third = Episode("c", "p", 3, "清晨", "到岸")
        val generated = listOf(third, second, first)
        for (offset in listOf(0, 5)) {
            val result = normalizeGeneratedEpisodes(offset, emptyList(), generated)
            assertEquals(listOf(offset + 1, offset + 2, offset + 3), result.map { it.episodeNumber })
            assertEquals("已取得船票", result[0].storyMemorySummary)
            assertTrue("登船" in result[1].storyMemorySummary && "起雾" in result[1].storyMemorySummary)
            assertFalse("到岸" in result[1].storyMemorySummary)
            assertTrue("到岸" in result[2].storyMemorySummary)
        }
    }
}
