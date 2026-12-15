package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.media.AudioWaveformExtractor
import com.huangguo.drama.media.BgmDucking
import com.huangguo.drama.media.DuckingInterval
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun TimelineBgmTrack(
    hasBgm: Boolean,
    bgmFile: File?,
    waveformMap: Map<String, FloatArray>,
    bgmVolume: Float,
    effectiveTrackWidth: Dp,
    effectiveDurations: List<Long>,
    blockWidthsDp: List<Float>,
    totalDurationMs: Long,
    duckingIntervals: List<DuckingInterval>
) {
    val density = LocalDensity.current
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
