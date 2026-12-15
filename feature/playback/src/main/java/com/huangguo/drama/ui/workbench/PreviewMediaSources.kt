@file:Suppress("UnsafeOptInUsageError")

package com.huangguo.drama.ui.workbench

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource

internal fun buildPreviewVideoItem(clip: PreviewClip): MediaItem? {
    val videoFile = clip.videoFile ?: return null
    val builder = MediaItem.Builder().setUri(Uri.fromFile(videoFile))
    if (clip.trimStartMs > 0L || clip.trimEndMs > 0L) {
        builder.setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(clip.trimStartMs.coerceAtLeast(0L))
                .apply {
                    if (clip.trimEndMs > clip.trimStartMs) setEndPositionMs(clip.trimEndMs)
                }
                .build()
        )
    }
    return builder.build()
}

private fun buildPreviewAudioItem(
    clip: PreviewClip,
    audioStartMs: Long,
    audioEndMs: Long
): MediaItem? {
    val audioFile = clip.audioFile ?: return null
    val builder = MediaItem.Builder().setUri(Uri.fromFile(audioFile))
    if (audioStartMs > 0L || audioEndMs > audioStartMs) {
        builder.setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(audioStartMs)
                .apply { if (audioEndMs > audioStartMs) setEndPositionMs(audioEndMs) }
                .build()
        )
    }
    return builder.build()
}

internal fun buildPreviewAudioSource(
    factory: MediaSource.Factory,
    clip: PreviewClip,
    plan: PreviewAudioSourcePlan
): MediaSource? {
    return when (plan.strategy) {
        PreviewAudioSourceStrategy.NONE -> null
        PreviewAudioSourceStrategy.SINGLE_SILENCE -> {
            SilenceMediaSource(plan.silenceDurationMs * 1000L)
        }
        PreviewAudioSourceStrategy.SINGLE_AUDIO_CLIP -> {
            val audioItem = buildPreviewAudioItem(clip, plan.audioStartMs, plan.audioEndMs) ?: return null
            factory.createMediaSource(audioItem)
        }
    }
}

internal fun seekLoopingPlayer(player: Player?, playlistPositionMs: Long) {
    val durationMs = runCatching { player?.duration ?: 0L }.getOrDefault(0L)
    val targetMs = if (durationMs > 0L) playlistPositionMs.mod(durationMs) else playlistPositionMs
    runCatching { player?.seekTo(targetMs.coerceAtLeast(0L)) }
}
