package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.FilmPlayback
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.AudioWaveformExtractor
import com.huangguo.drama.media.BgmDucking
import com.huangguo.drama.media.DuckingInterval
import com.huangguo.drama.media.SfxCueType
import com.huangguo.drama.media.ShotTransitionType
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val MIN_EFFECTIVE_SHOT_MS = 200L
private const val TRIM_STEP_MS = 500L
private const val AUDIO_OFFSET_STEP_MS = 200L
private const val MIN_AUDIO_OFFSET_MS = -2000L
private const val MAX_AUDIO_OFFSET_MS = 2000L
private const val DP_PER_SECOND = 24f
private const val BGM_FADE_IN_MS = 800L
private const val BGM_FADE_OUT_MS = 1000L
private const val BASE_SNAP_THRESHOLD_MS = 120f

private val MIN_BLOCK_WIDTH = 64.dp
private val MAX_BLOCK_WIDTH = 180.dp
private val BLOCK_GAP = 6.dp
private val TRACK_LABEL_WIDTH = 44.dp
private val TIME_RULER_HEIGHT = 24.dp
private val TRIM_HANDLE_TOUCH_WIDTH = 12.dp
private val TIMELINE_ZOOM_PRESETS = listOf(0.5f to "0.5x", 1.0f to "1.0x", 2.0f to "2.0x")

internal const val TIMELINE_TIME_RULER_TAG = "timeline_time_ruler"
internal const val TIMELINE_PLAYHEAD_HANDLE_TAG = "timeline_playhead_handle"
internal const val TIMELINE_LIPSYNC_LOCK_BADGE_TAG = "timeline_lipsync_lock_badge"
internal const val LIPSYNC_LOCK_HINT_TEXT = "口型已锁 0ms"

private fun rawShotDurationMs(shot: StoryboardShot): Long =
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

internal fun effectiveShotDurationMs(shot: StoryboardShot): Long {
    val (startMs, endMs) = resolveSafeTrimRangeMs(shot)
    return (endMs - startMs).coerceAtLeast(MIN_EFFECTIVE_SHOT_MS)
}

/**
 * V1 边缘拖拽裁剪磁吸计算：在 [thresholdMs] 阈值内寻找距离 [candidateMs] 最近的锚点。
 *
 * @return `Pair(resolvedMs, matchedAnchorMsOrNull)`
 */
internal fun resolveSnappedTrimMs(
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
internal fun buildTimelineDuckingIntervals(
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

private fun computeTimelineBgmFadeFactor(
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

internal fun formatTimelineDuration(totalMs: Long): String {
    val safeMs = totalMs.coerceAtLeast(0L)
    val totalTenths = safeMs / 100L
    val tenths = (totalTenths % 10L).toInt()
    val totalSeconds = totalTenths / 10L
    val seconds = (totalSeconds % 60L).toInt()
    val minutes = totalSeconds / 60L
    return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
}

internal fun formatTimelineDurationMmSs(totalMs: Long): String {
    val totalSeconds = totalMs.coerceAtLeast(0L) / 1000L
    val seconds = (totalSeconds % 60L).toInt()
    val minutes = totalSeconds / 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}

private fun formatOffsetLabel(offsetMs: Long): String = when {
    offsetMs > 0L -> "+${offsetMs}ms"
    offsetMs < 0L -> "${offsetMs}ms"
    else -> "0ms"
}

private fun formatTransitionShortLabel(transitionType: String): String =
    when (ShotTransitionType.fromId(transitionType)) {
        ShotTransitionType.CUT -> "硬切"
        ShotTransitionType.FLASH_WHITE -> "闪白"
        ShotTransitionType.FADE_BLACK -> "黑场"
    }

private fun formatSfxLabel(sfxCue: String): String {
    val trimmed = sfxCue.trim()
    if (trimmed.isEmpty() || trimmed.equals(SfxCueType.NONE.id, ignoreCase = true)) return ""
    val matched = SfxCueType.fromId(trimmed)
    return if (matched != SfxCueType.NONE) matched.label else trimmed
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

internal fun shotBlockWidth(effectiveDurationMs: Long, zoomScale: Float = 1.0f): Dp {
    val safeZoom = zoomScale.coerceIn(0.5f, 2.0f)
    val seconds = effectiveDurationMs / 1000f
    val minW = (MIN_BLOCK_WIDTH.value * safeZoom).coerceAtLeast(44f).dp
    val maxW = (MAX_BLOCK_WIDTH.value * safeZoom).dp
    return (seconds * DP_PER_SECOND * safeZoom).dp.coerceIn(minW, maxW)
}

internal fun isLipSyncAudioOffsetLocked(shot: StoryboardShot): Boolean =
    shot.lipSyncedVideoPath.isNotBlank()

internal fun mapTimelinePositionMsToDp(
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

internal fun mapTimelineDpToPositionMs(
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

private fun statusTrackColors(status: ShotStatus): Pair<Color, Color> = when (status) {
    ShotStatus.COMPLETED -> HuangguoColors.EmeraldDone.copy(alpha = 0.20f) to HuangguoColors.EmeraldDone
    ShotStatus.QUEUED,
    ShotStatus.SUBMITTING,
    ShotStatus.POLLING,
    ShotStatus.DOWNLOADING -> HuangguoColors.MangoAmber.copy(alpha = 0.22f) to HuangguoColors.MangoAmber
    ShotStatus.FAILED -> HuangguoColors.CrimsonHot.copy(alpha = 0.22f) to HuangguoColors.CrimsonHot
    ShotStatus.DRAFT -> HuangguoColors.SurfaceElevated to HuangguoColors.TextMuted
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VisualTimelineCard(
    shots: List<StoryboardShot>,
    selectedShotId: String?,
    hasBgm: Boolean,
    onSelectShot: (String) -> Unit,
    onUpdateTrimAndOffset: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit,
    onMoveShot: (fromIndex: Int, toIndex: Int) -> Unit,
    lockedShotIds: Set<String> = emptySet(),
    currentPositionMs: Long = 0L,
    onSeekToMs: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
    bgmFile: File? = null,
    bgmVolume: Float = 0.30f,
    film: FilmPlayback? = null
) {
    var zoomScale by remember { mutableFloatStateOf(1.0f) }
    var waveformMap by remember { mutableStateOf<Map<String, FloatArray>>(emptyMap()) }
    // The editor begins at the first shot. The exported file may have an intro and repeated ranges.
    val rendered = remember(shots, film) {
        film?.plan?.shots?.takeIf { plan -> plan.map { it.id } == shots.map { it.id } }
    }
    val filmOffset = rendered?.firstOrNull()?.startMs ?: 0L
    val effectiveDurations = remember(shots, rendered) {
        rendered?.map { it.durationMs } ?: shots.map(::effectiveShotDurationMs)
    }
    val totalDurationMs = remember(effectiveDurations) { effectiveDurations.sum() }
    val blockWidths = remember(effectiveDurations, zoomScale) {
        effectiveDurations.map { shotBlockWidth(it, zoomScale) }
    }
    val lockedCount = remember(shots, lockedShotIds) {
        shots.count { it.id in lockedShotIds }
    }

    LaunchedEffect(shots, bgmFile) {
        val audioPaths = shots
            .mapNotNull { it.localAudioPath.takeIf(String::isNotBlank) }
            .distinct()
        val bgmPath = bgmFile?.absolutePath?.takeIf { it.isNotBlank() }
        if (audioPaths.isEmpty() && bgmPath == null) {
            waveformMap = emptyMap()
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) {
            val map = LinkedHashMap<String, FloatArray>()
            for (path in audioPaths) {
                coroutineContext.ensureActive()
                AudioWaveformExtractor.extractAmplitudesCached(File(path), bucketCount = 64)?.let { amps ->
                    map[path] = amps
                }
            }
            if (bgmFile != null && bgmPath != null) {
                coroutineContext.ensureActive()
                AudioWaveformExtractor.extractAmplitudesCached(bgmFile, bucketCount = 96)?.let { amps ->
                    map[bgmPath] = amps
                }
            }
            map
        }
        waveformMap = loaded
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 顶部标尺栏
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(14.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(HuangguoColors.MangoGold)
                )
                Text(
                    text = "可视化多轨时间轴",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = formatTimelineDuration(totalDurationMs),
                    color = HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.AccentSoftBg)
                        .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
                Text(
                    text = "共 ${shots.size} 镜",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // 顶部摘要与缩放档位栏：总时长 MM:SS · 共 N 镜 + 已锁镜数 + 0.5x/1.0x/2.0x 缩放芯片
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = "总时长 ${formatTimelineDurationMmSs(totalDurationMs)} · 共 ${shots.size} 镜",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (lockedCount > 0) {
                    Text(
                        text = "已锁 $lockedCount 镜",
                        color = HuangguoColors.WarningInk,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(HuangguoColors.WarningSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(5.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TIMELINE_ZOOM_PRESETS.forEach { (presetZoom, presetLabel) ->
                    val isZoomSelected = abs(zoomScale - presetZoom) < 0.01f
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (isZoomSelected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceDark
                            )
                            .border(
                                width = 1.dp,
                                color = if (isZoomSelected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                shape = RoundedCornerShape(6.dp)
                            )
                            .clickable(role = Role.Button) { zoomScale = presetZoom }
                            .semantics {
                                contentDescription = "时间轴缩放$presetLabel"
                            }
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = presetLabel,
                            color = if (isZoomSelected) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = if (isZoomSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        if (shots.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.SurfaceDark)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 22.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "暂无分镜轨道数据，生成或添加分镜后可在此进行多轨精剪",
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.sp
                )
            }
            return@Column
        }

        val activeIndex = remember(shots, selectedShotId) {
            val found = if (selectedShotId != null) {
                shots.indexOfFirst { it.id == selectedShotId }
            } else {
                -1
            }
            if (found >= 0) found else 0
        }
        val activeShot = shots[activeIndex]
        VisualTimelineTracksSection(
            shots = shots,
            activeShot = activeShot,
            effectiveDurations = effectiveDurations,
            blockWidths = blockWidths,
            totalDurationMs = totalDurationMs,
            zoomScale = zoomScale,
            hasBgm = hasBgm,
            bgmFile = bgmFile,
            bgmVolume = bgmVolume,
            waveformMap = waveformMap,
            lockedShotIds = lockedShotIds,
            currentPositionMs = (currentPositionMs - filmOffset).coerceAtLeast(0L),
            onSelectShot = onSelectShot,
            onUpdateTrimAndOffset = onUpdateTrimAndOffset,
            onSeekToMs = { onSeekToMs(it + filmOffset) }
        )

        VisualTimelineActiveShotPanel(
            activeShot = activeShot,
            activeIndex = activeIndex,
            shotsLastIndex = shots.lastIndex,
            lockedShotIds = lockedShotIds,
            onUpdateTrimAndOffset = onUpdateTrimAndOffset,
            onMoveShot = onMoveShot
        )
    }
}

@Composable
private fun VisualTimelineTracksSection(
    shots: List<StoryboardShot>,
    activeShot: StoryboardShot,
    effectiveDurations: List<Long>,
    blockWidths: List<Dp>,
    totalDurationMs: Long,
    zoomScale: Float,
    hasBgm: Boolean,
    bgmFile: File?,
    bgmVolume: Float,
    waveformMap: Map<String, FloatArray>,
    lockedShotIds: Set<String>,
    currentPositionMs: Long,
    onSelectShot: (String) -> Unit,
    onUpdateTrimAndOffset: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit,
    onSeekToMs: (Long) -> Unit
) {
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    val blockWidthsDp = remember(blockWidths) { blockWidths.map { it.value } }
    var isDraggingPlayhead by remember { mutableStateOf(false) }
    var dragPositionMs by remember { mutableLongStateOf(currentPositionMs.coerceIn(0L, totalDurationMs.coerceAtLeast(0L))) }
    var trackViewportWidthPx by remember { mutableIntStateOf(0) }
    val latestOnSeekToMs by rememberUpdatedState(onSeekToMs)
    val latestOnUpdateTrimAndOffset by rememberUpdatedState(onUpdateTrimAndOffset)

    // V1 边缘拖拽裁剪草稿态与磁吸参考线
    var dragTrimShotId by remember { mutableStateOf<String?>(null) }
    var draftTrimStartMs by remember { mutableLongStateOf(0L) }
    var draftTrimEndMs by remember { mutableLongStateOf(0L) }
    var activeSnapGuideMs by remember { mutableLongStateOf(-1L) }

    val shotStartPositionsMs = remember(effectiveDurations) {
        val starts = ArrayList<Long>(effectiveDurations.size)
        var acc = 0L
        for (dur in effectiveDurations) {
            starts += acc
            acc += dur
        }
        starts
    }
    val duckingIntervals = remember(shots, effectiveDurations) { buildTimelineDuckingIntervals(shots, effectiveDurations) }

    val displayPlayheadMs = (if (isDraggingPlayhead) dragPositionMs else currentPositionMs)
        .coerceIn(0L, totalDurationMs.coerceAtLeast(0L))
    val latestPlayheadMs by rememberUpdatedState(displayPlayheadMs)
    val latestTotalDurationMs by rememberUpdatedState(totalDurationMs)

    val playheadOffsetDp = remember(displayPlayheadMs, effectiveDurations, blockWidthsDp) {
        mapTimelinePositionMsToDp(
            positionMs = displayPlayheadMs,
            effectiveDurationsMs = effectiveDurations,
            blockWidthsDp = blockWidthsDp
        )
    }
    val playheadOffsetPx = with(density) { playheadOffsetDp.dp.toPx() }

    LaunchedEffect(currentPositionMs, playheadOffsetPx, trackViewportWidthPx, isDraggingPlayhead) {
        if (isDraggingPlayhead || trackViewportWidthPx <= 0 || totalDurationMs <= 0L) return@LaunchedEffect
        val marginPx = (trackViewportWidthPx * 0.2f).coerceAtLeast(24f)
        val currentScroll = scrollState.value.toFloat()
        val visibleStart = currentScroll + marginPx
        val visibleEnd = currentScroll + trackViewportWidthPx - marginPx
        if (playheadOffsetPx < visibleStart || playheadOffsetPx > visibleEnd) {
            val targetScroll = (playheadOffsetPx - trackViewportWidthPx * 0.35f)
                .roundToInt()
                .coerceIn(0, scrollState.maxValue)
            if (abs(targetScroll - scrollState.value) > 4) {
                scrollState.animateScrollTo(targetScroll)
            }
        }
    }

    // 多轨同步横向滚动区域（V1 / A1 / T1 / A2 音效 / A3 BGM + 顶部标尺与播放头）
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceDark)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        // 左侧固定轨头
        Column(
            modifier = Modifier.width(TRACK_LABEL_WIDTH),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(TRACK_LABEL_WIDTH)
                    .height(TIME_RULER_HEIGHT)
                    .clip(RoundedCornerShape(5.dp))
                    .background(HuangguoColors.ObsidianBg)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(5.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = formatTimelineDurationMmSs(displayPlayheadMs),
                    color = HuangguoColors.MangoGold,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
            TrackHeaderCell(code = "V1", subtitle = "视频", accent = HuangguoColors.MangoGold, height = 56.dp)
            TrackHeaderCell(code = "A1", subtitle = "配音", accent = HuangguoColors.SkyProcessing, height = 36.dp)
            TrackHeaderCell(code = "T1", subtitle = "字幕", accent = Color(0xFFD97706), height = 32.dp)
            TrackHeaderCell(
                code = "A2",
                subtitle = "音效",
                accent = Color(0xFF8B5CF6),
                height = 30.dp,
                secondaryBadge = "FX"
            )
            if (hasBgm) {
                TrackHeaderCell(
                    code = "A3",
                    subtitle = "BGM",
                    accent = Color(0xFF4F46E5),
                    height = 38.dp
                )
            }
        }

        Spacer(modifier = Modifier.width(6.dp))

        // 右侧同步滚动多轨区
        val totalTrackWidth = remember(blockWidths) {
            blockWidths.fold(0.dp) { acc, w -> acc + w } +
                BLOCK_GAP * (blockWidths.size - 1).coerceAtLeast(0)
        }
        val effectiveTrackWidth = totalTrackWidth.coerceAtLeast(MIN_BLOCK_WIDTH)
        val rulerTicksMs = remember(totalDurationMs, zoomScale) {
            buildRulerTickMarksMs(totalDurationMs, zoomScale)
        }
        val latestRulerTicksMs by rememberUpdatedState(rulerTicksMs)
        val snapThresholdMs = remember(zoomScale) {
            (BASE_SNAP_THRESHOLD_MS / zoomScale.coerceIn(0.5f, 2.0f)).roundToLong().coerceIn(80L, 250L)
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .onSizeChanged { trackViewportWidthPx = it.width }
                .horizontalScroll(scrollState)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // 顶部时间标尺（点击/横向拖拽均可映射毫秒并回调 onSeekToMs）
                Box(
                    modifier = Modifier
                        .width(effectiveTrackWidth)
                        .height(TIME_RULER_HEIGHT)
                        .clip(RoundedCornerShape(5.dp))
                        .background(HuangguoColors.ObsidianBg)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(5.dp))
                        .testTag(TIMELINE_TIME_RULER_TAG)
                        .semantics {
                            contentDescription = "时间轴标尺"
                        }
                        .pointerInput(effectiveDurations, blockWidthsDp, totalDurationMs) {
                            detectTapGestures { offset ->
                                val tappedDp = offset.x / density.density
                                val targetMs = mapTimelineDpToPositionMs(
                                    offsetDp = tappedDp,
                                    effectiveDurationsMs = effectiveDurations,
                                    blockWidthsDp = blockWidthsDp
                                ).coerceIn(0L, totalDurationMs.coerceAtLeast(0L))
                                dragPositionMs = targetMs
                                latestOnSeekToMs(targetMs)
                            }
                        }
                        .pointerInput(effectiveDurations, blockWidthsDp, totalDurationMs) {
                            detectHorizontalDragGestures(
                                onDragStart = { startOffset ->
                                    isDraggingPlayhead = true
                                    val startDp = startOffset.x / density.density
                                    val targetMs = mapTimelineDpToPositionMs(
                                        offsetDp = startDp,
                                        effectiveDurationsMs = effectiveDurations,
                                        blockWidthsDp = blockWidthsDp
                                    ).coerceIn(0L, totalDurationMs.coerceAtLeast(0L))
                                    dragPositionMs = targetMs
                                    latestOnSeekToMs(targetMs)
                                },
                                onDragEnd = { isDraggingPlayhead = false },
                                onDragCancel = { isDraggingPlayhead = false },
                                onHorizontalDrag = { change, _ ->
                                    change.consume()
                                    val dragDp = change.position.x / density.density
                                    val targetMs = mapTimelineDpToPositionMs(
                                        offsetDp = dragDp,
                                        effectiveDurationsMs = effectiveDurations,
                                        blockWidthsDp = blockWidthsDp
                                    ).coerceIn(0L, totalDurationMs.coerceAtLeast(0L))
                                    dragPositionMs = targetMs
                                    latestOnSeekToMs(targetMs)
                                }
                            )
                        }
                ) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        rulerTicksMs.forEach { tickMs ->
                            val tickX = mapTimelinePositionMsToDp(
                                positionMs = tickMs,
                                effectiveDurationsMs = effectiveDurations,
                                blockWidthsDp = blockWidthsDp
                            ).dp.toPx().coerceIn(1f, (size.width - 1f).coerceAtLeast(1f))
                            drawLine(
                                color = HuangguoColors.TextMuted.copy(alpha = 0.65f),
                                start = Offset(tickX, size.height * 0.55f),
                                end = Offset(tickX, size.height),
                                strokeWidth = 1.dp.toPx()
                            )
                        }
                    }
                    rulerTicksMs.forEachIndexed { idx, tickMs ->
                        if (idx == rulerTicksMs.lastIndex && rulerTicksMs.size > 1) return@forEachIndexed
                        val tickDp = mapTimelinePositionMsToDp(
                            positionMs = tickMs,
                            effectiveDurationsMs = effectiveDurations,
                            blockWidthsDp = blockWidthsDp
                        )
                        Text(
                            text = formatTimelineDurationMmSs(tickMs),
                            color = HuangguoColors.TextMuted,
                            fontSize = 8.sp,
                            maxLines = 1,
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        x = (tickDp.dp.toPx().roundToInt() + 2).coerceAtLeast(2),
                                        y = 2
                                    )
                                }
                        )
                    }
                }

                // V1 视频轨（选中且未锁定时显示左右 12.dp 拖拽裁剪手柄 + 磁吸对齐）
                Row(
                    horizontalArrangement = Arrangement.spacedBy(BLOCK_GAP),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    shots.forEachIndexed { index, shot ->
                        val isSelected = shot.id == activeShot.id
                        val isLocked = shot.id in lockedShotIds
                        val isDraggingThis = dragTrimShotId == shot.id
                        val displayEffectiveMs = if (isDraggingThis) {
                            (draftTrimEndMs - draftTrimStartMs).coerceAtLeast(MIN_EFFECTIVE_SHOT_MS)
                        } else {
                            effectiveDurations[index]
                        }
                        val (bgColor, accentColor) = statusTrackColors(shot.status)
                        val borderColor = when {
                            isDraggingThis -> HuangguoColors.MangoAmber
                            isSelected -> HuangguoColors.MangoGold
                            else -> accentColor.copy(alpha = 0.65f)
                        }
                        val borderWidth = if (isSelected) 2.dp else 1.dp
                        val latestShot by rememberUpdatedState(shot)
                        val latestShotStartMs by rememberUpdatedState(shotStartPositionsMs.getOrElse(index) { 0L })

                        Box(
                            modifier = Modifier
                                .width(blockWidths[index])
                                .height(56.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (isSelected) {
                                        bgColor.copy(alpha = (bgColor.alpha + 0.14f).coerceAtMost(1f))
                                    } else {
                                        bgColor
                                    }
                                )
                                .border(borderWidth, borderColor, RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button) { onSelectShot(shot.id) }
                                .semantics {
                                    contentDescription = "视频轨分镜#${shot.shotIndex}"
                                }
                        ) {
                            Column(
                                modifier = Modifier
                                    .matchParentSize()
                                    .padding(
                                        horizontal = if (isSelected && !isLocked) 10.dp else 6.dp,
                                        vertical = 5.dp
                                    ),
                                verticalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "#${shot.shotIndex}",
                                        color = if (isSelected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = String.format(Locale.US, "%.1fs", displayEffectiveMs / 1000f),
                                        color = if (isDraggingThis) HuangguoColors.MangoAmber else accentColor,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = formatTransitionShortLabel(shot.transitionType),
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 9.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0x880A0B0F))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    )
                                    if (isLocked) {
                                        Text(
                                            text = "🔒",
                                            fontSize = 9.sp,
                                            maxLines = 1,
                                            modifier = Modifier.semantics {
                                                contentDescription = "已锁定分镜#${shot.shotIndex}"
                                            }
                                        )
                                    }
                                }
                            }

                            if (isSelected && !isLocked) {
                                // 左侧 12.dp 入点拖拽手柄
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .width(TRIM_HANDLE_TOUCH_WIDTH)
                                        .fillMaxHeight()
                                        .testTag("timeline_trim_handle_left_${shot.id}")
                                        .semantics {
                                            contentDescription = "分镜#${shot.shotIndex}左边缘裁剪手柄"
                                        }
                                        .pointerInput(shot.id, zoomScale) {
                                            var initialStart = 0L
                                            var initialEnd = 0L
                                            var rawMs = 0L
                                            var accDragDp = 0f
                                            val dpPerSec = DP_PER_SECOND * zoomScale.coerceIn(0.5f, 2.0f)
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    val s = latestShot
                                                    val range = resolveSafeTrimRangeMs(s)
                                                    initialStart = range.first
                                                    initialEnd = range.second
                                                    rawMs = rawShotDurationMs(s)
                                                    accDragDp = 0f
                                                    dragTrimShotId = s.id
                                                    draftTrimStartMs = initialStart
                                                    draftTrimEndMs = initialEnd
                                                    activeSnapGuideMs = -1L
                                                },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    change.consume()
                                                    val s = latestShot
                                                    accDragDp += dragAmount / density.density
                                                    val deltaMs = ((accDragDp / dpPerSec) * 1000f).roundToLong()
                                                    val maxStart = (initialEnd - MIN_EFFECTIVE_SHOT_MS).coerceAtLeast(0L)
                                                    val candidateStart = (initialStart + deltaMs).coerceIn(0L, maxStart)

                                                    val snapTargets = buildList {
                                                        add(0L)
                                                        add(initialStart + (latestPlayheadMs - latestShotStartMs))
                                                        for (tick in latestRulerTicksMs) {
                                                            add(initialStart + (tick - latestShotStartMs))
                                                        }
                                                        if (s.localAudioPath.isNotBlank() && s.audioDurationMs > 0L) {
                                                            val audioEnd = (s.audioOffsetMs + s.audioDurationMs).coerceIn(0L, rawMs)
                                                            add(audioEnd)
                                                        }
                                                    }
                                                    val (snapped, anchor) = resolveSnappedTrimMs(
                                                        candidateMs = candidateStart,
                                                        snapTargetsMs = snapTargets,
                                                        thresholdMs = snapThresholdMs
                                                    )
                                                    val finalStart = snapped.coerceIn(0L, maxStart)
                                                    draftTrimStartMs = finalStart
                                                    activeSnapGuideMs = if (anchor != null) {
                                                        (latestShotStartMs + (anchor - initialStart))
                                                            .coerceIn(0L, latestTotalDurationMs.coerceAtLeast(0L))
                                                    } else {
                                                        -1L
                                                    }
                                                },
                                                onDragEnd = {
                                                    val s = latestShot
                                                    val committedEnd = if (s.trimEndMs > 0L) draftTrimEndMs else 0L
                                                    latestOnUpdateTrimAndOffset(
                                                        s.id,
                                                        draftTrimStartMs,
                                                        committedEnd,
                                                        s.audioOffsetMs
                                                    )
                                                    dragTrimShotId = null
                                                    activeSnapGuideMs = -1L
                                                },
                                                onDragCancel = {
                                                    dragTrimShotId = null
                                                    activeSnapGuideMs = -1L
                                                }
                                            )
                                        },
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(start = 1.dp)
                                            .width(3.dp)
                                            .height(28.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(HuangguoColors.MangoAmber)
                                    )
                                }

                                // 右侧 12.dp 出点拖拽手柄
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .width(TRIM_HANDLE_TOUCH_WIDTH)
                                        .fillMaxHeight()
                                        .testTag("timeline_trim_handle_right_${shot.id}")
                                        .semantics {
                                            contentDescription = "分镜#${shot.shotIndex}右边缘裁剪手柄"
                                        }
                                        .pointerInput(shot.id, zoomScale) {
                                            var initialStart = 0L
                                            var initialEnd = 0L
                                            var rawMs = 0L
                                            var accDragDp = 0f
                                            val dpPerSec = DP_PER_SECOND * zoomScale.coerceIn(0.5f, 2.0f)
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    val s = latestShot
                                                    val range = resolveSafeTrimRangeMs(s)
                                                    initialStart = range.first
                                                    initialEnd = range.second
                                                    rawMs = rawShotDurationMs(s)
                                                    accDragDp = 0f
                                                    dragTrimShotId = s.id
                                                    draftTrimStartMs = initialStart
                                                    draftTrimEndMs = initialEnd
                                                    activeSnapGuideMs = -1L
                                                },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    change.consume()
                                                    val s = latestShot
                                                    accDragDp += dragAmount / density.density
                                                    val deltaMs = ((accDragDp / dpPerSec) * 1000f).roundToLong()
                                                    val minEnd = (initialStart + MIN_EFFECTIVE_SHOT_MS).coerceAtMost(rawMs)
                                                    val candidateEnd = (initialEnd + deltaMs).coerceIn(minEnd, rawMs)

                                                    val snapTargets = buildList {
                                                        add(rawMs)
                                                        add(initialStart + (latestPlayheadMs - latestShotStartMs))
                                                        for (tick in latestRulerTicksMs) {
                                                            add(initialStart + (tick - latestShotStartMs))
                                                        }
                                                        if (s.localAudioPath.isNotBlank() && s.audioDurationMs > 0L) {
                                                            val audioEnd = (s.audioOffsetMs + s.audioDurationMs).coerceIn(0L, rawMs)
                                                            add(audioEnd)
                                                        }
                                                    }
                                                    val (snapped, anchor) = resolveSnappedTrimMs(
                                                        candidateMs = candidateEnd,
                                                        snapTargetsMs = snapTargets,
                                                        thresholdMs = snapThresholdMs
                                                    )
                                                    val finalEnd = snapped.coerceIn(minEnd, rawMs)
                                                    draftTrimEndMs = finalEnd
                                                    activeSnapGuideMs = if (anchor != null) {
                                                        (latestShotStartMs + (anchor - initialStart))
                                                            .coerceIn(0L, latestTotalDurationMs.coerceAtLeast(0L))
                                                    } else {
                                                        -1L
                                                    }
                                                },
                                                onDragEnd = {
                                                    val s = latestShot
                                                    val committedEnd = if (draftTrimEndMs >= rawMs) 0L else draftTrimEndMs
                                                    latestOnUpdateTrimAndOffset(
                                                        s.id,
                                                        draftTrimStartMs,
                                                        committedEnd,
                                                        s.audioOffsetMs
                                                    )
                                                    dragTrimShotId = null
                                                    activeSnapGuideMs = -1L
                                                },
                                                onDragCancel = {
                                                    dragTrimShotId = null
                                                    activeSnapGuideMs = -1L
                                                }
                                            )
                                        },
                                    contentAlignment = Alignment.CenterEnd
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(end = 1.dp)
                                            .width(3.dp)
                                            .height(28.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(HuangguoColors.MangoAmber)
                                    )
                                }
                            }
                        }
                    }
                }

                // A1 配音轨（可视化 audioOffsetMs / audioDurationMs 与真实波形）
                Row(
                    horizontalArrangement = Arrangement.spacedBy(BLOCK_GAP),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    shots.forEachIndexed { index, shot ->
                        val hasAudio = shot.localAudioPath.isNotBlank()
                        val isSelected = shot.id == activeShot.id
                        val effMs = effectiveDurations[index].coerceAtLeast(1L)
                        val blockW = blockWidths[index]
                        Box(
                            modifier = Modifier
                                .width(blockW)
                                .height(36.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (hasAudio) {
                                        HuangguoColors.SkyProcessing.copy(alpha = if (isSelected) 0.14f else 0.08f)
                                    } else {
                                        HuangguoColors.ObsidianBg.copy(alpha = 0.55f)
                                    }
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (hasAudio) {
                                        HuangguoColors.SkyProcessing.copy(alpha = if (isSelected) 0.85f else 0.45f)
                                    } else {
                                        HuangguoColors.BorderSubtle.copy(alpha = 0.5f)
                                    },
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .clickable { onSelectShot(shot.id) }
                                .padding(horizontal = 4.dp, vertical = 3.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (hasAudio) {
                                val audioDurMs = shot.audioDurationMs.takeIf { it > 0L } ?: effMs
                                val clampedOffsetMs = shot.audioOffsetMs.coerceIn(MIN_AUDIO_OFFSET_MS, MAX_AUDIO_OFFSET_MS)
                                val visibleStartMs = clampedOffsetMs.coerceIn(0L, effMs)
                                val visibleEndMs = (clampedOffsetMs + audioDurMs).coerceIn(visibleStartMs, effMs)
                                val startFrac = (visibleStartMs.toFloat() / effMs.toFloat()).coerceIn(0f, 0.92f)
                                val spanFrac = ((visibleEndMs - visibleStartMs).toFloat() / effMs.toFloat())
                                    .coerceIn(0.08f, (1f - startFrac).coerceAtLeast(0.08f))

                                val innerAvailDp = (blockW.value - 8f).coerceAtLeast(12f)
                                val startPadDp = (innerAvailDp * startFrac).dp
                                val audioClipWidthDp = (innerAvailDp * spanFrac).coerceAtLeast(8f).dp

                                val rawAmps = waveformMap[shot.localAudioPath]
                                val slicedAmps = remember(rawAmps, clampedOffsetMs, audioDurMs, visibleStartMs, visibleEndMs) {
                                    if (rawAmps == null || rawAmps.isEmpty() || audioDurMs <= 0L) {
                                        null
                                    } else {
                                        val sRatio = ((visibleStartMs - clampedOffsetMs).toFloat() / audioDurMs.toFloat())
                                            .coerceIn(0f, 1f)
                                        val eRatio = ((visibleEndMs - clampedOffsetMs).toFloat() / audioDurMs.toFloat())
                                            .coerceIn(sRatio, 1f)
                                        AudioWaveformExtractor.sliceAmplitudesForRange(
                                            amplitudes = rawAmps,
                                            startRatio = sRatio,
                                            endRatio = eRatio,
                                            targetBuckets = 32
                                        )
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .padding(start = startPadDp)
                                        .width(audioClipWidthDp)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(
                                            HuangguoColors.SkyProcessing.copy(alpha = if (isSelected) 0.24f else 0.16f)
                                        ),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    WaveformBars(
                                        seed = shot.id.hashCode(),
                                        color = HuangguoColors.SkyProcessing.copy(alpha = 0.72f),
                                        amplitudes = slicedAmps,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(22.dp)
                                            .padding(horizontal = 2.dp)
                                    )
                                    if (clampedOffsetMs < 0L) {
                                        // 负偏移指示条：提示人声早于镜头入点开始
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.CenterStart)
                                                .width(2.dp)
                                                .fillMaxHeight()
                                                .background(HuangguoColors.MangoAmber)
                                        )
                                    }
                                }

                                val offsetText = if (shot.audioOffsetMs != 0L) {
                                    formatOffsetLabel(shot.audioOffsetMs)
                                } else {
                                    "配音"
                                }
                                Text(
                                    text = offsetText,
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xB30A0B0F))
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                            } else {
                                Text(
                                    text = "无配音",
                                    color = HuangguoColors.TextMuted.copy(alpha = 0.7f),
                                    fontSize = 9.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // T1 字幕/旁白轨
                Row(
                    horizontalArrangement = Arrangement.spacedBy(BLOCK_GAP),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    shots.forEachIndexed { index, shot ->
                        val narrationText = shot.narration.trim()
                        val dialogueText = shot.dialogue.trim()
                        val hasNarration = narrationText.isNotEmpty()
                        val hasDialogue = dialogueText.isNotEmpty()
                        val hasSubtitle = hasNarration || hasDialogue
                        val isPureNarration = hasNarration && !hasDialogue
                        val trackText = formatSubtitleTrackText(shot)
                        Box(
                            modifier = Modifier
                                .width(blockWidths[index])
                                .height(32.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    when {
                                        isPureNarration -> HuangguoColors.InfoSoftBg
                                        hasSubtitle -> HuangguoColors.WarningSoftBg
                                        else -> HuangguoColors.ObsidianBg.copy(alpha = 0.45f)
                                    }
                                )
                                .border(
                                    width = 1.dp,
                                    color = when {
                                        isPureNarration -> HuangguoColors.SkyProcessing.copy(alpha = 0.45f)
                                        hasSubtitle -> HuangguoColors.MangoGold.copy(alpha = 0.35f)
                                        else -> HuangguoColors.BorderSubtle.copy(alpha = 0.4f)
                                    },
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .clickable { onSelectShot(shot.id) }
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                text = trackText,
                                color = when {
                                    isPureNarration -> HuangguoColors.SkyProcessing
                                    hasSubtitle -> HuangguoColors.WarningInk
                                    else -> HuangguoColors.TextMuted.copy(alpha = 0.65f)
                                },
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // A2 音效轨（独立 SFX 触发标记 + 音效标签）
                Row(
                    horizontalArrangement = Arrangement.spacedBy(BLOCK_GAP),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    shots.forEachIndexed { index, shot ->
                        val sfxLabel = formatSfxLabel(shot.sfxCue)
                        val hasSfx = sfxLabel.isNotEmpty()
                        Box(
                            modifier = Modifier
                                .width(blockWidths[index])
                                .height(30.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (hasSfx) Color(0xFFF3E8FF) else HuangguoColors.ObsidianBg.copy(alpha = 0.45f)
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (hasSfx) {
                                        Color(0xFF8B5CF6).copy(alpha = 0.55f)
                                    } else {
                                        HuangguoColors.BorderSubtle.copy(alpha = 0.4f)
                                    },
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .clickable { onSelectShot(shot.id) }
                                .padding(horizontal = 5.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (hasSfx) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    // SFX 触发脉冲标记
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(Color(0xFF7C3AED))
                                    )
                                    Text(
                                        text = sfxLabel,
                                        color = Color(0xFF6B21A8),
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            } else {
                                Text(
                                    text = "—",
                                    color = HuangguoColors.TextMuted.copy(alpha = 0.6f),
                                    fontSize = 9.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // A3 BGM 轨（真实 BGM 波形 + 实时闪避与淡入淡出包络曲线）
                if (hasBgm) {
                    val bgmAmps = bgmFile?.absolutePath?.let { waveformMap[it] }
                    val safeBgmVolume = bgmVolume.coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .width(effectiveTrackWidth)
                            .height(38.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(
                                        Color(0xFFE0E7FF),
                                        Color(0xFFEDE9FE),
                                        Color(0xFFFEF3C7)
                                    )
                                )
                            )
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(6.dp)),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        // 背景：BGM 波形 + 实时 Ducking 包络曲线
                        Canvas(modifier = Modifier.matchParentSize()) {
                            val w = size.width
                            val h = size.height
                            if (w <= 1f || h <= 1f) return@Canvas

                            // 1) BGM 真实波形（或微弱占位波形）
                            val barCount = (w / 4.dp.toPx()).toInt().coerceIn(16, 160)
                            val spacing = w / barCount
                            val barW = (spacing * 0.45f).coerceAtLeast(1.5f)
                            val resampledBgm = if (bgmAmps != null && bgmAmps.isNotEmpty()) {
                                AudioWaveformExtractor.sliceAmplitudesForRange(bgmAmps, 0f, 1f, barCount)
                            } else {
                                null
                            }
                            for (i in 0 until barCount) {
                                val ratio = if (resampledBgm != null) {
                                    0.12f + resampledBgm[i].coerceIn(0f, 1f) * 0.72f
                                } else {
                                    val hSeed = abs((i * 23 + 11) % 100)
                                    0.16f + (hSeed / 100f) * 0.30f
                                }
                                val barH = h * ratio
                                val topY = (h - barH) / 2f
                                drawRoundRect(
                                    color = Color(0xFF6366F1).copy(alpha = if (resampledBgm != null) 0.28f else 0.14f),
                                    topLeft = Offset(i * spacing + spacing * 0.25f, topY),
                                    size = Size(barW, barH),
                                    cornerRadius = CornerRadius(1.5f, 1.5f)
                                )
                            }

                            // 2) 实时人声闪避包络曲线（BgmDucking.computeEnvelopeGain * intro/outro fade * bgmVolume）
                            val sampleCount = (w / 3.dp.toPx()).toInt().coerceIn(24, 240)
                            val topPad = 4.dp.toPx()
                            val bottomPad = 3.dp.toPx()
                            val usableH = (h - topPad - bottomPad).coerceAtLeast(4f)
                            val envelopePath = Path()
                            val fillPath = Path()

                            for (s in 0..sampleCount) {
                                val x = (w * s.toFloat() / sampleCount.toFloat()).coerceIn(0f, w)
                                val xDp = x / density.density
                                val posMs = mapTimelineDpToPositionMs(
                                    offsetDp = xDp,
                                    effectiveDurationsMs = effectiveDurations,
                                    blockWidthsDp = blockWidthsDp
                                ).coerceIn(0L, totalDurationMs.coerceAtLeast(0L))

                                val duckGain = BgmDucking.computeEnvelopeGain(
                                    positionMs = posMs,
                                    intervals = duckingIntervals
                                )
                                val fadeFactor = computeTimelineBgmFadeFactor(
                                    positionMs = posMs,
                                    totalDurationMs = totalDurationMs
                                )
                                val effectiveGain = (duckGain * fadeFactor * safeBgmVolume).coerceIn(0f, 1f)
                                val visualLevel = if (safeBgmVolume <= 0.001f) {
                                    0f
                                } else {
                                    val rel = (effectiveGain / safeBgmVolume).coerceIn(0f, 1f)
                                    rel * (0.35f + 0.65f * safeBgmVolume)
                                }
                                val y = topPad + (1f - visualLevel) * usableH

                                if (s == 0) {
                                    envelopePath.moveTo(x, y)
                                    fillPath.moveTo(x, h)
                                    fillPath.lineTo(x, y)
                                } else {
                                    envelopePath.lineTo(x, y)
                                    fillPath.lineTo(x, y)
                                }
                            }
                            fillPath.lineTo(w, h)
                            fillPath.close()

                            drawPath(
                                path = fillPath,
                                color = Color(0xFF4F46E5).copy(alpha = 0.16f)
                            )
                            drawPath(
                                path = envelopePath,
                                color = Color(0xFF4338CA),
                                style = Stroke(
                                    width = 1.6.dp.toPx(),
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round
                                )
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "BGM 铺底音轨（贯通全集）",
                                color = Color(0xFF3730A3),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "闪避 ${(safeBgmVolume * 100f).roundToInt()}%",
                                color = Color(0xFF3730A3),
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xCCFFFFFF))
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
            }

            // 贯穿全轨道的磁吸参考线与播放头竖线（非阻塞绘制层）
            Canvas(modifier = Modifier.matchParentSize()) {
                if (activeSnapGuideMs >= 0L) {
                    val snapX = mapTimelinePositionMsToDp(
                        positionMs = activeSnapGuideMs,
                        effectiveDurationsMs = effectiveDurations,
                        blockWidthsDp = blockWidthsDp
                    ).dp.toPx().coerceIn(1f, (size.width - 1f).coerceAtLeast(1f))
                    drawLine(
                        color = HuangguoColors.MangoAmber,
                        start = Offset(snapX, 0f),
                        end = Offset(snapX, size.height),
                        strokeWidth = 1.5.dp.toPx()
                    )
                }

                val lineX = playheadOffsetDp.dp.toPx().coerceIn(1f, (size.width - 1f).coerceAtLeast(1f))
                val headHalfW = 5.dp.toPx()
                val headHeight = 7.dp.toPx()
                val headPath = Path().apply {
                    moveTo(lineX - headHalfW, 0f)
                    lineTo(lineX + headHalfW, 0f)
                    lineTo(lineX, headHeight)
                    close()
                }
                drawPath(path = headPath, color = HuangguoColors.CrimsonHot)
                drawLine(
                    color = HuangguoColors.CrimsonHot,
                    start = Offset(lineX, headHeight),
                    end = Offset(lineX, size.height),
                    strokeWidth = 2.dp.toPx()
                )
            }

            // 播放头顶部拖动把手热区
            Box(
                modifier = Modifier
                    .offset {
                        val handleHalfPx = 10.dp.toPx()
                        IntOffset(
                            x = (playheadOffsetDp.dp.toPx() - handleHalfPx).roundToInt().coerceAtLeast(0),
                            y = 0
                        )
                    }
                    .width(20.dp)
                    .height(TIME_RULER_HEIGHT)
                    .testTag(TIMELINE_PLAYHEAD_HANDLE_TAG)
                    .semantics {
                        contentDescription = "拖动播放头"
                    }
                    .pointerInput(effectiveDurations, blockWidthsDp, totalDurationMs) {
                        var dragStartDp = 0f
                        detectHorizontalDragGestures(
                            onDragStart = {
                                dragPositionMs = latestPlayheadMs
                                isDraggingPlayhead = true
                                dragStartDp = mapTimelinePositionMsToDp(
                                    positionMs = dragPositionMs,
                                    effectiveDurationsMs = effectiveDurations,
                                    blockWidthsDp = blockWidthsDp
                                )
                            },
                            onDragEnd = { isDraggingPlayhead = false },
                            onDragCancel = { isDraggingPlayhead = false },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                dragStartDp = (dragStartDp + dragAmount / density.density)
                                    .coerceIn(0f, effectiveTrackWidth.value)
                                val targetMs = mapTimelineDpToPositionMs(
                                    offsetDp = dragStartDp,
                                    effectiveDurationsMs = effectiveDurations,
                                    blockWidthsDp = blockWidthsDp
                                ).coerceIn(0L, totalDurationMs.coerceAtLeast(0L))
                                dragPositionMs = targetMs
                                latestOnSeekToMs(targetMs)
                            }
                        )
                    }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualTimelineActiveShotPanel(
    activeShot: StoryboardShot,
    activeIndex: Int,
    shotsLastIndex: Int,
    lockedShotIds: Set<String>,
    onUpdateTrimAndOffset: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit,
    onMoveShot: (fromIndex: Int, toIndex: Int) -> Unit
) {
    // 选中分镜快捷微调条（无弹窗）
    val (safeTrimStart, safeTrimEnd) = resolveSafeTrimRangeMs(activeShot)
    val rawMs = rawShotDurationMs(activeShot)
    val isActiveShotLocked = activeShot.id in lockedShotIds
    val isLipSyncLocked = isLipSyncAudioOffsetLocked(activeShot)
    val canTrimStartMinus = safeTrimStart > 0L
    val canTrimStartPlus = safeTrimStart + MIN_EFFECTIVE_SHOT_MS < safeTrimEnd
    val canTrimEndMinus = safeTrimEnd - MIN_EFFECTIVE_SHOT_MS > safeTrimStart
    val canTrimEndPlus = safeTrimEnd < rawMs
    val canMovePrev = activeIndex > 0 && !isActiveShotLocked
    val canMoveNext = activeIndex < shotsLastIndex && !isActiveShotLocked

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceElevated)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "精剪镜 #${activeShot.shotIndex} · 裁剪 ${
                    String.format(Locale.US, "%.1fs~%.1fs", safeTrimStart / 1000f, safeTrimEnd / 1000f)
                }",
                color = HuangguoColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (isLipSyncLocked) {
                Text(
                    text = LIPSYNC_LOCK_HINT_TEXT,
                    color = HuangguoColors.EmeraldDone,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(HuangguoColors.SuccessSoftBg)
                        .border(1.dp, HuangguoColors.EmeraldDone.copy(alpha = 0.4f), RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                        .testTag(TIMELINE_LIPSYNC_LOCK_BADGE_TAG)
                )
            } else {
                Text(
                    text = "音画 ${formatOffsetLabel(activeShot.audioOffsetMs)}",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        val activeNarration = activeShot.narration.trim()
        val activeDialogue = activeShot.dialogue.trim()
        val voiceStatusLabel = formatVoiceTrackStatusBadge(activeShot)
        val (voiceBadgeBg, voiceBadgeColor) = when {
            activeNarration.isNotEmpty() && activeDialogue.isNotEmpty() ->
                HuangguoColors.AccentSoftBg to HuangguoColors.MangoGold
            activeNarration.isNotEmpty() ->
                HuangguoColors.InfoSoftBg to HuangguoColors.SkyProcessing
            activeDialogue.isNotEmpty() ->
                HuangguoColors.WarningSoftBg to HuangguoColors.WarningInk
            else ->
                HuangguoColors.SurfaceDark to HuangguoColors.TextMuted
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(HuangguoColors.SurfaceDark)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = voiceStatusLabel,
                    color = voiceBadgeColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(voiceBadgeBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
                if (activeNarration.isEmpty() && activeDialogue.isEmpty()) {
                    Text(
                        text = "当前分镜为纯画面镜，无旁白或对白字幕",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (activeNarration.isNotEmpty()) {
                Text(
                    text = "旁白：$activeNarration",
                    color = HuangguoColors.SkyProcessing,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (activeDialogue.isNotEmpty()) {
                Text(
                    text = "对白：$activeDialogue",
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (isActiveShotLocked) {
            Text(
                text = "🔒 当前分镜已锁定，前移/后移已禁用",
                color = HuangguoColors.MangoAmber,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(HuangguoColors.WarningSoftBg)
                    .border(1.dp, HuangguoColors.MangoAmber.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TimelineActionChip(
                label = "入点-0.5s",
                enabled = canTrimStartMinus,
                accent = HuangguoColors.MangoGold,
                onClick = {
                    val maxStart = (safeTrimEnd - MIN_EFFECTIVE_SHOT_MS).coerceAtLeast(0L)
                    val nextStart = (safeTrimStart - TRIM_STEP_MS)
                        .coerceAtLeast(0L)
                        .coerceAtMost(maxStart)
                    val nextEnd = if (activeShot.trimEndMs > 0L) safeTrimEnd else 0L
                    onUpdateTrimAndOffset(activeShot.id, nextStart, nextEnd, activeShot.audioOffsetMs)
                }
            )
            TimelineActionChip(
                label = "入点+0.5s",
                enabled = canTrimStartPlus,
                accent = HuangguoColors.MangoGold,
                onClick = {
                    val maxStart = (safeTrimEnd - MIN_EFFECTIVE_SHOT_MS).coerceAtLeast(0L)
                    val nextStart = (safeTrimStart + TRIM_STEP_MS).coerceIn(0L, maxStart)
                    val nextEnd = if (activeShot.trimEndMs > 0L) safeTrimEnd else 0L
                    onUpdateTrimAndOffset(activeShot.id, nextStart, nextEnd, activeShot.audioOffsetMs)
                }
            )
            TimelineActionChip(
                label = "重置裁剪",
                enabled = activeShot.trimStartMs > 0L || activeShot.trimEndMs > 0L,
                accent = HuangguoColors.TextSecondary,
                onClick = {
                    onUpdateTrimAndOffset(activeShot.id, 0L, 0L, activeShot.audioOffsetMs)
                }
            )
            TimelineActionChip(
                label = "出点-0.5s",
                enabled = canTrimEndMinus,
                accent = HuangguoColors.MangoGold,
                onClick = {
                    val minEnd = (safeTrimStart + MIN_EFFECTIVE_SHOT_MS).coerceAtMost(rawMs)
                    val nextEnd = (safeTrimEnd - TRIM_STEP_MS)
                        .coerceAtLeast(0L)
                        .coerceIn(minEnd, rawMs)
                    onUpdateTrimAndOffset(activeShot.id, safeTrimStart, nextEnd, activeShot.audioOffsetMs)
                }
            )
            TimelineActionChip(
                label = "出点+0.5s",
                enabled = canTrimEndPlus,
                accent = HuangguoColors.MangoGold,
                onClick = {
                    val minEnd = (safeTrimStart + MIN_EFFECTIVE_SHOT_MS).coerceAtMost(rawMs)
                    val candidateEnd = (safeTrimEnd + TRIM_STEP_MS)
                        .coerceAtLeast(0L)
                        .coerceIn(minEnd, rawMs)
                    val nextEnd = if (candidateEnd >= rawMs) 0L else candidateEnd
                    onUpdateTrimAndOffset(activeShot.id, safeTrimStart, nextEnd, activeShot.audioOffsetMs)
                }
            )
            TimelineActionChip(
                label = "音画-0.2s",
                enabled = !isLipSyncLocked && activeShot.audioOffsetMs > MIN_AUDIO_OFFSET_MS,
                accent = HuangguoColors.SkyProcessing,
                onClick = {
                    if (!isLipSyncLocked) {
                        val nextOffset = (activeShot.audioOffsetMs - AUDIO_OFFSET_STEP_MS)
                            .coerceIn(MIN_AUDIO_OFFSET_MS, MAX_AUDIO_OFFSET_MS)
                        onUpdateTrimAndOffset(activeShot.id, activeShot.trimStartMs, activeShot.trimEndMs, nextOffset)
                    }
                }
            )
            TimelineActionChip(
                label = "音画+0.2s",
                enabled = !isLipSyncLocked && activeShot.audioOffsetMs < MAX_AUDIO_OFFSET_MS,
                accent = HuangguoColors.SkyProcessing,
                onClick = {
                    if (!isLipSyncLocked) {
                        val nextOffset = (activeShot.audioOffsetMs + AUDIO_OFFSET_STEP_MS)
                            .coerceIn(MIN_AUDIO_OFFSET_MS, MAX_AUDIO_OFFSET_MS)
                        onUpdateTrimAndOffset(activeShot.id, activeShot.trimStartMs, activeShot.trimEndMs, nextOffset)
                    }
                }
            )
            TimelineActionChip(
                label = "前移",
                enabled = canMovePrev,
                accent = HuangguoColors.EmeraldDone,
                onClick = {
                    if (!isActiveShotLocked && activeIndex > 0) {
                        onMoveShot(activeIndex, activeIndex - 1)
                    }
                }
            )
            TimelineActionChip(
                label = "后移",
                enabled = canMoveNext,
                accent = HuangguoColors.EmeraldDone,
                onClick = {
                    if (!isActiveShotLocked && activeIndex < shotsLastIndex) {
                        onMoveShot(activeIndex, activeIndex + 1)
                    }
                }
            )
        }
    }
}

@Composable
private fun TrackHeaderCell(
    code: String,
    subtitle: String,
    accent: Color,
    height: Dp,
    secondaryBadge: String? = null
) {
    Column(
        modifier = Modifier
            .width(TRACK_LABEL_WIDTH)
            .height(height)
            .clip(RoundedCornerShape(6.dp))
            .background(HuangguoColors.ObsidianBg)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(6.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (secondaryBadge != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = code,
                    color = accent,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1
                )
                Text(
                    text = secondaryBadge,
                    color = accent.copy(alpha = 0.8f),
                    fontSize = 7.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        } else {
            Text(
                text = code,
                color = accent,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1
            )
        }
        Text(
            text = subtitle,
            color = HuangguoColors.TextMuted,
            fontSize = 8.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun WaveformBars(
    seed: Int,
    color: Color,
    modifier: Modifier = Modifier,
    amplitudes: FloatArray? = null
) {
    Canvas(modifier = modifier) {
        val barCount = (size.width / 6.dp.toPx()).toInt().coerceIn(5, 32)
        val spacing = size.width / barCount
        val barWidth = (spacing * 0.45f).coerceAtLeast(2f)
        val sampled = sampleWaveformAmplitudes(amplitudes, barCount)
        val hasRealAmps = sampled != null && sampled.isNotEmpty()
        val drawColor = if (hasRealAmps) color else color.copy(alpha = color.alpha * 0.55f)
        for (i in 0 until barCount) {
            val ratio = if (sampled != null && i < sampled.size) {
                0.10f + sampled[i].coerceIn(0f, 1f) * 0.88f
            } else {
                val hash = abs((seed * 31 + i * 17) % 100)
                0.22f + (hash / 100f) * 0.55f
            }
            val barHeight = size.height * ratio
            val top = (size.height - barHeight) / 2f
            drawRoundRect(
                color = drawColor,
                topLeft = Offset(i * spacing + spacing * 0.25f, top),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(2f, 2f)
            )
        }
    }
}

@Composable
private fun TimelineActionChip(
    label: String,
    enabled: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val bgColor = if (enabled) HuangguoColors.SurfaceDark else HuangguoColors.SurfaceDark.copy(alpha = 0.45f)
    val borderColor = if (enabled) accent.copy(alpha = 0.55f) else HuangguoColors.BorderSubtle.copy(alpha = 0.4f)
    val textColor = if (enabled) HuangguoColors.TextPrimary else HuangguoColors.TextMuted.copy(alpha = 0.55f)

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

internal fun sampleWaveformAmplitudes(amplitudes: FloatArray?, barCount: Int): FloatArray? {
    val validAmplitudes = amplitudes?.takeIf { it.isNotEmpty() } ?: return null
    if (barCount <= 0) return FloatArray(0)
    return AudioWaveformExtractor.sliceAmplitudesForRange(validAmplitudes, 0f, 1f, barCount)
}
