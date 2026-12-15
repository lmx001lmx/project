package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.FilmPlayback
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.AudioWaveformExtractor
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

const val TIMELINE_TIME_RULER_TAG = "timeline_time_ruler"
const val TIMELINE_PLAYHEAD_HANDLE_TAG = "timeline_playhead_handle"
const val TIMELINE_LIPSYNC_LOCK_BADGE_TAG = "timeline_lipsync_lock_badge"
internal const val LIPSYNC_LOCK_HINT_TEXT = "口型已锁 0ms"

private val TIMELINE_ZOOM_PRESETS = listOf(0.5f to "0.5x", 1.0f to "1.0x", 2.0f to "2.0x")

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
