package com.huangguo.drama.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.media.MediaMetadataRetriever
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ShotScale
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.ceil
import kotlin.math.max

/**
 * 导演分镜故事板 PDF 导出配置。
 */
data class StoryboardPdfOptions(
    val shotsPerPage: Int = 3,
    val includeThumbnails: Boolean = true,
    val includeReviewNotes: Boolean = true,
    val includeVisualPrompt: Boolean = true,
    val includeDialogue: Boolean = true,
    val includeNarration: Boolean = true,
    val includeCameraMeta: Boolean = true,
    val dynamicFlowPagination: Boolean = true
)

/**
 * 导演分镜故事板 PDF 导出结果。
 */
data class StoryboardPdfResult(
    val pdfFile: File,
    val pageCount: Int,
    val shotCount: Int
)

/**
 * 可打印导演分镜故事板 PDF 导出器。
 *
 * 基于 Android 原生 [PdfDocument]（零第三方依赖）生成 A4 横版（842 x 595 pt）
 * 导演分镜故事板 PDF，包含每页页眉、分镜缩略图/占位框、景别运镜、音效、台词、旁白、
 * 视觉提示词摘要以及关联的审片返修批注。
 */
object StoryboardPdfExporter {

    const val A4_LANDSCAPE_WIDTH_PT = 842
    const val A4_LANDSCAPE_HEIGHT_PT = 595

    private const val MARGIN_X = 28f
    private const val MARGIN_TOP = 24f
    private const val MARGIN_BOTTOM = 22f
    private const val HEADER_HEIGHT = 44f
    private const val CARD_GAP = 10f

    private const val COLOR_PAGE_BG = 0xFFFFFFFF.toInt()
    private const val COLOR_TEXT_PRIMARY = 0xFF0F172A.toInt()
    private const val COLOR_TEXT_SECONDARY = 0xFF475569.toInt()
    private const val COLOR_TEXT_MUTED = 0xFF64748B.toInt()
    private const val COLOR_ACCENT = 0xFF1D4ED8.toInt()
    private const val COLOR_DIVIDER = 0xFFCBD5E1.toInt()
    private const val COLOR_CARD_BG = 0xFFF8FAFC.toInt()
    private const val COLOR_CARD_BORDER = 0xFFE2E8F0.toInt()
    private const val COLOR_THUMB_BG = 0xFFE2E8F0.toInt()
    private const val COLOR_THUMB_BORDER = 0xFF94A3B8.toInt()
    private const val COLOR_BADGE_BG = 0xFFDBEAFE.toInt()
    private const val COLOR_NOTE_OPEN = 0xFFB45309.toInt()
    private const val COLOR_NOTE_RESOLVED = 0xFF15803D.toInt()

    fun exportEpisodeStoryboardPdf(
        project: DramaProjectEntity,
        episode: EpisodeEntity,
        shots: List<StoryboardShotEntity>,
        reviewNotes: List<ShotReviewNote> = emptyList(),
        outputFile: File,
        options: StoryboardPdfOptions = StoryboardPdfOptions()
    ): StoryboardPdfResult {
        if (shots.isEmpty()) {
            throw IllegalArgumentException("分镜列表不能为空")
        }
        require(options.shotsPerPage > 0) { "每页分镜数必须大于 0" }

        val orderedShots = shots.sortedBy { it.shotIndex }
        val notesByShotId = if (options.includeReviewNotes) {
            reviewNotes.groupBy { it.shotId }
        } else {
            emptyMap()
        }

        val pages = buildPaginatedPages(
            orderedShots = orderedShots,
            notesByShotId = notesByShotId,
            options = options
        )
        val totalPages = pages.size.coerceAtLeast(1)

        val nativeOk = runCatching {
            val document = PdfDocument()
            try {
                val paints = PdfPaints()
                for (pageIdx in pages.indices) {
                    val pageSlots = pages[pageIdx]

                    val pageInfo = PdfDocument.PageInfo.Builder(
                        A4_LANDSCAPE_WIDTH_PT,
                        A4_LANDSCAPE_HEIGHT_PT,
                        pageIdx + 1
                    ).create()
                    val page = document.startPage(pageInfo)
                    try {
                        val canvas = page.canvas
                        drawPage(
                            canvas = canvas,
                            project = project,
                            episode = episode,
                            pageSlots = pageSlots,
                            notesByShotId = notesByShotId,
                            pageNumber = pageIdx + 1,
                            totalPages = totalPages,
                            options = options,
                            paints = paints
                        )
                    } finally {
                        document.finishPage(page)
                    }
                }
                writePdfAtomically(document, outputFile)
                outputFile.exists() && outputFile.length() > 16L
            } finally {
                runCatching { document.close() }
            }
        }.getOrDefault(false)

        if (!nativeOk) {
            writeFallbackPdfAtomically(
                project = project,
                episode = episode,
                orderedShots = orderedShots,
                pages = pages,
                options = options,
                outputFile = outputFile
            )
        }

        return StoryboardPdfResult(
            pdfFile = outputFile,
            pageCount = totalPages,
            shotCount = orderedShots.size
        )
    }

    internal data class PaginatedShotSlot(
        val shot: StoryboardShotEntity,
        val cardHeightPt: Float
    )

    internal fun buildPaginatedPages(
        orderedShots: List<StoryboardShotEntity>,
        notesByShotId: Map<String, List<ShotReviewNote>>,
        options: StoryboardPdfOptions
    ): List<List<PaginatedShotSlot>> {
        val perPage = options.shotsPerPage.coerceIn(1, 6)
        val contentTop = MARGIN_TOP + HEADER_HEIGHT
        val contentBottom = A4_LANDSCAPE_HEIGHT_PT - MARGIN_BOTTOM
        val availableHeight = (contentBottom - contentTop).coerceAtLeast(100f)
        val totalGaps = (perPage - 1).coerceAtLeast(0) * CARD_GAP
        val baseCardHeight = ((availableHeight - totalGaps) / perPage).coerceAtLeast(64f)

        if (!options.dynamicFlowPagination) {
            return orderedShots.chunked(perPage).map { chunk ->
                chunk.map { shot -> PaginatedShotSlot(shot = shot, cardHeightPt = baseCardHeight) }
            }
        }

        val cardWidth = (A4_LANDSCAPE_WIDTH_PT - MARGIN_X * 2f).coerceAtLeast(240f)
        val innerPad = 8f
        val thumbWidth = (cardWidth * 0.27f).coerceIn(160f, 220f)
        val textWidthPt = (cardWidth - innerPad * 2f - thumbWidth - 14f).coerceAtLeast(80f)

        val pages = mutableListOf<MutableList<PaginatedShotSlot>>()
        var currentPage = mutableListOf<PaginatedShotSlot>()
        var usedHeight = 0f

        for (shot in orderedShots) {
            val shotNotes = if (options.includeReviewNotes) notesByShotId[shot.id].orEmpty() else emptyList()
            val cardHeight = measureShotCardHeight(
                shot = shot,
                notes = shotNotes,
                options = options,
                textWidthPt = textWidthPt,
                baseCardHeight = baseCardHeight,
                maxCardHeight = availableHeight
            )
            val neededWithGap = if (currentPage.isEmpty()) cardHeight else (CARD_GAP + cardHeight)
            if (currentPage.isNotEmpty() && (currentPage.size >= perPage || usedHeight + neededWithGap > availableHeight + 0.5f)) {
                pages += currentPage
                currentPage = mutableListOf()
                usedHeight = 0f
            }
            if (currentPage.isNotEmpty()) {
                usedHeight += CARD_GAP
            }
            currentPage += PaginatedShotSlot(shot = shot, cardHeightPt = cardHeight)
            usedHeight += cardHeight
        }
        if (currentPage.isNotEmpty()) {
            pages += currentPage
        }
        return pages
    }

    private fun measureShotCardHeight(
        shot: StoryboardShotEntity,
        notes: List<ShotReviewNote>,
        options: StoryboardPdfOptions,
        textWidthPt: Float,
        baseCardHeight: Float,
        maxCardHeight: Float
    ): Float {
        // top pad (8) + badge row (16) + gap (6) + bottom pad (8)
        var height = 38f
        val detailMaxLines = if (options.dynamicFlowPagination) 16 else 2

        if (shot.sfxCue.isNotBlank()) {
            height += estimateWrappedTextHeight("音效：${shot.sfxCue.trim()}", 9.2f, textWidthPt, if (options.dynamicFlowPagination) 4 else 1) + 3f
        }
        if (options.includeDialogue && shot.dialogue.isNotBlank()) {
            height += estimateWrappedTextHeight("台词：${shot.dialogue.trim()}", 9.2f, textWidthPt, detailMaxLines) + 3f
        }
        if (options.includeNarration && shot.narration.isNotBlank()) {
            height += estimateWrappedTextHeight("旁白：${shot.narration.trim()}", 9.2f, textWidthPt, detailMaxLines) + 3f
        }
        if (options.includeVisualPrompt && shot.visualPrompt.isNotBlank()) {
            height += estimateWrappedTextHeight("画面提示：${shot.visualPrompt.trim()}", 8.6f, textWidthPt, detailMaxLines) + 3f
        }
        if (options.includeReviewNotes && notes.isNotEmpty()) {
            val sortedNotes = notes.sortedBy { it.resolved }
            val notesToMeasure = if (options.dynamicFlowPagination) sortedNotes else sortedNotes.take(2)
            for (note in notesToMeasure) {
                val statusLabel = if (note.resolved) "已解决" else "待返修"
                val noteText = "[$statusLabel · ${note.tag.label}] ${note.comment.trim()}"
                height += estimateWrappedTextHeight(noteText, 8.6f, textWidthPt, if (options.dynamicFlowPagination) 4 else 1) + 2f
            }
        }
        return max(baseCardHeight, height).coerceAtMost(maxCardHeight)
    }

    private fun estimateWrappedTextHeight(
        text: String,
        fontSizePt: Float,
        widthPt: Float,
        maxLines: Int
    ): Float {
        if (text.isBlank() || widthPt <= 0f) return 0f
        val safeWidth = widthPt.coerceAtLeast(fontSizePt)
        var totalLines = 0
        for (paragraph in text.split('\n')) {
            if (paragraph.isEmpty()) {
                totalLines += 1
                continue
            }
            var lineWidth = 0f
            for (ch in paragraph) {
                val charWidth = if (ch.code <= 0x7F) fontSizePt * 0.56f else fontSizePt
                lineWidth += charWidth
            }
            totalLines += ceil((lineWidth / safeWidth).toDouble()).toInt().coerceAtLeast(1)
        }
        val clampedLines = totalLines.coerceIn(1, maxLines.coerceAtLeast(1))
        return clampedLines * (fontSizePt * 1.24f)
    }

    private fun drawPage(
        canvas: Canvas,
        project: DramaProjectEntity,
        episode: EpisodeEntity,
        pageSlots: List<PaginatedShotSlot>,
        notesByShotId: Map<String, List<ShotReviewNote>>,
        pageNumber: Int,
        totalPages: Int,
        options: StoryboardPdfOptions,
        paints: PdfPaints
    ) {
        canvas.drawColor(COLOR_PAGE_BG)

        drawHeader(
            canvas = canvas,
            project = project,
            episode = episode,
            pageNumber = pageNumber,
            totalPages = totalPages,
            paints = paints
        )

        val contentTop = MARGIN_TOP + HEADER_HEIGHT
        val contentBottom = A4_LANDSCAPE_HEIGHT_PT - MARGIN_BOTTOM
        val cardLeft = MARGIN_X
        val cardRight = A4_LANDSCAPE_WIDTH_PT - MARGIN_X

        var cursorTop = contentTop
        for (slot in pageSlots) {
            val bottom = (cursorTop + slot.cardHeightPt).coerceAtMost(contentBottom)
            if (bottom - cursorTop < 32f) break
            val cardRect = RectF(cardLeft, cursorTop, cardRight, bottom)
            val shotNotes = notesByShotId[slot.shot.id].orEmpty()
            drawShotCard(
                canvas = canvas,
                cardRect = cardRect,
                shot = slot.shot,
                notes = shotNotes,
                options = options,
                paints = paints
            )
            cursorTop = bottom + CARD_GAP
        }
    }

    private fun drawHeader(
        canvas: Canvas,
        project: DramaProjectEntity,
        episode: EpisodeEntity,
        pageNumber: Int,
        totalPages: Int,
        paints: PdfPaints
    ) {
        val left = MARGIN_X
        val right = A4_LANDSCAPE_WIDTH_PT - MARGIN_X
        val titleY = MARGIN_TOP + 15f
        val subY = MARGIN_TOP + 32f

        val projectTitle = project.title.trim().ifBlank { "未命名剧集项目" }
        val episodeTitle = episode.title.trim().ifBlank { "未命名分集" }
        val leftTitle = "$projectTitle · 第 ${episode.episodeNumber} 集《$episodeTitle》"
        val aspectText = project.aspectRatio.trim().ifBlank { "9:16" }
        val rightMeta = "画幅 $aspectText  |  第 $pageNumber / $totalPages 页"

        val rightWidth = paints.headerMetaPaint.measureText(rightMeta)
        val maxTitleWidth = (right - left - rightWidth - 16f).coerceAtLeast(120f)
        val ellipsizedTitle = TextUtils.ellipsize(
            leftTitle,
            paints.headerTitlePaint,
            maxTitleWidth,
            TextUtils.TruncateAt.END
        ).toString()

        canvas.drawText(ellipsizedTitle, left, titleY, paints.headerTitlePaint)
        canvas.drawText(rightMeta, right - rightWidth, titleY, paints.headerMetaPaint)

        val synopsis = episode.synopsis.trim()
        val subText = if (synopsis.isNotEmpty()) {
            "分集梗概：$synopsis"
        } else {
            "导演分镜故事板（A4 横版）"
        }
        val ellipsizedSub = TextUtils.ellipsize(
            subText,
            paints.headerSubPaint,
            (right - left).coerceAtLeast(120f),
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(ellipsizedSub, left, subY, paints.headerSubPaint)

        val lineY = MARGIN_TOP + HEADER_HEIGHT - 6f
        canvas.drawLine(left, lineY, right, lineY, paints.dividerPaint)
    }

    private fun drawShotCard(
        canvas: Canvas,
        cardRect: RectF,
        shot: StoryboardShotEntity,
        notes: List<ShotReviewNote>,
        options: StoryboardPdfOptions,
        paints: PdfPaints
    ) {
        canvas.drawRoundRect(cardRect, 8f, 8f, paints.cardBgPaint)
        canvas.drawRoundRect(cardRect, 8f, 8f, paints.cardBorderPaint)

        val innerPad = 8f
        val thumbWidth = (cardRect.width() * 0.27f).coerceIn(160f, 220f)
        val maxThumbHeight = (cardRect.height() - innerPad * 2f).coerceAtLeast(40f)
        val thumbHeight = if (options.dynamicFlowPagination) {
            minOf(maxThumbHeight, 168f)
        } else {
            maxThumbHeight
        }
        val thumbRect = RectF(
            cardRect.left + innerPad,
            cardRect.top + innerPad,
            cardRect.left + innerPad + thumbWidth,
            cardRect.top + innerPad + thumbHeight
        )

        val scaleLabel = resolveScaleLabel(shot.scaleName)
        val movementLabel = resolveMovementLabel(shot.cameraMovementName)

        drawThumbnailOrPlaceholder(
            canvas = canvas,
            thumbRect = thumbRect,
            shot = shot,
            scaleLabel = scaleLabel,
            movementLabel = movementLabel,
            includeThumbnails = options.includeThumbnails,
            includeCameraMeta = options.includeCameraMeta,
            paints = paints
        )

        val textLeft = thumbRect.right + 12f
        val textRight = cardRect.right - innerPad - 2f
        val textWidth = (textRight - textLeft).toInt().coerceAtLeast(80)
        var cursorY = cardRect.top + innerPad + 13f

        // 顶部镜号 + 参数行
        val shotTag = "分镜 #${shot.shotIndex}"
        val tagWidth = paints.badgeTextPaint.measureText(shotTag) + 12f
        val badgeRect = RectF(textLeft, cardRect.top + innerPad, textLeft + tagWidth, cardRect.top + innerPad + 16f)
        canvas.drawRoundRect(badgeRect, 4f, 4f, paints.badgeBgPaint)
        canvas.drawText(shotTag, badgeRect.left + 6f, badgeRect.top + 12f, paints.badgeTextPaint)

        val metaParts = buildList {
            add("时长 ${shot.durationSeconds.coerceAtLeast(1)}s")
            if (options.includeCameraMeta) {
                add("景别 $scaleLabel")
                add("运镜 $movementLabel")
            }
            if (shot.emotionMood.isNotBlank()) {
                add("情绪 ${shot.emotionMood.trim()}")
            }
        }
        val metaLine = metaParts.joinToString("  ·  ")
        val metaX = badgeRect.right + 8f
        val availMetaWidth = (textRight - metaX).coerceAtLeast(40f)
        val ellipsizedMeta = TextUtils.ellipsize(
            metaLine,
            paints.shotMetaPaint,
            availMetaWidth,
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(ellipsizedMeta, metaX, cursorY, paints.shotMetaPaint)

        cursorY = badgeRect.bottom + 6f
        val maxBottomY = cardRect.bottom - innerPad

        val detailMaxLines = if (options.dynamicFlowPagination) 16 else 2
        val sfxMaxLines = if (options.dynamicFlowPagination) 4 else 1
        val detailLines = buildList {
            if (shot.sfxCue.isNotBlank()) {
                add(DetailEntry("音效：${shot.sfxCue.trim()}", paints.bodyPaint, maxLines = sfxMaxLines))
            }
            if (options.includeDialogue && shot.dialogue.isNotBlank()) {
                add(DetailEntry("台词：${shot.dialogue.trim()}", paints.bodyPaint, maxLines = detailMaxLines))
            }
            if (options.includeNarration && shot.narration.isNotBlank()) {
                add(DetailEntry("旁白：${shot.narration.trim()}", paints.bodyPaint, maxLines = detailMaxLines))
            }
            if (options.includeVisualPrompt && shot.visualPrompt.isNotBlank()) {
                add(DetailEntry("画面提示：${shot.visualPrompt.trim()}", paints.promptPaint, maxLines = detailMaxLines))
            }
        }

        for (entry in detailLines) {
            if (cursorY >= maxBottomY - 10f) break
            val drawnHeight = drawWrappedText(
                canvas = canvas,
                text = entry.text,
                paint = entry.paint,
                left = textLeft,
                top = cursorY,
                width = textWidth,
                maxLines = entry.maxLines,
                maxBottomY = maxBottomY
            )
            if (drawnHeight <= 0f) break
            cursorY += drawnHeight + 3f
        }

        if (options.includeReviewNotes && notes.isNotEmpty() && cursorY < maxBottomY - 10f) {
            val sortedNotes = notes.sortedBy { it.resolved }
            val maxNotesToShow = if (options.dynamicFlowPagination) sortedNotes.size else 2
            val noteMaxLines = if (options.dynamicFlowPagination) 4 else 1
            for (note in sortedNotes.take(maxNotesToShow)) {
                if (cursorY >= maxBottomY - 10f) break
                val statusLabel = if (note.resolved) "已解决" else "待返修"
                val notePaint = if (note.resolved) paints.noteResolvedPaint else paints.noteOpenPaint
                val noteText = "[$statusLabel · ${note.tag.label}] ${note.comment.trim()}"
                val h = drawWrappedText(
                    canvas = canvas,
                    text = noteText,
                    paint = notePaint,
                    left = textLeft,
                    top = cursorY,
                    width = textWidth,
                    maxLines = noteMaxLines,
                    maxBottomY = maxBottomY
                )
                if (h <= 0f) break
                cursorY += h + 2f
            }
            if (!options.dynamicFlowPagination && sortedNotes.size > maxNotesToShow && cursorY < maxBottomY - 8f) {
                val extra = "另有 ${sortedNotes.size - maxNotesToShow} 条审片批注…"
                drawWrappedText(
                    canvas = canvas,
                    text = extra,
                    paint = paints.promptPaint,
                    left = textLeft,
                    top = cursorY,
                    width = textWidth,
                    maxLines = 1,
                    maxBottomY = maxBottomY
                )
            }
        }
    }

    private fun drawThumbnailOrPlaceholder(
        canvas: Canvas,
        thumbRect: RectF,
        shot: StoryboardShotEntity,
        scaleLabel: String,
        movementLabel: String,
        includeThumbnails: Boolean,
        includeCameraMeta: Boolean,
        paints: PdfPaints
    ) {
        var decodedBitmap: Bitmap? = null
        try {
            if (includeThumbnails) {
                decodedBitmap = decodeThumbnailSafely(
                    shot = shot,
                    reqWidth = thumbRect.width().toInt().coerceAtLeast(64),
                    reqHeight = thumbRect.height().toInt().coerceAtLeast(64)
                )
            }

            val clipPath = Path().apply {
                addRoundRect(thumbRect, 6f, 6f, Path.Direction.CW)
            }
            canvas.save()
            canvas.clipPath(clipPath)
            if (decodedBitmap != null) {
                drawCenterCropBitmap(canvas, decodedBitmap, thumbRect, paints.bitmapPaint)
            } else {
                canvas.drawRect(thumbRect, paints.thumbBgPaint)
                val line1 = "分镜 #${shot.shotIndex}"
                val centerX = thumbRect.centerX()
                val centerY = thumbRect.centerY()
                canvas.drawText(line1, centerX, centerY - 4f, paints.placeholderTitlePaint)
                if (includeCameraMeta) {
                    val line2 = "$scaleLabel / $movementLabel"
                    val ellipsizedLine2 = TextUtils.ellipsize(
                        line2,
                        paints.placeholderSubPaint,
                        (thumbRect.width() - 12f).coerceAtLeast(40f),
                        TextUtils.TruncateAt.END
                    ).toString()
                    canvas.drawText(ellipsizedLine2, centerX, centerY + 12f, paints.placeholderSubPaint)
                }
            }
            canvas.restore()

            canvas.drawRoundRect(thumbRect, 6f, 6f, paints.thumbBorderPaint)
        } finally {
            decodedBitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    private fun decodeThumbnailSafely(
        shot: StoryboardShotEntity,
        reqWidth: Int,
        reqHeight: Int
    ): Bitmap? {
        val imageCandidates = listOf(
            shot.keyframeLocalPath,
            shot.firstFrameUrl,
            shot.lastFrameUrl
        )
        for (rawPath in imageCandidates) {
            val file = resolveReadableLocalFile(rawPath) ?: continue
            val bitmap = decodeBitmapFileSafely(file, reqWidth, reqHeight)
            if (bitmap != null) return bitmap
        }

        val videoCandidates = listOf(
            shot.lipSyncedVideoPath,
            shot.localVideoPath
        )
        for (rawPath in videoCandidates) {
            val file = resolveReadableLocalFile(rawPath) ?: continue
            val frame = extractVideoThumbnailSafely(file)
            if (frame != null) return frame
        }
        return null
    }

    private fun resolveReadableLocalFile(rawPath: String): File? {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) ||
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
        return file.takeIf { it.exists() && it.isFile && it.canRead() && it.length() > 0L }
    }

    private fun decodeBitmapFileSafely(
        file: File,
        reqWidth: Int,
        reqHeight: Int
    ): Bitmap? = runCatching {
        val boundsOpts = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
            return@runCatching null
        }
        var sampleSize = 1
        while (boundsOpts.outWidth / (sampleSize * 2) >= reqWidth &&
            boundsOpts.outHeight / (sampleSize * 2) >= reqHeight
        ) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            ?.takeIf { it.width > 0 && it.height > 0 }
    }.getOrNull()

    private fun extractVideoThumbnailSafely(videoFile: File): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val bmp = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
            bmp?.takeIf { it.width > 0 && it.height > 0 }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun drawCenterCropBitmap(
        canvas: Canvas,
        bitmap: Bitmap,
        dest: RectF,
        paint: Paint
    ) {
        val srcW = bitmap.width.toFloat().coerceAtLeast(1f)
        val srcH = bitmap.height.toFloat().coerceAtLeast(1f)
        val scale = max(dest.width() / srcW, dest.height() / srcH)
        val dx = dest.left + (dest.width() - srcW * scale) * 0.5f
        val dy = dest.top + (dest.height() - srcH * scale) * 0.5f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        canvas.drawBitmap(bitmap, matrix, paint)
    }

    private fun drawWrappedText(
        canvas: Canvas,
        text: String,
        paint: TextPaint,
        left: Float,
        top: Float,
        width: Int,
        maxLines: Int,
        maxBottomY: Float
    ): Float {
        if (text.isBlank() || width <= 0) return 0f
        val availableHeight = (maxBottomY - top).coerceAtLeast(0f)
        if (availableHeight < 8f) return 0f

        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.12f)
            .setIncludePad(false)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setMaxLines(maxLines.coerceAtLeast(1))
            .build()

        val layoutHeight = layout.height.toFloat()
        if (layoutHeight > availableHeight && maxLines > 1) {
            val singleLineLayout = StaticLayout.Builder
                .obtain(text, 0, text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.12f)
                .setIncludePad(false)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setMaxLines(1)
                .build()
            if (singleLineLayout.height.toFloat() > availableHeight) return 0f
            canvas.save()
            canvas.translate(left, top)
            singleLineLayout.draw(canvas)
            canvas.restore()
            return singleLineLayout.height.toFloat()
        } else if (layoutHeight > availableHeight) {
            return 0f
        }

        canvas.save()
        canvas.translate(left, top)
        layout.draw(canvas)
        canvas.restore()
        return layoutHeight
    }

    private fun resolveScaleLabel(scaleName: String): String =
        runCatching { ShotScale.valueOf(scaleName.trim().uppercase()).label }
            .getOrElse { scaleName.trim().ifBlank { "中景" } }

    private fun resolveMovementLabel(movementName: String): String =
        runCatching { CameraMovement.valueOf(movementName.trim().uppercase()).label }
            .getOrElse { movementName.trim().ifBlank { "固定机位" } }

    private fun writePdfAtomically(document: PdfDocument, outputFile: File) {
        val parent = outputFile.parentFile ?: File(".")
        if (!parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent, ".${outputFile.name}.${System.nanoTime()}.tmp")
        var succeeded = false
        try {
            BufferedOutputStream(FileOutputStream(tmpFile), 16_384).use { out ->
                document.writeTo(out)
                out.flush()
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    outputFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    outputFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            succeeded = true
        } finally {
            if (!succeeded && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }


    internal fun writeFallbackPdfAtomically(
        project: DramaProjectEntity,
        episode: EpisodeEntity,
        orderedShots: List<StoryboardShotEntity>,
        pages: List<List<PaginatedShotSlot>>,
        options: StoryboardPdfOptions,
        outputFile: File
    ) {
        val totalPages = pages.size.coerceAtLeast(1)
        val parent = outputFile.parentFile ?: File(".")
        if (!parent.exists()) parent.mkdirs()
        val tmpFile = File(parent, ".${outputFile.name}.${System.nanoTime()}.tmp")
        var succeeded = false
        try {
            val objects = mutableListOf<String>()
            // 1: Catalog, 2: Pages, 3: Standard Type1 Font (/F1 -> Helvetica)
            val fontObjId = 3
            val pageObjIds = (0 until totalPages).map { 4 + it * 2 }
            objects.add("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            val kids = pageObjIds.joinToString(" ") { "$it 0 R" }
            objects.add("2 0 obj\n<< /Type /Pages /Kids [$kids] /Count $totalPages >>\nendobj\n")
            objects.add("$fontObjId 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n")

            for (pIdx in 0 until totalPages) {
                val pageId = 4 + pIdx * 2
                val contentId = pageId + 1
                val pageShots = pages.getOrNull(pIdx).orEmpty().map { it.shot }
                val summary = escapePdfLiteral(
                    "Storyboard Page ${pIdx + 1}/$totalPages - ${project.id} ${episode.id} (${orderedShots.size} shots)"
                )
                val streamBuilder = StringBuilder()
                streamBuilder.append("BT /F1 12 Tf 36 550 Td ($summary) Tj")
                var cursorOffsetY = -20
                for (shot in pageShots) {
                    val parts = buildList {
                        add("Shot #${shot.shotIndex} (${shot.durationSeconds.coerceAtLeast(1)}s)")
                        if (options.includeCameraMeta) {
                            add("${shot.scaleName}/${shot.cameraMovementName}")
                        }
                        if (options.includeDialogue && shot.dialogue.isNotBlank()) {
                            add("D:${shot.dialogue.trim().take(40)}")
                        }
                        if (options.includeNarration && shot.narration.isNotBlank()) {
                            add("N:${shot.narration.trim().take(40)}")
                        }
                        if (options.includeVisualPrompt && shot.visualPrompt.isNotBlank()) {
                            add("V:${shot.visualPrompt.trim().take(40)}")
                        }
                    }
                    val asciiLine = escapePdfLiteral(
                        parts.joinToString(" | ").map { ch -> if (ch.code in 0x20..0x7E) ch else '?' }.joinToString("")
                    )
                    streamBuilder.append(" 0 $cursorOffsetY Td ($asciiLine) Tj")
                    cursorOffsetY = -16
                }
                streamBuilder.append(" ET")
                val stream = streamBuilder.toString()
                val streamBytesLen = stream.toByteArray(Charsets.ISO_8859_1).size
                objects.add(
                    "$pageId 0 obj\n" +
                        "<< /Type /Page /Parent 2 0 R " +
                        "/MediaBox [0 0 $A4_LANDSCAPE_WIDTH_PT $A4_LANDSCAPE_HEIGHT_PT] " +
                        "/Resources << /Font << /F1 $fontObjId 0 R >> >> " +
                        "/Contents $contentId 0 R >>\nendobj\n"
                )
                objects.add("$contentId 0 obj\n<< /Length $streamBytesLen >>\nstream\n$stream\nendstream\nendobj\n")
            }
            val sb = StringBuilder()
            sb.append("%PDF-1.4\n")
            val offsets = mutableListOf<Int>()
            for (obj in objects) {
                offsets.add(sb.toString().toByteArray(Charsets.ISO_8859_1).size)
                sb.append(obj)
            }
            val xrefOffset = sb.toString().toByteArray(Charsets.ISO_8859_1).size
            sb.append("xref\n0 ${objects.size + 1}\n")
            sb.append("0000000000 65535 f \n")
            for (off in offsets) {
                sb.append(String.format(java.util.Locale.US, "%010d 00000 n \n", off))
            }
            sb.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
            tmpFile.writeBytes(sb.toString().toByteArray(Charsets.ISO_8859_1))
            try {
                Files.move(tmpFile.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmpFile.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            succeeded = true
        } finally {
            if (!succeeded && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun escapePdfLiteral(raw: String): String =
        raw.replace("\\", "\\\\")
            .replace("(", "\\(")
            .replace(")", "\\)")

    private data class DetailEntry(
        val text: String,
        val paint: TextPaint,
        val maxLines: Int
    )

    private class PdfPaints {
        val headerTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 13.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val headerMetaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 10.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val headerSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_MUTED
            textSize = 9.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_DIVIDER
            strokeWidth = 1f
            style = Paint.Style.STROKE
        }
        val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_CARD_BG
            style = Paint.Style.FILL
        }
        val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_CARD_BORDER
            strokeWidth = 1f
            style = Paint.Style.STROKE
        }
        val thumbBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_THUMB_BG
            style = Paint.Style.FILL
        }
        val thumbBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_THUMB_BORDER
            strokeWidth = 0.8f
            style = Paint.Style.STROKE
        }
        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val placeholderTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 11f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val placeholderSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 9f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BADGE_BG
            style = Paint.Style.FILL
        }
        val badgeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_ACCENT
            textSize = 9.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val shotMetaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 9.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 9.2f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val promptPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_MUTED
            textSize = 8.6f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val noteOpenPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_NOTE_OPEN
            textSize = 8.6f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val noteResolvedPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_NOTE_RESOLVED
            textSize = 8.6f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
    }
}
