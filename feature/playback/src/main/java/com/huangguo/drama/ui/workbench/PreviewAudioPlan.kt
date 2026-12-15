package com.huangguo.drama.ui.workbench

import com.huangguo.drama.media.resolveVoiceDuckedBgmGain
import java.util.Locale

data class PreviewAudioTiming(
    val hasVoiceAudio: Boolean,
    val leadingSilenceMs: Long,
    val trailingSilenceMs: Long,
    val audioStartMs: Long,
    val audioEndMs: Long
)

internal fun resolvePreviewClipDurationMs(clip: PreviewClip): Long {
    return when {
        clip.trimEndMs > clip.trimStartMs -> clip.trimEndMs - clip.trimStartMs
        clip.durationMs > clip.trimStartMs -> clip.durationMs - clip.trimStartMs
        clip.audioDurationMs > 0L -> clip.audioDurationMs
        else -> 0L
    }.coerceAtLeast(0L)
}

fun resolvePreviewAudioTiming(clip: PreviewClip): PreviewAudioTiming {
    val clipDurationMs = resolvePreviewClipDurationMs(clip)
    val offsetMs = clip.audioOffsetMs
    val leadingSilenceMs = offsetMs.coerceAtLeast(0L).let { offset ->
        if (clipDurationMs > 0L) offset.coerceAtMost(clipDurationMs) else offset
    }
    val audioStartMs = (-offsetMs).coerceAtLeast(0L)
    val availableVoiceMs = if (clip.audioDurationMs > 0L) {
        (clip.audioDurationMs - audioStartMs).coerceAtLeast(0L)
    } else {
        Long.MAX_VALUE
    }
    val desiredVoiceMs = if (clipDurationMs > 0L) {
        (clipDurationMs - leadingSilenceMs).coerceAtLeast(0L)
    } else {
        if (availableVoiceMs == Long.MAX_VALUE) 0L else availableVoiceMs
    }
    val hasVoiceAudio = clip.hasPlayableAudio() &&
        availableVoiceMs > 0L &&
        (clipDurationMs <= 0L || desiredVoiceMs > 0L)
    val audioEndMs = if (hasVoiceAudio) {
        val naturalEndMs = audioStartMs + desiredVoiceMs
        if (clip.audioDurationMs > 0L) {
            naturalEndMs.coerceAtMost(clip.audioDurationMs)
        } else {
            naturalEndMs
        }
    } else {
        0L
    }
    val trailingSilenceMs = if (clipDurationMs > 0L) {
        val voiceMs = if (hasVoiceAudio) audioEndMs - audioStartMs else 0L
        (clipDurationMs - leadingSilenceMs - voiceMs).coerceAtLeast(0L)
    } else {
        0L
    }
    return PreviewAudioTiming(
        hasVoiceAudio = hasVoiceAudio,
        leadingSilenceMs = leadingSilenceMs,
        trailingSilenceMs = trailingSilenceMs,
        audioStartMs = audioStartMs,
        audioEndMs = audioEndMs
    )
}

fun resolvePreviewBgmGain(baseVolume: Float, hasVoice: Boolean): Float {
    val base = baseVolume.coerceIn(0f, 1f)
    if (base <= 0f) return 0f
    return if (hasVoice) {
        resolveVoiceDuckedBgmGain(base)
    } else {
        base
    }
}

internal fun formatPreviewBgmPercent(volume: Float): String {
    return String.format(Locale.US, "%.0f%%", volume.coerceIn(0f, 1f) * 100f)
}

enum class PreviewAudioSourceStrategy {
    NONE,
    SINGLE_SILENCE,
    SINGLE_AUDIO_CLIP
}

data class PreviewAudioSourcePlan(
    val strategy: PreviewAudioSourceStrategy,
    val periodCount: Int,
    val silenceDurationMs: Long = 0L,
    val audioStartMs: Long = 0L,
    val audioEndMs: Long = 0L,
    val leadingSilenceMs: Long = 0L
)

/**
 * 为 `MergingMediaSource` 生成严格单周期（periodCount <= 1）的音频源方案。
 *
 * ExoPlayer/Media3 的 `MergingMediaSource` 要求所有子源周期数完全一致；
 * 视频源为单周期媒体源（通过 `DefaultMediaSourceFactory` 支持裁剪），若音频侧传入多周期 `ConcatenatingMediaSource`
 * 会抛出 `IllegalMergeException(REASON_PERIOD_COUNT_MISMATCH)`。
 * 正偏移先写入同一 WAV，避免增加播放周期。
 */
fun resolveSinglePeriodPreviewAudioPlan(clip: PreviewClip): PreviewAudioSourcePlan {
    if (!clip.hasPlayableAudio() || clip.audioFile == null) {
        return PreviewAudioSourcePlan(
            strategy = PreviewAudioSourceStrategy.NONE,
            periodCount = 0
        )
    }
    val timing = resolvePreviewAudioTiming(clip)
    if (timing.hasVoiceAudio) {
        val resolvedAudioEndMs = timing.audioEndMs + timing.leadingSilenceMs
        return PreviewAudioSourcePlan(
            strategy = PreviewAudioSourceStrategy.SINGLE_AUDIO_CLIP,
            periodCount = 1,
            audioStartMs = timing.audioStartMs,
            audioEndMs = resolvedAudioEndMs,
            leadingSilenceMs = timing.leadingSilenceMs
        )
    }
    val silenceMs = (timing.leadingSilenceMs + timing.trailingSilenceMs).coerceAtLeast(0L)
    return if (silenceMs > 0L) {
        PreviewAudioSourcePlan(
            strategy = PreviewAudioSourceStrategy.SINGLE_SILENCE,
            periodCount = 1,
            silenceDurationMs = silenceMs
        )
    } else {
        PreviewAudioSourcePlan(
            strategy = PreviewAudioSourceStrategy.NONE,
            periodCount = 0
        )
    }
}
