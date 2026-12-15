package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.huangguo.drama.media.AudioWaveformExtractor
import kotlin.math.abs

@Composable
internal fun WaveformBars(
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

fun sampleWaveformAmplitudes(amplitudes: FloatArray?, barCount: Int): FloatArray? {
    val validAmplitudes = amplitudes?.takeIf { it.isNotEmpty() } ?: return null
    if (barCount <= 0) return FloatArray(0)
    return AudioWaveformExtractor.sliceAmplitudesForRange(validAmplitudes, 0f, 1f, barCount)
}
