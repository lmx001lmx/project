package com.huangguo.drama.ui.comic

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs

@Stable
internal class ComicZoomState(
    private val maxScale: Float = 3f,
    private val doubleTapScale: Float = 2f
) {
    var scale by mutableFloatStateOf(1f)
        private set
    var pan by mutableStateOf(Offset.Zero)
        private set
    var viewportSize by mutableStateOf(IntSize.Zero)
        private set

    val isZoomed: Boolean get() = scale > ZOOM_THRESHOLD

    fun reset() {
        scale = 1f
        pan = Offset.Zero
    }

    fun toggleDoubleTap() {
        if (isZoomed) {
            reset()
        } else {
            scale = doubleTapScale.coerceIn(1f, maxScale)
            pan = Offset.Zero
        }
    }

    fun updateViewport(size: IntSize) {
        viewportSize = size
        pan = clampPan(pan, scale)
    }

    fun onTransform(zoomChange: Float, panChange: Offset) {
        val nextScale = (scale * zoomChange).coerceIn(1f, maxScale)
        scale = nextScale
        pan = if (nextScale <= ZOOM_THRESHOLD) {
            Offset.Zero
        } else {
            clampPan(pan + panChange, nextScale)
        }
    }

    private fun clampPan(offset: Offset, atScale: Float): Offset {
        val maxX = (viewportSize.width * (atScale - 1f) / 2f).coerceAtLeast(0f)
        val maxY = (viewportSize.height * (atScale - 1f) / 2f).coerceAtLeast(0f)
        return Offset(
            x = offset.x.coerceIn(-maxX, maxX),
            y = offset.y.coerceIn(-maxY, maxY)
        )
    }
}

/**
 * 双击切换 1x/2x，双指捏合缩放并在放大后平移。
 * 未放大且非捏合时不消费事件，避免抢走列表滚动或 Pager 翻页。
 */
internal fun Modifier.comicZoomGestures(
    state: ComicZoomState,
    trackViewport: Boolean = true,
    onTap: ((Offset) -> Unit)? = null,
    onDoubleTap: (() -> Unit)? = null,
    onVerticalPan: ((Float) -> Float)? = null
): Modifier = composed {
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val currentOnVerticalPan by rememberUpdatedState(onVerticalPan)
    this
        .then(
            if (trackViewport) Modifier.onSizeChanged { state.updateViewport(it) } else Modifier
        )
        .pointerInput(state) {
            detectTapGestures(
                onTap = { offset -> currentOnTap?.invoke(offset) },
                onDoubleTap = { currentOnDoubleTap?.invoke() ?: state.toggleDoubleTap() }
            )
        }
        .pointerInput(state) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var totalZoom = 1f
                var totalPan = Offset.Zero
                var transforming = false
                do {
                    val event = awaitPointerEvent()
                    val zoomChange = event.calculateZoom()
                    val panChange = event.calculatePan()
                    if (!transforming) {
                        totalZoom *= zoomChange
                        totalPan += panChange
                        val zoomMotion = abs(1f - totalZoom) * event.calculateCentroidSize(useCurrent = false)
                        transforming = zoomMotion > viewConfiguration.touchSlop ||
                            (state.isZoomed && totalPan.getDistance() > viewConfiguration.touchSlop)
                    }
                    if (transforming) {
                        val verticalPan = if (state.isZoomed) {
                            currentOnVerticalPan?.invoke(panChange.y) ?: panChange.y
                        } else {
                            panChange.y
                        }
                        state.onTransform(zoomChange, Offset(panChange.x, verticalPan))
                        event.changes.forEach { change ->
                            if (change.position != change.previousPosition) change.consume()
                        }
                    }
                } while (event.changes.any { it.pressed })
            }
        }
}

/**
 * 列表/Pager 内部子项使用：只识别单击与双击，捏合和平移统一交给外层容器，
 * 避免父子两级手势对同一次缩放各应用一遍。
 */
internal fun Modifier.comicZoomTapGestures(
    state: ComicZoomState,
    onTap: (Offset) -> Unit
): Modifier = composed {
    val currentOnTap by rememberUpdatedState(onTap)
    pointerInput(state) {
        detectTapGestures(
            onTap = { offset -> currentOnTap(offset) },
            onDoubleTap = { state.toggleDoubleTap() }
        )
    }
}

internal const val COMIC_READER_EDGE_FRACTION = 0.18f

internal inline fun handleComicReaderTap(
    x: Float,
    width: Float,
    edgeFraction: Float = COMIC_READER_EDGE_FRACTION,
    onLeftEdge: () -> Unit,
    onRightEdge: () -> Unit,
    onCenter: () -> Unit
) {
    when {
        width > 0f && x <= width * edgeFraction -> onLeftEdge()
        width > 0f && x >= width * (1f - edgeFraction) -> onRightEdge()
        else -> onCenter()
    }
}
