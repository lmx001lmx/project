package com.huangguo.drama.ui.workbench

data class ResolvedActiveShotContext(
    val shotId: String,
    val subtitleText: String,
    val shotStartOffsetMs: Long,
    val shotTrimStartMs: Long
)

data class PreviewClipTimelineEntry(
    val clip: PreviewClip,
    val startOffsetMs: Long,
    val endOffsetMs: Long,
    val subtitleText: String
)

fun buildPreviewClipTimelineEntries(
    clips: List<PreviewClip>
): List<PreviewClipTimelineEntry> {
    if (clips.isEmpty()) return emptyList()
    var cursorMs = 0L
    return clips.map { clip ->
        val durationMs = resolvePreviewClipDurationMs(clip).coerceAtLeast(0L)
        val startMs = cursorMs
        val endMs = startMs + durationMs
        cursorMs = endMs
        val clipSubtitle = listOf(clip.speakerName.trim(), clip.dialogue.trim(), clip.narration.trim())
            .filter { it.isNotBlank() }
            .joinToString("：")
        PreviewClipTimelineEntry(
            clip = clip,
            startOffsetMs = startMs,
            endOffsetMs = endMs,
            subtitleText = clipSubtitle
        )
    }
}

fun resolveActiveShotFromTimelineEntries(
    timelineEntries: List<PreviewClipTimelineEntry>,
    episodePositionMs: Long,
    fallbackShotId: String = "",
    fallbackSubtitleText: String = "",
    fallbackShotStartOffsetMs: Long = 0L,
    fallbackShotTrimStartMs: Long = 0L
): ResolvedActiveShotContext {
    if (timelineEntries.isEmpty()) {
        return ResolvedActiveShotContext(
            shotId = fallbackShotId,
            subtitleText = fallbackSubtitleText.trim(),
            shotStartOffsetMs = fallbackShotStartOffsetMs.coerceAtLeast(0L),
            shotTrimStartMs = fallbackShotTrimStartMs.coerceAtLeast(0L)
        )
    }
    val safePos = episodePositionMs.coerceAtLeast(0L)
    var low = 0
    var high = timelineEntries.lastIndex
    var matchedIndex = timelineEntries.lastIndex
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (safePos < timelineEntries[mid].endOffsetMs) {
            matchedIndex = mid
            high = mid - 1
        } else {
            low = mid + 1
        }
    }
    val entry = timelineEntries[matchedIndex]
    return ResolvedActiveShotContext(
        shotId = entry.clip.shotId.ifBlank { fallbackShotId },
        subtitleText = entry.subtitleText.ifBlank { fallbackSubtitleText.trim() },
        shotStartOffsetMs = entry.startOffsetMs,
        shotTrimStartMs = entry.clip.trimStartMs.coerceAtLeast(0L)
    )
}

fun resolveActiveShotAtEpisodePosition(
    clips: List<PreviewClip>,
    episodePositionMs: Long,
    fallbackShotId: String = "",
    fallbackSubtitleText: String = "",
    fallbackShotStartOffsetMs: Long = 0L,
    fallbackShotTrimStartMs: Long = 0L
): ResolvedActiveShotContext = resolveActiveShotFromTimelineEntries(
    timelineEntries = buildPreviewClipTimelineEntries(clips),
    episodePositionMs = episodePositionMs,
    fallbackShotId = fallbackShotId,
    fallbackSubtitleText = fallbackSubtitleText,
    fallbackShotStartOffsetMs = fallbackShotStartOffsetMs,
    fallbackShotTrimStartMs = fallbackShotTrimStartMs
)

internal fun resolveShotLocalFrameTimestampMs(
    episodePositionMs: Long,
    shotStartOffsetMs: Long,
    shotTrimStartMs: Long = 0L
): Long {
    val shotLocalOffsetMs = (episodePositionMs.coerceAtLeast(0L) - shotStartOffsetMs.coerceAtLeast(0L))
        .coerceAtLeast(0L)
    return resolveSourceFrameTimestampMs(shotTrimStartMs, shotLocalOffsetMs)
}

fun resolveSourceFrameTimestampMs(
    trimStartMs: Long,
    currentPositionMs: Long
): Long = trimStartMs.coerceAtLeast(0L) + currentPositionMs.coerceAtLeast(0L)
