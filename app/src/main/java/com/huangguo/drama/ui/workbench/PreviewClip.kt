package com.huangguo.drama.ui.workbench

import java.io.File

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
