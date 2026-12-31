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
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal const val MAX_BITMAP_SIDE = 8192
internal const val MAX_BITMAP_PIXELS = 1080 * MAX_BITMAP_SIDE
internal const val MAX_STRIP_SIDE = 16384
internal const val MAX_STRIP_PIXELS = 1080 * MAX_STRIP_SIDE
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
 * Android Canvas 漫画分格、矢量气泡、竖屏条漫与高清页漫渲染引擎。
 */
class ComicPageRenderer {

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

    internal fun renderSlot(panel: ComicPanel, safeWidth: Int, safeHeight: Int, monochrome: Boolean,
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
    ): List<File> = renderWebtoonStripsImpl(
        chapter = chapter,
        outputDir = outputDir,
        stripWidth = stripWidth,
        includeCoverPage = includeCoverPage,
        authorWatermark = authorWatermark,
        maxStripHeightPx = maxStripHeightPx,
        compressionFormat = compressionFormat,
        compressionQuality = compressionQuality,
        verticalText = verticalText,
        style = style,
        panelTransitions = panelTransitions,
        forceSrgb = forceSrgb,
        panelRhythmGutterScale = panelRhythmGutterScale,
        fullBleedPanelIndices = fullBleedPanelIndices,
        maxSliceBytes = maxSliceBytes
    )

    fun computeFocalCropBounds(
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Float,
        dstHeight: Float,
        focusX: Float = 0.5f,
        focusY: Float = 0.5f
    ): IntArray = computeFocalCropBoundsImpl(srcWidth, srcHeight, dstWidth, dstHeight, focusX, focusY)

    fun computeCenterCropBounds(
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Float,
        dstHeight: Float
    ): IntArray = computeFocalCropBounds(srcWidth, srcHeight, dstWidth, dstHeight, 0.5f, 0.5f)

    fun computeCompositeSecondaryRect(
        layout: WebtoonCompositeLayout,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        secondaryRatio: Float = 0.36f,
        diagonalOffset: Float = 0.08f
    ): ComicLayoutEngine.PanelRectF = computeCompositeSecondaryRectImpl(
        layout = layout,
        left = left,
        top = top,
        width = width,
        height = height,
        secondaryRatio = secondaryRatio,
        diagonalOffset = diagonalOffset
    )

    fun drawWhisperBubble(
        canvas: Canvas,
        rect: ComicLayoutEngine.PanelRectF,
        targetX: Float,
        targetY: Float,
        strokeW: Float,
        style: ComicPageRenderStyle = ComicPageRenderStyle.DEFAULT
    ) = drawWhisperBubbleImpl(canvas, rect, targetX, targetY, strokeW, style)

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
    ) = drawBubbleTextImpl(canvas, text, rect, insetX, insetY, baseFontSize, bold, textColor, verticalText, style)

    fun findSmartWhitespaceCutY(
        bitmap: Bitmap,
        targetY: Int,
        searchWindowPx: Int = 180,
        horizontalSampleStride: Int = 4
    ): Int = findSmartWhitespaceCutYImpl(bitmap, targetY, searchWindowPx, horizontalSampleStride)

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
    internal fun renderCoverPage(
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
}
