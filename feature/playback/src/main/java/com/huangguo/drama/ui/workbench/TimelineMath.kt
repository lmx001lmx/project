package com.huangguo.drama.ui.workbench

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.BgmDucking
import com.huangguo.drama.media.DuckingInterval
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

internal const val MIN_EFFECTIVE_SHOT_MS = 200L
internal const val TRIM_STEP_MS = 500L
internal const val AUDIO_OFFSET_STEP_MS = 200L
internal const val MIN_AUDIO_OFFSET_MS = -2000L
internal const val MAX_AUDIO_OFFSET_MS = 2000L
internal const val DP_PER_SECOND = 24f
private const val BGM_FADE_IN_MS = 800L
private const val BGM_FADE_OUT_MS = 1000L
internal val MIN_BLOCK_WIDTH = 64.dp
private val MAX_BLOCK_WIDTH = 180.dp
internal val BLOCK_GAP = 6.dp

internal fun rawShotDurationMs(shot: StoryboardShot): Long =
    maxOf(
        shot.durationSeconds.coerceAtLeast(1).toLong() * 1000L,
        shot.audioDurationMs.coerceAtLeast(0L)
    )

internal fun resolveSafeTrimRangeMs(shot: StoryboardShot): Pair<Long, Long> {
    val rawMs = rawShotDurationMs(shot)
    if (rawMs <= MIN_EFFECTIVE_SHOT_MS) return 0L to rawMs

    val safeStart = shot.trimStartMs.coerceIn(0L, rawMs)
    val safeEnd = if (shot.trimEndMs <= 0L) {
        rawMs
    } else {
        shot.trimEndMs.coerceAtMost(rawMs)
    }

    if (safeEnd - safeStart >= MIN_EFFECTIVE_SHOT_MS) {
        return safeStart to safeEnd
    }

    return if (safeStart + MIN_EFFECTIVE_SHOT_MS <= rawMs) {
        safeStart to (safeStart + MIN_EFFECTIVE_SHOT_MS)
    } else {
        (rawMs - MIN_EFFECTIVE_SHOT_MS).coerceAtLeast(0L) to rawMs
    }
}

fun effectiveShotDurationMs(shot: StoryboardShot): Long {
    val (startMs, endMs) = resolveSafeTrimRangeMs(shot)
    return (endMs - startMs).coerceAtLeast(MIN_EFFECTIVE_SHOT_MS)
}

/**
 * V1 边缘拖拽裁剪磁吸计算：在 [thresholdMs] 阈值内寻找距离 [candidateMs] 最近的锚点。
 *
 * @return `Pair(resolvedMs, matchedAnchorMsOrNull)`
 */
fun resolveSnappedTrimMs(
    candidateMs: Long,
    snapTargetsMs: List<Long>,
    thresholdMs: Long
): Pair<Long, Long?> {
    if (thresholdMs <= 0L || snapTargetsMs.isEmpty()) return candidateMs to null
    var bestTarget: Long? = null
    var bestDistance = Long.MAX_VALUE
    for (target in snapTargetsMs) {
        val distance = abs(candidateMs - target)
        if (distance <= thresholdMs && distance < bestDistance) {
            bestDistance = distance
            bestTarget = target
        }
    }
    return if (bestTarget != null) bestTarget to bestTarget else candidateMs to null
}

/**
 * 构建与 `EpisodeMediaComposer` / `BgmDucking` 同口径的全集人声闪避时间区间列表。
 */
fun buildTimelineDuckingIntervals(
    shots: List<StoryboardShot>, durations: List<Long> = shots.map(::effectiveShotDurationMs)
): List<DuckingInterval> {
    if (shots.isEmpty()) return emptyList()
    val rawIntervals = mutableListOf<DuckingInterval>()
    var cursorMs = 0L
    for ((index, shot) in shots.withIndex()) {
        val segDurMs = durations[index].coerceAtLeast(0L)
        val segStartMs = cursorMs
        val segEndMs = cursorMs + segDurMs
        val hasVoice = shot.localAudioPath.isNotBlank()
        if (hasVoice && segDurMs > 0L) {
            val rawVoiceDurMs = shot.audioDurationMs.takeIf { it > 0L } ?: segDurMs
            val clampedOffsetMs = shot.audioOffsetMs.coerceIn(MIN_AUDIO_OFFSET_MS, MAX_AUDIO_OFFSET_MS)
            val duckStart: Long
            val duckEnd: Long
            if (clampedOffsetMs >= 0L) {
                duckStart = (segStartMs + clampedOffsetMs).coerceAtMost(segEndMs)
                duckEnd = (duckStart + rawVoiceDurMs).coerceAtMost(segEndMs)
            } else {
                duckStart = segStartMs
                val remainingVoiceMs = (rawVoiceDurMs + clampedOffsetMs).coerceAtLeast(0L)
                duckEnd = (segStartMs + remainingVoiceMs).coerceAtMost(segEndMs)
            }
            if (duckEnd > duckStart) {
                rawIntervals += DuckingInterval(startMs = duckStart, endMs = duckEnd)
            }
        }
        cursorMs = segEndMs
    }
    return BgmDucking.mergeDuckingIntervals(rawIntervals)
}

internal fun computeTimelineBgmFadeFactor(
    positionMs: Long,
    totalDurationMs: Long,
    fadeInMs: Long = BGM_FADE_IN_MS,
    fadeOutMs: Long = BGM_FADE_OUT_MS
): Float {
    val pos = positionMs.coerceAtLeast(0L)
    var factor = 1f
    if (fadeInMs > 0L && pos < fadeInMs) {
        factor *= (pos.toFloat() / fadeInMs.toFloat()).coerceIn(0f, 1f)
    }
    if (totalDurationMs > 0L && fadeOutMs > 0L) {
        val fadeOutStart = totalDurationMs - fadeOutMs
        if (pos > fadeOutStart) {
            val remainingMs = (totalDurationMs - pos).coerceAtLeast(0L)
            factor *= (remainingMs.toFloat() / fadeOutMs.toFloat()).coerceIn(0f, 1f)
        }
    }
    return factor.coerceIn(0f, 1f)
}

fun formatTimelineDuration(totalMs: Long): String {
    val safeMs = totalMs.coerceAtLeast(0L)
    val totalTenths = safeMs / 100L
    val tenths = (totalTenths % 10L).toInt()
    val totalSeconds = totalTenths / 10L
    val seconds = (totalSeconds % 60L).toInt()
    val minutes = totalSeconds / 60L
    return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
}

fun formatTimelineDurationMmSs(totalMs: Long): String {
    val totalSeconds = totalMs.coerceAtLeast(0L) / 1000L
    val seconds = (totalSeconds % 60L).toInt()
    val minutes = totalSeconds / 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}

internal fun formatOffsetLabel(offsetMs: Long): String = when {
    offsetMs > 0L -> "+${offsetMs}ms"
    offsetMs < 0L -> "${offsetMs}ms"
    else -> "0ms"
}

internal fun formatSubtitleTrackText(shot: StoryboardShot): String {
    val narrationText = shot.narration.trim()
    val dialogueText = shot.dialogue.trim()
    return when {
        narrationText.isNotEmpty() && dialogueText.isNotEmpty() -> "[旁白] $narrationText · $dialogueText"
        narrationText.isNotEmpty() -> "[旁白] $narrationText"
        dialogueText.isNotEmpty() -> dialogueText
        else -> "无台词"
    }
}

internal fun formatVoiceTrackStatusBadge(shot: StoryboardShot): String {
    val hasNarration = shot.narration.isNotBlank()
    val hasDialogue = shot.dialogue.isNotBlank()
    return when {
        hasNarration && hasDialogue -> "旁白+对白"
        hasNarration -> "纯旁白"
        hasDialogue -> "对白"
        else -> "无旁白/对白"
    }
}

fun shotBlockWidth(effectiveDurationMs: Long, zoomScale: Float = 1.0f): Dp {
    val safeZoom = zoomScale.coerceIn(0.5f, 2.0f)
    val seconds = effectiveDurationMs / 1000f
    val minW = (MIN_BLOCK_WIDTH.value * safeZoom).coerceAtLeast(44f).dp
    val maxW = (MAX_BLOCK_WIDTH.value * safeZoom).dp
    return (seconds * DP_PER_SECOND * safeZoom).dp.coerceIn(minW, maxW)
}

internal fun isLipSyncAudioOffsetLocked(shot: StoryboardShot): Boolean =
    shot.lipSyncedVideoPath.isNotBlank()

fun mapTimelinePositionMsToDp(
    positionMs: Long,
    effectiveDurationsMs: List<Long>,
    blockWidthsDp: List<Float>,
    gapDp: Float = BLOCK_GAP.value
): Float {
    if (effectiveDurationsMs.isEmpty() || blockWidthsDp.isEmpty()) return 0f
    val count = minOf(effectiveDurationsMs.size, blockWidthsDp.size)
    val clampedMs = positionMs.coerceAtLeast(0L)
    if (clampedMs == 0L) return 0f

    var accMs = 0L
    var accDp = 0f
    for (i in 0 until count) {
        val durMs = effectiveDurationsMs[i].coerceAtLeast(1L)
        val widthDp = blockWidthsDp[i].coerceAtLeast(0f)
        val endMs = accMs + durMs
        if (clampedMs <= endMs || i == count - 1) {
            val fraction = ((clampedMs - accMs).toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
            return accDp + fraction * widthDp
        }
        accMs = endMs
        accDp += widthDp + gapDp
    }
    return accDp
}

fun mapTimelineDpToPositionMs(
    offsetDp: Float,
    effectiveDurationsMs: List<Long>,
    blockWidthsDp: List<Float>,
    gapDp: Float = BLOCK_GAP.value
): Long {
    if (effectiveDurationsMs.isEmpty() || blockWidthsDp.isEmpty()) return 0L
    val count = minOf(effectiveDurationsMs.size, blockWidthsDp.size)
    if (offsetDp <= 0f) return 0L

    var accMs = 0L
    var accDp = 0f
    for (i in 0 until count) {
        val durMs = effectiveDurationsMs[i].coerceAtLeast(1L)
        val widthDp = blockWidthsDp[i].coerceAtLeast(0.001f)
        val blockEndDp = accDp + widthDp
        if (offsetDp <= blockEndDp) {
            val fraction = ((offsetDp - accDp) / widthDp).coerceIn(0f, 1f)
            return accMs + (fraction * durMs.toFloat()).roundToLong()
        }
        val gapEndDp = blockEndDp + gapDp
        if (offsetDp < gapEndDp) {
            return accMs + durMs
        }
        accMs += durMs
        accDp = gapEndDp
    }
    return accMs
}

internal fun buildRulerTickMarksMs(totalDurationMs: Long, zoomScale: Float = 1.0f): List<Long> {
    if (totalDurationMs <= 0L) return listOf(0L)
    val stepMs = when {
        zoomScale >= 1.8f -> 1_000L
        zoomScale <= 0.6f -> 5_000L
        else -> 2_000L
    }
    val ticks = mutableListOf<Long>()
    var t = 0L
    while (t < totalDurationMs) {
        ticks += t
        t += stepMs
    }
    if (ticks.lastOrNull() != totalDurationMs) {
        ticks += totalDurationMs
    }
    return ticks
}
