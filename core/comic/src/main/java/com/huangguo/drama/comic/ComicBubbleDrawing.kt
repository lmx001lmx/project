package com.huangguo.drama.comic

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

val VERTICAL_ROTATE_CHARS: Set<Char> = setOf(
    '「', '」', '『', '』', '（', '）', '(', ')',
    '—', '―', '…', 'ー', '～', '~', '-',
    '【', '】', '《', '》', '〈', '〉', '〔', '〕', '[', ']',
    '！', '？', '：', '；', '!', '?', ':', ';'
)
val VERTICAL_OFFSET_PUNCTUATION: Set<Char> = setOf(
    '、', '。', '，', '．'
)

internal fun ComicPageRenderer.drawVectorBubble(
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

private fun ComicPageRenderer.drawSpeechBubble(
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
private fun ComicPageRenderer.drawShoutStarburstBubble(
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
internal fun ComicPageRenderer.drawWhisperBubbleImpl(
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
private fun ComicPageRenderer.drawBorderlessWhisperMist(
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
private fun ComicPageRenderer.drawMonologueGradientStrip(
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
 * 情感装饰（红晕斜线 / 水滴 / 心跳线），增强顶通氛围气泡表现力。
 */
private fun ComicPageRenderer.drawEmotionDecorationsIfNeeded(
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
private fun ComicPageRenderer.drawThoughtCloudBubble(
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
private fun ComicPageRenderer.drawNarrationBox(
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
 * 使用 StaticLayout.Builder 实现中文自动换行、居中排版与自适应字号缩放；
 * 当 verticalText = true 时切换为日漫/国漫经典竖排（右起左行、标点旋转）。
 */
internal fun ComicPageRenderer.drawBubbleTextImpl(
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

private fun resolveTailTarget(raw: Float?, axisSize: Float, fallback: Float): Float {
    if (raw == null || !raw.isFinite() || raw < 0f || raw > 1f) return fallback
    return raw * axisSize
}
