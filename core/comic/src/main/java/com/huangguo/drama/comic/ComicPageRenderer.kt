package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ColorSpace
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import java.io.ByteArrayOutputStream
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream
import java.util.zip.DeflaterOutputStream
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val MAX_BITMAP_SIDE = 8192
private const val MAX_BITMAP_PIXELS = 1080 * MAX_BITMAP_SIDE
private const val MAX_STRIP_SIDE = 16384
private const val MAX_STRIP_PIXELS = 1080 * MAX_STRIP_SIDE
private fun ComicPage.outerMargin(width: Int) = if (borderless || bleedOut) 0f else
    (width * 0.032f).coerceIn(28f, 64f) * marginScale.coerceIn(0f, 2.5f)

private fun ComicPage.pageWidth(width: Int, height: Int) =
    if (isDoubleSpread) (width * 2).coerceAtMost(MAX_BITMAP_PIXELS / height) else width

internal fun ComicPage.renderSlots(width: Int, height: Int, rtl: Boolean): List<ComicLayoutEngine.PanelRectF> =
    ComicLayoutEngine.computePagePanelRects(
        template = layoutTemplate,
        pageWidth = pageWidth(width, height).toFloat(),
        pageHeight = (height - if (bleedOut || layoutTemplate == ComicPageLayoutTemplate.FULL_PAGE) 0f else (height * 0.025f).coerceIn(36f, 64f)).coerceAtLeast(400f),
        outerMargin = outerMargin(width),
        gutter = if (borderless) 0f else (width * 0.016f).coerceIn(14f, 32f) * gutterScale.coerceIn(0f, 2.5f),
        rightToLeft = rtl,
        customPanelWeights = customPanelWeights
    )

private val renderJob = ThreadLocal<Job?>()
suspend fun <T> withComicCancellation(work: suspend () -> T): T =
    withContext(renderJob.asContextElement(currentCoroutineContext()[Job])) { work() }

internal fun checkRenderActive() = renderJob.get()?.ensureActive() ?: Unit

/**
 * 纯 Kotlin 漫画分格与气泡几何排版引擎（零 Android Framework 依赖，可直接运行于 JVM 单元测试）。
 */
object ComicLayoutEngine {

    /**
     * 与 Android Framework 解耦的矩形数据类，便于纯 JVM 数学计算与单元测试。
     */
    data class PanelRectF(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f

        fun overlaps(other: PanelRectF, epsilon: Float = 0.01f): Boolean {
            return left < other.right - epsilon &&
                right > other.left + epsilon &&
                top < other.bottom - epsilon &&
                bottom > other.top + epsilon
        }
    }

    data class ComicTypographyWarning(
        val panelId: String,
        val panelIndex: Int,
        val bubbleId: String,
        val issueType: String,
        val message: String,
        val suggestedFontScale: Float? = null,
        val suggestedNormalizedX: Float? = null
    )

    /**
     * 为全部页漫模板计算精确、不越界、无重叠的分格矩形列表。
     * 支持可选 [customPanelWeights] 按模板主分割比重微调分格尺寸。
     */
    fun computePagePanelRects(
        template: ComicPageLayoutTemplate,
        pageWidth: Float,
        pageHeight: Float,
        outerMargin: Float = 36f,
        gutter: Float = 20f,
        rightToLeft: Boolean = false,
        customPanelWeights: List<Float> = emptyList()
    ): List<PanelRectF> {
        require(pageWidth > 0f && pageHeight > 0f) {
            "pageWidth 和 pageHeight 必须大于 0"
        }

        val minSide = min(pageWidth, pageHeight)
        val margin = outerMargin.coerceIn(0f, minSide * 0.35f)
        val gap = gutter.coerceIn(0f, minSide * 0.2f)

        val x0 = margin
        val y0 = margin
        val usableW = (pageWidth - margin * 2f).coerceAtLeast(1f)
        val usableH = (pageHeight - margin * 2f).coerceAtLeast(1f)

        fun panelWeight(index: Int): Float =
            customPanelWeights[index].takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1f

        fun weightFraction(idxA: Int, idxB: Int, defaultRatio: Float): Float {
            if (customPanelWeights.size <= max(idxA, idxB)) return defaultRatio
            val a = panelWeight(idxA)
            val b = panelWeight(idxB)
            return (a / (a + b)).coerceIn(0.22f, 0.78f)
        }

        val ltrRects = when (template) {
            ComicPageLayoutTemplate.FULL_PAGE -> listOf(PanelRectF(x0, y0, x0 + usableW, y0 + usableH))
            ComicPageLayoutTemplate.STRIP_VERTICAL -> {
                val rows = 3
                val weights = if (customPanelWeights.size >= rows) {
                    List(rows) { panelWeight(it).coerceIn(0.3f, 3.0f) }
                } else {
                    List(rows) { 1.0f }
                }
                val totalW = weights.sum().coerceAtLeast(0.1f)
                val availH = usableH - gap * (rows - 1)
                var cursorY = y0
                weights.map { w ->
                    val h = availH * (w / totalW)
                    PanelRectF(x0, cursorY, x0 + usableW, cursorY + h).also { cursorY += h + gap }
                }
            }

            ComicPageLayoutTemplate.GRID_2X2 -> {
                val colRatio = weightFraction(0, 1, 0.5f)
                val rowRatio = weightFraction(0, 2, 0.5f)
                val colW = (usableW - gap) * colRatio
                val rowH = (usableH - gap) * rowRatio
                val x1 = x0 + colW + gap
                val y1 = y0 + rowH + gap
                listOf(
                    PanelRectF(x0, y0, x0 + colW, y0 + rowH),
                    PanelRectF(x1, y0, x0 + usableW, y0 + rowH),
                    PanelRectF(x0, y1, x0 + colW, y0 + usableH),
                    PanelRectF(x1, y1, x0 + usableW, y0 + usableH)
                )
            }

            ComicPageLayoutTemplate.HERO_TOP_3 -> {
                val topH = (usableH - gap) * weightFraction(0, 1, 0.56f)
                val y1 = y0 + topH + gap
                val colW = (usableW - gap) * weightFraction(1, 2, 0.5f)
                val x1 = x0 + colW + gap
                listOf(
                    PanelRectF(x0, y0, x0 + usableW, y0 + topH),
                    PanelRectF(x0, y1, x0 + colW, y0 + usableH),
                    PanelRectF(x1, y1, x0 + usableW, y0 + usableH)
                )
            }

            ComicPageLayoutTemplate.HERO_BOTTOM_3 -> {
                val topH = (usableH - gap) * weightFraction(0, 2, 0.44f)
                val y1 = y0 + topH + gap
                val colW = (usableW - gap) * weightFraction(0, 1, 0.5f)
                val x1 = x0 + colW + gap
                listOf(
                    PanelRectF(x0, y0, x0 + colW, y0 + topH),
                    PanelRectF(x1, y0, x0 + usableW, y0 + topH),
                    PanelRectF(x0, y1, x0 + usableW, y0 + usableH)
                )
            }

            ComicPageLayoutTemplate.SPLIT_2 -> {
                val topH = (usableH - gap) * weightFraction(0, 1, 0.5f)
                val y1 = y0 + topH + gap
                listOf(
                    PanelRectF(x0, y0, x0 + usableW, y0 + topH),
                    PanelRectF(x0, y1, x0 + usableW, y0 + usableH)
                )
            }

            ComicPageLayoutTemplate.CLASSIC_4_UNEVEN -> {
                val topH = (usableH - gap) * weightFraction(0, 2, 0.46f)
                val y1 = y0 + topH + gap
                val topLeftW = (usableW - gap) * weightFraction(0, 1, 0.62f)
                val topX1 = x0 + topLeftW + gap
                val botLeftW = (usableW - gap) * weightFraction(2, 3, 0.38f)
                val botX1 = x0 + botLeftW + gap
                listOf(
                    PanelRectF(x0, y0, x0 + topLeftW, y0 + topH),
                    PanelRectF(topX1, y0, x0 + usableW, y0 + topH),
                    PanelRectF(x0, y1, x0 + botLeftW, y0 + usableH),
                    PanelRectF(botX1, y1, x0 + usableW, y0 + usableH)
                )
            }

            ComicPageLayoutTemplate.DYNAMIC_5 -> {
                val availH = usableH - gap * 2f
                val rowWeights = if (customPanelWeights.size >= 5) {
                    listOf(
                        0.30f * panelWeight(0),
                        0.36f * (panelWeight(1) + panelWeight(2)) / 2f,
                        0.34f * (panelWeight(3) + panelWeight(4)) / 2f
                    )
                } else listOf(0.30f, 0.36f, 0.34f)
                val totalWeight = rowWeights.sum()
                val row0H = availH * rowWeights[0] / totalWeight
                val row1H = availH * rowWeights[1] / totalWeight
                val y1 = y0 + row0H + gap
                val y2 = y1 + row1H + gap

                val r1LeftW = (usableW - gap) * weightFraction(1, 2, 0.58f)
                val r1X1 = x0 + r1LeftW + gap

                val r2LeftW = (usableW - gap) * weightFraction(3, 4, 0.42f)
                val r2X1 = x0 + r2LeftW + gap

                listOf(
                    PanelRectF(x0, y0, x0 + usableW, y0 + row0H),
                    PanelRectF(x0, y1, x0 + r1LeftW, y1 + row1H),
                    PanelRectF(r1X1, y1, x0 + usableW, y1 + row1H),
                    PanelRectF(x0, y2, x0 + r2LeftW, y0 + usableH),
                    PanelRectF(r2X1, y2, x0 + usableW, y0 + usableH)
                )
            }
        }

        if (!rightToLeft) return ltrRects

        val contentLeft = x0
        val contentRight = x0 + usableW
        return ltrRects.map { rect ->
            PanelRectF(
                left = contentRight - (rect.right - contentLeft),
                top = rect.top,
                right = contentRight - (rect.left - contentLeft),
                bottom = rect.bottom
            )
        }
    }

    /**
     * 将竖排 CJK 文本按每列最大字符数切分为从右到左的列列表（显式换行符强制换列）。
     */
    fun layoutVerticalColumns(
        text: String,
        maxCharsPerColumn: Int
    ): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val limit = maxCharsPerColumn.coerceAtLeast(1)
        val columns = mutableListOf<String>()
        for (paragraph in trimmed.split('\n')) {
            if (paragraph.isEmpty()) {
                columns += ""
                continue
            }
            var idx = 0
            while (idx < paragraph.length) {
                val end = paragraph.offsetByCodePoints(idx, min(limit, paragraph.codePointCount(idx, paragraph.length)))
                columns += paragraph.substring(idx, end)
                idx = end
            }
        }
        return columns
    }

    /**
     * 根据气泡文本长度、fontScale、anchor / normalizedX / normalizedY 计算气泡框矩形，
     * 并执行垂直碰撞避让与边界约束，确保同一分格内多气泡互不遮挡且不超出分格边界。
     */
    fun resolveBubbleRects(
        bubbles: List<ComicSpeechBubble>,
        panelWidth: Float,
        panelHeight: Float
    ): List<PanelRectF> {
        if (bubbles.isEmpty() || panelWidth <= 0f || panelHeight <= 0f) {
            return emptyList()
        }

        val padX = (panelWidth * 0.035f).coerceIn(8f, 32f).coerceAtMost(panelWidth * 0.15f)
        val padY = (panelHeight * 0.035f).coerceIn(8f, 32f).coerceAtMost(panelHeight * 0.15f)
        val minX = padX
        val maxX = (panelWidth - padX).coerceAtLeast(minX + 1f)
        val minY = padY
        val maxY = (panelHeight - padY).coerceAtLeast(minY + 1f)
        val innerW = maxX - minX
        val innerH = maxY - minY
        val minGap = (panelHeight * 0.016f).coerceIn(6f, 18f)

        val maxHeightPerBubble = if (bubbles.size > 2) {
            ((innerH - minGap * (bubbles.size - 1)) / bubbles.size.toFloat())
                .coerceAtLeast(innerH * 0.12f)
                .coerceAtMost(innerH * 0.42f)
        } else {
            innerH * 0.44f
        }

        val initialRects = bubbles.map { bubble ->
            estimateInitialBubbleRect(
                bubble = bubble,
                panelWidth = panelWidth,
                panelHeight = panelHeight,
                minX = minX,
                maxX = maxX,
                minY = minY,
                maxY = maxY,
                maxBubbleHeight = maxHeightPerBubble
            )
        }

        // 按期望 top 从上到下依次放置，同时保留原索引映射
        val order = initialRects.indices.sortedWith(
            compareBy<Int>({ initialRects[it].top }, { initialRects[it].left }, { it })
        )
        val resolved = arrayOfNulls<PanelRectF>(bubbles.size)
        val placed = mutableListOf<PanelRectF>()

        for (idx in order) {
            val candidate = placeWithoutCollision(
                desired = initialRects[idx],
                placed = placed,
                minX = minX,
                maxX = maxX,
                minY = minY,
                maxY = maxY,
                gap = minGap
            )
            resolved[idx] = candidate
            placed += candidate
        }

        // 终极兜底：若极端拥挤场景仍存在交叠，则按当前顺序纵向等比压缩排布，确保严格不重叠、不越界
        val resultList = resolved.mapIndexed { i, rect -> rect ?: initialRects[i] }.toMutableList()
        if (hasAnyOverlap(resultList)) {
            val sortedIndices = resultList.indices.sortedBy { resultList[it].top }
            val count = sortedIndices.size
            val slotGap = min(minGap, (innerH * 0.08f) / max(1, count - 1))
            val slotH = ((innerH - slotGap * (count - 1)) / count).coerceAtLeast(8f)
            var cursorY = minY
            for (i in sortedIndices) {
                val cur = resultList[i]
                val h = min(cur.height, slotH).coerceAtLeast(8f)
                val top = cursorY.coerceIn(minY, (maxY - h).coerceAtLeast(minY))
                val bottom = (top + h).coerceAtMost(maxY)
                resultList[i] = PanelRectF(
                    left = cur.left.coerceIn(minX, maxX - 1f),
                    top = top,
                    right = cur.right.coerceIn(cur.left + 1f, maxX),
                    bottom = bottom
                )
                cursorY = bottom + slotGap
            }
        }

        return resultList
    }

    /**
     * 纯 JVM 智能留白切刀算法：在 [targetY] 上下 [searchWindowPx] 窗口内查找亮度最均匀的纯色留白带（白底/黑底过场优先），
     * 避免切片硬切在人物脸部、身体或对白气泡上。
     */
    fun findSmartWhitespaceCutY(
        rowLumaMeans: FloatArray,
        rowLumaRanges: FloatArray,
        targetY: Int,
        minCutY: Int = 0,
        maxCutY: Int = rowLumaMeans.lastIndex,
        searchWindowPx: Int = 180
    ): Int {
        if (rowLumaMeans.isEmpty() || rowLumaRanges.isEmpty()) return targetY.coerceAtLeast(0)
        val limit = min(rowLumaMeans.lastIndex, rowLumaRanges.lastIndex)
        val low = max(0, minCutY).coerceAtMost(limit)
        val high = max(low, maxCutY.coerceAtMost(limit))
        val clampedTarget = targetY.coerceIn(low, high)
        val window = searchWindowPx.coerceAtLeast(0)
        val start = max(low, clampedTarget - window)
        val end = min(high, clampedTarget + window)
        var bestY = clampedTarget
        var bestScore = Float.POSITIVE_INFINITY
        val denom = max(1f, window.toFloat())
        for (y in start..end) {
            val range = rowLumaRanges[y].coerceAtLeast(0f)
            val mean = rowLumaMeans[y]
            // 优先选极平坦的亮白/暗黑留白带；若全窗口皆有画面纹理，则轻微偏重距 targetY 最近的低变化行。
            val edgeNeutralPenalty = min(255f - mean, mean) * 0.22f
            val distPenalty = (kotlin.math.abs(y - clampedTarget) / denom) * 14f
            val score = range * 1.4f + edgeNeutralPenalty + distPenalty
            if (score < bestScore) {
                bestScore = score
                bestY = y
            }
        }
        return bestY
    }

    /**
     * 按最大安全高度（默认 8192px）将条漫分格列表自动切分为若干分段索引区间，防止单张 Bitmap OOM。
     */
    fun sliceStripChunks(
        panelHeights: List<Int>,
        gutterPx: Int = 28,
        maxChunkHeightPx: Int = 8192
    ): List<IntRange> {
        if (panelHeights.isEmpty()) return emptyList()
        require(maxChunkHeightPx > 0) { "maxChunkHeightPx 必须大于 0" }
        val safeGutter = gutterPx.coerceAtLeast(0)

        val chunks = mutableListOf<IntRange>()
        var chunkStart = 0
        var chunkHeight = panelHeights[0].coerceIn(1, maxChunkHeightPx).toLong()

        for (i in 1 until panelHeights.size) {
            val h = panelHeights[i].coerceIn(1, maxChunkHeightPx).toLong()
            if (chunkHeight + safeGutter + h <= maxChunkHeightPx) {
                chunkHeight += safeGutter + h
            } else {
                chunks += chunkStart until i
                chunkStart = i
                chunkHeight = h
            }
        }
        chunks += chunkStart..panelHeights.lastIndex
        return chunks
    }

    /** 按转场类型计算韩漫比例留白高度（0.6W~3.75W）及留白底色（回忆杀切 0xFF0E0E12 黑底）。 */
    fun resolveTransitionGutterPx(
        stripWidthPx: Int,
        transition: SceneTransitionType?,
        fallbackGutterPx: Int = 28
    ): Pair<Int, Long> {
        if (transition == null) return fallbackGutterPx.coerceAtLeast(0) to 0xFFFFFFFFL
        val safeW = stripWidthPx.coerceAtLeast(1)
        val ratio = transition.defaultGutterWidthRatio.coerceIn(0.6f, 3.75f)
        val px = (safeW * ratio).roundToInt().coerceAtLeast(fallbackGutterPx.coerceAtLeast(0))
        val colorHex = if (transition == SceneTransitionType.FLASHBACK) 0xFF0E0E12L else 0xFFFFFFFFL
        return px to colorHex
    }

    /** 按单镜 `WebtoonGutterTransition` 计算竖向留白高度与上下渐变色（白/黑/渐暗/渐亮/雾边回忆）。 */
    fun resolveWebtoonGutterBand(
        baseGutterPx: Int,
        transition: WebtoonGutterTransition?,
        heightMultiplier: Float = 1.0f
    ): Triple<Int, Long, Long> {
        if (transition == null || transition == WebtoonGutterTransition.DEFAULT) {
            val scaled = (baseGutterPx * heightMultiplier.coerceIn(0.3f, 4.0f)).roundToInt().coerceAtLeast(0)
            return Triple(scaled, 0xFFFFFFFFL, 0xFFFFFFFFL)
        }
        val combinedScale = (transition.heightMultiplier * heightMultiplier).coerceIn(0.3f, 4.5f)
        val px = (baseGutterPx * combinedScale).roundToInt().coerceAtLeast(8)
        return Triple(px, transition.topColorHex, transition.bottomColorHex)
    }

    /** 支持可变转场留白高度的条漫切片，保证切割线严格落在画格间留白处并尽量避开跨边线/留白带气泡。 */
    fun sliceStripChunksWithVariableGutters(
        panelHeights: List<Int>,
        gutterHeightsAfterPanel: List<Int>,
        maxChunkHeightPx: Int = 8192,
        protectedBreakAfter: Set<Int> = emptySet()
    ): List<IntRange> {
        if (panelHeights.isEmpty()) return emptyList()
        require(maxChunkHeightPx > 0) { "maxChunkHeightPx 必须大于 0" }
        val chunks = mutableListOf<IntRange>()
        var chunkStart = 0
        var chunkHeight = panelHeights[0].coerceIn(1, maxChunkHeightPx).toLong()
        for (i in 1 until panelHeights.size) {
            val gap = (gutterHeightsAfterPanel.getOrNull(i - 1) ?: 0).coerceAtLeast(0)
            val h = panelHeights[i].coerceIn(1, maxChunkHeightPx).toLong()
            if (chunkHeight + gap + h <= maxChunkHeightPx) {
                chunkHeight += gap + h
            } else {
                var cut = i
                // 若拟切点恰好穿过跨格/留白带气泡，在当前 chunk 内回退至最近的非保护边界
                while (cut - 1 > chunkStart && (cut - 1) in protectedBreakAfter) {
                    cut--
                }
                if (cut == i || cut <= chunkStart) {
                    if ((i - 1) in protectedBreakAfter) {
                        java.util.logging.Logger.getLogger("ComicPageRenderer")
                            .warning("条漫限高 $maxChunkHeightPx px 内均为跨格气泡保护区，被迫在格 #${i} 处切分")
                    }
                    chunks += chunkStart until i
                    chunkStart = i
                    chunkHeight = h
                } else {
                    chunks += chunkStart until cut
                    chunkStart = cut
                    chunkHeight = (cut..i).sumOf { idx ->
                        panelHeights[idx].coerceIn(1, maxChunkHeightPx).toLong() +
                            if (idx < i) (gutterHeightsAfterPanel.getOrNull(idx) ?: 0).coerceAtLeast(0).toLong() else 0L
                    }
                }
            }
        }
        chunks += chunkStart..panelHeights.lastIndex
        return chunks
    }

    /**
     * 计算留白带/跨格悬浮气泡在条漫长画布中的绘制矩形（允许自然落在上下留白带或半压画格边界）。
     */
    fun computeFloatingBubbleRect(
        bubble: ComicSpeechBubble,
        panelLeft: Float,
        panelTop: Float,
        panelWidth: Float,
        panelHeight: Float,
        gapAbove: Float,
        gapBelow: Float,
        stripWidth: Float,
        stripHeight: Float
    ): PanelRectF {
        val textLen = bubble.text.trim().length.coerceAtLeast(1)
        val estW = (panelWidth * (0.28f + (textLen.coerceAtMost(24) * 0.022f)) * bubble.fontScale.coerceIn(0.6f, 1.5f))
            .coerceIn(panelWidth * 0.24f, (stripWidth - 32f).coerceAtLeast(120f))
        val estLines = ((textLen + 11) / 12).coerceIn(1, 3)
        val estH = ((38f + estLines * 26f) * bubble.fontScale.coerceIn(0.6f, 1.5f))
            .coerceIn(48f, max(56f, max(gapAbove, gapBelow) * 1.15f + 44f))
        val cx = (panelLeft + panelWidth * bubble.normalizedX.coerceIn(0.16f, 0.84f))
            .coerceIn(16f + estW / 2f, (stripWidth - 16f - estW / 2f).coerceAtLeast(16f + estW / 2f))
        val cy = when (bubble.placementZone) {
            ComicBubblePlacementZone.GUTTER_ABOVE -> panelTop - max(gapAbove * 0.5f, estH * 0.45f)
            ComicBubblePlacementZone.GUTTER_BELOW -> panelTop + panelHeight + max(gapBelow * 0.5f, estH * 0.45f)
            ComicBubblePlacementZone.STRADDLE_TOP -> panelTop
            ComicBubblePlacementZone.STRADDLE_BOTTOM -> panelTop + panelHeight
            ComicBubblePlacementZone.IN_PANEL -> panelTop + panelHeight * bubble.normalizedY.coerceIn(0.1f, 0.9f)
        }
        val top = (cy - estH / 2f).coerceIn(4f, (stripHeight - estH - 4f).coerceAtLeast(4f))
        val left = (cx - estW / 2f).coerceIn(8f, (stripWidth - estW - 8f).coerceAtLeast(8f))
        return PanelRectF(left, top, left + estW, top + estH)
    }

    /**
     * 在 `[preferredY - searchAbovePx, preferredY + searchBelowPx]` 范围内查找最靠近
     * `preferredY` 的纯色留白行，避免平台限高切片腰斩画格或对白气泡。
     */
    fun findSmartWhitespaceCutY(
        preferredY: Int,
        searchAbovePx: Int,
        searchBelowPx: Int,
        minY: Int,
        maxY: Int,
        isUniformWhitespaceRow: (y: Int) -> Boolean
    ): Int {
        val clampedMin = minY.coerceAtLeast(0)
        val clampedMax = maxY.coerceAtLeast(clampedMin)
        val target = preferredY.coerceIn(clampedMin, clampedMax)
        if (isUniformWhitespaceRow(target)) return target
        val maxOffset = maxOf(searchAbovePx.coerceAtLeast(0), searchBelowPx.coerceAtLeast(0))
        for (offset in 1..maxOffset) {
            if (offset <= searchAbovePx) {
                val up = target - offset
                if (up in clampedMin..clampedMax && isUniformWhitespaceRow(up)) return up
            }
            if (offset <= searchBelowPx) {
                val down = target + offset
                if (down in clampedMin..clampedMax && isUniformWhitespaceRow(down)) return down
            }
        }
        return target
    }

    /**
     * 解析分格宽高比字符串或枚举名称（如 "3:4"、"16:9"、"1:1"、"PORTRAIT_3_4"），兜底返回 3:4 (0.75f)。
     */
    fun parseAspectRatio(aspect: Any?): Float {
        if (aspect is ComicPanelAspect) {
            return aspect.aspectRatio.coerceIn(0.35f, 3.0f)
        }
        if (aspect is Number) {
            val v = aspect.toFloat()
            if (v.isFinite() && v > 0f) return v.coerceIn(0.35f, 3.0f)
        }
        val raw = aspect?.toString()?.trim().orEmpty()
        if (raw.isEmpty()) return 0.75f

        val colonMatch = Regex("""(\d+(?:\.\d+)?)\s*[:/xX×]\s*(\d+(?:\.\d+)?)""").find(raw)
        if (colonMatch != null) {
            val w = colonMatch.groupValues[1].toFloatOrNull()
            val h = colonMatch.groupValues[2].toFloatOrNull()
            if (w != null && h != null && w > 0f && h > 0f) {
                return (w / h).coerceIn(0.35f, 3.0f)
            }
        }

        val underscoreMatch = Regex("""(\d+)_(\d+)""").find(raw)
        if (underscoreMatch != null) {
            val w = underscoreMatch.groupValues[1].toFloatOrNull()
            val h = underscoreMatch.groupValues[2].toFloatOrNull()
            if (w != null && h != null && w > 0f && h > 0f) {
                return (w / h).coerceIn(0.35f, 3.0f)
            }
        }
        return 0.75f
    }

    internal fun estimateBubbleFontSize(
        type: ComicBubbleType,
        fontScale: Float,
        panelWidth: Float
    ): Float {
        val base = (panelWidth * 0.036f).coerceIn(16f, 44f)
        val typeMultiplier = when (type.name) {
            "SPEECH" -> 1.0f
            "SHOUT" -> 1.12f
            "THOUGHT" -> 0.96f
            "NARRATION" -> 0.92f
            "SFX" -> 1.32f
            "WHISPER" -> 0.86f
            else -> 1.0f
        }
        return (base * typeMultiplier * fontScale.coerceIn(0.6f, 2.0f)).coerceIn(14f, 88f)
    }

    private fun estimateInitialBubbleRect(
        bubble: ComicSpeechBubble,
        panelWidth: Float,
        panelHeight: Float,
        minX: Float,
        maxX: Float,
        minY: Float,
        maxY: Float,
        maxBubbleHeight: Float
    ): PanelRectF {
        val innerW = maxX - minX
        val innerH = maxY - minY
        val fontSize = estimateBubbleFontSize(bubble.type, bubble.fontScale, panelWidth)
        val text = bubble.text.trim().ifEmpty { "…" }

        val maxWFraction = when (bubble.type.name) {
            "NARRATION" -> 0.86f
            "SFX" -> 0.62f
            "SHOUT" -> 0.60f
            "WHISPER" -> 0.54f
            else -> 0.56f
        }
        val maxBubbleW = (innerW * maxWFraction).coerceAtLeast(min(innerW, fontSize * 4f))
        val minBubbleW = min(maxBubbleW, max(innerW * 0.22f, fontSize * 3.4f))

        val padH = when (bubble.type.name) {
            "SHOUT" -> fontSize * 1.15f
            "THOUGHT" -> fontSize * 1.05f
            "SFX" -> fontSize * 0.45f
            "NARRATION" -> fontSize * 0.75f
            "WHISPER" -> fontSize * 0.85f
            else -> fontSize * 0.85f
        }
        val padV = when (bubble.type.name) {
            "SHOUT" -> fontSize * 1.05f
            "THOUGHT" -> fontSize * 0.92f
            "SFX" -> fontSize * 0.40f
            "NARRATION" -> fontSize * 0.58f
            "WHISPER" -> fontSize * 0.68f
            else -> fontSize * 0.68f
        }

        val paragraphs = text.split('\n')
        val maxSingleLineTextW = paragraphs.maxOfOrNull { measureVisualTextWidth(it, fontSize) } ?: fontSize
        val targetContentW = min(maxSingleLineTextW, (maxBubbleW - padH * 2f).coerceAtLeast(fontSize * 2f))
        val bubbleW = (targetContentW + padH * 2f).coerceIn(minBubbleW, maxBubbleW)
        val effectiveContentW = (bubbleW - padH * 2f).coerceAtLeast(fontSize)

        var totalLines = 0
        for (para in paragraphs) {
            if (para.isEmpty()) {
                totalLines += 1
            } else {
                val paraW = measureVisualTextWidth(para, fontSize)
                totalLines += ceil((paraW / effectiveContentW).toDouble()).toInt().coerceAtLeast(1)
            }
        }
        val lineHeight = fontSize * 1.28f
        val minBubbleH = (lineHeight + padV * 2f).coerceAtMost(innerH)
        val rawH = totalLines * lineHeight + padV * 2f
        val bubbleH = rawH.coerceIn(minBubbleH, max(minBubbleH, maxBubbleHeight)).coerceAtMost(innerH)

        val rawNormX: Float? = bubble.normalizedX
        val rawNormY: Float? = bubble.normalizedY
        val normX = if (rawNormX != null && rawNormX.isFinite()) {
            rawNormX.coerceIn(0.05f, 0.95f)
        } else {
            bubble.anchor.defaultX.coerceIn(0.05f, 0.95f)
        }
        val normY = if (rawNormY != null && rawNormY.isFinite()) {
            rawNormY.coerceIn(0.05f, 0.95f)
        } else {
            bubble.anchor.defaultY.coerceIn(0.05f, 0.95f)
        }

        val cx = panelWidth * normX
        val cy = panelHeight * normY
        val left = (cx - bubbleW * 0.5f).coerceIn(minX, (maxX - bubbleW).coerceAtLeast(minX))
        val top = (cy - bubbleH * 0.5f).coerceIn(minY, (maxY - bubbleH).coerceAtLeast(minY))

        return PanelRectF(
            left = left,
            top = top,
            right = (left + bubbleW).coerceAtMost(maxX),
            bottom = (top + bubbleH).coerceAtMost(maxY)
        )
    }

    private fun measureVisualTextWidth(text: String, fontSize: Float): Float {
        var w = 0f
        for (ch in text) {
            w += if (ch.code <= 0x7F) fontSize * 0.58f else fontSize
        }
        return w
    }

    private fun placeWithoutCollision(
        desired: PanelRectF,
        placed: List<PanelRectF>,
        minX: Float,
        maxX: Float,
        minY: Float,
        maxY: Float,
        gap: Float
    ): PanelRectF {
        if (placed.isEmpty() || !collidesWithAny(desired, placed, gap)) {
            return clampRect(desired, minX, maxX, minY, maxY)
        }

        // 1. 优先尝试在当前水平通道向下推离
        var downCandidate = desired
        for (attempt in 0 until placed.size + 2) {
            val blocker = firstCollider(downCandidate, placed, gap) ?: return clampRect(downCandidate, minX, maxX, minY, maxY)
            val newTop = blocker.bottom + gap
            if (newTop + downCandidate.height <= maxY + 0.01f) {
                downCandidate = PanelRectF(
                    left = downCandidate.left,
                    top = newTop,
                    right = downCandidate.right,
                    bottom = newTop + downCandidate.height
                )
            } else {
                break
            }
        }
        if (!collidesWithAny(downCandidate, placed, gap) && downCandidate.bottom <= maxY + 0.01f) {
            return clampRect(downCandidate, minX, maxX, minY, maxY)
        }

        // 2. 向下触底时，尝试在当前水平通道向上推离
        var upCandidate = desired
        for (attempt in 0 until placed.size + 2) {
            val blocker = firstCollider(upCandidate, placed, gap) ?: return clampRect(upCandidate, minX, maxX, minY, maxY)
            val newBottom = blocker.top - gap
            val newTop = newBottom - upCandidate.height
            if (newTop >= minY - 0.01f) {
                upCandidate = PanelRectF(
                    left = upCandidate.left,
                    top = newTop,
                    right = upCandidate.right,
                    bottom = newBottom
                )
            } else {
                break
            }
        }
        if (!collidesWithAny(upCandidate, placed, gap) && upCandidate.top >= minY - 0.01f) {
            return clampRect(upCandidate, minX, maxX, minY, maxY)
        }

        // 3. 尝试切换到水平对侧再找无碰撞垂直槽位
        val innerW = maxX - minX
        val altLefts = listOf(
            minX,
            (maxX - desired.width).coerceAtLeast(minX),
            minX + ((innerW - desired.width) * 0.5f).coerceAtLeast(0f)
        )
        val candidateTops = buildList {
            add(desired.top)
            add(minY)
            placed.forEach { r ->
                add(r.bottom + gap)
                add(r.top - gap - desired.height)
            }
            add((maxY - desired.height).coerceAtLeast(minY))
        }.distinct()

        for (altLeft in altLefts) {
            val right = (altLeft + desired.width).coerceAtMost(maxX)
            for (altTop in candidateTops) {
                if (altTop < minY - 0.01f || altTop + desired.height > maxY + 0.01f) continue
                val trial = PanelRectF(altLeft, altTop, right, altTop + desired.height)
                if (!collidesWithAny(trial, placed, gap)) {
                    return clampRect(trial, minX, maxX, minY, maxY)
                }
            }
        }

        // 4. 若仍无空隙，返回已限界的候选矩形（外层 resolveBubbleRects 会执行等比压缩兜底）
        return clampRect(downCandidate, minX, maxX, minY, maxY)
    }

    private fun firstCollider(rect: PanelRectF, others: List<PanelRectF>, gap: Float): PanelRectF? {
        return others.firstOrNull { other ->
            rect.left < other.right + gap * 0.4f &&
                rect.right > other.left - gap * 0.4f &&
                rect.top < other.bottom + gap &&
                rect.bottom > other.top - gap
        }
    }

    private fun collidesWithAny(rect: PanelRectF, others: List<PanelRectF>, gap: Float): Boolean {
        return firstCollider(rect, others, gap) != null
    }

    private fun hasAnyOverlap(rects: List<PanelRectF>): Boolean {
        for (i in rects.indices) {
            for (j in i + 1 until rects.size) {
                if (rects[i].overlaps(rects[j])) return true
            }
        }
        return false
    }

    private fun clampRect(
        rect: PanelRectF,
        minX: Float,
        maxX: Float,
        minY: Float,
        maxY: Float
    ): PanelRectF {
        val w = rect.width.coerceAtMost(maxX - minX)
        val h = rect.height.coerceAtMost(maxY - minY)
        val left = rect.left.coerceIn(minX, (maxX - w).coerceAtLeast(minX))
        val top = rect.top.coerceIn(minY, (maxY - h).coerceAtLeast(minY))
        return PanelRectF(left, top, left + w, top + h)
    }

    /**
     * 检查整话气泡排版的文字溢出、重叠加挤以及 LTR/RTL 阅读动线顺序（Feature 09）。
     */
    fun inspectBubbleTypographyAndCollisions(chapter: ComicChapter): List<ComicTypographyWarning> {
        val warnings = mutableListOf<ComicTypographyWarning>()
        val isRtl = chapter.rightToLeft
        chapter.panels.sortedBy { it.panelIndex }.forEach { panel ->
            if (panel.bubbles.isEmpty()) return@forEach
            val refW = 1080f
            val refH = (refW / parseAspectRatio(panel.aspect)).coerceIn(360f, 1920f)
            val rects = resolveBubbleRects(panel.bubbles, refW, refH)
            for (i in panel.bubbles.indices) {
                val bubble = panel.bubbles[i]
                val rect = rects[i]
                val fontSize = estimateBubbleFontSize(bubble.type, bubble.fontScale, refW)
                val cols = max(1f, (rect.width * 0.76f) / fontSize)
                val rows = max(1f, (rect.height * 0.72f) / (fontSize * 1.32f))
                val capacity = (cols * rows).toInt()
                val textUnits = bubble.text.trim().length
                if (textUnits > capacity * 1.15f && textUnits > 12) {
                    warnings += ComicTypographyWarning(
                        panelId = panel.id,
                        panelIndex = panel.panelIndex,
                        bubbleId = bubble.id,
                        issueType = "TEXT_OVERFLOW",
                        message = "第 ${panel.panelIndex + 1} 格气泡 ${i + 1} 文字偏长（${textUnits}字/建议≤${capacity}字），建议缩小字号或拆格",
                        suggestedFontScale = (bubble.fontScale * 0.85f).coerceAtLeast(0.65f)
                    )
                }
                for (j in i + 1 until panel.bubbles.size) {
                    val other = rects[j]
                    val ix = max(0f, min(rect.right, other.right) - max(rect.left, other.left))
                    val iy = max(0f, min(rect.bottom, other.bottom) - max(rect.top, other.top))
                    val interArea = ix * iy
                    val minArea = min(rect.width * rect.height, other.width * other.height).coerceAtLeast(1f)
                    if (interArea / minArea > 0.08f) {
                        warnings += ComicTypographyWarning(
                            panelId = panel.id,
                            panelIndex = panel.panelIndex,
                            bubbleId = bubble.id,
                            issueType = "COLLISION",
                            message = "第 ${panel.panelIndex + 1} 格气泡 ${i + 1} 与气泡 ${j + 1} 出现框体挤压重叠，建议手动错开锚点"
                        )
                    }
                    // 检查同横向高度带上先说后说顺序是否与阅读方向一致
                    val sameRow = abs(rect.centerY - other.centerY) < refH * 0.14f
                    if (sameRow) {
                        val earlierOnLeft = rect.centerX < other.centerX - refW * 0.06f
                        val earlierOnRight = rect.centerX > other.centerX + refW * 0.06f
                        if ((isRtl && earlierOnLeft) || (!isRtl && earlierOnRight)) {
                            warnings += ComicTypographyWarning(
                                panelId = panel.id,
                                panelIndex = panel.panelIndex,
                                bubbleId = bubble.id,
                                issueType = "READING_ORDER",
                                message = if (isRtl) {
                                    "第 ${panel.panelIndex + 1} 格（日漫右向左）第 ${i + 1} 句先说台词却偏左，建议互换左右位置"
                                } else {
                                    "第 ${panel.panelIndex + 1} 格（左向右）第 ${i + 1} 句先说台词却偏右，建议互换左右位置"
                                }
                            )
                        }
                    }
                }
            }
        }
        return warnings
    }
}

/**
 * 可配置的漫画页面渲染样式（配色、字体、描边粗细与拟声字旋转角度）。
 * 所有字段默认值与历史硬编码保持一致，默认样式输出等价。
 */
data class ComicPageRenderStyle(
    val paperWarm: Int = 0xFFF6EFE2.toInt(),
    val paperMono: Int = 0xFFF3F3F1.toInt(),
    val narrationBg: Int = 0xFFFAF4E4.toInt(),
    val narrationMono: Int = 0xFFF2F2F2.toInt(),
    val shoutBg: Int = 0xFFFFFBF0.toInt(),
    val ink: Int = 0xFF141418.toInt(),
    val sfxAccent: Int = 0xFFC81E1E.toInt(),
    val mutedText: Int = 0xFF6B655C.toInt(),
    val stripBg: Int = 0xFFFAF9F6.toInt(),
    val whisperInk: Int = 0xFF3A3A44.toInt(),
    val bubbleFill: Int = Color.WHITE,
    val whisperFill: Int = 0xF5FFFFFF.toInt(),
    val sfxOutlineColor: Int = Color.WHITE,
    val bodyTypeface: Typeface? = null,
    val serifTypeface: Typeface? = null,
    val sfxTypeface: Typeface? = null,
    val panelBorderWidthScale: Float = 1f,
    val pageBorderWidthScale: Float = 1f,
    val bubbleStrokeWidthScale: Float = 1f,
    val sfxStrokeWidthScale: Float = 1f,
    val sfxRotationDegrees: Float = -11f
) {
    companion object {
        val DEFAULT = ComicPageRenderStyle()

        fun fromTypography(config: ComicTypographyConfig?): ComicPageRenderStyle {
            if (config == null) return DEFAULT
            return DEFAULT.copy(
                sfxAccent = parseHexColorOrNull(config.sfxAccentHex) ?: DEFAULT.sfxAccent,
                ink = parseHexColorOrNull(config.inkHex) ?: DEFAULT.ink,
                bodyTypeface = loadTypefaceSafely(config.bodyFontPath),
                serifTypeface = loadTypefaceSafely(config.serifFontPath),
                sfxTypeface = loadTypefaceSafely(config.sfxFontPath),
                panelBorderWidthScale = config.panelBorderWidthScale.coerceIn(0.25f, 3f),
                pageBorderWidthScale = config.pageBorderWidthScale.coerceIn(0.25f, 3f),
                bubbleStrokeWidthScale = config.bubbleStrokeWidthScale.coerceIn(0.25f, 3f),
                sfxStrokeWidthScale = config.sfxStrokeWidthScale.coerceIn(0.25f, 3f),
                sfxRotationDegrees = config.sfxRotationDegrees.coerceIn(-45f, 45f)
            )
        }

        internal fun parseHexColorOrNull(raw: String): Int? {
            val clean = raw.trim().removePrefix("#")
            if (clean.length != 6 && clean.length != 8) return null
            return try {
                Color.parseColor("#$clean")
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        internal fun loadTypefaceSafely(rawPath: String): Typeface? {
            val path = rawPath.trim().removePrefix("file://")
            if (path.isEmpty()) return null
            val lower = path.lowercase(Locale.ROOT)
            if (!lower.endsWith(".ttf") && !lower.endsWith(".otf") && !lower.endsWith(".ttc")) return null
            val file = File(path)
            if (!file.isFile || !file.canRead() || file.length() <= 0L) return null
            return try {
                Typeface.createFromFile(file)
            } catch (_: RuntimeException) {
                null
            }
        }
    }
}

/**
 * 连续灰阶、局部点缀色保留、对比度/黑白场、暗角、底端渐暗与纸纹颗粒纯像素后处理。
 * 无额外整幅 Bitmap 拷贝，仅按行分配缓冲，兼容 Android 与 Robolectric JVM。
 */
internal object ComicToneProcessor {

    fun applyInPlace(bitmap: Bitmap, config: ComicTonePostProcess) {
        if (!config.hasEffect() || bitmap.width <= 0 || bitmap.height <= 0 || !bitmap.isMutable) return
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)

        val mode = config.mode
        val bp = config.blackPoint.coerceIn(0f, 0.45f)
        val wp = config.whitePoint.coerceIn(bp + 0.05f, 1.0f)
        val invRange = 1f / (wp - bp)
        val contrast = when (mode) {
            ComicToneMode.MONO_HIGH_CONTRAST -> max(config.contrast.coerceIn(0.5f, 2.2f), 1.28f)
            else -> config.contrast.coerceIn(0.5f, 2.2f)
        }
        val spotThreshold = config.spotSaturationThreshold.coerceIn(0.05f, 0.95f)
        val spotLow = (spotThreshold * 0.72f).coerceIn(0f, 0.94f)
        val spotHigh = (spotThreshold * 1.25f).coerceIn(spotLow + 0.04f, 1.0f)
        val spotPreservation = config.spotPreservation.coerceIn(0f, 1f)
        val vigStrength = config.vignetteStrength.coerceIn(0f, 1f)
        val bottomFade = config.bottomFadeDarkness.coerceIn(0f, 1f)
        val grainStrength = config.grainStrength.coerceIn(0f, 0.25f)
        val warmGlow = config.warmGlowStrength.coerceIn(0f, 0.6f)
        val invW = 2f / w.toFloat()
        val invH = 2f / h.toFloat()

        fun curve(v: Float): Float {
            val leveled = ((v - bp) * invRange).coerceIn(0f, 1f)
            val linear = ((leveled - 0.5f) * contrast + 0.5f).coerceIn(0f, 1f)
            return if (mode == ComicToneMode.MONO_HIGH_CONTRAST) {
                val sCurve = linear * linear * (3f - 2f * linear)
                linear * 0.65f + sCurve * 0.35f
            } else {
                linear
            }
        }

        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            val yf = (y + 0.5f) / h.toFloat()
            val ny = (y + 0.5f) * invH - 1f
            val nySq = ny * ny
            val bottomFactor = if (bottomFade > 0.001f) {
                1f - smoothstep(0.60f, 1.0f, yf) * bottomFade
            } else {
                1f
            }

            for (x in 0 until w) {
                val px = row[x]
                val a = (px ushr 24) and 0xFF
                if (a == 0) continue
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF

                val rf = r / 255f
                val gf = g / 255f
                val bf = b / 255f

                var outR: Float
                var outG: Float
                var outB: Float

                when (mode) {
                    ComicToneMode.NONE -> {
                        outR = curve(rf)
                        outG = curve(gf)
                        outB = curve(bf)
                    }

                    ComicToneMode.SOFT_GRAYSCALE,
                    ComicToneMode.MONO_HIGH_CONTRAST -> {
                        val gray = curve(0.299f * rf + 0.587f * gf + 0.114f * bf)
                        outR = gray
                        outG = gray
                        outB = gray
                    }

                    ComicToneMode.GRAYSCALE_SPOT_COLOR -> {
                        val maxC = max(r, max(g, b))
                        val minC = min(r, min(g, b))
                        val sat = if (maxC > 0) (maxC - minC).toFloat() / maxC.toFloat() else 0f
                        val valMask = ((maxC - 16f) / 28f).coerceIn(0f, 1f)
                        val keepChroma = smoothstep(spotLow, spotHigh, sat) * valMask * spotPreservation
                        val gray = curve(0.299f * rf + 0.587f * gf + 0.114f * bf)
                        if (keepChroma <= 0.001f) {
                            outR = gray
                            outG = gray
                            outB = gray
                        } else {
                            outR = gray + (curve(rf) - gray) * keepChroma
                            outG = gray + (curve(gf) - gray) * keepChroma
                            outB = gray + (curve(bf) - gray) * keepChroma
                        }
                    }
                }

                var shade = bottomFactor
                if (vigStrength > 0.001f) {
                    val nx = (x + 0.5f) * invW - 1f
                    val dist = sqrt(nx * nx + nySq)
                    shade *= (1f - smoothstep(0.65f, 1.48f, dist) * vigStrength)
                }

                outR *= shade
                outG *= shade
                outB *= shade

                if (grainStrength > 0.001f) {
                    var hVal = x * 374761393 + y * 668265263
                    hVal = (hVal xor (hVal ushr 13)) * 1274126177
                    hVal = hVal xor (hVal ushr 16)
                    val noise = ((hVal and 0xFF) / 127.5f - 1f) * grainStrength
                    outR += noise
                    outG += noise
                    outB += noise
                }

                val ri = (outR * 255f).roundToInt().coerceIn(0, 255)
                val gi = (outG * 255f).roundToInt().coerceIn(0, 255)
                val bi = (outB * 255f).roundToInt().coerceIn(0, 255)
                row[x] = (a shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
            bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
        if (warmGlow > 0.001f && mode != ComicToneMode.MONO_HIGH_CONTRAST) {
            applySpatialWarmBloom(bitmap, warmGlow, warmTint = mode != ComicToneMode.SOFT_GRAYSCALE)
        }
    }

    /** 降采样可分离水平+垂直盒式模糊高光溢色（真实空间柔光 Bloom），避免仅逐像素提亮发白；软灰阶模式自动转为中性柔光。 */
    private fun applySpatialWarmBloom(bitmap: Bitmap, strength: Float, warmTint: Boolean = true) {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return
        val scale = max(1, max(w, h) / 160)
        val bw = max(4, w / scale)
        val bh = max(4, h / scale)
        val small = Bitmap.createScaledBitmap(bitmap, bw, bh, true)
        val tmp = FloatArray(bw * bh)
        val glow = FloatArray(bw * bh)
        val smallPx = IntArray(bw * bh)
        try {
            small.getPixels(smallPx, 0, bw, 0, 0, bw, bh)
            for (i in smallPx.indices) {
                val p = smallPx[i]
                val r = ((p ushr 16) and 0xFF) / 255f
                val g = ((p ushr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                val luma = 0.299f * r + 0.587f * g + 0.114f * b
                tmp[i] = smoothstep(0.56f, 1.0f, luma)
            }
            val radius = 3
            val win = radius * 2 + 1
            for (y in 0 until bh) {
                val base = y * bw
                for (x in 0 until bw) {
                    var sum = 0f
                    for (k in -radius..radius) {
                        sum += tmp[base + (x + k).coerceIn(0, bw - 1)]
                    }
                    glow[base + x] = sum / win
                }
            }
            for (x in 0 until bw) {
                for (y in 0 until bh) {
                    var sum = 0f
                    for (k in -radius..radius) {
                        sum += glow[(y + k).coerceIn(0, bh - 1) * bw + x]
                    }
                    tmp[y * bw + x] = (sum / win).coerceIn(0f, 1f)
                }
            }
            val row = IntArray(w)
            for (y in 0 until h) {
                bitmap.getPixels(row, 0, w, 0, y, w, 1)
                val sy = (y * bh / h).coerceIn(0, bh - 1)
                val rowBase = sy * bw
                for (x in 0 until w) {
                    val px = row[x]
                    val a = (px ushr 24) and 0xFF
                    if (a == 0) continue
                    val sx = (x * bw / w).coerceIn(0, bw - 1)
                    val bVal = tmp[rowBase + sx] * strength
                    if (bVal <= 0.002f) continue
                    val r = ((px ushr 16) and 0xFF) / 255f
                    val g = ((px ushr 8) and 0xFF) / 255f
                    val b = (px and 0xFF) / 255f
                    val rGain = if (warmTint) 0.48f else 0.32f
                    val gGain = if (warmTint) 0.30f else 0.32f
                    val bGain = if (warmTint) 0.16f else 0.32f
                    val nr = ((r + bVal * rGain * (1f - r * 0.3f)) * 255f).roundToInt().coerceIn(0, 255)
                    val ng = ((g + bVal * gGain * (1f - g * 0.3f)) * 255f).roundToInt().coerceIn(0, 255)
                    val nb = ((b + bVal * bGain * (1f - b * 0.3f)) * 255f).roundToInt().coerceIn(0, 255)
                    row[x] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
                bitmap.setPixels(row, 0, w, 0, y, w, 1)
            }
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/**
 * Android Canvas 漫画分格、矢量气泡、竖屏条漫与高清页漫渲染引擎。
 */
class ComicPageRenderer {

    private companion object {
        const val COLOR_PAPER_WARM = 0xFFF6EFE2.toInt()
        const val COLOR_PAPER_MONO = 0xFFF3F3F1.toInt()
        const val COLOR_NARRATION_BG = 0xFFFAF4E4.toInt()
        const val COLOR_NARRATION_MONO = 0xFFF2F2F2.toInt()
        const val COLOR_SHOUT_BG = 0xFFFFFBF0.toInt()
        const val COLOR_INK = 0xFF141418.toInt()
        const val COLOR_SFX_ACCENT = 0xFFC81E1E.toInt()
        const val COLOR_MUTED_TEXT = 0xFF6B655C.toInt()
        const val COLOR_STRIP_BG = 0xFFFAF9F6.toInt()
        const val COLOR_WHISPER_INK = 0xFF3A3A44.toInt()

        val VERTICAL_ROTATE_CHARS: Set<Char> = setOf(
            '「', '」', '『', '』', '（', '）', '(', ')',
            '—', '―', '…', 'ー', '～', '~', '-',
            '【', '】', '《', '》', '〈', '〉', '〔', '〕', '[', ']',
            '！', '？', '：', '；', '!', '?', ':', ';'
        )
        val VERTICAL_OFFSET_PUNCTUATION: Set<Char> = setOf(
            '、', '。', '，', '．'
        )
    }

    /**
     * 渲染单个分格（加载本地原图或绘制暖纸占位底图，按 aspect 居中裁切，叠加黑白网点/速度线、漫画黑框与矢量气泡）。
     */
    fun renderPanelWithBubbles(
        panel: ComicPanel,
        targetWidth: Int = 1080,
        monochrome: Boolean = false,
        artStyle: ComicArtStyle? = null,
        verticalText: Boolean = false,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT,
        fullPage: Boolean = false,
        chapterPostProcess: ComicTonePostProcess? = null
    ): Bitmap {
        val safeWidth = targetWidth.coerceIn(240, 4096)
        val aspect = ComicLayoutEngine.parseAspectRatio(panel.aspect)
        val safeHeight = (safeWidth / aspect).roundToInt().coerceIn(240, min(4096, MAX_BITMAP_PIXELS / safeWidth))
        return renderSlot(panel, safeWidth, safeHeight, monochrome, artStyle, verticalText, style, fullPage, chapterPostProcess = chapterPostProcess)
    }

    private fun renderSlot(panel: ComicPanel, safeWidth: Int, safeHeight: Int, monochrome: Boolean,
                           artStyle: ComicArtStyle?, verticalText: Boolean,
                           style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT,
                           fullPage: Boolean = false, hideBorder: Boolean = false,
                           chapterPostProcess: ComicTonePostProcess? = null,
                           renderSecondaryAndGutterExternally: Boolean = false,
                           forceSrgb: Boolean = false): Bitmap {
        checkRenderActive()
        require(safeWidth.toLong() * safeHeight <= MAX_BITMAP_PIXELS)
        val postProcess = panel.resolvedPostProcess(chapterPostProcess)
        val effectiveMonochrome = postProcess == null && !fullPage && !panel.preservesOriginal &&
            (monochrome || artStyle?.isMonochrome == true)

        val output = Bitmap.createBitmap(safeWidth, safeHeight, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(output)
            val fullRect = RectF(0f, 0f, safeWidth.toFloat(), safeHeight.toFloat())

            // 1. 加载原图或绘制暖纸占位图
            val rawPath: String? = panel.imagePath
            val sourceBitmap = decodeReadableBitmap(rawPath, safeWidth, safeHeight)
            if (sourceBitmap != null) {
                try {
                    val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                        if (effectiveMonochrome) {
                            colorFilter = createMonochromeColorFilter()
                        }
                    }
                    if (fullPage) canvas.drawColor(Color.WHITE)
                    drawScaledBitmap(canvas, sourceBitmap, fullRect, bmpPaint, fit = fullPage)
                    if (postProcess != null) {
                        ComicToneProcessor.applyInPlace(output, postProcess)
                    }
                } finally {
                    if (!sourceBitmap.isRecycled) sourceBitmap.recycle()
                }
            } else {
                if (panel.status == ComicPanelStatus.READY) {
                    throw IOException("漫画分格无法解码：${panel.id}")
                }
                drawWarmPaperPlaceholder(canvas, fullRect, panel, effectiveMonochrome || postProcess?.mode == ComicToneMode.SOFT_GRAYSCALE || postProcess?.mode == ComicToneMode.MONO_HIGH_CONTRAST, style)
            }

            // Keep original BW defaults when a panel has no explicit effect settings.
            val effects = panel.resolvedEffects(artStyle, fullPage)
            if (effects.speedLines || effects.focusLines || effects.screentone) {
                drawMangaToneAndSpeedlinesOverlay(canvas, fullRect, style, effects, panel.effects == null)
            }

            // 2. 遮挡层（圣光 / 水雾 / 马赛克）仅作用于底图与特效，绝不打码气泡与文字
            if (panel.occlusionRegions.isNotEmpty()) {
                drawOcclusionRegions(
                    canvas = canvas,
                    regions = panel.occlusionRegions,
                    panelRect = fullRect,
                    sourceBitmap = output
                )
            }

            // 3. 复合分格副格/插格叠加层（始终位于底图与遮挡层之上、边框与矢量气泡之下）
            val compLayout = panel.compositeLayout?.takeIf { it != WebtoonCompositeLayout.NONE }
            val hasComposite = compLayout != null
            if (compLayout != null) {
                drawCompositePanelOverlay(
                    canvas = canvas,
                    panel = panel,
                    left = 0f,
                    top = 0f,
                    width = safeWidth.toFloat(),
                    height = safeHeight.toFloat(),
                    forceSrgb = forceSrgb
                )
            }

            // 4. 叠加 crisp 黑色漫画边框（位于复合分格之上、气泡之下）
            val borderWidth = ((safeWidth * 0.008f).coerceIn(4f, 10f) * style.panelBorderWidthScale).coerceAtLeast(1f)
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.style = Paint.Style.STROKE
                color = style.ink
                strokeWidth = borderWidth
                strokeJoin = Paint.Join.MITER
            }
            val inset = borderWidth * 0.5f
            if (!hideBorder && !fullPage) canvas.drawRect(inset, inset, safeWidth - inset, safeHeight - inset, borderPaint)

            // 5. 最顶层绘制矢量气泡、旁白、SFX 与字幕（条漫长图模式下将留白带悬浮气泡与副格气泡延后至条漫合成层绘制）
            val inPanelBubbles = if (renderSecondaryAndGutterExternally) {
                panel.bubbles.filter {
                    it.placementZone == ComicBubblePlacementZone.IN_PANEL &&
                        (!hasComposite || it.targetSubPanel == ComicBubbleSubPanel.PRIMARY)
                }
            } else if (hasComposite) {
                panel.bubbles.filter {
                    it.placementZone != ComicBubblePlacementZone.IN_PANEL ||
                        it.targetSubPanel != ComicBubbleSubPanel.SECONDARY
                }
            } else {
                panel.bubbles
            }
            if (inPanelBubbles.isNotEmpty()) {
                val bubbleRects = ComicLayoutEngine.resolveBubbleRects(
                    bubbles = inPanelBubbles,
                    panelWidth = safeWidth.toFloat(),
                    panelHeight = safeHeight.toFloat()
                )
                for (i in inPanelBubbles.indices) {
                    checkRenderActive()
                    val bubble = inPanelBubbles[i]
                    val rect = bubbleRects[i]
                    drawVectorBubble(
                        canvas = canvas,
                        bubble = bubble,
                        rect = rect,
                        panelWidth = safeWidth.toFloat(),
                        panelHeight = safeHeight.toFloat(),
                        monochrome = effectiveMonochrome,
                        verticalText = verticalText,
                        style = style
                    )
                }
            }
            if (!renderSecondaryAndGutterExternally && compLayout != null) {
                val secBubbles = panel.bubbles.filter {
                    it.placementZone == ComicBubblePlacementZone.IN_PANEL &&
                        it.targetSubPanel == ComicBubbleSubPanel.SECONDARY
                }
                if (secBubbles.isNotEmpty()) {
                    val secRect = computeCompositeSecondaryRect(
                        layout = compLayout,
                        left = 0f,
                        top = 0f,
                        width = safeWidth.toFloat(),
                        height = safeHeight.toFloat(),
                        secondaryRatio = panel.compositeSecondaryRatio,
                        diagonalOffset = panel.compositeDiagonalAngleOffset
                    )
                    val localRects = ComicLayoutEngine.resolveBubbleRects(secBubbles, secRect.width, secRect.height)
                    val secSave = canvas.save()
                    canvas.clipRect(secRect.left, secRect.top, secRect.right, secRect.bottom)
                    canvas.translate(secRect.left, secRect.top)
                    for (bi in secBubbles.indices) {
                        checkRenderActive()
                        drawVectorBubble(
                            canvas = canvas,
                            bubble = secBubbles[bi],
                            rect = localRects[bi],
                            panelWidth = secRect.width,
                            panelHeight = secRect.height,
                            monochrome = effectiveMonochrome,
                            verticalText = verticalText,
                            style = style
                        )
                    }
                    canvas.restoreToCount(secSave)
                }
            }

            return output
        } catch (t: Throwable) {
            if (!output.isRecycled) output.recycle()
            throw t
        }
    }

    /**
     * 渲染单个带矢量气泡的分格并原子写入到指定文件，便于单格保存与直接分享。
     */
    fun renderSinglePanelWithBubbles(
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        outputFile: File,
        verticalText: Boolean = false,
        targetWidth: Int = 1080,
        authorWatermark: String = "",
        compressionFormat: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
        compressionQuality: Int = 100,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT,
        fullPage: Boolean = false,
        chapterPostProcess: ComicTonePostProcess? = null
    ): File {
        val bitmap = renderPanelWithBubbles(
            fullPage = fullPage,
            panel = panel,
            targetWidth = targetWidth,
            monochrome = artStyle.isMonochrome,
            artStyle = artStyle,
            verticalText = verticalText,
            style = style,
            chapterPostProcess = chapterPostProcess
        )
        try {
            if (authorWatermark.isNotBlank()) {
                val canvas = Canvas(bitmap)
                drawAuthorWatermark(
                    canvas = canvas,
                    watermark = authorWatermark,
                    canvasWidth = bitmap.width.toFloat(),
                    baselineY = bitmap.height - (bitmap.width * 0.022f).coerceIn(14f, 28f),
                    rightPadding = (bitmap.width * 0.025f).coerceIn(16f, 32f),
                    style = style
                )
            }
            writeBitmapAtomically(
                bitmap = bitmap,
                outputFile = outputFile,
                format = compressionFormat,
                quality = compressionQuality
            )
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        return outputFile
    }

    /**
     * 按 OOM 安全高度上限自动切分并拼接竖屏条漫长图（带章节封面头与格间留白），保存为 strip_01.png 等。
     */
    fun renderWebtoonStrips(
        chapter: ComicChapter,
        outputDir: File,
        stripWidth: Int = 1080,
        includeCoverPage: Boolean = false,
        authorWatermark: String = "",
        maxStripHeightPx: Int = 8192,
        compressionFormat: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
        compressionQuality: Int = 100,
        verticalText: Boolean = chapter.rightToLeft,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT,
        panelTransitions: Map<Int, SceneTransitionType> = emptyMap(),
        forceSrgb: Boolean = false,
        panelRhythmGutterScale: Map<Int, Float> = emptyMap(),
        fullBleedPanelIndices: Set<Int> = emptySet(),
        maxSliceBytes: Long = 0L
    ): List<File> {
        if (!outputDir.exists()) outputDir.mkdirs()
        val orderedPanels = chapter.panels.sortedBy { it.panelIndex }
        if (orderedPanels.isEmpty()) return emptyList()

        val safeWidth = stripWidth.coerceIn(480, 2160)
        val sideMargin = (safeWidth * 0.03f).roundToInt().coerceIn(16, 48)
        val panelTargetW = (safeWidth - sideMargin * 2).coerceAtLeast(240)
        val gutterPx = 28
        val headerHeightPx = (safeWidth * 0.28f).roundToInt().coerceIn(220, 360)
        val bottomPaddingPx = if (authorWatermark.isNotBlank()) 64 else 48

        require(maxStripHeightPx > 0) { "条漫高度必须为正数" }
        val safeMaxStripH = min(maxStripHeightPx, min(MAX_STRIP_SIDE, MAX_STRIP_PIXELS / safeWidth))
        val maxContentHeight = safeMaxStripH - headerHeightPx - bottomPaddingPx - gutterPx
        require(maxContentHeight >= 120) { "条漫限高不足以容纳标题与分格" }
        val panelHeights = orderedPanels.map { panel ->
            val aspect = ComicLayoutEngine.parseAspectRatio(panel.aspect)
            val targetW = if (panel.panelIndex in fullBleedPanelIndices) safeWidth else panelTargetW
            (targetW / aspect).roundToInt().coerceIn(120, min(4096, maxContentHeight))
        }
        val hasVariableGutters = panelTransitions.isNotEmpty() || panelRhythmGutterScale.isNotEmpty() ||
            orderedPanels.any {
                (it.gutterTransition != null && it.gutterTransition != WebtoonGutterTransition.DEFAULT) ||
                    kotlin.math.abs(it.gutterHeightMultiplier - 1.0f) > 0.01f ||
                    it.bubbles.any { b ->
                        b.placementZone == ComicBubblePlacementZone.GUTTER_ABOVE ||
                            b.placementZone == ComicBubblePlacementZone.GUTTER_BELOW ||
                            b.placementZone == ComicBubblePlacementZone.STRADDLE_TOP ||
                            b.placementZone == ComicBubblePlacementZone.STRADDLE_BOTTOM
                    }
            }
        val gutterBands = orderedPanels.mapIndexed { idx, panel ->
            val nextTransition = orderedPanels.getOrNull(idx + 1)?.let { next -> panelTransitions[next.panelIndex] }
            val nextHasGutterAbove = orderedPanels.getOrNull(idx + 1)?.bubbles
                ?.any { it.placementZone == ComicBubblePlacementZone.GUTTER_ABOVE } == true
            val selfHasGutterBelow = panel.bubbles
                .any { it.placementZone == ComicBubblePlacementZone.GUTTER_BELOW }
            val scale = (panelRhythmGutterScale[panel.panelIndex] ?: 1.0f).coerceIn(0.35f, 4.0f) *
                panel.gutterHeightMultiplier.coerceIn(0.3f, 4.0f)
            val scaledGutter = (gutterPx * scale).roundToInt().coerceAtLeast(8)
            val minBubbleGutter = if (selfHasGutterBelow || nextHasGutterAbove) (safeWidth * 0.14f).roundToInt().coerceIn(88, 180) else 0
            val ownGutterTransition = panel.gutterTransition?.takeIf { it != WebtoonGutterTransition.DEFAULT }
            val band = when {
                ownGutterTransition != null -> ComicLayoutEngine.resolveWebtoonGutterBand(
                    baseGutterPx = gutterPx,
                    transition = ownGutterTransition,
                    heightMultiplier = scale
                )
                panelTransitions.isNotEmpty() && nextTransition != null -> {
                    val (transPx, colorHex) = ComicLayoutEngine.resolveTransitionGutterPx(safeWidth, nextTransition, scaledGutter)
                    Triple(maxOf(transPx, scaledGutter), colorHex, colorHex)
                }
                else -> {
                    val defaultHex = (if (chapter.artStyle.isMonochrome) style.bubbleFill else style.stripBg).toLong() and 0xFFFFFFFFL
                    Triple(scaledGutter, defaultHex, defaultHex)
                }
            }
            if (minBubbleGutter > band.first) Triple(minBubbleGutter, band.second, band.third) else band
        }
        val chunks = if (!hasVariableGutters) {
            ComicLayoutEngine.sliceStripChunks(
                panelHeights = panelHeights,
                gutterPx = gutterPx,
                maxChunkHeightPx = maxContentHeight
            )
        } else {
            val protectedBreaks = buildSet {
                orderedPanels.forEachIndexed { idx, p ->
                    if (idx < orderedPanels.lastIndex && p.bubbles.any {
                            it.placementZone == ComicBubblePlacementZone.GUTTER_BELOW ||
                                it.placementZone == ComicBubblePlacementZone.STRADDLE_BOTTOM
                        }) {
                        add(idx)
                    }
                    if (idx > 0 && p.bubbles.any {
                            it.placementZone == ComicBubblePlacementZone.GUTTER_ABOVE ||
                                it.placementZone == ComicBubblePlacementZone.STRADDLE_TOP
                        }) {
                        add(idx - 1)
                    }
                }
            }
            ComicLayoutEngine.sliceStripChunksWithVariableGutters(
                panelHeights = panelHeights,
                gutterHeightsAfterPanel = gutterBands.map { it.first },
                maxChunkHeightPx = maxContentHeight,
                protectedBreakAfter = protectedBreaks
            )
        }

        val outputFiles = mutableListOf<File>()
        val monochrome = chapter.artStyle.isMonochrome
        val resolvedStyle = if (style === ComicPageRenderStyle.DEFAULT && chapter.typography != null) {
            ComicPageRenderStyle.fromTypography(chapter.typography)
        } else {
            style
        }
        val ext = fileExtensionFor(compressionFormat)

        if (includeCoverPage) {
            checkRenderActive()
            val coverHeight = min(safeMaxStripH, (safeWidth * 1.42f).roundToInt().coerceIn(960, 4096))
            val coverFile = File(outputDir, "page_000_cover.$ext")
            renderCoverPage(
                chapter = chapter,
                orderedPanels = orderedPanels,
                pageWidth = safeWidth,
                pageHeight = coverHeight,
                authorWatermark = authorWatermark,
                outputFile = coverFile,
                compressionFormat = compressionFormat,
                compressionQuality = compressionQuality,
                style = resolvedStyle
            )
            outputFiles += coverFile
        }

        val pendingChunks = ArrayDeque(chunks)
        var emittedStripCount = 0
        while (pendingChunks.isNotEmpty()) {
            checkRenderActive()
            val range = pendingChunks.removeFirst()
            val isFirstChunk = emittedStripCount == 0
            val hasMoreChunks = pendingChunks.isNotEmpty()
            val baseStripBgHexGlobal = (if (monochrome) resolvedStyle.bubbleFill else resolvedStyle.stripBg).toLong() and 0xFFFFFFFFL
            val internalGuttersH = if (range.last > range.first) {
                (range.first until range.last).sumOf { gutterBands[it].first }
            } else 0
            val topSectionH = if (isFirstChunk) headerHeightPx + gutterPx else gutterPx
            val basePanelsH = range.sumOf { panelHeights[it] } + internalGuttersH
            val tailBand = if (hasMoreChunks && range.last < orderedPanels.lastIndex) {
                val (gap, topHex, botHex) = gutterBands[range.last]
                val isSpecial = gap > 0 && ((topHex and 0xFFFFFFFFL) != baseStripBgHexGlobal || (botHex and 0xFFFFFFFFL) != baseStripBgHexGlobal)
                if (isSpecial) {
                    gap.coerceAtMost((safeMaxStripH - (topSectionH + basePanelsH + bottomPaddingPx)).coerceAtLeast(0))
                } else 0
            } else 0
            val panelsInChunkHeight = basePanelsH + tailBand
            val totalHeight = topSectionH + panelsInChunkHeight + bottomPaddingPx
            check(totalHeight in 1..safeMaxStripH)

            val stripBitmap = try {
                Bitmap.createBitmap(safeWidth, totalHeight, Bitmap.Config.ARGB_8888)
            } catch (oom: OutOfMemoryError) {
                val chunkSize = range.last - range.first + 1
                if (chunkSize > 1) {
                    val mid = range.first + chunkSize / 2
                    pendingChunks.addFirst(mid..range.last)
                    pendingChunks.addFirst(range.first until mid)
                    System.err.println("[ComicPageRenderer] OOM allocating strip ${safeWidth}x$totalHeight ($chunkSize panels); halving chunk")
                    continue
                }
                throw oom
            }
            try {
                val canvas = Canvas(stripBitmap)
                canvas.drawColor(if (monochrome) resolvedStyle.bubbleFill else resolvedStyle.stripBg)

                var cursorY = if (isFirstChunk) {
                    drawChapterStripHeader(canvas, chapter, safeWidth.toFloat(), headerHeightPx.toFloat(), monochrome, resolvedStyle)
                    headerHeightPx + gutterPx
                } else {
                    gutterPx
                }
                val floatingDrawQueue = mutableListOf<Pair<ComicSpeechBubble, ComicLayoutEngine.PanelRectF>>()

                for (panelIdx in range) {
                    val panel = orderedPanels[panelIdx]
                    val height = panelHeights[panelIdx]
                    val maxW = if (panel.panelIndex in fullBleedPanelIndices) safeWidth else panelTargetW
                    val width = min(maxW, (height * ComicLayoutEngine.parseAspectRatio(panel.aspect)).roundToInt())
                    val rawPanelBitmap = renderSlot(
                        panel, width, height, monochrome, chapter.artStyle, verticalText, resolvedStyle,
                        hideBorder = panel.panelIndex in fullBleedPanelIndices,
                        chapterPostProcess = chapter.tonePostProcess,
                        renderSecondaryAndGutterExternally = true,
                        forceSrgb = forceSrgb
                    )
                    val panelBitmap = if (forceSrgb) ComicExporter.normalizeBitmapToSrgb(rawPanelBitmap) else rawPanelBitmap
                    try {
                        val drawLeft = (safeWidth - width) / 2f
                        val panelTopF = cursorY.toFloat()
                        canvas.drawBitmap(panelBitmap, drawLeft, panelTopF, null)
                        // 副格/插格独立气泡：绘制在已合成（底图→遮挡→复合副格→边框→主格气泡）的分格之上，并严格约束于副格区域内
                        val compLayout = panel.compositeLayout
                        if (compLayout != null && compLayout != WebtoonCompositeLayout.NONE) {
                            val secBubbles = panel.bubbles.filter {
                                it.placementZone == ComicBubblePlacementZone.IN_PANEL &&
                                    it.targetSubPanel == ComicBubbleSubPanel.SECONDARY
                            }
                            if (secBubbles.isNotEmpty()) {
                                val secRect = computeCompositeSecondaryRect(
                                    layout = compLayout,
                                    left = drawLeft,
                                    top = panelTopF,
                                    width = width.toFloat(),
                                    height = panelBitmap.height.toFloat(),
                                    secondaryRatio = panel.compositeSecondaryRatio,
                                    diagonalOffset = panel.compositeDiagonalAngleOffset
                                )
                                val localRects = ComicLayoutEngine.resolveBubbleRects(secBubbles, secRect.width, secRect.height)
                                val secSave = canvas.save()
                                canvas.clipRect(secRect.left, secRect.top, secRect.right, secRect.bottom)
                                canvas.translate(secRect.left, secRect.top)
                                for (bi in secBubbles.indices) {
                                    drawVectorBubble(
                                        canvas = canvas,
                                        bubble = secBubbles[bi],
                                        rect = localRects[bi],
                                        panelWidth = secRect.width,
                                        panelHeight = secRect.height,
                                        monochrome = monochrome,
                                        verticalText = verticalText,
                                        style = resolvedStyle
                                    )
                                }
                                canvas.restoreToCount(secSave)
                            }
                        }
                        val gapAbovePx = if (panelIdx > range.first) gutterBands[panelIdx - 1].first else gutterPx
                        val (gapAfter, topColorHex, bottomColorHex) = gutterBands[panelIdx]
                        panel.bubbles.filter { it.placementZone != ComicBubblePlacementZone.IN_PANEL }.forEach { fb ->
                            val fRect = ComicLayoutEngine.computeFloatingBubbleRect(
                                bubble = fb,
                                panelLeft = drawLeft,
                                panelTop = panelTopF,
                                panelWidth = width.toFloat(),
                                panelHeight = panelBitmap.height.toFloat(),
                                gapAbove = gapAbovePx.toFloat(),
                                gapBelow = gapAfter.toFloat(),
                                stripWidth = safeWidth.toFloat(),
                                stripHeight = totalHeight.toFloat()
                            )
                            floatingDrawQueue += fb to fRect
                        }
                        val baseStripBgHex = (if (monochrome) resolvedStyle.bubbleFill else resolvedStyle.stripBg).toLong() and 0xFFFFFFFFL
                        val isNonDefaultBand = (topColorHex and 0xFFFFFFFFL) != baseStripBgHex || (bottomColorHex and 0xFFFFFFFFL) != baseStripBgHex
                        val shouldDrawBand = gapAfter > 0 && isNonDefaultBand &&
                            (panelIdx < range.last || (hasMoreChunks && panelIdx < orderedPanels.lastIndex))
                        if (shouldDrawBand) {
                            val topY = (cursorY + panelBitmap.height).toFloat()
                            val bottomY = topY + gapAfter.toFloat()
                            val gapPaint = Paint().apply {
                                this.style = Paint.Style.FILL
                                if (topColorHex == bottomColorHex) {
                                    color = topColorHex.toInt()
                                } else {
                                    shader = LinearGradient(
                                        0f, topY, 0f, bottomY,
                                        topColorHex.toInt(), bottomColorHex.toInt(),
                                        Shader.TileMode.CLAMP
                                    )
                                }
                            }
                            canvas.drawRect(0f, topY, safeWidth.toFloat(), bottomY, gapPaint)
                        }
                        cursorY += panelBitmap.height + gapAfter
                    } finally {
                        if (panelBitmap !== rawPanelBitmap && !panelBitmap.isRecycled) panelBitmap.recycle()
                        if (!rawPanelBitmap.isRecycled) rawPanelBitmap.recycle()
                    }
                }
                // 垂直避让相邻画格的留白带气泡，避免上一格下留白与下一格上留白气泡重叠
                val resolvedFloatingQueue = if (floatingDrawQueue.size > 1) {
                    val sorted = floatingDrawQueue.sortedBy { it.second.top }
                    val minGapY = 10f
                    val placed = mutableListOf<Pair<ComicSpeechBubble, ComicLayoutEngine.PanelRectF>>()
                    for ((fb, rect) in sorted) {
                        var adjusted = rect
                        for ((_, prev) in placed) {
                            val horizOverlap = adjusted.left < prev.right + 6f && adjusted.right > prev.left - 6f
                            if (horizOverlap && adjusted.top < prev.bottom + minGapY) {
                                val shift = (prev.bottom + minGapY) - adjusted.top
                                val maxTop = (totalHeight.toFloat() - adjusted.height - 4f).coerceAtLeast(0f)
                                val nextTop = (adjusted.top + shift).coerceAtMost(maxTop)
                                adjusted = ComicLayoutEngine.PanelRectF(
                                    left = adjusted.left,
                                    top = nextTop,
                                    right = adjusted.right,
                                    bottom = nextTop + adjusted.height
                                )
                            }
                        }
                        placed += fb to adjusted
                    }
                    placed
                } else {
                    floatingDrawQueue
                }
                // 在所有画格与留白渐变带之上绘制留白带悬浮/跨格气泡，保证不被画格或转场带遮挡
                for ((fb, fRect) in resolvedFloatingQueue) {
                    checkRenderActive()
                    drawVectorBubble(
                        canvas = canvas,
                        bubble = fb,
                        rect = fRect,
                        panelWidth = panelTargetW.toFloat(),
                        panelHeight = max(240f, fRect.height * 2.5f),
                        monochrome = monochrome,
                        verticalText = verticalText,
                        style = resolvedStyle
                    )
                }

                if (authorWatermark.isNotBlank()) {
                    drawAuthorWatermark(
                        canvas = canvas,
                        watermark = authorWatermark,
                        canvasWidth = safeWidth.toFloat(),
                        baselineY = totalHeight - bottomPaddingPx * 0.32f,
                        rightPadding = sideMargin.toFloat(),
                        style = resolvedStyle
                    )
                }

                emittedStripCount++
                val totalPlannedStrips = emittedStripCount + pendingChunks.size
                val outFile = File(outputDir, String.format(Locale.ROOT, "strip_%0${maxOf(2, totalPlannedStrips.toString().length)}d.%s", emittedStripCount, ext))
                writeBitmapWithinByteLimit(stripBitmap, outFile, compressionFormat, compressionQuality, maxSliceBytes)
                outputFiles += outFile
            } finally {
                if (!stripBitmap.isRecycled) stripBitmap.recycle()
            }
        }

        return outputFiles
    }

    /**
     * 计算支持重心焦点（`focusX`, `focusY` in `0..1`）的等比裁剪源矩形 `[left, top, right, bottom]`，
     * 避免人物偏置构图在画中画/对切框中被居中裁切切掉半张脸或手部细节。
     */
    fun computeFocalCropBounds(
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Float,
        dstHeight: Float,
        focusX: Float = 0.5f,
        focusY: Float = 0.5f
    ): IntArray {
        val sw = srcWidth.coerceAtLeast(1)
        val sh = srcHeight.coerceAtLeast(1)
        if (dstWidth <= 0f || dstHeight <= 0f) return intArrayOf(0, 0, sw, sh)
        val fx = focusX.coerceIn(0f, 1f)
        val fy = focusY.coerceIn(0f, 1f)
        val srcAspect = sw.toFloat() / sh.toFloat()
        val dstAspect = dstWidth / dstHeight
        return if (srcAspect > dstAspect) {
            val cropW = (sh * dstAspect).roundToInt().coerceIn(1, sw)
            val maxLeft = (sw - cropW).coerceAtLeast(0)
            val offsetX = (sw * fx - cropW * 0.5f).toInt().coerceIn(0, maxLeft)
            intArrayOf(offsetX, 0, (offsetX + cropW).coerceAtMost(sw), sh)
        } else if (srcAspect < dstAspect) {
            val cropH = (sw / dstAspect).roundToInt().coerceIn(1, sh)
            val maxTop = (sh - cropH).coerceAtLeast(0)
            val offsetY = (sh * fy - cropH * 0.5f).toInt().coerceIn(0, maxTop)
            intArrayOf(0, offsetY, sw, (offsetY + cropH).coerceAtMost(sh))
        } else {
            intArrayOf(0, 0, sw, sh)
        }
    }

    /**
     * 计算 CenterCrop 等比裁剪源矩形 `[left, top, right, bottom]`，避免副格图在画中画/分屏/斜切框中被非等比拉伸变形。
     */
    fun computeCenterCropBounds(
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Float,
        dstHeight: Float
    ): IntArray = computeFocalCropBounds(srcWidth, srcHeight, dstWidth, dstHeight, 0.5f, 0.5f)

    /**
     * 计算复合分格副格的几何矩形（供副格绘制与副格独立气泡共用，支持比例与斜切角度微调）。
     */
    fun computeCompositeSecondaryRect(
        layout: WebtoonCompositeLayout,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        secondaryRatio: Float = 0.36f,
        diagonalOffset: Float = 0.08f
    ): ComicLayoutEngine.PanelRectF {
        val ratio = secondaryRatio.coerceIn(0.20f, 0.55f)
        val tilt = diagonalOffset.coerceIn(-0.25f, 0.25f)
        return when (layout) {
            WebtoonCompositeLayout.INSET_BOTTOM_RIGHT -> {
                val insetW = width * ratio
                val insetH = height * (ratio * 0.84f).coerceIn(0.18f, 0.48f)
                val margin = width * 0.04f
                val l = left + width - insetW - margin
                val t = top + height - insetH - margin
                ComicLayoutEngine.PanelRectF(l, t, l + insetW, t + insetH)
            }
            WebtoonCompositeLayout.INSET_BOTTOM_LEFT -> {
                val insetW = width * ratio
                val insetH = height * (ratio * 0.84f).coerceIn(0.18f, 0.48f)
                val margin = width * 0.04f
                val l = left + margin
                val t = top + height - insetH - margin
                ComicLayoutEngine.PanelRectF(l, t, l + insetW, t + insetH)
            }
            WebtoonCompositeLayout.SPLIT_VERTICAL_LR -> {
                val splitW = width * (1f - ratio).coerceIn(0.35f, 0.80f)
                ComicLayoutEngine.PanelRectF(left + splitW, top, left + width, top + height)
            }
            WebtoonCompositeLayout.DIAGONAL_SPLIT_LR -> {
                val midRatio = (1f - ratio.coerceIn(0.30f, 0.55f)).coerceIn(0.35f, 0.70f)
                val minVisibleLeft = left + width * min(midRatio + tilt, midRatio - tilt).coerceIn(0.20f, 0.80f)
                ComicLayoutEngine.PanelRectF(minVisibleLeft, top, left + width, top + height)
            }
            WebtoonCompositeLayout.NONE -> ComicLayoutEngine.PanelRectF(left, top, left + width, top + height)
        }
    }

    private fun drawMissingSecondaryPlaceholder(
        canvas: Canvas,
        rect: RectF,
        title: String,
        borderPx: Float
    ) {
        if (rect.width() <= 4f || rect.height() <= 4f) return
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(196, 22, 26, 36)
            style = Paint.Style.FILL
        }
        canvas.drawRect(rect, bgPaint)

        val inset = borderPx * 1.4f
        if (rect.width() > inset * 4f && rect.height() > inset * 4f) {
            val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(145, 255, 255, 255)
                style = Paint.Style.STROKE
                strokeWidth = (borderPx * 0.45f).coerceIn(1.5f, 4f)
                pathEffect = DashPathEffect(floatArrayOf(borderPx * 2.2f, borderPx * 1.6f), 0f)
            }
            canvas.drawRect(
                rect.left + inset,
                rect.top + inset,
                rect.right - inset,
                rect.bottom - inset,
                dashPaint
            )
        }

        val cx = rect.centerX()
        val cy = rect.centerY()
        val titleSize = (min(rect.width(), rect.height()) * 0.115f).coerceIn(12f, 34f)
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 245, 247, 252)
            textAlign = Paint.Align.CENTER
            textSize = titleSize
            isFakeBoldText = true
        }
        val showSub = rect.width() >= 110f && rect.height() >= 84f
        val titleBaseline = if (showSub) cy - titleSize * 0.18f else cy - (titlePaint.ascent() + titlePaint.descent()) * 0.5f
        canvas.drawText(title, cx, titleBaseline, titlePaint)
        if (showSub) {
            val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(175, 198, 206, 224)
                textAlign = Paint.Align.CENTER
                textSize = (titleSize * 0.68f).coerceIn(10f, 22f)
            }
            canvas.drawText("请在分镜中绑定副图", cx, titleBaseline + titleSize * 1.08f, subPaint)
        }
    }

    /** 绘制顶通高频复合分格（右下/左下叠画小插格、左右对切分格、斜切对峙分格）。 */
    private fun drawCompositePanelOverlay(
        canvas: Canvas,
        panel: ComicPanel,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        forceSrgb: Boolean
    ) {
        val layout = panel.compositeLayout ?: return
        if (layout == WebtoonCompositeLayout.NONE || width <= 4f || height <= 4f) return
        val secondaryFile = panel.secondaryImagePath.trim().takeIf { it.isNotEmpty() }?.let { File(it) }
            ?.takeIf { it.isFile && it.length() > 0L }
        val secondaryRaw = secondaryFile?.let { ComicExporter.decodeBitmapSafely(it, width.toInt(), height.toInt()) }
        if (secondaryRaw == null) {
            val missingReason = if (panel.secondaryImagePath.isBlank()) "未绑定副图" else "副图文件缺失或无法解码"
            java.util.logging.Logger.getLogger("ComicPageRenderer")
                .warning("复合分镜 panel=${panel.id} layout=${layout.name} $missingReason，已绘制占位提示")
        }
        val secondaryBitmap = if (secondaryRaw != null && forceSrgb) {
            ComicExporter.normalizeBitmapToSrgb(secondaryRaw)
        } else {
            secondaryRaw
        }
        try {
            val borderPx = (width * 0.012f).coerceIn(3f, 10f)
            val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                this.style = Paint.Style.STROKE
                strokeWidth = borderPx
            }
            when (layout) {
                WebtoonCompositeLayout.NONE -> Unit
                WebtoonCompositeLayout.INSET_BOTTOM_RIGHT,
                WebtoonCompositeLayout.INSET_BOTTOM_LEFT -> {
                    val subRect = computeCompositeSecondaryRect(
                        layout = layout,
                        left = left,
                        top = top,
                        width = width,
                        height = height,
                        secondaryRatio = panel.compositeSecondaryRatio,
                        diagonalOffset = panel.compositeDiagonalAngleOffset
                    )
                    val dstRect = RectF(subRect.left, subRect.top, subRect.right, subRect.bottom)
                    val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(90, 0, 0, 0)
                        this.style = Paint.Style.FILL
                    }
                    canvas.drawRect(
                        dstRect.left + borderPx * 0.6f,
                        dstRect.top + borderPx * 0.6f,
                        dstRect.right + borderPx * 0.6f,
                        dstRect.bottom + borderPx * 0.6f,
                        shadowPaint
                    )
                    val save = canvas.save()
                    canvas.clipRect(dstRect)
                    if (secondaryBitmap != null) {
                        val b = computeFocalCropBounds(
                            secondaryBitmap.width, secondaryBitmap.height, dstRect.width(), dstRect.height(),
                            panel.secondaryCropFocusX, panel.secondaryCropFocusY
                        )
                        val srcRect = android.graphics.Rect(b[0], b[1], b[2], b[3])
                        canvas.drawBitmap(secondaryBitmap, srcRect, dstRect, bitmapPaint)
                    } else {
                        drawMissingSecondaryPlaceholder(canvas, dstRect, "待补副格特写", borderPx)
                    }
                    canvas.restoreToCount(save)
                    canvas.drawRect(dstRect, borderPaint)
                }
                WebtoonCompositeLayout.SPLIT_VERTICAL_LR -> {
                    val subRect = computeCompositeSecondaryRect(
                        layout = layout, left = left, top = top, width = width, height = height,
                        secondaryRatio = panel.compositeSecondaryRatio, diagonalOffset = panel.compositeDiagonalAngleOffset
                    )
                    val midX = subRect.left
                    val rightRect = RectF(midX, top, left + width, top + height)
                    val save = canvas.save()
                    canvas.clipRect(rightRect)
                    if (secondaryBitmap != null) {
                        val b = computeFocalCropBounds(
                            secondaryBitmap.width, secondaryBitmap.height, rightRect.width(), rightRect.height(),
                            panel.secondaryCropFocusX, panel.secondaryCropFocusY
                        )
                        val srcRect = android.graphics.Rect(b[0], b[1], b[2], b[3])
                        canvas.drawBitmap(secondaryBitmap, srcRect, rightRect, bitmapPaint)
                    } else {
                        drawMissingSecondaryPlaceholder(canvas, rightRect, "待补右格画面", borderPx)
                    }
                    canvas.restoreToCount(save)
                    val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        this.style = Paint.Style.STROKE
                        strokeWidth = borderPx * 1.4f
                    }
                    canvas.drawLine(midX, top, midX, top + height, dividerPaint)
                }
                WebtoonCompositeLayout.DIAGONAL_SPLIT_LR -> {
                    val midRatio = (1f - panel.compositeSecondaryRatio.coerceIn(0.30f, 0.55f)).coerceIn(0.35f, 0.70f)
                    val tilt = panel.compositeDiagonalAngleOffset.coerceIn(-0.25f, 0.25f)
                    val topX = left + width * (midRatio + tilt).coerceIn(0.18f, 0.85f)
                    val botX = left + width * (midRatio - tilt).coerceIn(0.18f, 0.85f)
                    val clipPath = Path().apply {
                        moveTo(topX, top)
                        lineTo(left + width, top)
                        lineTo(left + width, top + height)
                        lineTo(botX, top + height)
                        close()
                    }
                    val save = canvas.save()
                    canvas.clipPath(clipPath)
                    if (secondaryBitmap != null) {
                        val fullRect = RectF(left, top, left + width, top + height)
                        val b = computeFocalCropBounds(
                            secondaryBitmap.width, secondaryBitmap.height, fullRect.width(), fullRect.height(),
                            panel.secondaryCropFocusX, panel.secondaryCropFocusY
                        )
                        val srcRect = android.graphics.Rect(b[0], b[1], b[2], b[3])
                        canvas.drawBitmap(secondaryBitmap, srcRect, fullRect, bitmapPaint)
                    } else {
                        val rightVisibleRect = RectF(min(topX, botX), top, left + width, top + height)
                        drawMissingSecondaryPlaceholder(canvas, rightVisibleRect, "待补对峙副格", borderPx)
                    }
                    canvas.restoreToCount(save)
                    val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        this.style = Paint.Style.STROKE
                        strokeWidth = borderPx * 1.5f
                    }
                    canvas.drawLine(topX, top, botX, top + height, dividerPaint)
                }
            }
        } finally {
            if (secondaryBitmap != null && secondaryBitmap !== secondaryRaw && !secondaryBitmap.isRecycled) {
                secondaryBitmap.recycle()
            }
            if (secondaryRaw != null && !secondaryRaw.isRecycled) {
                secondaryRaw.recycle()
            }
        }
    }

    /**
     * 按 chapter.pages（若为空则按 4 格/页自动分页）调用 computePagePanelRects 合成高清页漫图片，
     * 支持日漫从右到左排版、竖排 CJK 气泡文字、暖纸封面页、作者水印与多压缩格式导出。
     */
    fun renderMangaPages(
        chapter: ComicChapter,
        outputDir: File,
        pageWidth: Int = 1440,
        pageHeight: Int = 2048,
        rightToLeft: Boolean = chapter.rightToLeft,
        verticalText: Boolean = rightToLeft,
        includeCoverPage: Boolean = false,
        authorWatermark: String = "",
        compressionFormat: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
        compressionQuality: Int = 100,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ): List<File> {
        if (!outputDir.exists()) outputDir.mkdirs()
        val orderedPanels = chapter.panels.sortedBy { it.panelIndex }
        if (orderedPanels.isEmpty()) return emptyList()

        // Cap both dimensions together so large exports keep the paper ratio under the bitmap budget.
        val maxWidth = if (chapter.format == ComicFormat.ILLUSTRATION_PAGE)
            kotlin.math.sqrt(MAX_BITMAP_PIXELS / 1.41421356).toInt() else 4096
        val safePageW = pageWidth.coerceIn(720, maxWidth)
        val targetH = if (chapter.format == ComicFormat.ILLUSTRATION_PAGE) (safePageW * 1.41421356f).roundToInt() else pageHeight
        val safePageH = targetH.coerceIn(960, min(4096, MAX_BITMAP_PIXELS / safePageW))
        val monochrome = chapter.artStyle.isMonochrome
        val resolvedStyle = if (style === ComicPageRenderStyle.DEFAULT && chapter.typography != null) {
            ComicPageRenderStyle.fromTypography(chapter.typography)
        } else {
            style
        }
        val ext = fileExtensionFor(compressionFormat)
        val panelsById = orderedPanels.associateBy { it.id }

        val pageSpecs = chapter.checkedPages().map { page ->
            page to page.panelIds.map { panelsById.getValue(it) }
        }

        val footerSpace = (safePageH * 0.025f).coerceIn(36f, 64f)
        val borderStroke = ((safePageW * 0.0045f).coerceIn(4f, 8f) * resolvedStyle.pageBorderWidthScale).coerceAtLeast(1f)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            color = resolvedStyle.ink
            strokeWidth = borderStroke
        }
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = resolvedStyle.mutedText
            textSize = (safePageW * 0.018f).coerceIn(20f, 32f)
            textAlign = Paint.Align.CENTER
            typeface = resolvedStyle.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        }

        val outputFiles = mutableListOf<File>()
        if (includeCoverPage) {
            checkRenderActive()
            val coverFile = File(outputDir, "page_000_cover.$ext")
            renderCoverPage(
                chapter = chapter,
                orderedPanels = orderedPanels,
                pageWidth = safePageW,
                pageHeight = safePageH,
                authorWatermark = authorWatermark,
                outputFile = coverFile,
                compressionFormat = compressionFormat,
                compressionQuality = compressionQuality,
                style = resolvedStyle
            )
            outputFiles += coverFile
        }

        for (pageIdx in pageSpecs.indices) {
            checkRenderActive()
            val (pageModel, panels) = pageSpecs[pageIdx]
            val pageW = pageModel.pageWidth(safePageW, safePageH)
            val effectiveOuterMargin = pageModel.outerMargin(safePageW)
            val rects = pageModel.renderSlots(safePageW, safePageH, rightToLeft)

            val pageBitmap = Bitmap.createBitmap(pageW, safePageH, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(pageBitmap)
                canvas.drawColor(Color.WHITE)

                require(panels.size <= rects.size) { "漫画模板容量不足" }
                for (slot in panels.indices) {
                    checkRenderActive()
                    val panel = panels[slot]
                    val slotRect = rects[slot]
                    val destRect = RectF(slotRect.left, slotRect.top, slotRect.right, slotRect.bottom)
                    val fullPage = pageModel.layoutTemplate == ComicPageLayoutTemplate.FULL_PAGE
                    val panelBitmap = renderSlot(panel, slotRect.width.roundToInt(), slotRect.height.roundToInt(),
                        monochrome, chapter.artStyle, verticalText, resolvedStyle, fullPage, pageModel.borderless || pageModel.bleedOut,
                        chapterPostProcess = chapter.tonePostProcess)
                    try {
                        canvas.save()
                        canvas.clipRect(destRect)
                        canvas.drawBitmap(panelBitmap, null, destRect, bmpPaint)
                        canvas.restore()
                        if (!fullPage && !pageModel.borderless && !pageModel.bleedOut) {
                            canvas.drawRect(destRect, borderPaint)
                        }
                    } finally {
                        if (!panelBitmap.isRecycled) panelBitmap.recycle()
                    }
                }

                // 页脚页码与可选作者水印（非出血模式）
                if (!pageModel.bleedOut) {
                    val footerText = "— ${pageIdx + 1} / ${pageSpecs.size} —"
                    val footerBaselineY = safePageH - footerSpace * 0.42f
                    if (pageModel.layoutTemplate != ComicPageLayoutTemplate.FULL_PAGE) canvas.drawText(footerText, pageW * 0.5f, footerBaselineY, footerPaint)
                    if (authorWatermark.isNotBlank()) {
                        drawAuthorWatermark(
                            canvas = canvas,
                            watermark = authorWatermark,
                            canvasWidth = pageW.toFloat(),
                            baselineY = footerBaselineY,
                            rightPadding = max(16f, effectiveOuterMargin),
                            style = resolvedStyle
                        )
                    }
                }

                val pageDigits = maxOf(3, pageSpecs.size.toString().length)
                val outFile = File(outputDir, String.format(Locale.ROOT, "page_%0${pageDigits}d.%s", pageIdx + 1, ext))
                writeBitmapAtomically(pageBitmap, outFile, compressionFormat, compressionQuality)
                outputFiles += outFile
            } finally {
                if (!pageBitmap.isRecycled) pageBitmap.recycle()
            }
        }

        return outputFiles
    }

    /**
     * 导出无字纯图原始分格序列（Feature 12: 不带矢量气泡，适配第三方后期嵌字或发行存档）。
     */
    fun exportUnletteredPanels(
        chapter: ComicChapter,
        outputDir: File,
        targetWidth: Int = 1080,
        compressionFormat: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
        compressionQuality: Int = 100,
        fileNamePrefix: String? = null,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ): List<File> {
        if (!outputDir.exists()) outputDir.mkdirs()
        val ext = fileExtensionFor(compressionFormat)
        val prefix = fileNamePrefix?.trim()?.takeIf { it.isNotEmpty() }
            ?: String.format(Locale.ROOT, "raw_ch%03d", chapter.chapterNumber)
        val sortedPanels = chapter.panels.sortedBy { it.panelIndex }
        val panelDigits = maxOf(3, sortedPanels.size.toString().length)
        val resolvedStyle = if (style === ComicPageRenderStyle.DEFAULT && chapter.typography != null) {
            ComicPageRenderStyle.fromTypography(chapter.typography)
        } else {
            style
        }
        return sortedPanels.mapIndexed { idx, panel ->
            val unlettered = panel.copy(bubbles = emptyList())
            val outFile = File(outputDir, String.format(Locale.ROOT, "%s_p%0${panelDigits}d.%s", prefix, idx + 1, ext))
            renderSinglePanelWithBubbles(
                panel = unlettered,
                fullPage = chapter.isFullPage(panel),
                artStyle = chapter.artStyle,
                outputFile = outFile,
                verticalText = false,
                targetWidth = targetWidth,
                compressionFormat = compressionFormat,
                compressionQuality = compressionQuality,
                style = resolvedStyle,
                chapterPostProcess = chapter.tonePostProcess
            )
            outFile
        }
    }

    // -------------------------------------------------------------------------
    // 矢量气泡绘制
    // -------------------------------------------------------------------------

    private fun drawVectorBubble(
        canvas: Canvas,
        bubble: ComicSpeechBubble,
        rect: ComicLayoutEngine.PanelRectF,
        panelWidth: Float,
        panelHeight: Float,
        monochrome: Boolean,
        verticalText: Boolean = false,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val strokeW = ((panelWidth * 0.0042f).coerceIn(2.6f, 5.5f) * style.bubbleStrokeWidthScale).coerceAtLeast(1f)
        val targetX = resolveTailTarget(bubble.tailTowardX, panelWidth, panelWidth * 0.5f)
        val targetY = resolveTailTarget(bubble.tailTowardY, panelHeight, panelHeight * 0.55f)
        val text = bubble.text.trim()
        if (text.isEmpty()) return

        val effectiveVertical = bubble.verticalTextOverride ?: verticalText
        val fontSize = ComicLayoutEngine.estimateBubbleFontSize(bubble.type, bubble.fontScale, panelWidth)
        if (bubble.caption != null || bubble.captionStyle != null) {
            val caption = bubble.caption
            val cs = bubble.captionStyle
            val fillColor = cs?.fillHex?.let { ComicPageRenderStyle.parseHexColorOrNull(it) }
                ?: caption?.color ?: style.sfxAccent
            val outlineColor = cs?.outlineHex?.let { ComicPageRenderStyle.parseHexColorOrNull(it) }
                ?: caption?.outline ?: style.sfxOutlineColor
            val secondaryOutline = cs?.secondaryOutlineHex?.let { ComicPageRenderStyle.parseHexColorOrNull(it) }
            val glowColor = cs?.glowColorHex?.let { ComicPageRenderStyle.parseHexColorOrNull(it) }
            val gradientEnd = cs?.gradientEndHex?.let { ComicPageRenderStyle.parseHexColorOrNull(it) }
            val strokeScale = (cs?.strokeScale ?: 0.7f).coerceIn(0.2f, 2.5f)
            val glowScale = (cs?.glowRadiusScale ?: 0f).coerceIn(0f, 1.5f)
            drawSfxText(
                canvas = canvas,
                text = text,
                rect = rect,
                baseFontSize = fontSize / 1.15f,
                monochrome = false,
                verticalText = effectiveVertical,
                style = style.copy(
                    sfxTypeface = style.bodyTypeface ?: Typeface.DEFAULT_BOLD,
                    sfxRotationDegrees = 0f,
                    sfxStrokeWidthScale = strokeScale,
                    sfxAccent = fillColor,
                    sfxOutlineColor = outlineColor
                ),
                secondaryOutlineColor = secondaryOutline,
                glowColor = glowColor,
                glowRadiusScale = glowScale,
                gradientEndColor = gradientEnd
            )
            return
        }
        when (bubble.type.name) {
            "SPEECH" -> {
                drawSpeechBubble(canvas, rect, targetX, targetY, strokeW, style)
                drawBubbleText(
                    canvas = canvas,
                    text = text,
                    rect = rect,
                    insetX = rect.width * 0.11f,
                    insetY = rect.height * 0.12f,
                    baseFontSize = fontSize,
                    bold = false,
                    textColor = style.ink,
                    verticalText = effectiveVertical,
                    style = style
                )
            }

            "SHOUT" -> {
                val rawTailX = bubble.tailTowardX
                val rawTailY = bubble.tailTowardY
                val hasExplicitTail = rawTailX != null && rawTailY != null &&
                    rawTailX.isFinite() && rawTailY.isFinite() &&
                    rawTailX in 0f..1f && rawTailY in 0f..1f
                drawShoutStarburstBubble(
                    canvas = canvas,
                    rect = rect,
                    strokeW = strokeW,
                    monochrome = monochrome,
                    tailTargetX = if (hasExplicitTail) rawTailX!! * panelWidth else null,
                    tailTargetY = if (hasExplicitTail) rawTailY!! * panelHeight else null,
                    style = style
                )
                drawBubbleText(
                    canvas = canvas,
                    text = text,
                    rect = rect,
                    insetX = rect.width * 0.19f,
                    insetY = rect.height * 0.20f,
                    baseFontSize = fontSize,
                    bold = true,
                    textColor = style.ink,
                    verticalText = effectiveVertical,
                    style = style
                )
            }

            "THOUGHT" -> {
                val useMonologueStrip = !effectiveVertical &&
                    (rect.width >= rect.height * 1.45f || rect.height >= rect.width * 1.8f)
                if (useMonologueStrip) {
                    drawMonologueGradientStrip(canvas, rect, monochrome, style)
                } else {
                    drawThoughtCloudBubble(canvas, rect, targetX, targetY, strokeW, style)
                }
                drawBubbleText(
                    canvas = canvas,
                    text = text,
                    rect = rect,
                    insetX = rect.width * if (useMonologueStrip) 0.10f else 0.16f,
                    insetY = rect.height * if (useMonologueStrip) 0.14f else 0.16f,
                    baseFontSize = fontSize,
                    bold = false,
                    textColor = style.ink,
                    verticalText = effectiveVertical,
                    style = style
                )
                drawEmotionDecorationsIfNeeded(canvas, text, rect, monochrome, style)
            }

            "NARRATION" -> {
                drawNarrationBox(canvas, rect, strokeW, monochrome, style)
                drawBubbleText(
                    canvas = canvas,
                    text = text,
                    rect = rect,
                    insetX = rect.width * 0.08f,
                    insetY = rect.height * 0.12f,
                    baseFontSize = fontSize,
                    bold = false,
                    textColor = style.ink,
                    verticalText = effectiveVertical,
                    style = style
                )
            }

            "SFX" -> {
                val lettering = bubble.sfxStyle
                val isMist = lettering?.font == ComicSfxFont.WHISPER_MIST
                val isHand = lettering?.font == ComicSfxFont.HANDWRITTEN
                val isHeavy = lettering?.font == ComicSfxFont.HEAVY
                val sfxStyle = if (lettering == null) style else style.copy(
                    sfxTypeface = when (lettering.font) {
                        ComicSfxFont.DEFAULT -> style.sfxTypeface
                        ComicSfxFont.HEAVY -> Typeface.create("sans-serif-black", Typeface.BOLD)
                        ComicSfxFont.SERIF -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
                        ComicSfxFont.MONO -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        ComicSfxFont.HANDWRITTEN -> Typeface.create("cursive", Typeface.BOLD_ITALIC)
                        ComicSfxFont.WHISPER_MIST -> Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                    },
                    sfxRotationDegrees = lettering.rotation.coerceIn(-45f, 45f),
                    sfxStrokeWidthScale = (lettering.outlineScale * if (isHeavy) 1.25f else 1f).coerceIn(0.2f, 2.5f)
                )
                val autoGradientEnd = if (!monochrome) when {
                    isMist -> 0xFFB87092.toInt()
                    isHand -> 0xFFE65A7A.toInt()
                    isHeavy -> 0xFF5A0A1E.toInt()
                    else -> 0xFFE05263.toInt()
                } else null
                val autoSecondaryOutline = if (isHeavy && !monochrome) 0xFF1A090F.toInt() else null
                drawSfxText(
                    canvas = canvas,
                    text = text,
                    rect = rect,
                    baseFontSize = fontSize,
                    monochrome = monochrome,
                    verticalText = effectiveVertical,
                    style = sfxStyle,
                    secondaryOutlineColor = autoSecondaryOutline,
                    glowColor = if (isMist && !monochrome) Color.argb(175, 255, 224, 238) else if (!monochrome && isHeavy) Color.argb(90, 255, 195, 160) else null,
                    glowRadiusScale = if (isMist) 1.05f else if (isHeavy) 0.45f else 0f,
                    gradientEndColor = autoGradientEnd,
                    jitterPx = if (isHand && (lettering?.jitterPx ?: 0f) <= 0f) (fontSize * 0.12f).coerceIn(2f, 8f) else (lettering?.jitterPx ?: 0f),
                    arcCurvature = lettering?.arcCurvature ?: 0f,
                    mistAlpha = if (isMist && (lettering?.mistBlurAlpha ?: 1f) >= 0.99f) 0.80f else (lettering?.mistBlurAlpha ?: 1f)
                )
            }

            "WHISPER" -> {
                val borderlessMist = bubble.sfxStyle?.font == ComicSfxFont.WHISPER_MIST || text.length <= 8
                if (borderlessMist) {
                    drawBorderlessWhisperMist(canvas, rect, style)
                } else {
                    drawWhisperBubble(canvas, rect, targetX, targetY, strokeW, style)
                }
                drawBubbleText(
                    canvas = canvas,
                    text = text,
                    rect = rect,
                    insetX = rect.width * 0.12f,
                    insetY = rect.height * 0.13f,
                    baseFontSize = fontSize * if (borderlessMist) 0.92f else 1f,
                    bold = false,
                    textColor = style.whisperInk,
                    verticalText = effectiveVertical,
                    style = if (borderlessMist) style.copy(bodyTypeface = style.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.ITALIC)) else style
                )
                drawEmotionDecorationsIfNeeded(canvas, text, rect, monochrome, style)
            }

            else -> {
                drawSpeechBubble(canvas, rect, targetX, targetY, strokeW, style)
                drawBubbleText(
                    canvas = canvas,
                    text = text,
                    rect = rect,
                    insetX = rect.width * 0.11f,
                    insetY = rect.height * 0.12f,
                    baseFontSize = fontSize,
                    bold = false,
                    textColor = style.ink,
                    verticalText = effectiveVertical,
                    style = style
                )
            }
        }
    }

    private fun drawSpeechBubble(
        canvas: Canvas,
        rect: ComicLayoutEngine.PanelRectF,
        targetX: Float,
        targetY: Float,
        strokeW: Float,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val rf = RectF(rect.left, rect.top, rect.right, rect.bottom)
        val radius = min(rect.width, rect.height) * 0.28f

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = style.bubbleFill
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            color = style.ink
            strokeWidth = strokeW
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }

        // 计算从气泡中心指向说话人的尾角路径
        val tailPath = buildSpeechTailPath(rect, targetX, targetY)

        // 先绘制尾角与气泡的外描边，再叠加内部白底消除接缝，最后补画清晰轮廓
        if (tailPath != null) {
            canvas.drawPath(tailPath, fillPaint)
            canvas.drawPath(tailPath, strokePaint)
        }
        canvas.drawRoundRect(rf, radius, radius, fillPaint)
        canvas.drawRoundRect(rf, radius, radius, strokePaint)
        if (tailPath != null) {
            // 覆盖气泡边缘与尾角根部的重合黑线，使气泡与尾角融为一体
            canvas.drawPath(tailPath, fillPaint)
            val tailOutline = buildSpeechTailOpenEdges(rect, targetX, targetY)
            if (tailOutline != null) {
                canvas.drawPath(tailOutline, strokePaint)
            }
        }
    }

    private fun buildSpeechTailPath(
        rect: ComicLayoutEngine.PanelRectF,
        targetX: Float,
        targetY: Float
    ): Path? {
        val cx = rect.centerX
        val cy = rect.centerY
        val dx = targetX - cx
        val dy = targetY - cy
        val dist = sqrt(dx * dx + dy * dy)
        if (dist < 1f) return null

        val angle = atan2(dy.toDouble(), dx.toDouble())
        val baseHalfW = (min(rect.width, rect.height) * 0.13f).coerceIn(10f, 26f)
        val tailLen = (min(rect.width, rect.height) * 0.32f).coerceIn(18f, 52f)

        // 将尾角根部锚定在气泡边缘内侧少许位置，避免缝隙
        val rx = rect.width * 0.44f
        val ry = rect.height * 0.44f
        val anchorX = cx + (cos(angle) * rx).toFloat()
        val anchorY = cy + (sin(angle) * ry).toFloat()

        val perpX = (-sin(angle)).toFloat() * baseHalfW
        val perpY = cos(angle).toFloat() * baseHalfW

        val tipDist = min(dist * 0.45f, tailLen)
        val tipX = anchorX + (cos(angle) * tipDist).toFloat()
        val tipY = anchorY + (sin(angle) * tipDist).toFloat()

        return Path().apply {
            moveTo(anchorX + perpX, anchorY + perpY)
            lineTo(tipX, tipY)
            lineTo(anchorX - perpX, anchorY - perpY)
            close()
        }
    }

    private fun buildSpeechTailOpenEdges(
        rect: ComicLayoutEngine.PanelRectF,
        targetX: Float,
        targetY: Float
    ): Path? {
        val cx = rect.centerX
        val cy = rect.centerY
        val dx = targetX - cx
        val dy = targetY - cy
        val dist = sqrt(dx * dx + dy * dy)
        if (dist < 1f) return null

        val angle = atan2(dy.toDouble(), dx.toDouble())
        val baseHalfW = (min(rect.width, rect.height) * 0.13f).coerceIn(10f, 26f)
        val tailLen = (min(rect.width, rect.height) * 0.32f).coerceIn(18f, 52f)

        val rx = rect.width * 0.48f
        val ry = rect.height * 0.48f
        val anchorX = cx + (cos(angle) * rx).toFloat()
        val anchorY = cy + (sin(angle) * ry).toFloat()

        val perpX = (-sin(angle)).toFloat() * baseHalfW
        val perpY = cos(angle).toFloat() * baseHalfW

        val tipDist = min(dist * 0.45f, tailLen)
        val tipX = anchorX + (cos(angle) * tipDist).toFloat()
        val tipY = anchorY + (sin(angle) * tipDist).toFloat()

        return Path().apply {
            moveTo(anchorX + perpX, anchorY + perpY)
            lineTo(tipX, tipY)
            lineTo(anchorX - perpX, anchorY - perpY)
        }
    }

    /**
     * 12 齿星芒锯齿多边形 + 粗黑描边（呐喊气泡），可选尖锐指向尾角。
     */
    private fun drawShoutStarburstBubble(
        canvas: Canvas,
        rect: ComicLayoutEngine.PanelRectF,
        strokeW: Float,
        monochrome: Boolean,
        tailTargetX: Float? = null,
        tailTargetY: Float? = null,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val spikes = 12
        val totalVertices = spikes * 2
        val cx = rect.centerX
        val cy = rect.centerY
        val outerRx = rect.width * 0.50f
        val outerRy = rect.height * 0.50f
        val innerRx = rect.width * 0.38f
        val innerRy = rect.height * 0.37f

        val path = Path()
        for (i in 0 until totalVertices) {
            val theta = (2.0 * PI * i) / totalVertices - PI / 2.0
            val isOuter = (i % 2 == 0)
            val rx = if (isOuter) outerRx else innerRx
            val ry = if (isOuter) outerRy else innerRy
            val px = cx + (cos(theta) * rx).toFloat()
            val py = cy + (sin(theta) * ry).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = if (monochrome) style.bubbleFill else style.shoutBg
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            color = style.ink
            strokeWidth = strokeW * 1.45f
            strokeJoin = Paint.Join.MITER
        }

        val tailPath = if (tailTargetX != null && tailTargetY != null) {
            buildShoutTailPath(rect, tailTargetX, tailTargetY)
        } else {
            null
        }
        if (tailPath != null) {
            canvas.drawPath(tailPath, fillPaint)
            canvas.drawPath(tailPath, strokePaint)
        }

        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, strokePaint)
        if (tailPath != null) {
            // 用底色平滑覆盖尾角与星芒边界接缝，并补画尾角外侧两翼
            canvas.drawPath(tailPath, fillPaint)
            val openEdges = buildShoutTailPath(rect, tailTargetX!!, tailTargetY!!, closed = false)
            if (openEdges != null) {
                canvas.drawPath(openEdges, strokePaint)
            }
        }
    }

    private fun buildShoutTailPath(
        rect: ComicLayoutEngine.PanelRectF,
        targetX: Float,
        targetY: Float,
        closed: Boolean = true
    ): Path? {
        val cx = rect.centerX
        val cy = rect.centerY
        val dx = targetX - cx
        val dy = targetY - cy
        val dist = sqrt(dx * dx + dy * dy)
        if (dist < 1f) return null

        val angle = atan2(dy.toDouble(), dx.toDouble())
        val baseHalfW = (min(rect.width, rect.height) * 0.12f).coerceIn(9f, 24f)
        val tailLen = (min(rect.width, rect.height) * 0.38f).coerceIn(22f, 64f)

        val anchorX = cx + (cos(angle) * rect.width * 0.38f).toFloat()
        val anchorY = cy + (sin(angle) * rect.height * 0.37f).toFloat()
        val perpX = (-sin(angle)).toFloat() * baseHalfW
        val perpY = cos(angle).toFloat() * baseHalfW

        val tipDist = min(dist * 0.52f, tailLen)
        val tipX = anchorX + (cos(angle) * tipDist).toFloat()
        val tipY = anchorY + (sin(angle) * tipDist).toFloat()

        return Path().apply {
            moveTo(anchorX + perpX, anchorY + perpY)
            lineTo(tipX, tipY)
            lineTo(anchorX - perpX, anchorY - perpY)
            if (closed) close()
        }
    }

    /**
     * 虚线椭圆耳语/低语气泡（WHISPER 样式）。
     */
    fun drawWhisperBubble(
        canvas: Canvas,
        rect: ComicLayoutEngine.PanelRectF,
        targetX: Float,
        targetY: Float,
        strokeW: Float,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val rf = RectF(rect.left, rect.top, rect.right, rect.bottom)
        val dashLen = (strokeW * 3.0f).coerceIn(8f, 18f)
        val gapLen = (strokeW * 2.2f).coerceIn(6f, 14f)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = style.whisperFill
        }
        val dashedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            color = style.whisperInk
            strokeWidth = (strokeW * 0.85f).coerceAtLeast(2f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            pathEffect = DashPathEffect(floatArrayOf(dashLen, gapLen), 0f)
        }

        val tailPath = buildSpeechTailPath(rect, targetX, targetY)
        if (tailPath != null) {
            canvas.drawPath(tailPath, fillPaint)
            val openEdges = buildSpeechTailOpenEdges(rect, targetX, targetY)
            if (openEdges != null) {
                canvas.drawPath(openEdges, dashedStrokePaint)
            }
        }
        canvas.drawOval(rf, fillPaint)
        canvas.drawOval(rf, dashedStrokePaint)
    }

    /**
     * 无框贴肤气音小字底晕（多段柔白雾化背板，保证在暗室/复杂背景下仍清晰可读）。
     */
    private fun drawBorderlessWhisperMist(
        canvas: Canvas,
        rect: ComicLayoutEngine.PanelRectF,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val cx = rect.centerX
        val cy = rect.centerY
        val radius = max(rect.width, rect.height) * 0.62f
        val mistPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            shader = RadialGradient(
                cx, cy, radius.coerceAtLeast(14f),
                intArrayOf(
                    Color.argb(242, 255, 252, 254),
                    Color.argb(192, 255, 244, 248),
                    Color.argb(65, 255, 240, 246),
                    Color.argb(0, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.50f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawOval(RectF(rect.left, rect.top, rect.right, rect.bottom), mistPaint)
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(105, Color.red(style.whisperInk), Color.green(style.whisperInk), Color.blue(style.whisperInk))
            strokeWidth = 1.6f
            pathEffect = DashPathEffect(floatArrayOf(5f, 6f), 0f)
        }
        canvas.drawLine(rect.left + rect.width * 0.18f, rect.bottom - rect.height * 0.08f, rect.right - rect.width * 0.18f, rect.bottom - rect.height * 0.08f, linePaint)
    }

    /**
     * 韩漫内心独白渐变长条（上下或左右羽化半透明过渡底条）。
     */
    private fun drawMonologueGradientStrip(
        canvas: Canvas,
        rect: ComicLayoutEngine.PanelRectF,
        monochrome: Boolean,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val rf = RectF(rect.left, rect.top, rect.right, rect.bottom)
        val radius = min(rect.width, rect.height) * 0.22f
        val midColor = if (monochrome) Color.argb(228, 242, 242, 244) else Color.argb(226, 255, 246, 250)
        val edgeColor = if (monochrome) Color.argb(40, 242, 242, 244) else Color.argb(38, 234, 224, 245)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            shader = if (rect.height > rect.width) {
                LinearGradient(rect.left, rect.top, rect.left, rect.bottom, intArrayOf(edgeColor, midColor, midColor, edgeColor), floatArrayOf(0f, 0.18f, 0.82f, 1f), Shader.TileMode.CLAMP)
            } else {
                LinearGradient(rect.left, rect.top, rect.right, rect.top, intArrayOf(edgeColor, midColor, midColor, edgeColor), floatArrayOf(0f, 0.14f, 0.86f, 1f), Shader.TileMode.CLAMP)
            }
        }
        canvas.drawRoundRect(rf, radius, radius, fillPaint)
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (monochrome) Color.argb(110, 40, 40, 48) else Color.argb(120, Color.red(style.sfxAccent), Color.green(style.sfxAccent), Color.blue(style.sfxAccent))
            strokeWidth = 2.6f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(rect.left + rect.width * 0.06f, rect.top + rect.height * 0.22f, rect.left + rect.width * 0.06f, rect.bottom - rect.height * 0.22f, barPaint)
    }

    /**
     * 绘制可选本地合规遮挡层（圣光 / 水雾蒸汽 / 马赛克），用于发行前快速打码而不必返工重绘底图。
     */
    internal fun drawOcclusionRegions(
        canvas: Canvas,
        regions: List<ComicOcclusionRegion>,
        panelRect: RectF,
        sourceBitmap: Bitmap? = null
    ) {
        if (regions.isEmpty() || panelRect.width() <= 1f || panelRect.height() <= 1f) return
        for (region in regions) {
            if (region.style == ComicOcclusionStyle.NONE) continue
            val l = panelRect.left + region.left.coerceIn(0f, 1f) * panelRect.width()
            val t = panelRect.top + region.top.coerceIn(0f, 1f) * panelRect.height()
            val r = panelRect.left + region.right.coerceIn(region.left.coerceIn(0f, 1f), 1f) * panelRect.width()
            val b = panelRect.top + region.bottom.coerceIn(region.top.coerceIn(0f, 1f), 1f) * panelRect.height()
            if (r - l < 2f || b - t < 2f) continue
            val alpha = (region.intensity.coerceIn(0.25f, 1f) * 255f).roundToInt()
            val rf = RectF(l, t, r, b)
            when (region.style) {
                ComicOcclusionStyle.LIGHT_BEAM -> {
                    val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            rf.centerX(), rf.centerY(), max(rf.width(), rf.height()) * 0.65f,
                            intArrayOf(Color.argb(alpha, 255, 255, 255), Color.argb((alpha * 0.65f).roundToInt(), 255, 252, 240), Color.argb(0, 255, 255, 255)),
                            floatArrayOf(0f, 0.55f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawOval(rf, beamPaint)
                }
                ComicOcclusionStyle.STEAM_MIST -> {
                    val mistPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            rf.centerX(), rf.centerY(), max(rf.width(), rf.height()) * 0.60f,
                            intArrayOf(Color.argb(alpha, 246, 247, 250), Color.argb((alpha * 0.72f).roundToInt(), 238, 240, 245), Color.argb(0, 238, 240, 245)),
                            floatArrayOf(0f, 0.58f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawOval(rf, mistPaint)
                }
                ComicOcclusionStyle.MOSAIC -> {
                    val block = max(8f, min(rf.width(), rf.height()) / 8f)
                    val mosaicPaint = Paint().apply { style = Paint.Style.FILL }
                    var y = t
                    var rowIdx = 0
                    while (y < b) {
                        var x = l
                        var colIdx = 0
                        while (x < r) {
                            val xEnd = min(x + block, r)
                            val yEnd = min(y + block, b)
                            val color = if (sourceBitmap != null && !sourceBitmap.isRecycled) {
                                val sx = ((((x + xEnd) * 0.5f) - panelRect.left) / panelRect.width() * sourceBitmap.width).toInt().coerceIn(0, sourceBitmap.width - 1)
                                val sy = ((((y + yEnd) * 0.5f) - panelRect.top) / panelRect.height() * sourceBitmap.height).toInt().coerceIn(0, sourceBitmap.height - 1)
                                val p = sourceBitmap.getPixel(sx, sy)
                                Color.argb(alpha, Color.red(p), Color.green(p), Color.blue(p))
                            } else {
                                val v = if ((rowIdx + colIdx) % 2 == 0) 212 else 188
                                Color.argb(alpha, v, v, v)
                            }
                            mosaicPaint.color = color
                            canvas.drawRect(x, y, xEnd, yEnd, mosaicPaint)
                            x += block
                            colIdx++
                        }
                        y += block
                        rowIdx++
                    }
                }
                ComicOcclusionStyle.NONE -> Unit
            }
        }
    }

    /**
     * 情感装饰（红晕斜线 / 水滴 / 心跳线），增强顶通氛围气泡表现力。
     */
    private fun drawEmotionDecorationsIfNeeded(
        canvas: Canvas,
        text: String,
        rect: ComicLayoutEngine.PanelRectF,
        monochrome: Boolean,
        style: ComicPageRenderStyle
    ) {
        val hasHeartbeat = text.contains("扑通") || text.contains("心跳") || text.contains("♡") || text.contains("❤")
        val hasDrop = text.contains("呜") || text.contains("泪") || text.contains("汗") || text.contains("喘") || text.contains("哈啊")
        // 避免普通省略号 `…` 误触发粉色腮红线，仅在明确害羞/脸红情绪线索时绘制。
        val hasBlush = text.contains("红晕") || text.contains("脸红") || text.contains("害羞") ||
            text.contains("别看") || text.contains("唔") || text.contains("///") || text.contains("blush", ignoreCase = true)
        if (!hasHeartbeat && !hasDrop && !hasBlush) return
        val accent = if (monochrome) style.ink else 0xFFE86A8D.toInt()
        if (hasBlush) {
            val blushPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(110, Color.red(accent), Color.green(accent), Color.blue(accent))
                strokeWidth = 2.2f
                strokeCap = Paint.Cap.ROUND
            }
            val bx = rect.right - rect.width * 0.16f
            val by = rect.top + rect.height * 0.14f
            for (i in 0..2) {
                val ox = bx + i * 7f
                canvas.drawLine(ox, by, ox - 4f, by + 9f, blushPaint)
            }
        }
        if (hasDrop) {
            val dropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (monochrome) Color.argb(130, 80, 80, 90) else Color.argb(155, 130, 195, 235)
                this.style = Paint.Style.FILL
            }
            val dx = rect.left + rect.width * 0.12f
            val dy = rect.top + rect.height * 0.16f
            val p = Path().apply {
                moveTo(dx, dy - 7f)
                quadTo(dx + 6f, dy + 2f, dx, dy + 6f)
                quadTo(dx - 6f, dy + 2f, dx, dy - 7f)
                close()
            }
            canvas.drawPath(p, dropPaint)
        }
        if (hasHeartbeat) {
            val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(145, Color.red(accent), Color.green(accent), Color.blue(accent))
                this.style = Paint.Style.STROKE
                strokeWidth = 2.2f
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
            val px = rect.left + rect.width * 0.16f
            val py = rect.bottom - rect.height * 0.12f
            val pw = (rect.width * 0.28f).coerceIn(28f, 68f)
            val pulse = Path().apply {
                moveTo(px, py)
                lineTo(px + pw * 0.28f, py)
                lineTo(px + pw * 0.40f, py - 9f)
                lineTo(px + pw * 0.54f, py + 7f)
                lineTo(px + pw * 0.68f, py - 4f)
                lineTo(px + pw * 0.80f, py)
                lineTo(px + pw, py)
            }
            canvas.drawPath(pulse, pulsePaint)
        }
    }

    /**
     * 圆润云朵描边 + 小圆气泡尾（内心独白/思考气泡）。
     */
    private fun drawThoughtCloudBubble(
        canvas: Canvas,
        rect: ComicLayoutEngine.PanelRectF,
        targetX: Float,
        targetY: Float,
        strokeW: Float,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val cx = rect.centerX
        val cy = rect.centerY
        val rx = rect.width * 0.42f
        val ry = rect.height * 0.40f
        val puffs = 10
        val puffRadius = (min(rect.width, rect.height) * 0.19f).coerceIn(14f, 44f)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = style.bubbleFill
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            color = style.ink
            strokeWidth = strokeW
        }

        // 先画所有外圈圆的描边，再用白底填充中心和各圆形成无缝云朵轮廓
        val centers = (0 until puffs).map { i ->
            val theta = (2.0 * PI * i) / puffs
            (cx + (cos(theta) * rx).toFloat()) to (cy + (sin(theta) * ry).toFloat())
        }
        for ((px, py) in centers) {
            canvas.drawCircle(px, py, puffRadius, strokePaint)
        }
        canvas.drawOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), fillPaint)
        for ((px, py) in centers) {
            canvas.drawCircle(px, py, puffRadius - strokeW * 0.45f, fillPaint)
        }

        // 绘制 3 个由大到小的小圆思考气泡尾
        val dx = targetX - cx
        val dy = targetY - cy
        val angle = atan2(dy.toDouble(), dx.toDouble())
        val baseRadius = (min(rect.width, rect.height) * 0.065f).coerceIn(5f, 13f)
        val startX = cx + (cos(angle) * (rx + puffRadius * 0.7f)).toFloat()
        val startY = cy + (sin(angle) * (ry + puffRadius * 0.7f)).toFloat()

        val dotRadii = listOf(baseRadius, baseRadius * 0.72f, baseRadius * 0.48f)
        var offset = baseRadius * 1.1f
        for (r in dotRadii) {
            val dotX = startX + (cos(angle) * offset).toFloat()
            val dotY = startY + (sin(angle) * offset).toFloat()
            canvas.drawCircle(dotX, dotY, r, fillPaint)
            canvas.drawCircle(dotX, dotY, r, strokePaint)
            offset += r * 2.7f
        }
    }

    /**
     * 米白/暖纸矩形旁白盒 + 细墨框。
     */
    private fun drawNarrationBox(
        canvas: Canvas,
        rect: ComicLayoutEngine.PanelRectF,
        strokeW: Float,
        monochrome: Boolean,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val rf = RectF(rect.left, rect.top, rect.right, rect.bottom)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = if (monochrome) style.narrationMono else style.narrationBg
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            color = style.ink
            strokeWidth = (strokeW * 0.8f).coerceAtLeast(2f)
        }
        canvas.drawRect(rf, fillPaint)
        canvas.drawRect(rf, strokePaint)
    }

    /**
     * 无底框、粗体旋转拟声艺术字 + 白色外描边 + 深色内填充。
     */
    private fun drawSfxText(
        canvas: Canvas,
        text: String,
        rect: ComicLayoutEngine.PanelRectF,
        baseFontSize: Float,
        monochrome: Boolean,
        verticalText: Boolean = false,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT,
        secondaryOutlineColor: Int? = null,
        glowColor: Int? = null,
        glowRadiusScale: Float = 0f,
        gradientEndColor: Int? = null,
        jitterPx: Float = 0f,
        arcCurvature: Float = 0f,
        mistAlpha: Float = 1.0f
    ) {
        fun rotatedFit(w: Float, h: Float): Float {
            val angle = style.sfxRotationDegrees * PI / 180.0
            val c = abs(cos(angle)).toFloat()
            val s = abs(sin(angle)).toFloat()
            return min(1f, min(rect.width / (w * c + h * s), rect.height / (h * c + w * s)))
        }
        val textSize = (baseFontSize * 1.15f).coerceIn(22f, 96f)
        val maxW = rect.width.toInt().coerceAtLeast(40)
        val sfxTypeface = style.sfxTypeface ?: Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
        val baseStrokeW = ((textSize * 0.22f).coerceIn(5f, 16f) * style.sfxStrokeWidthScale).coerceAtLeast(1f)
        val glowW = if (glowColor != null && glowRadiusScale > 0.01f) baseStrokeW * (1f + glowRadiusScale * 2.2f) else 0f
        val secondaryW = if (secondaryOutlineColor != null) baseStrokeW * 1.55f else 0f
        val maxOutlineW = max(baseStrokeW, max(secondaryW, glowW))

        fun buildStrokePaint(color: Int, width: Float, alphaOverride: Int? = null): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.textSize = textSize
            typeface = sfxTypeface
            this.style = Paint.Style.STROKE
            strokeWidth = width
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            this.color = color
            if (alphaOverride != null) alpha = alphaOverride.coerceIn(0, 255)
        }

        val glowOuterPaint = if (glowColor != null && glowRadiusScale > 0.01f) {
            buildStrokePaint(glowColor, glowW, (Color.alpha(glowColor) * 0.30f).roundToInt())
        } else null
        val glowInnerPaint = if (glowColor != null && glowRadiusScale > 0.01f) {
            buildStrokePaint(glowColor, baseStrokeW * (1f + glowRadiusScale * 1.1f), (Color.alpha(glowColor) * 0.55f).roundToInt())
        } else null
        val secondaryOutlinePaint = secondaryOutlineColor?.let { buildStrokePaint(it, secondaryW) }
        val outlinePaint = buildStrokePaint(style.sfxOutlineColor, baseStrokeW)
        val fillColor = if (monochrome) style.ink else style.sfxAccent
        val alphaInt = (mistAlpha.coerceIn(0.25f, 1.0f) * 255f).roundToInt()
        outlinePaint.alpha = (outlinePaint.alpha * alphaInt) / 255
        secondaryOutlinePaint?.let { it.alpha = (it.alpha * alphaInt) / 255 }
        val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.textSize = textSize
            typeface = sfxTypeface
            this.style = Paint.Style.FILL
            color = fillColor
            alpha = alphaInt
        }
        val safeJitter = jitterPx.coerceIn(0f, 18f)
        val safeArc = arcCurvature.coerceIn(-1f, 1f)

        // 弧线排布分支（横排且 arcCurvature != 0）：沿二次贝塞尔曲线逐层绘制发光/描边/填充
        if (!verticalText && abs(safeArc) >= 0.04f) {
            val layerPaints = listOfNotNull(glowOuterPaint, glowInnerPaint, secondaryOutlinePaint, outlinePaint, fillPaint)
            layerPaints.forEach { it.textAlign = Paint.Align.CENTER }
            val spanW = (rect.width * 0.84f).coerceAtLeast(60f)
            val archHeight = safeArc * min(rect.height * 0.42f, spanW * 0.28f)
            val arcPath = Path().apply {
                moveTo(rect.left + (rect.width - spanW) * 0.5f, rect.centerY + archHeight * 0.35f)
                quadTo(rect.centerX, rect.centerY - archHeight, rect.left + (rect.width + spanW) * 0.5f, rect.centerY + archHeight * 0.35f)
            }
            val pathLength = PathMeasure(arcPath, false).length
            val availablePathLen = (pathLength - maxOutlineW * 2f).coerceAtLeast(16f)
            val measuredTextW = fillPaint.measureText(text)
            if (measuredTextW > availablePathLen && measuredTextW > 0f) {
                val scale = (availablePathLen / measuredTextW).coerceIn(0.42f, 1f)
                val fittedSize = (textSize * scale).coerceAtLeast(10f)
                layerPaints.forEach { p -> p.textSize = fittedSize }
            }
            val fm = fillPaint.fontMetrics
            val vOffset = -(fm.ascent + fm.descent) * 0.5f
            if (!monochrome && gradientEndColor != null) {
                val topY = min(rect.centerY - archHeight, rect.centerY + archHeight * 0.35f) - textSize * 0.5f
                val bottomY = max(rect.centerY - archHeight, rect.centerY + archHeight * 0.35f) + textSize * 0.5f
                fillPaint.shader = LinearGradient(
                    rect.centerX, topY, rect.centerX, bottomY.coerceAtLeast(topY + 1f),
                    fillColor, gradientEndColor, Shader.TileMode.CLAMP
                )
            }
            canvas.save()
            canvas.clipRect(rect.left, rect.top, rect.right, rect.bottom)
            canvas.rotate(style.sfxRotationDegrees * 0.45f, rect.centerX, rect.centerY)
            layerPaints.forEach { p -> canvas.drawTextOnPath(text, arcPath, 0f, vOffset, p) }
            canvas.restore()
            return
        }

        // 手写微颤抖分支（横排且 jitterPx > 0）：按字符确定性施加垂直微偏移与微倾角
        if (!verticalText && safeJitter > 0.1f) {
            val layerPaints = listOfNotNull(glowOuterPaint, glowInnerPaint, secondaryOutlinePaint, outlinePaint, fillPaint)
            layerPaints.forEach { it.textAlign = Paint.Align.CENTER }
            val glyphs = text.codePoints().toArray().map { String(Character.toChars(it)) }
            if (glyphs.isNotEmpty()) {
                val widths = glyphs.map { fillPaint.measureText(it).coerceAtLeast(textSize * 0.36f) }
                val totalW = widths.sum() + maxOutlineW * 2f
                val totalH = textSize * 1.45f + safeJitter * 2f + maxOutlineW * 2f
                val fit = rotatedFit(totalW, totalH)
                val fm = fillPaint.fontMetrics
                val baselineY = -(fm.ascent + fm.descent) * 0.5f
                if (!monochrome && gradientEndColor != null) {
                    fillPaint.shader = LinearGradient(
                        0f, baselineY + fm.ascent, 0f, (baselineY + fm.descent).coerceAtLeast(baselineY + fm.ascent + 1f),
                        fillColor, gradientEndColor, Shader.TileMode.CLAMP
                    )
                }
                canvas.save()
                canvas.clipRect(rect.left, rect.top, rect.right, rect.bottom)
                canvas.translate(rect.centerX, rect.centerY)
                canvas.scale(fit, fit)
                canvas.rotate(style.sfxRotationDegrees)
                var cursorX = -widths.sum() * 0.5f
                for (gi in glyphs.indices) {
                    val gw = widths[gi]
                    val jY = sin(gi * 2.7 + 0.6).toFloat() * safeJitter
                    val jRot = cos(gi * 3.1).toFloat() * (safeJitter * 1.4f).coerceAtMost(9f)
                    canvas.save()
                    canvas.translate(cursorX + gw * 0.5f, jY)
                    canvas.rotate(jRot)
                    layerPaints.forEach { p -> canvas.drawText(glyphs[gi], 0f, baselineY, p) }
                    canvas.restore()
                    cursorX += gw
                }
                canvas.restore()
                return
            }
        }

        if (verticalText) {
            listOfNotNull(glowOuterPaint, glowInnerPaint, secondaryOutlinePaint, outlinePaint, fillPaint).forEach {
                it.textAlign = Paint.Align.CENTER
            }
            val fm = fillPaint.fontMetrics
            val baselineOffset = -(fm.ascent + fm.descent) * 0.5f
            val charStepY = max(textSize * 1.12f, fm.bottom - fm.top)
            val maxCharsPerCol = max(1, ((rect.height * 0.85f) / charStepY).toInt())
            val columns = ComicLayoutEngine.layoutVerticalColumns(text, maxCharsPerCol)
            if (columns.isEmpty()) return
            val visibleCols = columns.map { it.codePoints().toArray() }
            val glyphWidth = visibleCols.maxOf { col ->
                col.maxOfOrNull { fillPaint.measureText(String(Character.toChars(it))) } ?: 0f
            }
            val colStepX = max(textSize * 1.24f, glyphWidth)
            val colUnitW = max(textSize, glyphWidth)
            val blockWidth = (visibleCols.size - 1) * colStepX + colUnitW
            val maxCharsInVisible = visibleCols.maxOfOrNull { it.size } ?: 1
            val blockHeight = maxCharsInVisible * charStepY
            if (!monochrome && gradientEndColor != null) {
                fillPaint.shader = LinearGradient(
                    0f, -blockHeight * 0.5f, 0f, blockHeight * 0.5f,
                    fillColor, gradientEndColor, Shader.TileMode.CLAMP
                )
            }
            val w = blockWidth + maxOutlineW * 2f + textSize * 0.5f
            val h = blockHeight + maxOutlineW * 2f + textSize * 0.5f
            val fit = rotatedFit(w, h)
            val rightmostColCenterX = blockWidth * 0.5f - colUnitW * 0.5f
            val topCenterY = -blockHeight * 0.5f + charStepY * 0.5f
            val layerPaints = listOfNotNull(glowOuterPaint, glowInnerPaint, secondaryOutlinePaint, outlinePaint, fillPaint)

            canvas.save()
            canvas.clipRect(rect.left, rect.top, rect.right, rect.bottom)
            canvas.translate(rect.centerX, rect.centerY)
            canvas.scale(fit, fit)
            canvas.rotate(style.sfxRotationDegrees)
            for (colIdx in visibleCols.indices) {
                val colText = visibleCols[colIdx]
                val colX = rightmostColCenterX - colIdx * colStepX
                for (rowIdx in colText.indices) {
                    val glyph = String(Character.toChars(colText[rowIdx]))
                    val ch = glyph.first()
                    val charCenterY = topCenterY + rowIdx * charStepY
                    when {
                        ch in VERTICAL_ROTATE_CHARS -> {
                            canvas.save()
                            canvas.translate(colX, charCenterY)
                            canvas.rotate(90f)
                            layerPaints.forEach { p -> canvas.drawText(glyph, 0f, baselineOffset, p) }
                            canvas.restore()
                        }

                        ch in VERTICAL_OFFSET_PUNCTUATION -> {
                            val px = colX + textSize * 0.22f
                            val py = charCenterY - textSize * 0.18f + baselineOffset
                            layerPaints.forEach { p -> canvas.drawText(glyph, px, py, p) }
                        }

                        else -> {
                            layerPaints.forEach { p -> canvas.drawText(glyph, colX, charCenterY + baselineOffset, p) }
                        }
                    }
                }
            }
            canvas.restore()
            return
        }

        fun buildLayout(paint: TextPaint): StaticLayout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, maxW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()

        val fillLayout = buildLayout(fillPaint)
        if (!monochrome && gradientEndColor != null) {
            fillPaint.shader = LinearGradient(
                0f, 0f, 0f, fillLayout.height.toFloat().coerceAtLeast(1f),
                fillColor, gradientEndColor, Shader.TileMode.CLAMP
            )
        }
        val layerLayouts = listOfNotNull(
            glowOuterPaint?.let(::buildLayout),
            glowInnerPaint?.let(::buildLayout),
            secondaryOutlinePaint?.let(::buildLayout),
            buildLayout(outlinePaint),
            fillLayout
        )

        canvas.save()
        canvas.clipRect(rect.left, rect.top, rect.right, rect.bottom)
        canvas.translate(rect.centerX, rect.centerY)
        val w = maxW + maxOutlineW * 2f + textSize * 0.5f
        val h = fillLayout.height + maxOutlineW * 2f + textSize * 0.5f
        val fit = rotatedFit(w, h)
        canvas.scale(fit, fit)
        canvas.rotate(style.sfxRotationDegrees)
        canvas.translate(-maxW * 0.5f, -fillLayout.height * 0.5f)
        layerLayouts.forEach { it.draw(canvas) }
        canvas.restore()
    }

    /**
     * 使用 StaticLayout.Builder 实现中文自动换行、居中排版与自适应字号缩放；
     * 当 verticalText = true 时切换为日漫/国漫经典竖排（右起左行、标点旋转）。
     */
    fun drawBubbleText(
        canvas: Canvas,
        text: String,
        rect: ComicLayoutEngine.PanelRectF,
        insetX: Float,
        insetY: Float,
        baseFontSize: Float,
        bold: Boolean,
        textColor: Int,
        verticalText: Boolean = false,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        if (verticalText) {
            drawVerticalCjkText(
                canvas = canvas,
                text = text,
                rect = rect,
                insetX = insetX,
                insetY = insetY,
                baseFontSize = baseFontSize,
                bold = bold,
                textColor = textColor,
                style = style
            )
            return
        }

        val innerW = (rect.width - insetX * 2f).toInt().coerceAtLeast(32)
        val innerH = (rect.height - insetY * 2f).coerceAtLeast(24f)

        var currentSize = baseFontSize
        var layout: StaticLayout? = null
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            typeface = style.bodyTypeface ?: Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

        for (step in 0..5) {
            textPaint.textSize = currentSize
            val built = StaticLayout.Builder
                .obtain(text, 0, text.length, textPaint, innerW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.15f)
                .setIncludePad(false)
                .build()
            layout = built
            if (built.height <= innerH || currentSize <= 14f) break
            currentSize = (currentSize * 0.86f).coerceAtLeast(14f)
        }

        val finalLayout = layout ?: return
        canvas.save()
        canvas.clipRect(rect.left, rect.top, rect.right, rect.bottom)
        val widest = (0 until finalLayout.lineCount).maxOfOrNull { finalLayout.getLineWidth(it) } ?: 0f
        val fit = min(1f, min((rect.width - 2 * insetX).coerceAtLeast(1f) / max(widest, innerW.toFloat()),
            (rect.height - 2 * insetY).coerceAtLeast(1f) / max(1, finalLayout.height)))
        canvas.translate(rect.centerX, rect.centerY)
        canvas.scale(fit, fit)
        canvas.translate(-innerW * 0.5f, -finalLayout.height * 0.5f)
        finalLayout.draw(canvas)
        canvas.restore()
    }

    private fun drawVerticalCjkText(
        canvas: Canvas,
        text: String,
        rect: ComicLayoutEngine.PanelRectF,
        insetX: Float,
        insetY: Float,
        baseFontSize: Float,
        bold: Boolean,
        textColor: Int,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val innerW = (rect.width - insetX * 2f).coerceAtLeast(24f)
        val innerH = (rect.height - insetY * 2f).coerceAtLeast(24f)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            textAlign = Paint.Align.CENTER
            typeface = style.bodyTypeface ?: Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

        var currentSize = baseFontSize
        var columns: List<String> = emptyList()
        var charStepY = currentSize * 1.12f
        var colStepX = currentSize * 1.24f

        for (step in 0..5) {
            paint.textSize = currentSize
            val loopFm = paint.fontMetrics
            charStepY = max(currentSize * 1.12f, loopFm.bottom - loopFm.top)
            colStepX = currentSize * 1.24f
            val maxCharsPerCol = max(1, (innerH / charStepY).toInt())
            columns = ComicLayoutEngine.layoutVerticalColumns(text, maxCharsPerCol)
            val totalWidth = if (columns.isEmpty()) 0f else (columns.size - 1) * colStepX + currentSize
            if (totalWidth <= innerW || currentSize <= 14f) break
            currentSize = (currentSize * 0.86f).coerceAtLeast(14f)
        }

        if (columns.isEmpty()) return
        paint.textSize = currentSize
        val fm = paint.fontMetrics
        val baselineOffset = -(fm.ascent + fm.descent) * 0.5f

        val visibleCols = columns.map { it.codePoints().toArray() }
        val glyphWidth = visibleCols.maxOf { col -> col.maxOfOrNull { paint.measureText(String(Character.toChars(it))) } ?: 0f }
        colStepX = max(colStepX, glyphWidth)
        charStepY = max(charStepY, fm.bottom - fm.top)
        val colUnitW = max(currentSize, glyphWidth)
        val blockWidth = (visibleCols.size - 1) * colStepX + colUnitW
        val rightmostColCenterX = rect.centerX + blockWidth * 0.5f - colUnitW * 0.5f

        val maxCharsInVisible = visibleCols.maxOfOrNull { it.size } ?: 1
        val blockHeight = maxCharsInVisible * charStepY
        val topCenterY = rect.top + (rect.height - blockHeight) * 0.5f + charStepY * 0.5f

        canvas.save()
        canvas.clipRect(rect.left + insetX * 0.5f, rect.top + insetY * 0.5f, rect.right - insetX * 0.5f, rect.bottom - insetY * 0.5f)
        val fit = min(1f, min(innerW / max(1f, blockWidth), innerH / max(1f, blockHeight)))
        canvas.scale(fit, fit, rect.centerX, rect.centerY)
        for (colIdx in visibleCols.indices) {
            val colText = visibleCols[colIdx]
            val colX = rightmostColCenterX - colIdx * colStepX
            for (rowIdx in colText.indices) {
                val glyph = String(Character.toChars(colText[rowIdx]))
                val ch = glyph.first()
                val charCenterY = topCenterY + rowIdx * charStepY
                when {
                    ch in VERTICAL_ROTATE_CHARS -> {
                        canvas.save()
                        canvas.translate(colX, charCenterY)
                        canvas.rotate(90f)
                        canvas.drawText(glyph, 0f, baselineOffset, paint)
                        canvas.restore()
                    }

                    ch in VERTICAL_OFFSET_PUNCTUATION -> {
                        canvas.drawText(
                            glyph,
                            colX + currentSize * 0.22f,
                            charCenterY - currentSize * 0.18f + baselineOffset,
                            paint
                        )
                    }

                    else -> {
                        canvas.drawText(glyph, colX, charCenterY + baselineOffset, paint)
                    }
                }
            }
        }
        canvas.restore()
    }

    /**
     * 黑白网点日漫专用：程序化边缘网点（Halftone Dots）+ 角落放射速度线（Radial Corner Speedlines）。
     * 纯 Canvas 轻量绘制，有界迭代，零额外 Bitmap 分配。
     */
    internal fun drawMangaToneAndSpeedlinesOverlay(
        canvas: Canvas,
        rect: RectF,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT,
        effects: ComicPanelEffects = ComicPanelEffects.forStyle(ComicArtStyle.BW_MANGA_TONE),
        legacy: Boolean = true
    ) {
        val w = rect.width()
        val h = rect.height()
        if (w <= 16f || h <= 16f) return

        val minSide = min(w, h)
        val cx = rect.centerX()
        val cy = rect.centerY()
        val halfW = (w * 0.5f).coerceAtLeast(1f)
        val halfH = (h * 0.5f).coerceAtLeast(1f)

        canvas.save()
        canvas.clipRect(rect)

        // 1. 角落与边缘渐变网点（仅在中心安全椭圆外绘制，保持画面主体清晰）
        val dotStep = (minSide / 34f).coerceIn(14f, 34f)
        val baseDotR = (dotStep * 0.12f).coerceIn(1.3f, 2.8f)
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = Color.argb(if (legacy) 28 else 85, 20, 20, 24)
        }
        var row = 0
        var y = rect.top + dotStep * 0.5f
        while (effects.screentone && y < rect.bottom && row < 320) {
            val offsetX = if (row % 2 == 0) 0f else dotStep * 0.5f
            var col = 0
            var x = rect.left + dotStep * 0.5f + offsetX
            while (x < rect.right && col < 320) {
                val nx = (x - cx) / halfW
                val ny = (y - cy) / halfH
                val distSq = nx * nx + ny * ny
                if (distSq >= 0.62f) {
                    val scale = ((distSq - 0.62f) / 1.1f).coerceIn(0.45f, 1.35f)
                    canvas.drawCircle(x, y, baseDotR * scale, dotPaint)
                }
                x += dotStep
                col++
            }
            y += dotStep
            row++
        }

        // 2. 四角放射速度线（确定性角度与起止半径，增强日漫张力）
        val lineCount = if (!effects.focusLines) 0 else if (legacy) 32 else 100
        val maxRadius = sqrt(halfW * halfW + halfH * halfH) * 1.05f
        val speedlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            color = Color.argb(if (legacy) 40 else 118, 20, 20, 24)
            strokeCap = Paint.Cap.ROUND
        }
        for (i in 0 until lineCount) {
            val angle = (2.0 * PI * i) / lineCount + ((i % 3) - 1) * 0.018
            val startRatio = 0.72f + (i % 5) * 0.032f
            val rStart = if (legacy) maxRadius * startRatio else minSide * (0.22f + (i * 7 % 13) * 0.015f)
            val cosA = cos(angle).toFloat()
            val sinA = sin(angle).toFloat()
            speedlinePaint.strokeWidth = (minSide * (0.0016f + (i % 3) * 0.0006f)).coerceIn(1.1f, 3.0f)
            canvas.drawLine(
                cx + cosA * rStart,
                cy + sinA * rStart,
                cx + cosA * maxRadius,
                cy + sinA * maxRadius,
                speedlinePaint
            )
        }

        if (effects.speedLines) {
            speedlinePaint.color = style.ink
            for (i in 0 until 54) {
                val lineY = rect.top + h * ((i * 37 % 113) / 112f)
                val length = w * (0.12f + (i * 13 % 23) * 0.012f)
                val start = if (i % 2 == 0) rect.left else rect.right - length
                speedlinePaint.strokeWidth = minSide * (0.001f + (i % 4) * 0.0008f)
                speedlinePaint.alpha = 75 + (i % 5) * 20
                canvas.drawLine(start, lineY, start + length, lineY - h * 0.045f, speedlinePaint)
            }
        }
        canvas.restore()
    }

    private fun resolveTailTarget(raw: Float?, axisSize: Float, fallback: Float): Float {
        if (raw == null || !raw.isFinite() || raw < 0f || raw > 1f) return fallback
        return raw * axisSize
    }

    // -------------------------------------------------------------------------
    // 占位图、章节头与位图工具
    // -------------------------------------------------------------------------

    private fun drawWarmPaperPlaceholder(
        canvas: Canvas,
        rect: RectF,
        panel: ComicPanel,
        monochrome: Boolean,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = if (monochrome) style.paperMono else style.paperWarm
        }
        canvas.drawRect(rect, bgPaint)

        // 柔和网格纹理线
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            color = if (monochrome) 0x18000000 else 0x1A8C7853
            strokeWidth = 2f
        }
        val step = (rect.width() / 8f).coerceAtLeast(48f)
        var x = rect.left + step
        while (x < rect.right) {
            canvas.drawLine(x, rect.top, x, rect.bottom, gridPaint)
            x += step
        }
        var y = rect.top + step
        while (y < rect.bottom) {
            canvas.drawLine(rect.left, y, rect.right, y, gridPaint)
            y += step
        }

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.mutedText
            textSize = (rect.width() * 0.042f).coerceIn(22f, 44f)
            textAlign = Paint.Align.CENTER
            typeface = style.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.mutedText
            textSize = (rect.width() * 0.026f).coerceIn(16f, 28f)
            textAlign = Paint.Align.CENTER
        }
        val label = "分格 #${panel.panelIndex + 1}"
        canvas.drawText(label, rect.centerX(), rect.centerY() - 8f, titlePaint)
        val scene = panel.sceneName.trim()
        if (scene.isNotEmpty()) {
            canvas.drawText(scene, rect.centerX(), rect.centerY() + subPaint.textSize * 1.4f, subPaint)
        }
    }

    private fun drawChapterStripHeader(
        canvas: Canvas,
        chapter: ComicChapter,
        width: Float,
        height: Float,
        monochrome: Boolean,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = if (monochrome) style.paperMono else style.paperWarm
        }
        canvas.drawRect(0f, 0f, width, height, bgPaint)

        val chapterTagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.mutedText
            textSize = (width * 0.028f).coerceIn(22f, 36f)
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.12f
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.ink
            textSize = (width * 0.056f).coerceIn(36f, 72f)
            textAlign = Paint.Align.CENTER
            typeface = style.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.BOLD)
        }
        val stylePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.mutedText
            textSize = (width * 0.024f).coerceIn(18f, 30f)
            textAlign = Paint.Align.CENTER
        }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.ink
            strokeWidth = 3f
        }

        val chapterLabel = "第 ${chapter.chapterNumber} 话"
        val title = chapter.title.trim().ifEmpty { "未命名漫画章节" }
        val styleLabel = chapter.artStyle.label.trim()

        canvas.drawText(chapterLabel, width * 0.5f, height * 0.30f, chapterTagPaint)
        canvas.drawText(title, width * 0.5f, height * 0.58f, titlePaint)
        if (styleLabel.isNotEmpty()) {
            canvas.drawText("画风 · $styleLabel", width * 0.5f, height * 0.78f, stylePaint)
        }
        canvas.drawLine(width * 0.14f, height - 10f, width * 0.86f, height - 10f, linePaint)
    }

    private fun createMonochromeColorFilter(): ColorMatrixColorFilter {
        val sat = ColorMatrix().apply { setSaturation(0f) }
        val contrast = 1.12f
        val translate = (-0.5f * contrast + 0.5f) * 255f
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        sat.postConcat(contrastMatrix)
        return ColorMatrixColorFilter(sat)
    }

    private fun decodeReadableBitmap(rawPath: String?, reqWidth: Int, reqHeight: Int): Bitmap? {
        val trimmed = rawPath?.trim().orEmpty()
        if (trimmed.isEmpty() ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        val normalized = if (trimmed.startsWith("file://", ignoreCase = true)) {
            trimmed.removePrefix("file://")
        } else {
            trimmed
        }
        val file = File(normalized)
        if (!file.exists() || !file.isFile || !file.canRead() || file.length() <= 0L) {
            return null
        }
        return ComicExporter.decodeBitmapSafely(file, reqWidth, reqHeight)
    }

    private fun drawScaledBitmap(
        canvas: Canvas,
        bitmap: Bitmap,
        dest: RectF,
        paint: Paint,
        fit: Boolean = false
    ) {
        val srcW = bitmap.width.toFloat().coerceAtLeast(1f)
        val srcH = bitmap.height.toFloat().coerceAtLeast(1f)
        val scale = if (fit) min(dest.width() / srcW, dest.height() / srcH) else max(dest.width() / srcW, dest.height() / srcH)
        val dx = dest.left + (dest.width() - srcW * scale) * 0.5f
        val dy = dest.top + (dest.height() - srcH * scale) * 0.5f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        canvas.drawBitmap(bitmap, matrix, paint)
    }

    /**
     * 渲染暖纸质感封面/扉页（page_000_cover.png）：以首个已就绪分格为封面主图，配章节标题与作者水印。
     */
    private fun renderCoverPage(
        chapter: ComicChapter,
        orderedPanels: List<ComicPanel>,
        pageWidth: Int,
        pageHeight: Int,
        authorWatermark: String,
        outputFile: File,
        compressionFormat: Bitmap.CompressFormat,
        compressionQuality: Int,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val monochrome = chapter.artStyle.isMonochrome
        val coverBitmap = Bitmap.createBitmap(pageWidth, pageHeight, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(coverBitmap)
            val w = pageWidth.toFloat()
            val h = pageHeight.toFloat()

            // 暖纸底色 + 双重装帧细框
            val outerFramePaint = drawEditorialFrame(canvas, w, h, monochrome, style)
            val frameMargin = (w * 0.045f).coerceIn(32f, 72f)

            // 顶部话数标签
            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = style.mutedText
                textSize = (w * 0.026f).coerceIn(22f, 40f)
                textAlign = Paint.Align.CENTER
                letterSpacing = 0.16f
            }
            val badgeY = frameMargin + h * 0.065f
            canvas.drawText("第 ${chapter.chapterNumber} 话", w * 0.5f, badgeY, badgePaint)

            // 封面主图（优先取首个 READY 分格，兜底取首格）
            val heroPanel = orderedPanels.firstOrNull { it.status == ComicPanelStatus.READY }
                ?: orderedPanels.first()
            val artLeft = frameMargin + w * 0.06f
            val artRight = w - frameMargin - w * 0.06f
            val artTop = badgeY + h * 0.035f
            val artBottom = h * 0.68f
            val artRect = RectF(artLeft, artTop, artRight, artBottom)

            val heroBmp = decodeReadableBitmap(
                heroPanel.imagePath,
                artRect.width().roundToInt().coerceAtLeast(240),
                artRect.height().roundToInt().coerceAtLeast(240)
            )
            canvas.save()
            canvas.clipRect(artRect)
            if (heroBmp != null) {
                try {
                    val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                        if (monochrome && !heroPanel.preservesOriginal && chapter.format != ComicFormat.ILLUSTRATION_PAGE) {
                            colorFilter = createMonochromeColorFilter()
                        }
                    }
                    drawScaledBitmap(canvas, heroBmp, artRect, bmpPaint)
                } finally {
                    if (!heroBmp.isRecycled) heroBmp.recycle()
                }
            } else {
                drawWarmPaperPlaceholder(canvas, artRect, heroPanel, monochrome, style)
            }
            if (chapter.artStyle == ComicArtStyle.BW_MANGA_TONE && !heroPanel.preservesOriginal && chapter.format != ComicFormat.ILLUSTRATION_PAGE) {
                drawMangaToneAndSpeedlinesOverlay(canvas, artRect, style)
            }
            canvas.restore()
            canvas.drawRect(artRect, outerFramePaint)

            // 章节大标题（自动换行）
            val title = chapter.title.trim().ifEmpty { "未命名漫画章节" }
            val titleMaxW = (w - frameMargin * 2f - w * 0.10f).toInt().coerceAtLeast(200)
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = style.ink
                textSize = (w * 0.052f).coerceIn(36f, 76f)
                typeface = style.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.BOLD)
            }
            val titleLayout = StaticLayout.Builder
                .obtain(title, 0, title.length, titlePaint, titleMaxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.15f)
                .setIncludePad(false)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            val titleTop = artBottom + h * 0.055f
            canvas.save()
            canvas.translate((w - titleMaxW) * 0.5f, titleTop)
            titleLayout.draw(canvas)
            canvas.restore()

            // 画风副标题
            val styleLabel = chapter.artStyle.label.trim()
            if (styleLabel.isNotEmpty()) {
                val stylePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.mutedText
                    textSize = (w * 0.022f).coerceIn(18f, 32f)
                    textAlign = Paint.Align.CENTER
                }
                canvas.drawText(
                    "画风 · $styleLabel",
                    w * 0.5f,
                    titleTop + titleLayout.height + h * 0.04f,
                    stylePaint
                )
            }

            // 底部作者水印
            if (authorWatermark.isNotBlank()) {
                val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.mutedText
                    alpha = 210
                    textSize = (w * 0.020f).coerceIn(18f, 30f)
                    textAlign = Paint.Align.CENTER
                    typeface = style.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                }
                canvas.drawText(
                    authorWatermark.trim(),
                    w * 0.5f,
                    h - frameMargin - h * 0.032f,
                    wmPaint
                )
            }

            writeBitmapAtomically(coverBitmap, outputFile, compressionFormat, compressionQuality)
        } finally {
            if (!coverBitmap.isRecycled) coverBitmap.recycle()
        }
    }

    /**
     * 渲染多话单行本定制封面页与目录页（000_omnibus_cover / 000_omnibus_toc_*）。
     * 目录页自动换算封面与目录自身占页，给出每话在合集内的准确起始与结束页码范围。
     */
    fun renderOmnibusFrontMatter(
        omnibusTitle: String,
        chapters: List<ComicChapter>,
        chapterPageCounts: List<Int>,
        outputDir: File,
        authorWatermark: String = "",
        pageWidth: Int = 1440,
        pageHeight: Int = 2048,
        rightToLeft: Boolean = chapters.firstOrNull()?.rightToLeft == true,
        compressionFormat: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
        compressionQuality: Int = 100,
        customCoverPath: String = "",
        publisher: String = "",
        synopsis: String = "",
        volumeNumber: Int = 1,
        copyrightNotice: String = "",
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ): List<File> {
        require(chapters.isNotEmpty() && chapters.size == chapterPageCounts.size) {
            "合集封面与目录的章节列表与页数清单必须一致"
        }
        if (!outputDir.exists()) outputDir.mkdirs()

        val stripOnly = chapters.all { it.format == ComicFormat.WEBTOON_STRIP }
        val safeW = pageWidth.coerceIn(if (stripOnly) 480 else 720, 4096)
        val safeH = pageHeight.coerceIn(960, min(4096, MAX_BITMAP_PIXELS / safeW))
        val monochrome = chapters.all { it.artStyle.isMonochrome }
        val ext = fileExtensionFor(compressionFormat)
        val resolvedTitle = omnibusTitle.trim().ifEmpty { "黄果漫剧单行本合集" }
        val resolvedAuthor = authorWatermark.trim().ifEmpty {
            chapters.firstOrNull { it.authorName.isNotBlank() }?.authorName?.trim().orEmpty()
        }
        val resolvedPublisher = publisher.trim()
        val resolvedSynopsis = synopsis.trim()
        val resolvedCopyright = copyrightNotice.trim()
        val resolvedVolume = volumeNumber.coerceAtLeast(1)
        val hasCustomCover = customCoverPath.trim().isNotEmpty() &&
            ComicExporter.isDecodableImage(File(customCoverPath.trim()))
        val firstChapter = chapters.first()
        val lastChapter = chapters.last()
        val entriesPerPage = 10
        val tocChunks = chapters.indices.chunked(entriesPerPage)
        val frontMatterCount = 1 + tocChunks.size
        val totalBookPages = frontMatterCount + chapterPageCounts.sum()
        val outputFiles = mutableListOf<File>()

        // 1. 单行本封面页
        checkRenderActive()
        val coverFile = File(outputDir, "000_omnibus_cover.$ext")
        val coverBitmap = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(coverBitmap)
            val w = safeW.toFloat()
            val h = safeH.toFloat()
            val outerFramePaint = drawEditorialFrame(canvas, w, h, monochrome, style)
            val frameMargin = (w * 0.045f).coerceIn(32f, 72f)

            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = style.mutedText
                textSize = (w * 0.024f).coerceIn(20f, 36f)
                textAlign = Paint.Align.CENTER
                letterSpacing = 0.14f
            }
            val badgeY = frameMargin + h * 0.06f
            canvas.drawText(
                "第 $resolvedVolume 卷 · 单行本合集 · 共 ${chapters.size} 话",
                w * 0.5f,
                badgeY,
                badgePaint
            )

            val heroPanel = chapters.asSequence()
                .flatMap { ch -> ch.panels.sortedBy { it.panelIndex }.asSequence() }
                .firstOrNull { it.status == ComicPanelStatus.READY && ComicExporter.isDecodableImage(File(it.imagePath)) }
                ?: firstChapter.panels.firstOrNull()
            val heroCoverPath = if (hasCustomCover) {
                customCoverPath.trim()
            } else {
                chapters.firstNotNullOfOrNull { ch ->
                    ch.exportedCoverPath.takeIf { it.isNotBlank() && ComicExporter.isDecodableImage(File(it)) }
                } ?: heroPanel?.imagePath.orEmpty()
            }

            val artLeft = frameMargin + w * 0.06f
            val artRight = w - frameMargin - w * 0.06f
            val artTop = badgeY + h * 0.032f
            val extraMetadata = resolvedPublisher.isNotBlank() || resolvedSynopsis.isNotBlank() || resolvedCopyright.isNotBlank()
            val artBottom = h * if (extraMetadata) 0.585f else 0.65f
            val artRect = RectF(artLeft, artTop, artRight, artBottom)
            val heroBmp = if (heroCoverPath.isNotBlank()) {
                decodeReadableBitmap(heroCoverPath, artRect.width().roundToInt().coerceAtLeast(240), artRect.height().roundToInt().coerceAtLeast(240))
            } else null

            canvas.save()
            canvas.clipRect(artRect)
            if (heroBmp != null) {
                try {
                    val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                        if (monochrome && heroPanel?.preservesOriginal != true && firstChapter.format != ComicFormat.ILLUSTRATION_PAGE) colorFilter = createMonochromeColorFilter()
                    }
                    drawScaledBitmap(canvas, heroBmp, artRect, bmpPaint)
                } finally {
                    if (!heroBmp.isRecycled) heroBmp.recycle()
                }
            } else if (heroPanel != null) {
                drawWarmPaperPlaceholder(canvas, artRect, heroPanel, monochrome, style)
            } else {
                canvas.drawColor(if (monochrome) Color.LTGRAY else style.stripBg)
            }
            if (monochrome && firstChapter.artStyle == ComicArtStyle.BW_MANGA_TONE && heroPanel?.preservesOriginal != true && firstChapter.format != ComicFormat.ILLUSTRATION_PAGE) {
                drawMangaToneAndSpeedlinesOverlay(canvas, artRect, style)
            }
            canvas.restore()
            canvas.drawRect(artRect, outerFramePaint)

            val titleMaxW = (w - frameMargin * 2f - w * 0.10f).toInt().coerceAtLeast(200)
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = style.ink
                textSize = (w * 0.054f).coerceIn(36f, 78f)
                typeface = style.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.BOLD)
            }
            val titleLayout = StaticLayout.Builder
                .obtain(resolvedTitle, 0, resolvedTitle.length, titlePaint, titleMaxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.15f)
                .setIncludePad(false)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            val titleTop = artBottom + h * 0.052f
            canvas.save()
            canvas.translate((w - titleMaxW) * 0.5f, titleTop)
            titleLayout.draw(canvas)
            canvas.restore()

            val rangeLabel = if (chapters.size == 1) {
                "第 ${firstChapter.chapterNumber} 话"
            } else {
                "第 ${firstChapter.chapterNumber} – ${lastChapter.chapterNumber} 话"
            }
            val directionLabel = if (rightToLeft) "日漫右→左" else "左→右阅读"
            val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = style.mutedText
                textSize = (w * 0.022f).coerceIn(18f, 32f)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(
                "$rangeLabel · $directionLabel · 全书 $totalBookPages 页",
                w * 0.5f,
                titleTop + titleLayout.height + h * 0.038f,
                subPaint
            )

            val metaLeft = frameMargin + w * 0.075f
            val metaWidth = (w - (frameMargin + w * 0.075f) * 2f).toInt().coerceAtLeast(200)
            var metaY = titleTop + titleLayout.height + h * 0.072f
            if (resolvedPublisher.isNotBlank()) {
                val publisherPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.ink
                    textSize = (w * 0.022f).coerceIn(18f, 32f)
                    textAlign = Paint.Align.CENTER
                    typeface = style.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.BOLD)
                }
                val publisherText = TextUtils.ellipsize(
                    resolvedPublisher,
                    publisherPaint,
                    metaWidth.toFloat(),
                    TextUtils.TruncateAt.END
                ).toString()
                canvas.drawText(publisherText, w * 0.5f, metaY, publisherPaint)
                metaY += h * 0.032f
            }
            if (resolvedSynopsis.isNotBlank()) {
                val synopsisPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.mutedText
                    textSize = (w * 0.0185f).coerceIn(16f, 27f)
                }
                val synopsisLayout = StaticLayout.Builder
                    .obtain(resolvedSynopsis, 0, resolvedSynopsis.length, synopsisPaint, metaWidth)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setLineSpacing(0f, 1.2f)
                    .setIncludePad(false)
                    .setMaxLines(3)
                    .setEllipsize(TextUtils.TruncateAt.END)
                    .build()
                canvas.save()
                canvas.translate((w - metaWidth) * 0.5f, metaY - synopsisPaint.textSize)
                synopsisLayout.draw(canvas)
                canvas.restore()
            }

            if (resolvedAuthor.isNotBlank()) {
                val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.mutedText
                    alpha = 215
                    textSize = (w * 0.021f).coerceIn(18f, 30f)
                    textAlign = Paint.Align.CENTER
                    typeface = style.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                }
                canvas.drawText("作者 · $resolvedAuthor", w * 0.5f, h - frameMargin - h * 0.032f, wmPaint)
            }
            if (resolvedCopyright.isNotBlank()) {
                val copyrightPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.mutedText
                    alpha = 200
                    textSize = (w * 0.0165f).coerceIn(14f, 24f)
                    textAlign = Paint.Align.CENTER
                }
                val copyrightText = TextUtils.ellipsize(
                    resolvedCopyright,
                    copyrightPaint,
                    metaWidth.toFloat(),
                    TextUtils.TruncateAt.END
                ).toString()
                canvas.drawText(copyrightText, w * 0.5f, h - frameMargin - h * 0.014f, copyrightPaint)
            }

            writeBitmapAtomically(coverBitmap, coverFile, compressionFormat, compressionQuality)
            outputFiles += coverFile
        } finally {
            if (!coverBitmap.isRecycled) coverBitmap.recycle()
        }

        // 2. 合集目录页（按每页 10 话自动分页）
        val startPages = IntArray(chapters.size)
        var cursor = frontMatterCount + 1
        for (i in chapters.indices) {
            startPages[i] = cursor
            cursor += chapterPageCounts[i].coerceAtLeast(1)
        }

        for (tocIdx in tocChunks.indices) {
            checkRenderActive()
            val indices = tocChunks[tocIdx]
            val tocFile = File(outputDir, String.format(Locale.ROOT, "000_omnibus_toc_%02d.$ext", tocIdx + 1))
            val tocBitmap = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(tocBitmap)
                val w = safeW.toFloat()
                val h = safeH.toFloat()
                drawEditorialFrame(canvas, w, h, monochrome, style)
                val frameMargin = (w * 0.045f).coerceIn(32f, 72f)
                val contentLeft = frameMargin + w * 0.055f
                val contentRight = w - frameMargin - w * 0.055f

                val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.ink
                    textSize = (w * 0.044f).coerceIn(32f, 64f)
                    typeface = style.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.BOLD)
                    textAlign = Paint.Align.LEFT
                }
                val subHeadingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.mutedText
                    textSize = (w * 0.020f).coerceIn(18f, 28f)
                    textAlign = Paint.Align.LEFT
                }
                val headerY = frameMargin + h * 0.075f
                val pageSuffix = if (tocChunks.size > 1) "（${tocIdx + 1}/${tocChunks.size}）" else ""
                canvas.drawText("目录 · CONTENTS$pageSuffix", contentLeft, headerY, headingPaint)
                canvas.drawText(resolvedTitle, contentLeft, headerY + h * 0.035f, subHeadingPaint)

                val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.ink
                    strokeWidth = 2.5f
                }
                val listTop = headerY + h * 0.062f
                canvas.drawLine(contentLeft, listTop, contentRight, listTop, dividerPaint)

                val rowRulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.mutedText
                    alpha = 85
                    strokeWidth = 1.5f
                }
                val rowTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.ink
                    textSize = (w * 0.025f).coerceIn(22f, 36f)
                    typeface = style.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.BOLD)
                }
                val rowMetaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.mutedText
                    textSize = (w * 0.020f).coerceIn(18f, 28f)
                    textAlign = Paint.Align.RIGHT
                }
                val rowHeight = ((h - listTop - frameMargin - h * 0.09f) / entriesPerPage.toFloat()).coerceIn(64f, 132f)
                val maxTitleW = ((contentRight - contentLeft) * 0.68f).toInt().coerceAtLeast(180)

                indices.forEachIndexed { localRow, chapterIdx ->
                    val ch = chapters[chapterIdx]
                    val startP = startPages[chapterIdx]
                    val endP = startP + chapterPageCounts[chapterIdx].coerceAtLeast(1) - 1
                    val rowY = listTop + h * 0.028f + localRow * rowHeight
                    val titleStr = "第 ${ch.chapterNumber} 话 · ${ch.title.trim().ifBlank { "未命名漫画" }}"
                    val ellipsized = TextUtils.ellipsize(titleStr, rowTitlePaint, maxTitleW.toFloat(), TextUtils.TruncateAt.END).toString()
                    canvas.drawText(ellipsized, contentLeft, rowY + rowTitlePaint.textSize, rowTitlePaint)

                    val pageRange = if (startP == endP) "P.$startP" else "P.$startP–$endP"
                    val rightLabel = "${ch.panels.size} 格 · $pageRange"
                    canvas.drawText(rightLabel, contentRight, rowY + rowTitlePaint.textSize, rowMetaPaint)

                    val ruleY = rowY + rowHeight * 0.72f
                    canvas.drawLine(contentLeft, ruleY, contentRight, ruleY, rowRulePaint)
                }

                val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = style.mutedText
                    textSize = (w * 0.018f).coerceIn(16f, 26f)
                    textAlign = Paint.Align.CENTER
                }
                val footerText = buildString {
                    if (resolvedPublisher.isNotBlank()) {
                        append(resolvedPublisher)
                        append(" · ")
                    }
                    append("— ${tocIdx + 2} / $totalBookPages —")
                }
                canvas.drawText(
                    footerText,
                    w * 0.5f,
                    h - frameMargin - h * 0.028f,
                    footerPaint
                )
                if (resolvedCopyright.isNotBlank()) {
                    canvas.drawText(
                        TextUtils.ellipsize(
                            resolvedCopyright,
                            footerPaint,
                            (contentRight - contentLeft),
                            TextUtils.TruncateAt.END
                        ).toString(),
                        w * 0.5f,
                        h - frameMargin - h * 0.008f,
                        footerPaint
                    )
                }

                writeBitmapAtomically(tocBitmap, tocFile, compressionFormat, compressionQuality)
                outputFiles += tocFile
            } finally {
                if (!tocBitmap.isRecycled) tocBitmap.recycle()
            }
        }

        return outputFiles
    }

    private fun drawEditorialFrame(
        canvas: Canvas,
        width: Float,
        height: Float,
        monochrome: Boolean,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ): Paint {
        canvas.drawColor(if (monochrome) style.paperMono else style.paperWarm)
        val frameMargin = (width * 0.045f).coerceIn(32f, 72f)
        val outerFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            color = style.ink
            strokeWidth = ((width * 0.0035f).coerceIn(3f, 6f) * style.pageBorderWidthScale).coerceAtLeast(1f)
        }
        val innerFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            color = style.mutedText
            strokeWidth = ((width * 0.0018f).coerceIn(1.5f, 3f) * style.pageBorderWidthScale).coerceAtLeast(1f)
        }
        canvas.drawRect(frameMargin, frameMargin, width - frameMargin, height - frameMargin, outerFramePaint)
        val innerInset = frameMargin + 12f
        canvas.drawRect(innerInset, innerInset, width - innerInset, height - innerInset, innerFramePaint)
        return outerFramePaint
    }

    private fun drawAuthorWatermark(
        canvas: Canvas,
        watermark: String,
        canvasWidth: Float,
        baselineY: Float,
        rightPadding: Float,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) {
        val text = watermark.trim()
        if (text.isEmpty()) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.mutedText
            alpha = 185
            textSize = (canvasWidth * 0.016f).coerceIn(15f, 26f)
            textAlign = Paint.Align.RIGHT
            typeface = style.serifTypeface ?: Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        }
        canvas.drawText(text, canvasWidth - rightPadding, baselineY, paint)
    }

    private fun fileExtensionFor(format: Bitmap.CompressFormat): String {
        return when (format) {
            Bitmap.CompressFormat.PNG -> "png"
            Bitmap.CompressFormat.JPEG -> "jpg"
            else -> "webp"
        }
    }

    /**
     * 对已渲染长条图执行快速采样留白切刀（仅读取目标窗口内横向抽样像素，零全图内存分配）。
     */
    fun findSmartWhitespaceCutY(
        bitmap: Bitmap,
        targetY: Int,
        searchWindowPx: Int = 180,
        horizontalSampleStride: Int = 4
    ): Int {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 1) return targetY.coerceIn(0, max(0, h - 1))
        val safeWindow = searchWindowPx.coerceAtLeast(0)
        val clampedTarget = targetY.coerceIn(0, h - 1)
        val startY = max(0, clampedTarget - safeWindow)
        val endY = min(h - 1, clampedTarget + safeWindow)
        val bandH = endY - startY + 1
        val means = FloatArray(bandH)
        val ranges = FloatArray(bandH)
        val stride = horizontalSampleStride.coerceIn(1, max(1, w))
        val row = IntArray(w)
        for (idx in 0 until bandH) {
            bitmap.getPixels(row, 0, w, 0, startY + idx, w, 1)
            var sum = 0f
            var count = 0
            var minLuma = 255f
            var maxLuma = 0f
            var x = 0
            while (x < w) {
                val px = row[x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val luma = 0.299f * r + 0.587f * g + 0.114f * b
                sum += luma
                if (luma < minLuma) minLuma = luma
                if (luma > maxLuma) maxLuma = luma
                count++
                x += stride
            }
            means[idx] = if (count > 0) sum / count else 255f
            ranges[idx] = if (count > 0) (maxLuma - minLuma) else 0f
        }
        return startY + ComicLayoutEngine.findSmartWhitespaceCutY(
            rowLumaMeans = means,
            rowLumaRanges = ranges,
            targetY = clampedTarget - startY,
            minCutY = 0,
            maxCutY = bandH - 1,
            searchWindowPx = safeWindow
        )
    }

    private fun writeBitmapAtomically(
        bitmap: Bitmap,
        outputFile: File,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
        quality: Int = 100
    ) {
        val safeQuality = quality.coerceIn(1, 100)
        ComicExporter.writeFileAtomically(outputFile) { out ->
            check(bitmap.compress(format, safeQuality, out)) {
                "图片编码写入失败 (${format.name}): ${outputFile.name}"
            }
        }
    }

    /**
     * 若指定了单切片体积上限 [maxBytes] 且为有损格式（JPEG/WebP），逐级下调压缩质量直至满足体积上限或到达保底质量。
     * 绝不丢弃任何切片，无损 PNG 或未超限时零额外编码开销。
     */
    private fun writeBitmapWithinByteLimit(
        bitmap: Bitmap,
        outputFile: File,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
        initialQuality: Int = 100,
        maxBytes: Long = 0L
    ) {
        val safeInitial = initialQuality.coerceIn(1, 100)
        val isLossy = format != Bitmap.CompressFormat.PNG &&
            !(android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
                format == Bitmap.CompressFormat.WEBP_LOSSLESS)
        if (maxBytes <= 0L || !isLossy) {
            writeBitmapAtomically(bitmap, outputFile, format, safeInitial)
            if (maxBytes > 0L && outputFile.length() > maxBytes) {
                System.err.println("[ComicPageRenderer] 无损切片 ${outputFile.name} 体积 ${outputFile.length()}B 超出上限 ${maxBytes}B，建议切换 JPG/WebP 导出")
            }
            return
        }
        val qualitySteps = buildList {
            add(safeInitial)
            listOf(82, 72, 62, 52).forEach { q -> if (q < safeInitial) add(q) }
        }
        var bestBytes: ByteArray? = null
        var usedQuality = qualitySteps.last()
        val buffer = ByteArrayOutputStream()
        for (q in qualitySteps) {
            buffer.reset()
            check(bitmap.compress(format, q, buffer)) {
                "图片编码失败 (${format.name}): ${outputFile.name}"
            }
            val bytes = buffer.toByteArray()
            bestBytes = bytes
            usedQuality = q
            if (bytes.size.toLong() <= maxBytes) break
        }
        val finalBytes = checkNotNull(bestBytes) { "图片编码为空: ${outputFile.name}" }
        ComicExporter.writeFileAtomically(outputFile) { out ->
            out.write(finalBytes)
        }
        if (finalBytes.size.toLong() > maxBytes) {
            System.err.println("[ComicPageRenderer] 切片 ${outputFile.name} 降至 $usedQuality% 后仍为 ${finalBytes.size}B（上限 ${maxBytes}B）")
        }
    }
}

/**
 * 漫画多格式导出器（PDF / CBZ）。
 */
object ComicExporter {

    fun imageExtension(file: File): String? {
        if (!file.isFile || file.length() !in 24L..(96L * 1024 * 1024)) return null
        val header = ByteArray(24)
        java.io.RandomAccessFile(file, "r").use { input ->
            input.readFully(header)
            // Cameras and exporters can append padding or metadata after the image terminator.
            val tail = ByteArray(minOf(input.length(), 64L * 1024).toInt())
            input.seek(input.length() - tail.size)
            input.readFully(tail)
            fun containsEnd(vararg marker: Byte): Boolean = (tail.size - marker.size downTo 0).any { start ->
                tail[start] == marker[0] && marker.indices.all { tail[start + it] == marker[it] }
            }
            return when {
                header.copyOf(8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) &&
                    String(header, 12, 4, Charsets.US_ASCII) == "IHDR" &&
                    containsEnd(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126) -> "png"
                header[0] == (-1).toByte() && header[1] == (-40).toByte() && header[2] == (-1).toByte() &&
                    containsEnd(-1, -39) -> "jpg"
                String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(header, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"
                else -> null
            }
        }
    }

    fun isDecodableImage(file: File): Boolean = try {
        withPixels(file, 512) { _, _, _ -> true }
    } catch (_: IOException) { false }

    // ImageIO is only present on desktop JVMs. Keep java.desktop out of Android's class references.
    private fun <T> withPixels(file: File, size: Int, use: (Int, Int, (Int, IntArray) -> Unit) -> T): T {
        checkRenderActive()
        if (imageExtension(file) == null) throw IOException("图片缺失或格式错误：${file.name}")
        val bitmap = decodeBitmapSafely(file, size, size)
        if (bitmap != null) {
            try {
                val w = bitmap.width
                return use(w, bitmap.height) { y, pixels -> bitmap.getPixels(pixels, 0, w, 0, y, w, 1) }
            } finally { bitmap.recycle() }
        }
        try {
            val imageIO = Class.forName("javax.imageio.ImageIO")
            val stream = Class.forName("javax.imageio.stream.FileImageInputStream")
                .getConstructor(File::class.java).newInstance(file) as java.io.Closeable
            stream.use { input ->
                val readers = imageIO.getMethod("getImageReaders", Any::class.java).invoke(null, input) as Iterator<*>
                if (!readers.hasNext()) throw IOException("没有可用的图片解码器：${file.name}")
                val reader = readers.next()
                val type = Class.forName("javax.imageio.ImageReader")
                val int = Integer.TYPE
                try {
                    type.getMethod("setInput", Any::class.java).invoke(reader, input)
                    val width = type.getMethod("getWidth", int).invoke(reader, 0) as Int
                    val height = type.getMethod("getHeight", int).invoke(reader, 0) as Int
                    if (width !in 1..MAX_BITMAP_SIDE || height !in 1..MAX_BITMAP_SIDE ||
                        width.toLong() * height > MAX_BITMAP_PIXELS) throw IOException("图片尺寸超限：${file.name}")
                    val image = type.getMethod("read", int).invoke(reader, 0) ?: throw IOException("图片解码失败")
                    val rgb = image.javaClass.getMethod("getRGB", int, int, int, int, IntArray::class.java, int, int)
                    return use(width, height) { y, pixels -> rgb.invoke(image, 0, y, width, 1, pixels, 0, width) }
                } finally { type.getMethod("dispose").invoke(reader) }
            }
        } catch (error: ReflectiveOperationException) {
            throw IOException("图片解码失败：${file.name}", error)
        }
    }

    private fun readImageDimensions(file: File): Pair<Int, Int> {
        checkRenderActive()
        if (imageExtension(file) == null) throw IOException("图片缺失或格式错误：${file.name}")
        try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            file.inputStream().use { BitmapFactory.decodeStream(it, null, opts) }
            if (opts.outWidth > 0 && opts.outHeight > 0) {
                val w = opts.outWidth
                val h = opts.outHeight
                if (w !in 1..MAX_BITMAP_SIDE || h !in 1..MAX_STRIP_SIDE ||
                    w.toLong() * h > MAX_STRIP_PIXELS) {
                    throw IOException("图片尺寸超限：${file.name}")
                }
                return w to h
            }
        } catch (error: IOException) {
            throw error
        } catch (error: Exception) {
            error.rethrowComicStop()
        }
        try {
            val imageIO = Class.forName("javax.imageio.ImageIO")
            val stream = Class.forName("javax.imageio.stream.FileImageInputStream")
                .getConstructor(File::class.java).newInstance(file) as java.io.Closeable
            stream.use { input ->
                val readers = imageIO.getMethod("getImageReaders", Any::class.java).invoke(null, input) as Iterator<*>
                if (!readers.hasNext()) throw IOException("没有可用的图片解码器：${file.name}")
                val reader = readers.next()
                val type = Class.forName("javax.imageio.ImageReader")
                val int = Integer.TYPE
                try {
                    type.getMethod("setInput", Any::class.java).invoke(reader, input)
                    val width = type.getMethod("getWidth", int).invoke(reader, 0) as Int
                    val height = type.getMethod("getHeight", int).invoke(reader, 0) as Int
                    if (width !in 1..MAX_BITMAP_SIDE || height !in 1..MAX_STRIP_SIDE ||
                        width.toLong() * height > MAX_STRIP_PIXELS) {
                        throw IOException("图片尺寸超限：${file.name}")
                    }
                    return width to height
                } finally { type.getMethod("dispose").invoke(reader) }
            }
        } catch (error: ReflectiveOperationException) {
            throw IOException("图片解码失败：${file.name}", error)
        }
    }

    /** Returns true only for baseline 8-bit 3-component YCbCr JPEGs safe to embed via /DCTDecode. */
    private fun isSafeBaselineRgbJpeg(file: File, expectedW: Int, expectedH: Int): Boolean {
        if (imageExtension(file) != "jpg") return false
        return try {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen < 4 || raf.readUnsignedByte() != 0xFF || raf.readUnsignedByte() != 0xD8) {
                    return false
                }
                var foundSof0 = false
                while (raf.filePointer < fileLen) {
                    var prefix = raf.readUnsignedByte()
                    while (prefix != 0xFF) {
                        if (raf.filePointer >= fileLen) return false
                        prefix = raf.readUnsignedByte()
                    }
                    var marker = raf.readUnsignedByte()
                    while (marker == 0xFF) {
                        if (raf.filePointer >= fileLen) return false
                        marker = raf.readUnsignedByte()
                    }
                    if (marker == 0xD9 || marker == 0xDA) break
                    if (marker in 0xD0..0xD7 || marker == 0x01) continue
                    if (raf.filePointer + 2 > fileLen) return false
                    val length = raf.readUnsignedShort()
                    if (length < 2 || raf.filePointer + length - 2 > fileLen) return false
                    val bodyStart = raf.filePointer
                    when (marker) {
                        // Skip DCTDecode pass-through if EXIF orientation or metadata could affect display.
                        0xE1 -> return false
                        0xEE -> {
                            if (length >= 14) {
                                val app14 = ByteArray(12)
                                raf.readFully(app14)
                                val isAdobe = app14[0] == 'A'.code.toByte() && app14[1] == 'd'.code.toByte() &&
                                    app14[2] == 'o'.code.toByte() && app14[3] == 'b'.code.toByte() && app14[4] == 'e'.code.toByte()
                                if (isAdobe && (app14[11].toInt() and 0xFF) != 1) return false
                            }
                        }
                        0xC0 -> {
                            if (length < 17) return false
                            val sof = ByteArray(15)
                            raf.readFully(sof)
                            val precision = sof[0].toInt() and 0xFF
                            val h = ((sof[1].toInt() and 0xFF) shl 8) or (sof[2].toInt() and 0xFF)
                            val w = ((sof[3].toInt() and 0xFF) shl 8) or (sof[4].toInt() and 0xFF)
                            val comps = sof[5].toInt() and 0xFF
                            val id1 = sof[6].toInt() and 0xFF
                            val id2 = sof[9].toInt() and 0xFF
                            val id3 = sof[12].toInt() and 0xFF
                            if (precision != 8 || comps != 3 || w != expectedW || h != expectedH ||
                                id1 != 1 || id2 != 2 || id3 != 3) {
                                return false
                            }
                            foundSof0 = true
                        }
                        0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF -> return false
                    }
                    raf.seek(bodyStart + length - 2)
                }
                foundSof0
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun findTallStripCutRow(
        totalHeight: Int,
        width: Int,
        sliceStart: Int,
        maxSliceHeight: Int,
        readRow: (Int, IntArray) -> Unit,
        sampleBandBitmap: ((bandStart: Int, bandEndExclusive: Int) -> Bitmap?)? = null
    ): Int {
        val remaining = totalHeight - sliceStart
        if (remaining <= maxSliceHeight) return totalHeight
        val remainingPages = (remaining + maxSliceHeight - 1) / maxSliceHeight
        val balancedStep = ((remaining + remainingPages - 1) / remainingPages).coerceIn(1, maxSliceHeight)
        val searchWindow = min(180, max(16, maxSliceHeight / 8))
        val targetRow = (sliceStart + balancedStep - 1).coerceIn(sliceStart, sliceStart + maxSliceHeight - 1)
        val bandStart = max(sliceStart, targetRow - searchWindow)
        val bandEnd = min(min(totalHeight - 1, sliceStart + maxSliceHeight - 1), targetRow + searchWindow)
        val bandH = bandEnd - bandStart + 1
        val means = FloatArray(bandH)
        val ranges = FloatArray(bandH)
        val sampled = sampleBandBitmap?.invoke(bandStart, bandEnd + 1)
        if (sampled != null && sampled.width > 0 && sampled.height > 0) {
            try {
                val sw = sampled.width
                val sh = sampled.height
                val rowBuf = IntArray(sw)
                for (idx in 0 until bandH) {
                    checkRenderActive()
                    val sy = ((idx.toLong() * sh) / bandH).toInt().coerceIn(0, sh - 1)
                    sampled.getPixels(rowBuf, 0, sw, 0, sy, sw, 1)
                    var sum = 0f
                    var minLuma = 255f
                    var maxLuma = 0f
                    for (x in 0 until sw) {
                        val px = rowBuf[x]
                        val luma = 0.299f * ((px ushr 16) and 0xFF) +
                            0.587f * ((px ushr 8) and 0xFF) +
                            0.114f * (px and 0xFF)
                        sum += luma
                        if (luma < minLuma) minLuma = luma
                        if (luma > maxLuma) maxLuma = luma
                    }
                    means[idx] = sum / sw
                    ranges[idx] = maxLuma - minLuma
                }
            } finally {
                if (!sampled.isRecycled) sampled.recycle()
            }
        } else {
            val stride = 4.coerceIn(1, max(1, width))
            val pixels = IntArray(width)
            for (idx in 0 until bandH) {
                checkRenderActive()
                readRow(bandStart + idx, pixels)
                var sum = 0f
                var count = 0
                var minLuma = 255f
                var maxLuma = 0f
                var x = 0
                while (x < width) {
                    val px = pixels[x]
                    val luma = 0.299f * ((px ushr 16) and 0xFF) +
                        0.587f * ((px ushr 8) and 0xFF) +
                        0.114f * (px and 0xFF)
                    sum += luma
                    if (luma < minLuma) minLuma = luma
                    if (luma > maxLuma) maxLuma = luma
                    count++
                    x += stride
                }
                means[idx] = if (count > 0) sum / count else 255f
                ranges[idx] = if (count > 0) (maxLuma - minLuma) else 0f
            }
        }
        val localBest = ComicLayoutEngine.findSmartWhitespaceCutY(
            rowLumaMeans = means,
            rowLumaRanges = ranges,
            targetY = targetRow - bandStart,
            minCutY = 0,
            maxCutY = bandH - 1,
            searchWindowPx = searchWindow
        )
        return (bandStart + localBest + 1).coerceIn(sliceStart + 1, min(totalHeight, sliceStart + maxSliceHeight))
    }

    /**
     * Slices images taller than [maxSliceHeight] along whitespace gutters without downsampling.
     * Uses BitmapRegionDecoder on Android (1024-row rolling buffer) and ImageIO on desktop JVM.
     */
    private fun forEachTallImageSlice(
        file: File,
        width: Int,
        height: Int,
        maxSliceHeight: Int,
        onSlice: (Int, Int, (Int, IntArray) -> Unit) -> Unit
    ) {
        val decoder = try {
            file.inputStream().use {
                @Suppress("DEPRECATION")
                android.graphics.BitmapRegionDecoder.newInstance(it, false)
            }
        } catch (error: Exception) {
            error.rethrowComicStop()
            null
        }
        if (decoder != null) {
            val regionOpts = BitmapFactory.Options().apply {
                inSampleSize = 1
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            var bandTop = -1
            var bandBottom = -1
            var bandBitmap: Bitmap? = null
            try {
                val readRow: (Int, IntArray) -> Unit = { absY, pixels ->
                    if (absY < bandTop || absY >= bandBottom || bandBitmap == null) {
                        bandBitmap?.takeIf { !it.isRecycled }?.recycle()
                        bandBitmap = null
                        bandTop = absY
                        bandBottom = min(height, absY + 1024)
                        val decoded = decoder.decodeRegion(
                            android.graphics.Rect(0, bandTop, width, bandBottom),
                            regionOpts
                        ) ?: throw IOException("长图分片解码失败：${file.name}")
                        if (decoded.width != width || decoded.height != bandBottom - bandTop) {
                            decoded.recycle()
                            throw IOException("长图分片尺寸异常：${file.name}")
                        }
                        bandBitmap = decoded
                    }
                    bandBitmap!!.getPixels(pixels, 0, width, 0, absY - bandTop, width, 1)
                }
                val probeOpts = BitmapFactory.Options().apply {
                    inSampleSize = 4
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val sampleBandBitmap: (Int, Int) -> Bitmap? = { bStart, bEndExclusive ->
                    runCatching {
                        decoder.decodeRegion(android.graphics.Rect(0, bStart, width, bEndExclusive), probeOpts)
                    }.getOrNull()
                }
                var sliceStart = 0
                while (sliceStart < height) {
                    checkRenderActive()
                    val cutY = findTallStripCutRow(height, width, sliceStart, maxSliceHeight, readRow, sampleBandBitmap)
                    val currentStart = sliceStart
                    onSlice(width, cutY - currentStart) { localY, pixels ->
                        readRow(currentStart + localY, pixels)
                    }
                    sliceStart = cutY
                }
                return
            } finally {
                bandBitmap?.takeIf { !it.isRecycled }?.recycle()
                if (!decoder.isRecycled) decoder.recycle()
            }
        }
        try {
            val imageIO = Class.forName("javax.imageio.ImageIO")
            val stream = Class.forName("javax.imageio.stream.FileImageInputStream")
                .getConstructor(File::class.java).newInstance(file) as java.io.Closeable
            stream.use { input ->
                val readers = imageIO.getMethod("getImageReaders", Any::class.java).invoke(null, input) as Iterator<*>
                if (!readers.hasNext()) throw IOException("没有可用的图片解码器：${file.name}")
                val reader = readers.next()
                val type = Class.forName("javax.imageio.ImageReader")
                val int = Integer.TYPE
                try {
                    type.getMethod("setInput", Any::class.java).invoke(reader, input)
                    val rw = type.getMethod("getWidth", int).invoke(reader, 0) as Int
                    val rh = type.getMethod("getHeight", int).invoke(reader, 0) as Int
                    if (rw !in 1..MAX_BITMAP_SIDE || rh !in 1..MAX_STRIP_SIDE ||
                        rw.toLong() * rh > MAX_STRIP_PIXELS) {
                        throw IOException("图片尺寸超限：${file.name}")
                    }
                    val image = type.getMethod("read", int).invoke(reader, 0) ?: throw IOException("图片解码失败")
                    val rgb = image.javaClass.getMethod("getRGB", int, int, int, int, IntArray::class.java, int, int)
                    var sliceStart = 0
                    while (sliceStart < rh) {
                        checkRenderActive()
                        val cutY = findTallStripCutRow(rh, rw, sliceStart, maxSliceHeight, readRow = { absY, pixels ->
                            rgb.invoke(image, 0, absY, rw, 1, pixels, 0, rw)
                        })
                        val currentStart = sliceStart
                        onSlice(rw, cutY - currentStart) { localY, pixels ->
                            rgb.invoke(image, 0, currentStart + localY, rw, 1, pixels, 0, rw)
                        }
                        sliceStart = cutY
                    }
                } finally { type.getMethod("dispose").invoke(reader) }
            }
        } catch (error: ReflectiveOperationException) {
            throw IOException("图片解码失败：${file.name}", error)
        }
    }

    /** PDF 1.4, one RGB XObject per page. Tall strips (>8192px) slice on whitespace without downsampling. */
    fun exportImagesToPdf(imageFiles: List<File>, outputPdf: File, rightToLeft: Boolean = false): File {
        require(imageFiles.isNotEmpty()) { "导出的漫画图片列表不能为空" }
        writeFallbackComicPdfAtomically(imageFiles, outputPdf, rightToLeft)
        return outputPdf
    }

    private fun writeFallbackComicPdfAtomically(images: List<File>, output: File, rightToLeft: Boolean) = writeFileAtomically(output) { out ->
        var position = 0L
        val offsets = mutableListOf<Long>()
        val sink = object : OutputStream() {
            override fun write(b: Int) { out.write(b); position++ }
            override fun write(bytes: ByteArray, off: Int, len: Int) { out.write(bytes, off, len); position += len }
        }
        fun ascii(value: String) = sink.write(value.toByteArray(StandardCharsets.US_ASCII))
        fun begin() {
            offsets.add(position)
            ascii("${offsets.size} 0 obj\n")
        }
        fun obj(body: String) {
            begin()
            ascii("$body\nendobj\n")
        }
        fun writeFlateRgbStream(w: Int, h: Int, row: (Int, IntArray) -> Unit) {
            val pixels = IntArray(w)
            val rgb = ByteArray(w * 3)
            DeflaterOutputStream(sink).use { compressed ->
                for (y in 0 until h) {
                    checkRenderActive()
                    row(y, pixels)
                    var offset = 0
                    for (color in pixels) {
                        val alpha = color ushr 24
                        for (shift in 16 downTo 0 step 8) {
                            val channel = (color ushr shift) and 255
                            rgb[offset++] = (255 - (255 - channel) * alpha / 255).toByte()
                        }
                    }
                    compressed.write(rgb)
                }
            }
        }
        ascii("%PDF-1.4\n")
        val direction = if (rightToLeft) " /ViewerPreferences << /Direction /R2L >>" else ""
        obj("<< /Type /Catalog /Pages 2 0 R$direction >>")
        // Reserve object 2 (/Pages) slot so tall strips can split into multiple crisp PDF pages.
        offsets.add(0L)
        var pageCount = 0
        fun writePdfPage(w: Int, h: Int, filter: String, writeStream: () -> Unit) {
            val id = 3 + pageCount * 4
            pageCount++
            obj("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $w $h] " +
                "/Resources << /XObject << /Im0 ${id + 2} 0 R >> >> /Contents ${id + 1} 0 R >>")
            val commands = "q\n$w 0 0 $h 0 0 cm\n/Im0 Do\nQ\n"
            obj("<< /Length ${commands.length} >>\nstream\n${commands}endstream")
            begin()
            ascii("<< /Type /XObject /Subtype /Image /Width $w /Height $h /ColorSpace /DeviceRGB " +
                "/BitsPerComponent 8 /Filter /$filter /Length ${id + 3} 0 R >>\nstream\n")
            val start = position
            writeStream()
            val length = position - start
            if (length <= 0) throw IOException("PDF 图片流为空")
            ascii("\nendstream\nendobj\n")
            obj(length.toString())
        }
        for (image in images) {
            checkRenderActive()
            val (imgW, imgH) = readImageDimensions(image)
            val maxPdfSliceHeight = min(MAX_BITMAP_SIDE, (MAX_BITMAP_PIXELS / imgW).coerceAtLeast(1))
            if (imgH > maxPdfSliceHeight) {
                forEachTallImageSlice(image, imgW, imgH, maxPdfSliceHeight) { w, h, row ->
                    writePdfPage(w, h, "FlateDecode") { writeFlateRgbStream(w, h, row) }
                }
            } else if (isSafeBaselineRgbJpeg(image, imgW, imgH)) {
                writePdfPage(imgW, imgH, "DCTDecode") {
                    val buffer = ByteArray(16_384)
                    FileInputStream(image).use { input ->
                        while (true) {
                            checkRenderActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            sink.write(buffer, 0, read)
                        }
                    }
                }
            } else {
                withPixels(image, MAX_BITMAP_SIDE) { w, h, row ->
                    writePdfPage(w, h, "FlateDecode") { writeFlateRgbStream(w, h, row) }
                }
            }
        }
        offsets[1] = position
        val kids = (0 until pageCount).joinToString(" ") { "${3 + 4 * it} 0 R" }
        ascii("2 0 obj\n<< /Type /Pages /Kids [ $kids ] /Count $pageCount >>\nendobj\n")
        check(pageCount > 0 && offsets.size == 2 + pageCount * 4 && position < 10_000_000_000L)
        val xref = position
        ascii("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { ascii(String.format(Locale.ROOT, "%010d 00000 n \n", it)) }
        ascii("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    }

    /**
     * 使用纯 Java [ZipOutputStream] 将漫画图片序列打包为标准 CBZ（001.png, 002.png, ... + ComicInfo.xml）。
     * 零 Android Framework 依赖，可在 JVM 单元测试中直接运行验证。
     */
    fun exportImagesToCbz(
        imageFiles: List<File>,
        outputCbz: File
    ): File {
        val fallbackChapter = ComicChapter(
            id = outputCbz.nameWithoutExtension,
            projectId = "",
            chapterNumber = 1,
            title = outputCbz.nameWithoutExtension
        )
        return exportImagesToCbz(
            chapter = fallbackChapter,
            imageFiles = imageFiles,
            outputCbz = outputCbz
        )
    }

    fun exportImagesToCbz(
        chapter: ComicChapter,
        imageFiles: List<File>,
        outputCbz: File,
        rightToLeft: Boolean = chapter.rightToLeft,
        series: String = "",
        writer: String = "",
        publishConfig: ComicBookPublishConfig? = null
    ): File {
        val validFiles = imageFiles
        require(validFiles.isNotEmpty()) { "导出的漫画图片列表不能为空" }

        val comicInfoXml = buildComicInfoXml(
            chapter = chapter,
            pageCount = validFiles.size,
            rightToLeft = rightToLeft,
            series = series,
            writer = writer,
            publishConfig = publishConfig
        )

        writeFileAtomically(outputCbz) { rawOut ->
            ZipOutputStream(object : java.io.FilterOutputStream(rawOut) {
                override fun close() = flush()
                override fun write(bytes: ByteArray, off: Int, len: Int) = rawOut.write(bytes, off, len)
            }).use { zip ->
                val buffer = ByteArray(16_384)
                val pageDigits = maxOf(3, validFiles.size.toString().length)
                for (index in validFiles.indices) {
                    checkRenderActive()
                    val file = validFiles[index]
                    if (!isDecodableImage(file)) throw IOException("漫画缺页或损坏：${file.name}")
                    val ext = imageExtension(file) ?: throw IOException("图片格式错误：${file.name}")
                    val entryName = String.format(Locale.ROOT, "%0${pageDigits}d.%s", index + 1, ext)
                    zip.putNextEntry(ZipEntry(entryName))
                    FileInputStream(file).use { input ->
                        while (true) {
                            checkRenderActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            zip.write(buffer, 0, read)
                        }
                    }
                    zip.closeEntry()
                }

                zip.putNextEntry(ZipEntry("ComicInfo.xml"))
                zip.write(comicInfoXml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
                zip.finish()
            }
        }
        return outputCbz
    }

    fun buildComicInfoXml(
        chapter: ComicChapter,
        pageCount: Int,
        rightToLeft: Boolean = chapter.rightToLeft,
        series: String = "",
        writer: String = "",
        publishConfig: ComicBookPublishConfig? = null
    ): String {
        val config = publishConfig
        val baseTitle = chapter.title.trim().ifEmpty { "Chapter ${chapter.chapterNumber}" }
        val title = escapeXml(
            if (config != null) config.seriesTitle.trim().ifEmpty { baseTitle } else baseTitle
        )
        val resolvedSeries = series.trim().ifEmpty {
            if (config != null) {
                config.seriesTitle.trim().ifEmpty { chapter.projectId.trim() }
            } else {
                chapter.projectId.trim()
            }
        }
        val resolvedWriter = writer.trim().ifEmpty {
            if (config != null) {
                config.authorName.trim().ifEmpty { chapter.authorName.trim() }
            } else {
                chapter.authorName.trim()
            }
        }
        val styleLabel = escapeXml(chapter.artStyle.label.trim())
        val isManga = chapter.format.isPaged
        val strictMono = chapter.artStyle.isMonochrome && chapter.panels.none { panel ->
            panel.preservesOriginal || chapter.isFullPage(panel) || panel.bubbles.any { it.caption != null }
        }
        val blackAndWhite = if (strictMono) "Yes" else "No"
        val formatTag = if (isManga) "Manga Page" else "Webtoon Strip"
        val mangaTag = if (rightToLeft) "YesAndRightToLeft" else "Yes"
        val baseNotes = "Generated by Huangguo Comic Studio | Style: $styleLabel | Format: $formatTag"
        val notes = escapeXml(
            if (config != null) {
                listOfNotNull(
                    baseNotes,
                    config.publisher.trim().takeIf { it.isNotEmpty() }?.let { "Publisher: $it" },
                    config.copyrightNotice.trim().takeIf { it.isNotEmpty() }
                ).joinToString(" | ")
            } else {
                baseNotes
            }
        )

        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<ComicInfo xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\">\n")
            append("  <Title>").append(title).append("</Title>\n")
            if (resolvedSeries.isNotEmpty()) {
                append("  <Series>").append(escapeXml(resolvedSeries)).append("</Series>\n")
            }
            if (config != null) {
                append("  <Volume>").append(config.volumeNumber.coerceAtLeast(1)).append("</Volume>\n")
            }
            append("  <Number>").append(chapter.chapterNumber).append("</Number>\n")
            if (resolvedWriter.isNotEmpty()) {
                append("  <Writer>").append(escapeXml(resolvedWriter)).append("</Writer>\n")
            }
            if (config != null && config.publisher.isNotBlank()) {
                append("  <Publisher>").append(escapeXml(config.publisher.trim())).append("</Publisher>\n")
            }
            if (config != null && config.synopsis.isNotBlank()) {
                append("  <Summary>").append(escapeXml(config.synopsis.trim())).append("</Summary>\n")
            }
            append("  <PageCount>").append(pageCount).append("</PageCount>\n")
            append("  <Format>").append(formatTag).append("</Format>\n")
            append("  <BlackAndWhite>").append(blackAndWhite).append("</BlackAndWhite>\n")
            append("  <Manga>").append(mangaTag).append("</Manga>\n")
            append("  <Notes>").append(notes).append("</Notes>\n")
            append("</ComicInfo>\n")
        }
    }

    internal fun escapeXml(input: String): String {
        val sb = StringBuilder(input.length + 16)
        for (code in input.codePoints().toArray()) {
            if (code in 0x10000..0x10ffff) {
                sb.appendCodePoint(code)
                continue
            }
            if (code !in 0x20..0xd7ff && code !in 0xe000..0xfffd && code != 9 && code != 10 && code != 13) continue
            val ch = code.toChar()
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun exportImagesToOfflineHtml(
        imageFiles: List<File>,
        outputHtml: File,
        title: String,
        isWebtoon: Boolean = true,
        rightToLeft: Boolean = false,
        author: String = ""
    ): File {
        val validFiles = imageFiles.filter { it.isFile && it.canRead() && it.length() > 0L && isDecodableImage(it) }
        if (validFiles.isEmpty()) throw IOException("没有可导出的有效漫画图片")
        val safeTitle = escapeXml(title.ifBlank { "未命名漫画" })
        val safeAuthor = escapeXml(author.trim())
        val initialMode = if (isWebtoon) "webtoon" else "page"
        val initialDir = if (rightToLeft) "rtl" else "ltr"
        writeFileAtomically(outputHtml) { out ->
            fun writeUtf8(text: String) {
                out.write(text.toByteArray(java.nio.charset.StandardCharsets.UTF_8))
            }
            writeUtf8(
                """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>$safeTitle</title>
<style>
*{box-sizing:border-box;margin:0;padding:0}
html,body{background:#0f1115;color:#e8eaf0;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;min-height:100%}
.bar{position:sticky;top:0;z-index:20;display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:8px;padding:10px 14px;background:rgba(15,17,21,.92);border-bottom:1px solid #262a34;backdrop-filter:blur(8px)}
.meta{display:flex;flex-direction:column;min-width:0}
.title{font-size:15px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:52vw}
.sub{font-size:12px;color:#9aa3b2}
.ctrls{display:flex;align-items:center;gap:6px;flex-wrap:wrap}
button{background:#1d222c;color:#e8eaf0;border:1px solid #303746;border-radius:6px;padding:6px 10px;font-size:12px;cursor:pointer}
button:hover{background:#283040}
button:disabled{opacity:.45;cursor:default}
#reader{width:100%;max-width:960px;margin:0 auto;padding:12px 0 48px}
#reader.mode-webtoon .page{display:block;margin:0 auto}
#reader.mode-webtoon .page img{display:block;width:100%;height:auto}
#reader.mode-page{display:flex;flex-direction:column;align-items:center;padding:16px 12px 64px}
#reader.mode-page .page{display:none;width:100%;text-align:center}
#reader.mode-page .page.active{display:block}
#reader.mode-page .page img{max-width:100%;max-height:82vh;width:auto;height:auto;margin:0 auto;border-radius:4px;box-shadow:0 8px 30px rgba(0,0,0,.45)}
.pager{display:none;position:fixed;bottom:14px;left:50%;transform:translateX(-50%);z-index:20;align-items:center;gap:10px;padding:8px 14px;background:rgba(20,24,32,.92);border:1px solid #303746;border-radius:999px}
body.mode-page .pager{display:flex}
.ind{font-size:12px;color:#cbd3e1;min-width:64px;text-align:center}
</style>
</head>
<body class="mode-$initialMode">
<header class="bar">
  <div class="meta">
    <div class="title">$safeTitle</div>
    <div class="sub">${if (safeAuthor.isNotEmpty()) "$safeAuthor · " else ""}共 ${validFiles.size} 页 · 离线阅读包</div>
  </div>
  <div class="ctrls">
    <button type="button" id="btnMode"></button>
    <button type="button" id="btnDir"></button>
    <span class="ind" id="topInd">1 / ${validFiles.size}</span>
  </div>
</header>
<main id="reader" class="mode-$initialMode">
"""
            )
            val encoder = java.util.Base64.getEncoder()
            val chunkBuf = ByteArray(24 * 1024)
            validFiles.forEachIndexed { idx, file ->
                checkRenderActive()
                val mime = when (imageExtension(file)) {
                    "jpg" -> "image/jpeg"
                    "webp" -> "image/webp"
                    else -> "image/png"
                }
                val activeCls = if (idx == 0) " active" else ""
                writeUtf8("<figure class=\"page$activeCls\" data-idx=\"$idx\"><img alt=\"P${idx + 1}\" loading=\"lazy\" src=\"data:$mime;base64,")
                java.io.BufferedInputStream(java.io.FileInputStream(file), 24 * 1024).use { input ->
                    var filled = 0
                    while (true) {
                        val read = input.read(chunkBuf, filled, chunkBuf.size - filled)
                        if (read < 0) break
                        filled += read
                        if (filled == chunkBuf.size) {
                            checkRenderActive()
                            out.write(encoder.encode(chunkBuf))
                            filled = 0
                        }
                    }
                    if (filled > 0) {
                        out.write(encoder.encode(chunkBuf.copyOf(filled)))
                    }
                }
                writeUtf8("\"></figure>\n")
            }
            writeUtf8(
                """</main>
<nav class="pager" aria-label="翻页控制">
  <button type="button" id="btnPrev">上一页</button>
  <span class="ind" id="botInd">1 / ${validFiles.size}</span>
  <button type="button" id="btnNext">下一页</button>
</nav>
<script>
(function(){
  var reader=document.getElementById("reader");
  var pages=Array.prototype.slice.call(reader.querySelectorAll(".page"));
  var btnMode=document.getElementById("btnMode");
  var btnDir=document.getElementById("btnDir");
  var btnPrev=document.getElementById("btnPrev");
  var btnNext=document.getElementById("btnNext");
  var topInd=document.getElementById("topInd");
  var botInd=document.getElementById("botInd");
  var mode="$initialMode";
  var dir="$initialDir";
  var idx=0;
  function render(){
    document.body.className="mode-"+mode;
    reader.className="mode-"+mode;
    btnMode.textContent=mode==="webtoon"?"切换单页翻页":"切换条漫纵滑";
    btnDir.textContent=dir==="rtl"?"方向: 右→左":"方向: 左→右";
    btnDir.style.display=mode==="page"?"inline-block":"none";
    for(var i=0;i<pages.length;i++){pages[i].classList.toggle("active",i===idx);}
    var label=(idx+1)+" / "+pages.length;
    topInd.textContent=label;
    botInd.textContent=label;
    btnPrev.disabled=idx<=0;
    btnNext.disabled=idx>=pages.length-1;
  }
  function step(delta){
    var next=idx+delta;
    if(next<0||next>=pages.length)return;
    idx=next;
    render();
    window.scrollTo(0,0);
  }
  btnMode.onclick=function(){mode=mode==="webtoon"?"page":"webtoon";render();};
  btnDir.onclick=function(){dir=dir==="rtl"?"ltr":"rtl";render();};
  btnPrev.onclick=function(){step(-1);};
  btnNext.onclick=function(){step(1);};
  document.addEventListener("keydown",function(e){
    if(mode!=="page")return;
    if(e.key==="ArrowLeft"){step(dir==="rtl"?1:-1);}
    else if(e.key==="ArrowRight"){step(dir==="rtl"?-1:1);}
  });
  window.addEventListener("scroll",function(){
    if(mode!=="webtoon"||!pages.length)return;
    var mid=window.innerHeight*0.35;
    for(var i=0;i<pages.length;i++){
      var r=pages[i].getBoundingClientRect();
      if(r.bottom>=mid){idx=i;topInd.textContent=(idx+1)+" / "+pages.length;break;}
    }
  },{passive:true});
  render();
})();
</script>
</body>
</html>"""
            )
        }
        return outputHtml
    }

    internal fun normalizeBitmapToSrgb(bitmap: Bitmap): Bitmap {
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        if (bitmap.colorSpace == null || bitmap.colorSpace == srgb) return bitmap
        var converted: Bitmap? = null
        return try {
            val allocated = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888, true, srgb)
            converted = allocated
            Canvas(allocated).drawBitmap(bitmap, 0f, 0f, null)
            allocated
        } catch (_: RuntimeException) {
            converted?.takeIf { !it.isRecycled }?.recycle()
            bitmap
        } catch (_: OutOfMemoryError) {
            converted?.takeIf { !it.isRecycled }?.recycle()
            bitmap
        }
    }

    internal fun decodeBitmapSafely(file: File, reqWidth: Int, reqHeight: Int): Bitmap? = try {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        file.inputStream().use { BitmapFactory.decodeStream(it, null, boundsOpts) }
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
            throw IOException("图片尺寸无效")
        }
        var sampleSize = 1
        val width = boundsOpts.outWidth.toLong()
        val height = boundsOpts.outHeight.toLong()
        if (width > 131072 || height > 131072) throw IOException("图片尺寸超限")
        while (true) {
            val w = (width + sampleSize - 1) / sampleSize
            val h = (height + sampleSize - 1) / sampleSize
            if (w <= MAX_BITMAP_SIDE && h <= MAX_BITMAP_SIDE && w * h <= MAX_BITMAP_PIXELS &&
                (w / 2 < reqWidth.coerceAtLeast(1) || h / 2 < reqHeight.coerceAtLeast(1))) break
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        file.inputStream().use { BitmapFactory.decodeStream(it, null, decodeOpts) }
            ?.also { bitmap ->
                if (bitmap.width !in 1..MAX_BITMAP_SIDE || bitmap.height !in 1..MAX_BITMAP_SIDE ||
                    bitmap.width.toLong() * bitmap.height > MAX_BITMAP_PIXELS) {
                    bitmap.recycle()
                    throw IOException("图片解码尺寸超限")
                }
            }
    } catch (error: Exception) {
        error.rethrowComicStop()
        null
    }

    fun writeFileAtomically(outputFile: File, writer: (BufferedOutputStream) -> Unit) {
        writeFileAtomically(outputFile, { commit -> commit() }, writer)
    }

    internal fun writeFileAtomically(
        outputFile: File,
        withCommit: (() -> Unit) -> Unit,
        writer: (BufferedOutputStream) -> Unit
    ) {
        com.huangguo.drama.media.writeFileAtomically(
            outputFile,
            validate = { temporary ->
                checkRenderActive()
                if (temporary.length() == 0L) throw IOException("漫画导出为空")
            },
            withCommit = { commit ->
                withCommit {
                    checkRenderActive()
                    commit()
                }
            },
            writer = writer
        )
    }
}
