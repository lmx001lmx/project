package com.huangguo.drama.data

import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.sync.withLock

internal fun StoryboardShot.hasActiveShotWork() = when (status) {
    ShotStatus.QUEUED, ShotStatus.SUBMITTING, ShotStatus.POLLING, ShotStatus.DOWNLOADING -> true
    else -> false
}

internal fun requireNoActiveShotWork(shot: StoryboardShot) {
    check(!shot.hasActiveShotWork()) {
        "分镜 #${shot.shotIndex} 有在途任务，请等待任务结束"
    }
}

internal fun DramaRepository.requireShotEditable(shot: StoryboardShot) {
    check(!isShotLocked(shot.id)) { "分镜 #${shot.shotIndex} 已锁定，请先解锁" }
    requireNoActiveShotWork(shot)
}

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
    return copy(
        visualPrompt = merge("画面提示词") { it.visualPrompt },
        dialogue = merge("对白") { it.dialogue },
        narration = merge("旁白") { it.narration },
        scale = merge("景别") { it.scale },
        characterIds = merge("角色绑定") { it.characterIds },
        sceneId = merge("场景绑定") { it.sceneId },
        keyframeLocalPath = merge("关键帧") { it.keyframeLocalPath },
        modelName = if (edited.keyframeLocalPath == base.keyframeLocalPath) modelName else ""
    )
}

suspend fun DramaRepository.applyRegenerationPrompt(expected: StoryboardShot, prompt: String): StoryboardShot =
    lockedShotsMutex.withLock {
        runInRoomTransaction {
            check(dao.getShot(expected.id)?.toDomain() == expected) { "分镜已变化，未应用重绘提示词" }
            requireShotEditable(expected)
            check(readShotImageSettings(expected).activePromptOverride() == null) {
                "本镜已自定义最终提示词，请在分镜卡片中修改或恢复自动后再用新画面描述重绘"
            }
            checkNotNull(saveShotEditableFields(expected.copy(visualPrompt = prompt))) { "分镜已变化，未应用重绘提示词" }
        }
    }

internal fun StoryboardShot.invalidateChangedMedia(previous: StoryboardShot): StoryboardShot {
    val artworkChanged = visualPrompt != previous.visualPrompt || characterIds != previous.characterIds ||
        sceneId != previous.sceneId || scale != previous.scale || emotionMood != previous.emotionMood
    val textChanged = dialogue != previous.dialogue || narration != previous.narration
    if (!artworkChanged && !textChanged && keyframeLocalPath == previous.keyframeLocalPath) return this
    check(!previous.hasActiveShotWork()) { "分镜有在途任务，请等待任务结束" }
    return copy(
        keyframeLocalPath = if (artworkChanged && previous.keyframeLocalPath == keyframeLocalPath) "" else keyframeLocalPath,
        status = if (artworkChanged) ShotStatus.DRAFT else status,
        progressPercent = if (artworkChanged) 0 else progressPercent,
        errorMessage = "",
        remoteTaskId = "",
        remotePollEndpoint = ""
    )
}
