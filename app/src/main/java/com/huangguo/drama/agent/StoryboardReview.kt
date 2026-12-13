package com.huangguo.drama.agent

import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/** Only production inputs belong in the grant. Saving a new image/audio/video must not revoke it. */
@Serializable
data class StoryboardReview(
    val projectId: String,
    val episodeId: String,
    val chapterNumber: Int,
    val title: String,
    val ratio: String,
    val source: String,
    val shots: List<StoryboardShot>
) {
    fun version(): String = MessageDigest.getInstance("SHA-256")
        .digest(Json.encodeToString(this).toByteArray()).joinToString("") { "%02x".format(it) }
}

internal fun storyboardReview(episode: Episode, ratio: String, shots: List<StoryboardShot>) = StoryboardReview(
    episode.projectId, episode.id, episode.episodeNumber, episode.title, ratio,
    episode.sourceNovelText.ifBlank { episode.synopsis },
    shots.sortedBy { it.shotIndex }.map { shot ->
        StoryboardShot(
            id = shot.id, episodeId = shot.episodeId, projectId = shot.projectId, shotIndex = shot.shotIndex,
            scale = shot.scale, cameraMovement = shot.cameraMovement, characterIds = shot.characterIds,
            sceneId = shot.sceneId, visualPrompt = shot.visualPrompt, dialogue = shot.dialogue,
            narration = shot.narration, emotionMood = shot.emotionMood, durationSeconds = shot.durationSeconds,
            sfxCue = shot.sfxCue, transitionType = shot.transitionType, trimStartMs = shot.trimStartMs,
            trimEndMs = shot.trimEndMs, audioOffsetMs = shot.audioOffsetMs, updatedAt = 0L
        )
    }
)
