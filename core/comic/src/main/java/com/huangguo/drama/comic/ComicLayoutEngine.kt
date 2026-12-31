package com.huangguo.drama.comic

import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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
