package com.huangguo.drama.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.exifinterface.media.ExifInterface
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.VideoAspectRatio
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

enum class CoverAspectPreset(
    val ratio: String,
    val width: Int,
    val height: Int,
    val cornerLabel: String
) {
    LANDSCAPE_16_9("16:9", 1920, 1080, "AI影视 · 16:9"),
    PORTRAIT_9_16("9:16", 1080, 1920, "AI短剧 · 9:16"),
    PORTRAIT_3_4("3:4", 1080, 1440, "AI封面 · 3:4");

    val isLandscape: Boolean get() = width > height

    companion object {
        fun fromRatio(raw: String?): CoverAspectPreset {
            val cleaned = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.ratio.equals(cleaned, ignoreCase = true) ||
                    it.name.equals(cleaned, ignoreCase = true)
            } ?: if (VideoAspectRatio.fromRatio(cleaned).isLandscape) {
                LANDSCAPE_16_9
            } else {
                PORTRAIT_9_16
            }
        }
    }
}

object DramaCoverPosterGenerator {

    const val UNSET_DIMENSION = Int.MIN_VALUE

    fun generateMultiAspectCoverSet(
        project: DramaProject,
        episode: Episode,
        outputDir: File,
        backdropImageFile: File? = null,
        presets: List<CoverAspectPreset> = CoverAspectPreset.entries,
        customTitle: String = "",
        customSubtitle: String = "",
        badgeText: String = "",
        fileNamePrefix: String = "cover"
    ): Map<CoverAspectPreset, File> {
        outputDir.mkdirs()
        val safePrefix = fileNamePrefix.trim().ifBlank { "cover" }
        val result = LinkedHashMap<CoverAspectPreset, File>(presets.size)
        for (preset in presets) {
            val ratioSlug = preset.ratio.replace(":", "x")
            val outFile = File(outputDir, "${safePrefix}_${ratioSlug}.png")
            result[preset] = generateCoverPoster(
                project = project,
                episode = episode,
                outputFile = outFile,
                backdropImageFile = backdropImageFile,
                width = preset.width,
                height = preset.height,
                aspectRatio = preset.ratio,
                customTitle = customTitle,
                customSubtitle = customSubtitle,
                badgeText = badgeText
            )
        }
        return result
    }

    fun generateCoverPoster(
        project: DramaProject,
        episode: Episode,
        outputFile: File,
        backdropImageFile: File? = null,
        width: Int = UNSET_DIMENSION,
        height: Int = UNSET_DIMENSION,
        aspectRatio: String = VideoAspectRatio.PORTRAIT_9_16.ratio,
        customTitle: String = "",
        customSubtitle: String = "",
        badgeText: String = ""
    ): File {
        val resolvedPreset = CoverAspectPreset.fromRatio(aspectRatio)
        val resolvedWidth = if (width == UNSET_DIMENSION) resolvedPreset.width else width
        val resolvedHeight = if (height == UNSET_DIMENSION) resolvedPreset.height else height

        require(resolvedWidth > 0 && resolvedHeight > 0) { "海报尺寸必须为正整数: ${resolvedWidth}x${resolvedHeight}" }

        val isLandscape = resolvedWidth > resolvedHeight
        val isPortrait34 = !isLandscape && (
            resolvedPreset == CoverAspectPreset.PORTRAIT_3_4 ||
                (resolvedHeight.toFloat() / resolvedWidth.toFloat()) <= 1.45f
        )
        outputFile.parentFile?.mkdirs()

        var posterBitmap: Bitmap? = null
        var backdropBitmap: Bitmap? = null

        try {
            val bitmap = Bitmap.createBitmap(resolvedWidth, resolvedHeight, Bitmap.Config.ARGB_8888)
            posterBitmap = bitmap
            val canvas = Canvas(bitmap)

            val decodedBackdrop = decodeBackdropSafely(backdropImageFile, resolvedWidth, resolvedHeight)
            backdropBitmap = decodedBackdrop

            if (decodedBackdrop != null) {
                drawBackdropWithVignette(canvas, decodedBackdrop, resolvedWidth, resolvedHeight, isLandscape)
            } else {
                drawCinematicGradientBackground(
                    canvas = canvas,
                    startColor = normalizeOpaqueColor(project.coverColorStart, fallback = 0xFFFFB800.toInt()),
                    endColor = normalizeOpaqueColor(project.coverColorEnd, fallback = 0xFFEA580C.toInt()),
                    width = resolvedWidth,
                    height = resolvedHeight
                )
            }

            drawSubtleFrameAccents(canvas, resolvedWidth, resolvedHeight, isLandscape, isPortrait34)
            drawTopBadges(canvas, project, episode, resolvedWidth, resolvedHeight, resolvedPreset, isLandscape, isPortrait34, badgeText)
            drawBottomTypographyAndHook(canvas, project, episode, resolvedWidth, resolvedHeight, isLandscape, isPortrait34, customTitle, customSubtitle)

            writePngAtomically(bitmap, outputFile)
            return outputFile
        } finally {
            backdropBitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            posterBitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    private fun resolvePosterScale(
        width: Int,
        height: Int,
        isLandscape: Boolean,
        isPortrait34: Boolean
    ): Float = when {
        isLandscape -> minOf(width / 1920f, height / 1080f)
        isPortrait34 -> minOf(width / 1080f, height / 1440f)
        else -> minOf(width / 1080f, height / 1920f)
    }

    private fun decodeBackdropSafely(
        backdropImageFile: File?,
        reqWidth: Int,
        reqHeight: Int
    ): Bitmap? {
        if (backdropImageFile == null || !backdropImageFile.exists() || !backdropImageFile.isFile || !backdropImageFile.canRead() || backdropImageFile.length() <= 0L) {
            return null
        }
        val orientation = runCatching {
            ExifInterface(backdropImageFile.absolutePath)
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val decoded = runCatching {
            val boundsOpts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(backdropImageFile.absolutePath, boundsOpts)
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                return@runCatching null
            }

            val swapsDimensions = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE
            val orientedSrcW = if (swapsDimensions) boundsOpts.outHeight else boundsOpts.outWidth
            val orientedSrcH = if (swapsDimensions) boundsOpts.outWidth else boundsOpts.outHeight

            val targetW = reqWidth.coerceAtLeast(1)
            val targetH = reqHeight.coerceAtLeast(1)
            var inSampleSize = 1
            if (orientedSrcH > targetH || orientedSrcW > targetW) {
                val halfHeight = orientedSrcH / 2
                val halfWidth = orientedSrcW / 2
                while (halfHeight / inSampleSize >= targetH && halfWidth / inSampleSize >= targetW) {
                    inSampleSize *= 2
                }
            }

            val decodeOpts = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(backdropImageFile.absolutePath, decodeOpts)
        }.getOrNull()
        if (decoded == null || decoded.width <= 0 || decoded.height <= 0) {
            decoded?.let { if (!it.isRecycled) it.recycle() }
            return null
        }
        return applyExifOrientation(decoded, orientation)
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        val transformed = runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrNull()
        return if (transformed != null && transformed.width > 0 && transformed.height > 0) {
            if (transformed !== bitmap && !bitmap.isRecycled) {
                bitmap.recycle()
            }
            transformed
        } else {
            bitmap
        }
    }

    private fun drawBackdropWithVignette(
        canvas: Canvas,
        backdrop: Bitmap,
        width: Int,
        height: Int,
        isLandscape: Boolean = false
    ) {
        val srcW = backdrop.width.toFloat()
        val srcH = backdrop.height.toFloat()
        val dstW = width.toFloat()
        val dstH = height.toFloat()

        val scale = maxOf(dstW / srcW, dstH / srcH)
        val dx = (dstW - srcW * scale) * 0.5f
        val dy = (dstH - srcH * scale) * 0.5f

        val matrix = Matrix().apply {
            postScale(scale, scale)
            postTranslate(dx, dy)
        }
        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(backdrop, matrix, bitmapPaint)

        // Top cinematic dark vignette mask
        val topMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f,
                0f, dstH * 0.34f,
                intArrayOf(
                    Color.argb(220, 8, 6, 12),
                    Color.argb(120, 12, 8, 16),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, dstW, dstH * 0.34f, topMaskPaint)

        // Bottom cinematic dark vignette mask for high-contrast titles & hook bar
        val bottomMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, dstH * 0.42f,
                0f, dstH,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(145, 14, 8, 16),
                    Color.argb(232, 10, 6, 12),
                    Color.argb(252, 6, 4, 9)
                ),
                floatArrayOf(0f, 0.34f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, dstH * 0.42f, dstW, dstH, bottomMaskPaint)

        if (isLandscape) {
            // Left-side widescreen dark scrim for cinema title readability
            val leftMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f,
                    dstW * 0.65f, 0f,
                    intArrayOf(
                        Color.argb(195, 8, 6, 12),
                        Color.argb(95, 10, 7, 14),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, dstW * 0.65f, dstH, leftMaskPaint)
        }

        // Subtle warm-gold cinematic rim glow near the lower-middle focal zone
        val rimGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                dstW * 0.5f,
                dstH * 0.56f,
                maxOf(dstW, dstH) * 0.55f,
                intArrayOf(
                    Color.argb(42, 255, 198, 66),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, dstW, dstH, rimGlowPaint)
    }

    private fun drawCinematicGradientBackground(
        canvas: Canvas,
        startColor: Int,
        endColor: Int,
        width: Int,
        height: Int
    ) {
        val dstW = width.toFloat()
        val dstH = height.toFloat()

        val darkTop = blendColor(startColor, Color.rgb(12, 9, 18), 0.76f)
        val richMid = blendColor(endColor, Color.rgb(24, 12, 16), 0.62f)
        val deepBottom = Color.rgb(8, 6, 11)

        // Deep obsidian + dark-gold base gradient
        val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f,
                dstW * 0.35f, dstH,
                intArrayOf(darkTop, richMid, Color.rgb(19, 11, 18), deepBottom),
                floatArrayOf(0f, 0.38f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, dstW, dstH, basePaint)

        // Upper-right dramatic highlight halo using project coverColorStart
        val haloPrimary = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                dstW * 0.78f,
                dstH * 0.24f,
                dstW * 0.85f,
                intArrayOf(
                    withAlpha(startColor, 168),
                    withAlpha(endColor, 76),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, dstW, dstH, haloPrimary)

        // Lower-left warm amber/crimson secondary glow using coverColorEnd
        val haloSecondary = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                dstW * 0.22f,
                dstH * 0.64f,
                dstW * 0.78f,
                intArrayOf(
                    withAlpha(endColor, 130),
                    Color.argb(46, 255, 200, 72),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, dstW, dstH, haloSecondary)

        // Center-upper golden spotlight flare for Hongguo-style drama impact
        val centerGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                dstW * 0.5f,
                dstH * 0.40f,
                dstW * 0.55f,
                intArrayOf(
                    Color.argb(95, 255, 224, 130),
                    Color.argb(28, 255, 174, 38),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, dstW, dstH, centerGlow)

        // Bottom dark anchor vignette to maximize title & hook bar contrast
        val bottomAnchor = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, dstH * 0.52f,
                0f, dstH,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(190, 9, 6, 12),
                    Color.argb(245, 5, 4, 8)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, dstH * 0.52f, dstW, dstH, bottomAnchor)
    }

    private fun drawSubtleFrameAccents(
        canvas: Canvas,
        width: Int,
        height: Int,
        isLandscape: Boolean = false,
        isPortrait34: Boolean = false
    ) {
        val scale = resolvePosterScale(width, height, isLandscape, isPortrait34)
        val inset = 28f * scale
        val cornerRadius = 24f * scale
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, 2.5f * scale)
            shader = LinearGradient(
                0f, inset,
                0f, height - inset,
                intArrayOf(
                    Color.argb(140, 255, 215, 102),
                    Color.argb(48, 255, 184, 0),
                    Color.argb(150, 255, 215, 102)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(
            RectF(inset, inset, width - inset, height - inset),
            cornerRadius,
            cornerRadius,
            borderPaint
        )
    }

    private fun drawTopBadges(
        canvas: Canvas,
        project: DramaProject,
        episode: Episode,
        width: Int,
        height: Int,
        preset: CoverAspectPreset = CoverAspectPreset.PORTRAIT_9_16,
        isLandscape: Boolean = false,
        isPortrait34: Boolean = false,
        customBadgeText: String = ""
    ) {
        val scale = resolvePosterScale(width, height, isLandscape, isPortrait34)
        val marginX = (if (isLandscape) 72f else 56f) * scale
        val topY = (if (isLandscape) 56f else if (isPortrait34) 60f else 76f) * scale
        val badgeHeight = (if (isLandscape) 62f else if (isPortrait34) 66f else 70f) * scale
        val radius = badgeHeight * 0.5f
        val padH = (if (isLandscape) 28f else 30f) * scale

        // Measure top-right badge first so left badge never overlaps it on narrow widths
        val rightLabel = preset.cornerLabel
        val rightTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 232, 163)
            textSize = 30f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val rightTextWidth = rightTextPaint.measureText(rightLabel)
        val rightPadH = 26f * scale
        val rightBadgeW = rightTextWidth + rightPadH * 2f
        val rightRect = RectF(
            width - marginX - rightBadgeW,
            topY,
            width - marginX,
            topY + badgeHeight
        )
        val minGap = maxOf(8f, 16f * scale)

        // Top-left gold gradient capsule badge: "${project.genre.label} · 第${episode.episodeNumber}集"
        val leftLabel = customBadgeText.trim().ifBlank { "${project.genre.label} · 第${episode.episodeNumber}集" }
        val leftTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(34, 18, 4)
            textSize = 34f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val maxLeftRightByWidth = (width * 0.62f).coerceAtLeast(marginX + 1f)
        val maxLeftRightByGap = (rightRect.left - minGap).coerceAtLeast(marginX + 1f)
        val maxLeftRight = minOf(maxLeftRightByWidth, maxLeftRightByGap)
        val leftTextWidth = leftTextPaint.measureText(leftLabel)
        val leftRect = RectF(
            marginX,
            topY,
            (marginX + leftTextWidth + padH * 2f).coerceIn(marginX + 1f, maxLeftRight),
            topY + badgeHeight
        )
        val safeLeftLabel = ellipsizeSingleLine(
            text = leftLabel,
            paint = leftTextPaint,
            maxWidth = (leftRect.width() - padH * 2f).coerceAtLeast(1f)
        )
        val goldFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                leftRect.left, leftRect.top,
                leftRect.right, leftRect.bottom,
                intArrayOf(
                    Color.rgb(255, 241, 168),
                    Color.rgb(255, 196, 46),
                    Color.rgb(235, 134, 18)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val goldStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, 2.5f * scale)
            color = Color.argb(230, 255, 246, 200)
        }
        canvas.drawRoundRect(leftRect, radius, radius, goldFillPaint)
        canvas.drawRoundRect(leftRect, radius, radius, goldStrokePaint)

        val leftFm = leftTextPaint.fontMetrics
        val leftBaseline = leftRect.centerY() - (leftFm.ascent + leftFm.descent) * 0.5f
        canvas.drawText(safeLeftLabel, leftRect.left + padH, leftBaseline, leftTextPaint)
        val rightBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(190, 14, 10, 20)
        }
        val rightBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, 2.2f * scale)
            color = Color.argb(200, 255, 204, 77)
        }
        canvas.drawRoundRect(rightRect, radius, radius, rightBgPaint)
        canvas.drawRoundRect(rightRect, radius, radius, rightBorderPaint)

        val rightFm = rightTextPaint.fontMetrics
        val rightBaseline = rightRect.centerY() - (rightFm.ascent + rightFm.descent) * 0.5f
        canvas.drawText(rightLabel, rightRect.left + rightPadH, rightBaseline, rightTextPaint)
    }

    private fun drawBottomTypographyAndHook(
        canvas: Canvas,
        project: DramaProject,
        episode: Episode,
        width: Int,
        height: Int,
        isLandscape: Boolean = false,
        isPortrait34: Boolean = false,
        customTitle: String = "",
        customSubtitle: String = ""
    ) {
        val scale = resolvePosterScale(width, height, isLandscape, isPortrait34)
        val marginX = (if (isLandscape) 84f else 64f) * scale
        val maxContentWidth = if (isLandscape) {
            (width * 0.68f).coerceAtMost(width - marginX * 2f).coerceAtLeast(100f)
        } else {
            (width - marginX * 2f).coerceAtLeast(100f)
        }

        // 1. High-contrast dark-red & gold hook bar anchored near bottom
        val hookText = episode.hookEnding.ifBlank { project.logline }.trim().ifBlank { "高能反转，敬请期待" }
        val hookTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 245, 220)
            textSize = (if (isLandscape) 32f else 36f) * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val hookInnerPadX = (if (isLandscape) 32f else 36f) * scale
        val hookInnerPadY = (if (isLandscape) 22f else 28f) * scale
        val hookStripeWidth = 10f * scale
        val hookLines = wrapLines(
            text = hookText,
            paint = hookTextPaint,
            maxWidth = (maxContentWidth - hookInnerPadX * 2f - hookStripeWidth - 16f * scale).coerceAtLeast(80f),
            maxLines = 2
        )
        val hookLineHeight = (hookTextPaint.fontMetrics.descent - hookTextPaint.fontMetrics.ascent) * 1.24f
        val hookBoxHeight = hookInnerPadY * 2f + hookLines.size * hookLineHeight
        val hookBottom = height - (if (isLandscape) 64f else if (isPortrait34) 72f else 96f) * scale
        val hookTop = hookBottom - hookBoxHeight
        val hookRight = if (isLandscape) marginX + maxContentWidth else width - marginX
        val hookRect = RectF(marginX, hookTop, hookRight, hookBottom)
        val hookRadius = 22f * scale

        val hookBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                hookRect.left, hookRect.top,
                hookRect.right, hookRect.bottom,
                intArrayOf(
                    Color.argb(238, 138, 18, 24),
                    Color.argb(242, 78, 10, 16)
                ),
                null,
                Shader.TileMode.CLAMP
            )
        }
        val hookBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(2f, 3.5f * scale)
            shader = LinearGradient(
                hookRect.left, hookRect.top,
                hookRect.right, hookRect.top,
                intArrayOf(
                    Color.rgb(255, 224, 118),
                    Color.rgb(255, 166, 36),
                    Color.rgb(255, 232, 148)
                ),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(hookRect, hookRadius, hookRadius, hookBgPaint)
        canvas.drawRoundRect(hookRect, hookRadius, hookRadius, hookBorderPaint)

        // Left bright gold accent bar inside hook card
        val stripeRect = RectF(
            hookRect.left + 16f * scale,
            hookRect.top + 18f * scale,
            hookRect.left + 16f * scale + hookStripeWidth,
            hookRect.bottom - 18f * scale
        )
        val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 212, 74)
        }
        canvas.drawRoundRect(stripeRect, hookStripeWidth * 0.5f, hookStripeWidth * 0.5f, stripePaint)

        val hookTextX = stripeRect.right + 20f * scale
        var hookLineY = hookRect.top + hookInnerPadY - hookTextPaint.fontMetrics.ascent
        for (line in hookLines) {
            canvas.drawText(line, hookTextX, hookLineY, hookTextPaint)
            hookLineY += hookLineHeight
        }

        // 2. Subtitle (episode.title) above hook bar
        val subtitleText = customSubtitle.trim().ifBlank { episode.title.trim().ifBlank { "第${episode.episodeNumber}集" } }
        val subtitleFontSize = (if (isLandscape) 42f else 48f) * scale
        val subtitleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(3f, 7f * scale)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            color = Color.argb(225, 10, 6, 12)
            textSize = subtitleFontSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 244, 214)
            textSize = subtitleFontSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitleLines = wrapLines(subtitleText, subtitleFillPaint, maxContentWidth, maxLines = 1)
        val subtitleLineHeight = (subtitleFillPaint.fontMetrics.descent - subtitleFillPaint.fontMetrics.ascent) * 1.15f
        val subtitleBottom = hookTop - (if (isLandscape) 26f else 34f) * scale
        val subtitleBaseline = subtitleBottom - subtitleFillPaint.fontMetrics.descent
        for (line in subtitleLines) {
            canvas.drawText(line, marginX, subtitleBaseline, subtitleStrokePaint)
            canvas.drawText(line, marginX, subtitleBaseline, subtitleFillPaint)
        }

        // Gold divider bar between main title and subtitle
        val dividerWidth = (if (isLandscape) 320f else 240f) * scale
        val dividerY = subtitleBottom - subtitleLineHeight - (if (isLandscape) 14f else 16f) * scale
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                marginX, dividerY,
                marginX + dividerWidth, dividerY,
                intArrayOf(
                    Color.rgb(255, 221, 94),
                    Color.rgb(255, 146, 28),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(
            RectF(marginX, dividerY, marginX + dividerWidth, dividerY + 6f * scale),
            3f * scale,
            3f * scale,
            dividerPaint
        )

        // 3. Bold black-stroked + warm-gold gradient filled main title (project.title)
        val mainTitleText = customTitle.trim().ifBlank { project.title.trim().ifBlank { "热门短剧" } }
        val titleSize = if (isLandscape) {
            when {
                mainTitleText.length <= 6 -> 112f * scale
                mainTitleText.length <= 12 -> 94f * scale
                else -> 76f * scale
            }
        } else {
            when {
                mainTitleText.length <= 6 -> 122f * scale
                mainTitleText.length <= 10 -> 104f * scale
                else -> 86f * scale
            }
        }
        val titleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(6f, 16f * scale)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            color = Color.rgb(12, 7, 10)
            textSize = titleSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val titleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            textSize = titleSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val titleLines = wrapLines(mainTitleText, titleFillPaint, maxContentWidth, maxLines = 2)
        val titleFm = titleFillPaint.fontMetrics
        val titleLineHeight = (titleFm.descent - titleFm.ascent) * 1.12f
        val titleBlockBottom = dividerY - 26f * scale
        val titleBlockTop = titleBlockBottom - titleLines.size * titleLineHeight

        val safeGradientBottom = maxOf(titleBlockBottom, titleBlockTop + 1f)
        titleFillPaint.shader = LinearGradient(
            0f, titleBlockTop,
            0f, safeGradientBottom,
            intArrayOf(
                Color.rgb(255, 248, 200),
                Color.rgb(255, 211, 66),
                Color.rgb(245, 142, 18)
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )

        var titleBaseline = titleBlockTop - titleFm.ascent
        for (line in titleLines) {
            canvas.drawText(line, marginX, titleBaseline, titleStrokePaint)
            canvas.drawText(line, marginX, titleBaseline, titleFillPaint)
            titleBaseline += titleLineHeight
        }
    }

    private fun wrapLines(
        text: String,
        paint: Paint,
        maxWidth: Float,
        maxLines: Int
    ): List<String> {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return listOf("")
        if (maxLines <= 1) {
            return listOf(ellipsizeSingleLine(cleaned, paint, maxWidth))
        }

        val lines = mutableListOf<String>()
        var start = 0
        while (start < cleaned.length && lines.size < maxLines) {
            val remaining = cleaned.substring(start).trimStart()
            if (remaining.isEmpty()) break

            val isLastLine = lines.size == maxLines - 1
            if (isLastLine) {
                lines += ellipsizeSingleLine(remaining, paint, maxWidth)
                break
            }

            val count = adjustSurrogateBoundary(
                text = remaining,
                rawCount = paint.breakText(remaining, true, maxWidth, null).coerceIn(1, remaining.length)
            )
            lines += remaining.substring(0, count).trimEnd()
            start = cleaned.length - remaining.length + count
        }
        return if (lines.isEmpty()) listOf("") else lines
    }

    private fun ellipsizeSingleLine(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        val ellipsisWidth = paint.measureText(ellipsis)
        val availWidth = (maxWidth - ellipsisWidth).coerceAtLeast(1f)
        val count = adjustSurrogateBoundary(
            text = text,
            rawCount = paint.breakText(text, true, availWidth, null).coerceIn(1, text.length)
        )
        return text.substring(0, count).trimEnd() + ellipsis
    }

    private fun adjustSurrogateBoundary(text: String, rawCount: Int): Int {
        if (rawCount <= 0 || rawCount >= text.length) return rawCount.coerceIn(0, text.length)
        return if (Character.isHighSurrogate(text[rawCount - 1])) {
            if (rawCount > 1) rawCount - 1 else (rawCount + 1).coerceAtMost(text.length)
        } else {
            rawCount
        }
    }

    private fun writePngAtomically(bitmap: Bitmap, outputFile: File) {
        val parent = outputFile.parentFile ?: File(".")
        parent.mkdirs()
        val tmpFile = File(parent, ".${outputFile.name}.${System.nanoTime()}.tmp")
        var succeeded = false
        try {
            BufferedOutputStream(FileOutputStream(tmpFile), 16_384).use { out ->
                val ok = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.flush()
                if (!ok) {
                    throw IllegalStateException("PNG 编码失败: ${outputFile.absolutePath}")
                }
            }
            if (outputFile.exists()) {
                outputFile.delete()
            }
            if (!tmpFile.renameTo(outputFile)) {
                tmpFile.copyTo(outputFile, overwrite = true)
                runCatching { tmpFile.delete() }
            }
            succeeded = true
        } finally {
            if (!succeeded && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun normalizeOpaqueColor(raw: Long, fallback: Int): Int {
        val c = if (raw == 0L) fallback else raw.toInt()
        return c or (0xFF shl 24)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        val a = alpha.coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun blendColor(c1: Int, c2: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val inv = 1f - t
        val r = (Color.red(c1) * inv + Color.red(c2) * t).toInt().coerceIn(0, 255)
        val g = (Color.green(c1) * inv + Color.green(c2) * t).toInt().coerceIn(0, 255)
        val b = (Color.blue(c1) * inv + Color.blue(c2) * t).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
