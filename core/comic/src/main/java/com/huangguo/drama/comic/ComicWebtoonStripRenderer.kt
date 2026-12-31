package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 按 OOM 安全高度上限自动切分并拼接竖屏条漫长图（带章节封面头与格间留白），保存为 strip_01.png 等。
 */
internal fun ComicPageRenderer.renderWebtoonStripsImpl(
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

internal fun ComicPageRenderer.drawAuthorWatermark(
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

internal fun fileExtensionFor(format: Bitmap.CompressFormat): String {
    return when (format) {
        Bitmap.CompressFormat.PNG -> "png"
        Bitmap.CompressFormat.JPEG -> "jpg"
        else -> "webp"
    }
}

/**
 * 对已渲染长条图执行快速采样留白切刀（仅读取目标窗口内横向抽样像素，零全图内存分配）。
 */
internal fun findSmartWhitespaceCutYImpl(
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

internal fun ComicPageRenderer.writeBitmapAtomically(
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
private fun ComicPageRenderer.writeBitmapWithinByteLimit(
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
