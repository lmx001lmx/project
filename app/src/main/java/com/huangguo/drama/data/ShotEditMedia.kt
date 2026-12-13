package com.huangguo.drama.data

import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.sync.withLock

internal fun StoryboardShot.hasActiveVideoWork() = when (status) {
    ShotStatus.QUEUED, ShotStatus.SUBMITTING, ShotStatus.POLLING, ShotStatus.DOWNLOADING -> true
    else -> false
}

// During a paid re-render the previous completed video stays in Room until acceptance.
// Check both the live claim and the persisted state, from inside the write transaction.
internal fun DramaRepository.requireNoVideoWork(shot: StoryboardShot) {
    check(!shot.hasActiveVideoWork() && !isVideoGenerating(shot.id)) {
        "分镜 #${shot.shotIndex} 有在途视频任务，请先续接或等待任务结束"
    }
}

internal fun DramaRepository.requireShotEditable(shot: StoryboardShot) {
    check(!isShotLocked(shot.id)) { "分镜 #${shot.shotIndex} 已锁定，请先解锁" }
    requireNoVideoWork(shot)
}

/** A dialog owns only fields changed since it opened. Compare the paired frame references together. */
internal fun StoryboardShot.mergeDialogChanges(base: StoryboardShot, edited: StoryboardShot): StoryboardShot {
    require(listOf(base, edited).all { it.id == id && it.episodeId == episodeId && it.projectId == projectId }) {
        "分镜归属已变化，请重新打开"
    }
    fun <T> merge(label: String, read: (StoryboardShot) -> T): T {
        val before = read(base)
        val after = read(edited)
        val latest = read(this)
        if (before == after) return latest
        check(latest == before || latest == after) { "$label 已被其他操作修改，请复制需要保留的内容并重新打开分镜" }
        return after
    }
    val frame = merge("首帧") { it.firstFrameUrl to it.keyframeLocalPath }
    return copy(
        visualPrompt = merge("画面提示词") { it.visualPrompt },
        dialogue = merge("对白") { it.dialogue },
        narration = merge("旁白") { it.narration },
        cameraMovement = merge("运镜") { it.cameraMovement },
        scale = merge("景别") { it.scale },
        durationSeconds = merge("时长") { it.durationSeconds },
        characterIds = merge("角色绑定") { it.characterIds },
        sceneId = merge("场景绑定") { it.sceneId },
        firstFrameUrl = frame.first, keyframeLocalPath = frame.second
    )
}

internal fun ShotTake.isOriginalFor(shot: StoryboardShot): Boolean =
    shotId == shot.id && projectId == shot.projectId && remoteVideoUrl == shot.remoteVideoUrl &&
        (id.startsWith("take_pre_lipsync_") || note.contains("对口型前"))

/** A random historical Take may predate the current script; only use a marked backup. */
internal fun DramaRepository.originalBeforeLipSync(shot: StoryboardShot, takes: List<ShotTake>): ShotTake? {
    if (shot.lipSyncedVideoPath.isBlank()) return null
    val synced = canonicalOrAbsolute(shot.lipSyncedVideoPath)
    return takes.firstOrNull { take ->
        take.isOriginalFor(shot) && validateExistingMediaPath(take.localVideoPath).isNotEmpty() &&
            canonicalOrAbsolute(take.localVideoPath) != synced
    }
}

internal suspend fun DramaRepository.applyRegenerationPrompt(expected: StoryboardShot, prompt: String): StoryboardShot =
    lockedShotsMutex.withLock {
        runInRoomTransaction {
            check(dao.getShot(expected.id)?.toDomain() == expected) { "分镜已变化，未应用重绘提示词" }
            requireShotEditable(expected)
            checkNotNull(saveShotEditableFields(expected.copy(visualPrompt = prompt))) { "分镜已变化，未应用重绘提示词" }
        }
    }

/** Invalidate pointers, never delete files: undo, Takes and snapshots may still own them. */
internal fun StoryboardShot.invalidateChangedMedia(previous: StoryboardShot): StoryboardShot {
    val artworkChanged = visualPrompt != previous.visualPrompt || characterIds != previous.characterIds ||
        sceneId != previous.sceneId || scale != previous.scale || emotionMood != previous.emotionMood
    val voiceChanged = dialogue != previous.dialogue || narration != previous.narration ||
        characterIds != previous.characterIds || emotionMood != previous.emotionMood
    val videoChanged = artworkChanged || voiceChanged || cameraMovement != previous.cameraMovement ||
        durationSeconds != previous.durationSeconds || firstFrameUrl != previous.firstFrameUrl ||
        lastFrameUrl != previous.lastFrameUrl || keyframeLocalPath != previous.keyframeLocalPath
    if (!videoChanged) return this
    check(!previous.hasActiveVideoWork()) { "分镜有在途视频任务，请先续接或等待任务结束" }
    return copy(
        localAudioPath = if (voiceChanged) "" else localAudioPath,
        audioDurationMs = if (voiceChanged) 0L else audioDurationMs,
        lipSyncedVideoPath = "",
        keyframeLocalPath = if (artworkChanged && previous.keyframeLocalPath == keyframeLocalPath) "" else keyframeLocalPath,
        firstFrameUrl = if (artworkChanged && previous.firstFrameUrl == firstFrameUrl) "" else firstFrameUrl,
        status = ShotStatus.DRAFT, progressPercent = 0, errorMessage = "", localVideoPath = "",
        remoteTaskId = "", remoteVideoUrl = "", remotePollEndpoint = ""
    )
}
