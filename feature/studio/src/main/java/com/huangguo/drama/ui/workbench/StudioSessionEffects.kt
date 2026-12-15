package com.huangguo.drama.ui.workbench

import androidx.activity.compose.BackHandler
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
    BackHandler(enabled = episodeState.preview != null) {
        episodeState.preview = null
    }
    DisposableEffect(session) {
        onDispose {
            runCatching { session.activeVoicePlayer?.release() }
            session.activeVoicePlayer = null
            session.exportJobTracker.clearIfSame(null)
        }
    }

    LaunchedEffect(selectedEpisodeId, wave2Actions.onLoadEpisodeReviewNotes) {
        val loader = wave2Actions.onLoadEpisodeReviewNotes
        if (selectedEpisodeId.isNotBlank() && loader != null) {
            episodeState.episodeReviewNotes = runCatchingCancellable { loader(selectedEpisodeId) }.getOrElse { emptyList() }
        }
    }
    LaunchedEffect(selectedEpisodeId, wave2Actions.onLoadEpisodeSnapshots) {
        val loader = wave2Actions.onLoadEpisodeSnapshots
        if (selectedEpisodeId.isNotBlank() && loader != null) {
            episodeState.episodeSnapshots = runCatchingCancellable { loader(selectedEpisodeId) }.getOrElse { emptyList() }
        }
    }
    LaunchedEffect(projectId, characterCount, wave2Actions.onLoadTurnaroundCharacterIds) {
        val loader = wave2Actions.onLoadTurnaroundCharacterIds
        if (loader != null) {
            session.turnaroundCharacterIds = runCatchingCancellable { loader(projectId) }.getOrElse { emptySet() }
        }
    }
    LaunchedEffect(projectId, wave2Actions.onLoadStyleControls) {
        val loader = wave2Actions.onLoadStyleControls
        if (loader != null) {
            session.styleControls = runCatchingCancellable { loader(projectId) }.getOrElse { ProjectStyleControls() }
        }
    }
    LaunchedEffect(projectId, characterCount, wave2Actions.onLoadCharacterVoiceSpeeds) {
        val loader = wave2Actions.onLoadCharacterVoiceSpeeds
        if (loader != null) {
            session.characterVoiceSpeeds = runCatchingCancellable { loader() }.getOrElse { emptyMap() }
        }
    }
}
