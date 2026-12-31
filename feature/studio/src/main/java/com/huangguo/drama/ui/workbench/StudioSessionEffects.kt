package com.huangguo.drama.ui.workbench

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import com.huangguo.drama.data.ProjectStyleControls
import com.huangguo.drama.runCatchingCancellable

@Composable
internal fun StudioSessionEffects(
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    projectId: String,
    selectedEpisodeId: String,
    characterCount: Int,
    wave2Actions: ProjectStudioWave2Actions
) {
    DisposableEffect(session) {
        onDispose {
            session.exportJobTracker.cancelActive()
        }
    }

    LaunchedEffect(episodeState, selectedEpisodeId, wave2Actions.onLoadEpisodeReviewNotes) {
        episodeState.episodeReviewNotes = emptyList()
        val loader = wave2Actions.onLoadEpisodeReviewNotes
        if (selectedEpisodeId.isNotBlank() && loader != null) {
            runCatchingCancellable { loader(selectedEpisodeId) }
                .onSuccess { episodeState.episodeReviewNotes = it }
        }
    }
    LaunchedEffect(episodeState, selectedEpisodeId, wave2Actions.onLoadEpisodeSnapshots) {
        episodeState.episodeSnapshots = emptyList()
        val loader = wave2Actions.onLoadEpisodeSnapshots
        if (selectedEpisodeId.isNotBlank() && loader != null) {
            runCatchingCancellable { loader(selectedEpisodeId) }
                .onSuccess { episodeState.episodeSnapshots = it }
        }
    }
    LaunchedEffect(session, projectId, characterCount, wave2Actions.onLoadTurnaroundCharacterIds) {
        session.turnaroundCharacterIds = emptySet()
        val loader = wave2Actions.onLoadTurnaroundCharacterIds
        if (projectId.isNotBlank() && loader != null) {
            runCatchingCancellable { loader(projectId) }
                .onSuccess { session.turnaroundCharacterIds = it }
        }
    }
    LaunchedEffect(session, projectId, wave2Actions.onLoadStyleControls) {
        session.styleControls = ProjectStyleControls()
        val loader = wave2Actions.onLoadStyleControls
        if (projectId.isNotBlank() && loader != null) {
            runCatchingCancellable { loader(projectId) }
                .onSuccess { session.styleControls = it }
        }
    }
}
