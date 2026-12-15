package com.huangguo.drama

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class StudioEpisodeStateTest {
    private val selection = mutableStateOf("A")
    private val state = StudioEpisodeState(selection)

    @Test
    fun switchingEpisodesClearsResultsButReselectingKeepsThem() {
        state.updatePromptLint("提示词", 3, 1)
        state.updatePacing(75, "节奏")
        state.select("A", "A")
        assertEquals("提示词", state.promptSummary)
        assertEquals("节奏", state.pacingSummary)
        state.select("A", "B")
        assertEquals("B", selection.value)
        assertEquals("", state.promptSummary)
        assertEquals(0, state.riskyCount)
        assertEquals(0, state.highRiskCount)
        assertNull(state.pacingScore)
        assertEquals("", state.pacingSummary)
    }

    @Test
    fun returningToAnEpisodeCannotReviveAnEarlierAnalysis() {
        val old = state.beginAnalysis("lint", "A", "A")
        state.select("A", "B")
        state.select("B", "A")
        val current = state.beginAnalysis("lint", "A", "A")
        assertThrows(CancellationException::class.java) { old() }
        current()
    }

    @Test
    fun onlyTheNewestAnalysisOfEachKindCanApply() {
        val first = state.beginAnalysis("lint", "A", "A")
        val pacing = state.beginAnalysis("pacing", "A", "A")
        val second = state.beginAnalysis("lint", "A", "A")
        assertThrows(CancellationException::class.java) { first() }
        assertThrows(CancellationException::class.java) { state.beginAnalysis("lint", "B", "A") }
        assertThrows(CancellationException::class.java) { state.beginAnalysis("lint", "B", "B") }
        pacing()
        second()
    }
}
