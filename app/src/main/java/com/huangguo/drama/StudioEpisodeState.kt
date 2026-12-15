package com.huangguo.drama

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.domain.model.Episode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Keep selection saveable. Analysis results and in-flight checks live only in this project session.
internal class StudioEpisodeState(selection: MutableState<String>) {
    var selectedId by selection
        private set
    var undoVersion by mutableIntStateOf(0)
    private val analysisVersions = mutableMapOf<String, Any>()
    var promptSummary by mutableStateOf("")
        private set
    var riskyCount by mutableIntStateOf(0)
        private set
    var highRiskCount by mutableIntStateOf(0)
        private set
    var pacingScore by mutableStateOf<Int?>(null)
        private set
    var pacingSummary by mutableStateOf("")
        private set

    fun select(previousId: String, episodeId: String) {
        selectedId = episodeId
        if (previousId == episodeId) return
        analysisVersions.clear()
        updatePromptLint("", 0, 0)
        updatePacing(null, "")
    }

    fun updatePromptLint(summary: String, risky: Int, highRisk: Int) {
        promptSummary = summary
        riskyCount = risky
        highRiskCount = highRisk
    }

    fun updatePacing(score: Int?, summary: String) {
        pacingScore = score
        pacingSummary = summary
    }

    fun beginAnalysis(kind: String, episode: String, activeEpisodeId: String): () -> Unit {
        // A -> B -> A must not revive an earlier request after the map is cleared.
        val version = Any()
        val expected = selectedId
        if (episode != activeEpisodeId || (expected.isNotBlank() && expected != episode)) {
            throw CancellationException("已切换剧集")
        }
        analysisVersions[kind] = version
        return {
            if (analysisVersions[kind] !== version || selectedId != expected) throw CancellationException("分析已过期")
        }
    }
}

@Composable
internal fun rememberStudioEpisodeState(projectId: String, repository: DramaRepository): StudioEpisodeState {
    val selection = rememberSaveable(projectId) { mutableStateOf("") }
    val state = remember(projectId) { StudioEpisodeState(selection) }
    LaunchedEffect(projectId, state.selectedId) {
        val id = state.selectedId.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        kotlinx.coroutines.delay(150)
        withContext(Dispatchers.IO) { repository.saveLastActiveEpisodeId(projectId, id) }
    }
    return state
}

internal fun resolveActiveEpisodeIdForUndo(
    activeEpisodeId: String,
    episodes: List<Episode>
): String = activeEpisodeId.trim().takeIf { id -> episodes.any { it.id == id } }
    ?: episodes.firstOrNull()?.id.orEmpty()
