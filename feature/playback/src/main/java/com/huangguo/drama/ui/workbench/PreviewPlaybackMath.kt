package com.huangguo.drama.ui.workbench

import java.util.Locale

const val FRAME_STEP_MS = 40L

fun resolvePlaylistSeekTarget(
    clipDurationsMs: List<Long>,
    targetGlobalMs: Long
): Pair<Int, Long> {
    if (clipDurationsMs.isEmpty()) return 0 to 0L
    val safeTarget = targetGlobalMs.coerceAtLeast(0L)
    var accMs = 0L
    clipDurationsMs.forEachIndexed { index, rawDur ->
        val dur = rawDur.coerceAtLeast(0L)
        val endMs = accMs + dur
        if (safeTarget < endMs || index == clipDurationsMs.lastIndex) {
            val localMs = (safeTarget - accMs).coerceIn(0L, dur.coerceAtLeast(0L))
            return index to localMs
        }
        accMs = endMs
    }
    return clipDurationsMs.lastIndex to clipDurationsMs.last().coerceAtLeast(0L)
}

fun formatPlayerTimeMmSs(timeMs: Long): String {
    val totalSeconds = timeMs.coerceAtLeast(0L) / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}

data class AbLoopState(
    val loopStartMs: Long? = null,
    val loopEndMs: Long? = null
) {
    val isActive: Boolean
        get() = loopStartMs != null && loopEndMs != null && loopEndMs > loopStartMs

    val hasOnlyStart: Boolean
        get() = loopStartMs != null && loopEndMs == null
}

fun computeFrameStepMs(
    currentMs: Long,
    deltaMs: Long,
    durationMs: Long
): Long {
    val safeCurrent = currentMs.coerceAtLeast(0L)
    val raw = safeCurrent + deltaMs
    return if (durationMs > 0L) {
        raw.coerceIn(0L, durationMs)
    } else {
        raw.coerceAtLeast(0L)
    }
}

fun formatPreciseTimecodeMs(timeMs: Long): String {
    val safeMs = timeMs.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    val millis = safeMs % 1000L
    return String.format(Locale.US, "%02d:%02d.%03d", minutes, seconds, millis)
}

fun nextAbLoopState(
    current: AbLoopState,
    currentPositionMs: Long
): AbLoopState {
    val pos = currentPositionMs.coerceAtLeast(0L)
    val start = current.loopStartMs
    val end = current.loopEndMs
    return when {
        start == null -> AbLoopState(loopStartMs = pos, loopEndMs = null)
        end == null -> when {
            pos > start -> AbLoopState(loopStartMs = start, loopEndMs = pos)
            pos < start -> AbLoopState(loopStartMs = pos, loopEndMs = start)
            else -> AbLoopState(loopStartMs = start, loopEndMs = start + FRAME_STEP_MS)
        }
        else -> AbLoopState(loopStartMs = null, loopEndMs = null)
    }
}

internal fun formatAbLoopLabel(state: AbLoopState): String {
    val start = state.loopStartMs
    val end = state.loopEndMs
    return when {
        start != null && end != null && end > start ->
            "A-B ${formatPlayerTimeMmSs(start)}-${formatPlayerTimeMmSs(end)}"
        start != null ->
            "A:${formatPlayerTimeMmSs(start)} · 设B"
        else -> "A-B"
    }
}
