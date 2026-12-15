package com.huangguo.drama.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.DanmakuComment
import kotlin.math.roundToInt

@Composable
fun DanmakuOverlay(
    comments: List<DanmakuComment>,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val validComments = remember(comments) {
        comments.filter { it.text.isNotBlank() }.take(8)
    }
    if (!enabled || validComments.isEmpty()) return
    val infiniteTransition = rememberInfiniteTransition(label = "danmaku")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "danmaku_scroll"
    )
    BoxWithConstraints(modifier = modifier) {
        val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
        validComments.forEachIndexed { index, item ->
            val track = index % 3
            val stagger = (index * 0.19f) % 1f
            val localProgress = (phase + stagger) % 1f
            val xPx = widthPx * (1.05f - localProgress * 1.95f)
            val yDp = (track * 30).dp
            val textColor = if (item.colorHex == 0L) Color.White else Color(item.colorHex)
            Text(
                text = item.text.trim(),
                color = textColor,
                fontSize = if (item.isHighlight) 13.sp else 12.sp,
                fontWeight = if (item.isHighlight) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier
                    .offset { IntOffset(xPx.roundToInt(), 0) }
                    .padding(top = yDp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (item.isHighlight) Color(0x991F1400) else Color(0x66000000)
                    )
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            )
        }
    }
}
