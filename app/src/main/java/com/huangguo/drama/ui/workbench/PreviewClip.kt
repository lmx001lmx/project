package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.StoryboardShot
import java.io.File

internal data class StudioPreview(
    val clips: List<PreviewClip>,
    val bgmPath: String = "",
    val bgmVolume: Float = 0f,
    val renderedVideoPath: String? = null,
    val film: com.huangguo.drama.data.FilmPlayback? = null,
    val captureFilmFrame: ((String, Long) -> Unit)? = null
)

// Rendered previews still need shot timing and subtitles after source files are removed.
internal fun buildStudioPreviewClips(
    shots: List<StoryboardShot>,
    characters: List<CharacterAsset>
): List<PreviewClip> = shots.map { shot ->
    val (startMs, endMs) = resolveSafeTrimRangeMs(shot)
    PreviewClip(
        shotId = shot.id,
        shotNumber = shot.shotIndex,
        videoPath = shot.localVideoPath,
        audioPath = shot.localAudioPath,
        dialogue = shot.dialogue,
        narration = shot.narration,
        trimStartMs = startMs,
        trimEndMs = if (shot.trimEndMs > 0L) endMs else 0L,
        durationMs = endMs,
        audioDurationMs = shot.audioDurationMs,
        audioOffsetMs = shot.audioOffsetMs,
        transitionLabel = shot.transitionType.ifBlank { "切" },
        speakerName = characters.firstOrNull { it.id in shot.characterIds }?.name.orEmpty()
    )
}

/**
 * 一段无需重新渲染即可进入整集预演的分镜片段。
 *
 * videoPath 保持原始视频文件，裁剪和配音在播放器的 MediaItem 层完成，
 * 因此调整时间轴后可以立即查看连贯节奏。
 */
data class PreviewClip(
    val shotId: String,
    val shotNumber: Int,
    val videoPath: String,
    val audioPath: String = "",
    val dialogue: String = "",
    val narration: String = "",
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val durationMs: Long = 0L,
    val audioDurationMs: Long = 0L,
    val audioOffsetMs: Long = 0L,
    val transitionLabel: String = "切",
    val speakerName: String = ""
) {
    val videoFile: File?
        get() = videoPath.trim().takeIf { it.isNotEmpty() }?.let(::File)

    val audioFile: File?
        get() = audioPath.trim().takeIf { it.isNotEmpty() }?.let(::File)

    fun hasPlayableVideo(): Boolean {
        val file = videoFile
        return file != null && file.exists() && file.isFile && file.length() > 0L
    }

    fun hasPlayableAudio(): Boolean {
        val file = audioFile
        return file != null && file.exists() && file.isFile && file.length() > 0L
    }
}
