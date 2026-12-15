package com.huangguo.drama

import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.extractShotFrameAtMsImpl
import com.huangguo.drama.data.loadFilmPlayback
import com.huangguo.drama.ui.workbench.ProjectStudioWave2Actions

internal fun buildStudioWave2Actions(
    repository: DramaRepository
): ProjectStudioWave2Actions {
    return ProjectStudioWave2Actions(
        onLoadEpisodeReviewNotes = { epId ->
            repository.getShotReviewNotesForEpisode(epId)
        },
        onAddShotReviewNote = { projId, epId, shotId, tag, comment ->
            repository.addShotReviewNote(projId, epId, shotId, tag, comment)
        },
        onAddShotReviewNoteWithTimestamp = { projId, epId, shotId, tag, comment, timestampMs ->
            repository.addShotReviewNote(projId, epId, shotId, tag, comment, timestampMs)
        },
        onToggleShotReviewNoteResolved = { noteId, resolved ->
            repository.toggleShotReviewNoteResolved(noteId, resolved)
        },
        onDeleteShotReviewNote = { noteId ->
            repository.deleteShotReviewNote(noteId)
        },
        onGenerateCharacterTurnaround = { projId, charId ->
            repository.generateCharacterTurnaroundSheet(projId, charId)
        },
        onLoadTurnaroundCharacterIds = { projId ->
            repository.getTurnaroundCharacterIds(projId)
        },
        onLoadEpisodeSnapshots = { epId ->
            repository.listEpisodeSnapshots(epId)
        },
        onSaveEpisodeSnapshot = { projId, epId, label ->
            repository.saveEpisodeSnapshot(projId, epId, label)
        },
        onRestoreEpisodeSnapshot = { epId, snapshotId ->
            repository.restoreEpisodeSnapshot(epId, snapshotId)
        },
        onDeleteEpisodeSnapshot = { epId, snapshotId ->
            repository.deleteEpisodeSnapshot(epId, snapshotId)
        },
        onPreviewBatchReplace = { projId, epId, findText, replaceText, fieldScope, ignoreCase ->
            repository.previewBatchReplaceShots(projId, epId, findText, replaceText, fieldScope, ignoreCase)
        },
        onApplyBatchReplace = { projId, epId, findText, replaceText, fieldScope, ignoreCase ->
            repository.applyBatchReplaceShots(projId, epId, findText, replaceText, fieldScope, ignoreCase)
        },
        onLoadStyleControls = { projId ->
            repository.getProjectStyleControls(projId)
        },
        onUpdateStyleControls = { projId, moodboardLocalPath, moodboardUrl, globalSeed ->
            repository.updateProjectStyleControls(projId, moodboardLocalPath, moodboardUrl, globalSeed)
        },
        onLoadCharacterVoiceSpeeds = {
            repository.getCharacterVoiceSpeedMap()
        },
        onUpdateCharacterVoiceSpeed = { charId, speed ->
            repository.updateCharacterVoiceSpeed(charId, speed)
        },
        loadFilmPlayback = { id, version -> repository.loadFilmPlayback(id, version) },
        captureFilmFrame = { film, shotId, filmMs -> repository.extractShotFrameAtMsImpl(shotId, filmMs, true, film) },
        onExtractShotFrameAtMs = { shotId, timestampMs, setAsNextShotFirstFrame ->
            repository.extractShotFrameAtMs(shotId, timestampMs, setAsNextShotFirstFrame)
        }
    )
}
