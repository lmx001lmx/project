package com.huangguo.drama.ui.workbench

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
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
import com.huangguo.drama.media.ShotTransitionType
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
internal fun VisualTimelineTracksSection(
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

                TimelineVoiceTrack(
                    shots = shots,
                    activeShotId = activeShot.id,
                    effectiveDurations = effectiveDurations,
                    blockWidths = blockWidths,
                    waveformMap = waveformMap,
                    onSelectShot = onSelectShot
                )

                TimelineSubtitleTrack(
                    shots = shots,
                    blockWidths = blockWidths,
                    onSelectShot = onSelectShot
                )

                TimelineSfxTrack(
                    shots = shots,
                    blockWidths = blockWidths,
                    onSelectShot = onSelectShot
                )

                TimelineBgmTrack(
                    hasBgm = hasBgm,
                    bgmFile = bgmFile,
                    waveformMap = waveformMap,
                    bgmVolume = bgmVolume,
                    effectiveTrackWidth = effectiveTrackWidth,
                    effectiveDurations = effectiveDurations,
                    blockWidthsDp = blockWidthsDp,
                    totalDurationMs = totalDurationMs,
                    duckingIntervals = duckingIntervals
                )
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

private const val BASE_SNAP_THRESHOLD_MS = 120f
private val TRACK_LABEL_WIDTH = 44.dp
private val TIME_RULER_HEIGHT = 24.dp
private val TRIM_HANDLE_TOUCH_WIDTH = 12.dp

private fun formatTransitionShortLabel(transitionType: String): String =
    when (ShotTransitionType.fromId(transitionType)) {
        ShotTransitionType.CUT -> "硬切"
        ShotTransitionType.FLASH_WHITE -> "闪白"
        ShotTransitionType.FADE_BLACK -> "黑场"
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
