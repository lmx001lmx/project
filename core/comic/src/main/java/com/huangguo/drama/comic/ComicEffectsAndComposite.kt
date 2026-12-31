package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import java.io.File
import java.util.logging.Logger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 计算支持重心焦点（`focusX`, `focusY` in `0..1`）的等比裁剪源矩形 `[left, top, right, bottom]`，
 * 避免人物偏置构图在画中画/对切框中被居中裁切切掉半张脸或手部细节。
 */
internal fun computeFocalCropBoundsImpl(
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
 * 计算复合分格副格的几何矩形（供副格绘制与副格独立气泡共用，支持比例与斜切角度微调）。
 */
internal fun computeCompositeSecondaryRectImpl(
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
internal fun ComicPageRenderer.drawCompositePanelOverlay(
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
 * 绘制可选本地合规遮挡层（圣光 / 水雾蒸汽 / 马赛克），用于发行前快速打码而不必返工重绘底图。
 */
internal fun ComicPageRenderer.drawOcclusionRegions(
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
 * 无底框、粗体旋转拟声艺术字 + 白色外描边 + 深色内填充。
 */
internal fun ComicPageRenderer.drawSfxText(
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
 * 黑白网点日漫专用：程序化边缘网点（Halftone Dots）+ 角落放射速度线（Radial Corner Speedlines）。
 * 纯 Canvas 轻量绘制，有界迭代，零额外 Bitmap 分配。
 */
internal fun ComicPageRenderer.drawMangaToneAndSpeedlinesOverlay(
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
