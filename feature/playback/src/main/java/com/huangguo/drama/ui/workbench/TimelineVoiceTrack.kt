package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.AudioWaveformExtractor
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun TimelineVoiceTrack(
    shots: List<StoryboardShot>,
    activeShotId: String,
    effectiveDurations: List<Long>,
    blockWidths: List<Dp>,
    waveformMap: Map<String, FloatArray>,
    onSelectShot: (String) -> Unit
) {
    // A1 配音轨（可视化 audioOffsetMs / audioDurationMs 与真实波形）
    Row(
        horizontalArrangement = Arrangement.spacedBy(BLOCK_GAP),
        verticalAlignment = Alignment.CenterVertically
    ) {
        shots.forEachIndexed { index, shot ->
            val hasAudio = shot.localAudioPath.isNotBlank()
            val isSelected = shot.id == activeShotId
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
}
