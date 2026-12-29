package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.media.FaceDetector
import com.huangguo.drama.comic.ComicLayoutEngine.PanelRectF
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Local analysis uses the same fit or center crop as the output slot, never the lettered preview. */
object ComicBubblePlacement {
    suspend fun plan(chapter: ComicChapter): Map<String, List<ComicSpeechBubble>> {
        val fullPageIds = mutableSetOf<String>()
        val slots = if (chapter.format.isPaged) chapter.checkedPages().flatMap { page ->
            if (page.layoutTemplate == ComicPageLayoutTemplate.FULL_PAGE) fullPageIds.addAll(page.panelIds)
            val pageWidth = if (chapter.format == ComicFormat.ILLUSTRATION_PAGE) 1448 else 1440
            page.panelIds.zip(page.renderSlots(pageWidth, 2048, chapter.rightToLeft))
        }.toMap() else emptyMap()
        val result = mutableMapOf<String, List<ComicSpeechBubble>>()
        for (panel in chapter.panels) {
            currentCoroutineContext().ensureActive()
            if (panel.isPlaceholder || panel.imagePath.isBlank() || panel.bubbles.none(::movable)) continue
            val slot = slots[panel.id]
            val width = slot?.width ?: 1016f
            val height = slot?.height ?: width / panel.aspect.aspectRatio
            val source = ComicExporter.decodeBitmapSafely(File(panel.imagePath), 320, 320) ?: continue
            val sample = try {
                val scale = 384f / max(width, height)
                val w = (width * scale).roundToInt().coerceAtLeast(2) and -2
                val h = (height * scale).roundToInt().coerceAtLeast(2)
                Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565).also { target ->
                    val fit = panel.id in fullPageIds
                    val zoom = if (fit) min(w.toFloat() / source.width, h.toFloat() / source.height)
                        else max(w.toFloat() / source.width, h.toFloat() / source.height)
                    Canvas(target).apply {
                        if (fit) drawColor(android.graphics.Color.WHITE)
                        translate((w - source.width * zoom) / 2, (h - source.height * zoom) / 2)
                        scale(zoom, zoom)
                        drawBitmap(source, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                    }
                }
            } finally { source.recycle() }
            try {
                val faces = detectFaces(sample)
                val pixels = IntArray(sample.width * sample.height)
                sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
                val density = detailMap(pixels, sample.width, sample.height)
                val skin = skinToneMap(pixels, sample.width, sample.height)
                result[panel.id] = place(panel.bubbles, width, height, faces, density, skin)
            } finally { sample.recycle() }
        }
        return result
    }

    private fun movable(bubble: ComicSpeechBubble) = bubble.type != ComicBubbleType.SFX && bubble.text.isNotBlank()

    private fun detectFaces(bitmap: Bitmap): List<PanelRectF> = try {
        val faces = arrayOfNulls<FaceDetector.Face>(10)
        val count = FaceDetector(bitmap.width, bitmap.height, faces.size).findFaces(bitmap, faces)
        faces.take(count).filterNotNull().map { face ->
            val point = PointF().also(face::getMidPoint)
            val radius = face.eyesDistance() * 1.6f
            PanelRectF((point.x - radius) / bitmap.width, (point.y - radius) / bitmap.height,
                (point.x + radius) / bitmap.width, (point.y + radius * 1.35f) / bitmap.height)
        }
    } catch (_: RuntimeException) {
        emptyList() // Some devices lack usable face detection; retain the detail-based penalty.
    } catch (_: LinkageError) { emptyList() }

    // Local contrast also covers illustrated faces and foreground shapes missed by FaceDetector.
    private const val GRID = 24
    private fun detailMap(pixels: IntArray, w: Int, h: Int): FloatArray {
        fun brightness(pixel: Int) = ((pixel shr 16 and 255) + 2 * (pixel shr 8 and 255) + (pixel and 255)) / 4
        val map = FloatArray(GRID * GRID)
        val counts = IntArray(map.size)
        for (y in 1 until h) for (x in 1 until w) {
            val i = y * w + x
            val cell = (y * GRID / h) * GRID + x * GRID / w
            val value = brightness(pixels[i])
            val contrast = abs(value - brightness(pixels[i - 1])) + abs(value - brightness(pixels[i - w]))
            map[cell] += min(contrast / 60f, 1f)
            counts[cell]++
        }
        return FloatArray(map.size) { map[it] / max(1, counts[it]) }
    }

    /**
     * 针对韩漫/顶通厚涂柔和肤质的简易肤色惩罚热力图：
     * 避免原对比度避让算法误把光滑脸颊、肩颈与胸腹皮肤判为“低细节干净留白区”而贴上气泡。
     */
    internal fun skinToneMap(pixels: IntArray, w: Int, h: Int): FloatArray {
        val map = FloatArray(GRID * GRID)
        val counts = IntArray(map.size)
        for (y in 0 until h) for (x in 0 until w) {
            val p = pixels[y * w + x]
            val r = (p shr 16) and 255
            val g = (p shr 8) and 255
            val b = p and 255
            val delta = r - b
            val isWarmSkin = r >= 145 && g >= 100 && b >= 75 && r > g && g >= b && delta in 18..110
            val cell = (y * GRID / h) * GRID + x * GRID / w
            if (isWarmSkin) map[cell] += 1f
            counts[cell]++
        }
        return FloatArray(map.size) { map[it] / max(1, counts[it]) }
    }

    /** Face boxes are normalized to the visible crop. Keep the real collision solver as final authority. */
    fun place(
        bubbles: List<ComicSpeechBubble>,
        width: Float,
        height: Float,
        faces: List<PanelRectF>,
        detail: FloatArray = FloatArray(GRID * GRID),
        skinPenalty: FloatArray = FloatArray(GRID * GRID)
    ): List<ComicSpeechBubble> {
        require(width > 0 && height > 0 && detail.size == GRID * GRID && skinPenalty.size == GRID * GRID)
        val rects = ComicLayoutEngine.resolveBubbleRects(bubbles, width, height)
        fun normalized(r: PanelRectF) = PanelRectF(r.left / width, r.top / height, r.right / width, r.bottom / height)
        val occupied = bubbles.indices.filterNot { movable(bubbles[it]) }.map { normalized(rects[it]) }.toMutableList()
        val gap = (height * 0.016f).coerceIn(6f, 18f)
        val padX = (width * 0.035f).coerceIn(8f, 32f) / width
        val padY = (height * 0.035f).coerceIn(8f, 32f) / height
        return bubbles.mapIndexed { i, bubble ->
            if (!movable(bubble)) return@mapIndexed bubble
            val original = normalized(rects[i])
            val dx = original.width / 2
            val dy = original.height / 2
            var best = original
            var lowest = Float.POSITIVE_INFINITY
            for (row in 1..9) for (col in 1..9) {
                val x = (col / 10f).coerceIn(padX + dx, max(padX + dx, 1 - padX - dx))
                val y = (row / 10f).coerceIn(padY + dy, max(padY + dy, 1 - padY - dy))
                val rect = PanelRectF(x - dx, y - dy, x + dx, y + dy)
                val padded = PanelRectF(rect.left - gap / width, rect.top - gap / height,
                    rect.right + gap / width, rect.bottom + gap / height)
                var cost = abs(original.centerX - x) + abs(original.centerY - y)
                if (occupied.any { it.overlaps(padded, 0f) }) cost += 1000f
                for (face in faces) {
                    val overlap = max(0f, min(rect.right, face.right) - max(rect.left, face.left)) *
                        max(0f, min(rect.bottom, face.bottom) - max(rect.top, face.top))
                    if (overlap > 0f) cost += 50f + 100f * overlap
                }
                var busy = 0f
                var skin = 0f
                var cells = 0
                for (cy in (rect.top * GRID).toInt().coerceAtLeast(0)..(rect.bottom * GRID).toInt().coerceAtMost(GRID - 1)) {
                    for (cx in (rect.left * GRID).toInt().coerceAtLeast(0)..(rect.right * GRID).toInt().coerceAtMost(GRID - 1)) {
                        busy += detail[cy * GRID + cx]
                        skin += skinPenalty[cy * GRID + cx]
                        cells++
                    }
                }
                cost += 10f * busy / max(1, cells) + 24f * skin / max(1, cells)
                if (cost < lowest) { best = rect; lowest = cost }
            }
            occupied += best
            bubble.copy(anchor = ComicBubbleAnchor.CUSTOM, normalizedX = best.centerX, normalizedY = best.centerY)
        }
    }
}
