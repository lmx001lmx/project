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
        val loader = wave2Actions.onLoadEpisodeReviewNotes
        if (selectedEpisodeId.isBlank()) {
            episodeState.episodeReviewNotes = emptyList()
        } else if (loader != null) {
            runCatchingCancellable { loader(selectedEpisodeId) }
                .onSuccess { episodeState.episodeReviewNotes = it }
        }
    }
    LaunchedEffect(episodeState, selectedEpisodeId, wave2Actions.onLoadEpisodeSnapshots) {
        val loader = wave2Actions.onLoadEpisodeSnapshots
        if (selectedEpisodeId.isBlank()) {
            episodeState.episodeSnapshots = emptyList()
        } else if (loader != null) {
            runCatchingCancellable { loader(selectedEpisodeId) }
                .onSuccess { episodeState.episodeSnapshots = it }
        }
    }
    LaunchedEffect(session, projectId, characterCount, wave2Actions.onLoadTurnaroundCharacterIds) {
        val loader = wave2Actions.onLoadTurnaroundCharacterIds
        if (loader != null) {
            runCatchingCancellable { loader(projectId) }
                .onSuccess { session.turnaroundCharacterIds = it }
        }
    }
    LaunchedEffect(session, projectId, wave2Actions.onLoadStyleControls) {
        val loader = wave2Actions.onLoadStyleControls
        if (loader != null) {
            runCatchingCancellable { loader(projectId) }
                .onSuccess { session.styleControls = it }
        }
    }
}
