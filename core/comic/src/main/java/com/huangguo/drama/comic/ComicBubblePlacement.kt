package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.media.FaceDetector
import com.huangguo.drama.comic.ComicLayoutEngine.PanelRectF
import com.huangguo.drama.domain.model.NormalizedMaskBox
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
                result[panel.id] = place(
                    panel.bubbles, width, height, faces, density, skin,
                    allowGutterFallback = true
                )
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
     * 针对韩漫/顶通厚涂柔和肤质的肤色惩罚热力图（兼顾暖光日常与 `DARK_ROOM_RIM` 暗室冷青蓝逆光肤色）：
     * 避免原对比度避让算法误把光滑脸颊、肩颈与胸腹皮肤判为“低细节干净留白区”而贴上气泡。
     */
    fun skinToneMap(pixels: IntArray, w: Int, h: Int): FloatArray {
        val map = FloatArray(GRID * GRID)
        val counts = IntArray(map.size)
        for (y in 0 until h) for (x in 0 until w) {
            val p = pixels[y * w + x]
            val r = (p shr 16) and 255
            val g = (p shr 8) and 255
            val b = p and 255
            val delta = r - b
            val isWarmSkin = r >= 145 && g >= 100 && b >= 75 && r > g && g >= b && delta in 18..110
            val weight = if (isWarmSkin) {
                1f
            } else {
                // 暗室冷光/月光逆光（DARK_ROOM_RIM）下偏冷偏暗的韩漫肤色兜底判定
                val luma = 0.299f * r + 0.587f * g + 0.114f * b
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val sat = if (maxC > 0) (maxC - minC).toFloat() / maxC.toFloat() else 0f
                val isCoolRimSkin = luma in 52f..178f &&
                    r >= 58 && g >= 50 && b >= 52 &&
                    (r - g) in -10..42 &&
                    abs(r - b) <= 58 &&
                    sat in 0.06f..0.40f &&
                    (r >= b - 24)
                if (isCoolRimSkin) 0.72f else 0f
            }
            val cell = (y * GRID / h) * GRID + x * GRID / w
            if (weight > 0f) map[cell] += weight
            counts[cell]++
        }
        return FloatArray(map.size) { map[it] / max(1, counts[it]) }
    }

    /**
     * 检测图像中主人物头部/人脸归一化框：
     * 优先使用 Android FaceDetector；对韩漫厚涂检出为 0 时回退至上半幅暖肤色聚类质心。
     */
    fun detectPrimaryFaceBox(imageFile: File): NormalizedMaskBox? {
        if (!imageFile.isFile || imageFile.length() == 0L) return null
        val src = ComicExporter.decodeBitmapSafely(imageFile, 384, 384) ?: return null
        return try {
            detectPrimaryFaceBox(src)
        } finally {
            if (!src.isRecycled) src.recycle()
        }
    }

    fun detectPrimaryFaceBox(source: Bitmap): NormalizedMaskBox? {
        if (source.width < 32 || source.height < 32) return null
        val scale = min(1f, 384f / max(source.width, source.height))
        val w = (source.width * scale).roundToInt().coerceAtLeast(2) and -2
        val h = (source.height * scale).roundToInt().coerceAtLeast(2)
        val sample = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        return try {
            Canvas(sample).drawBitmap(
                source,
                android.graphics.Rect(0, 0, source.width, source.height),
                android.graphics.Rect(0, 0, w, h),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
            val detected = detectFaces(sample).maxByOrNull { it.width * it.height }
            if (detected != null) {
                return NormalizedMaskBox(
                    left = detected.left.coerceIn(0f, 0.92f),
                    top = detected.top.coerceIn(0f, 0.92f),
                    right = detected.right.coerceIn((detected.left + 0.08f).coerceAtMost(1f), 1f),
                    bottom = detected.bottom.coerceIn((detected.top + 0.08f).coerceAtMost(1f), 1f)
                )
            }
            // 韩漫厚涂兜底：仅在 0..65% 上半幅寻找高肤色聚集区质心作为近似头部框
            val pixels = IntArray(w * h)
            sample.getPixels(pixels, 0, w, 0, 0, w, h)
            val skin = skinToneMap(pixels, w, h)
            detectUpperSkinClusterBox(skin)
        } catch (_: RuntimeException) {
            null
        } catch (_: LinkageError) {
            null
        } finally {
            if (!sample.isRecycled) sample.recycle()
        }
    }

    /**
     * 根据 24x24 肤色热力图定位上半幅主人物头部簇（纯函数，便于单测）：
     * 使用连通域拆分避免双人紧贴或大面积肩颈/胸背露肤把质心拉偏到胸口或两人正中间，
     * 并对纵长连体肤色块自动截断聚焦至上方头部核心区。
     */
    fun detectUpperSkinClusterBox(skinMap: FloatArray): NormalizedMaskBox? {
        if (skinMap.size != GRID * GRID) return null
        val maxRow = (GRID * 0.62f).toInt().coerceAtLeast(1)
        val visited = BooleanArray(maxRow * GRID)
        data class Cluster(
            val sumW: Float,
            val cx: Float,
            val cy: Float,
            val minX: Int,
            val maxX: Int,
            val minY: Int,
            val maxY: Int,
            val varX: Float,
            val varY: Float
        )
        val clusters = mutableListOf<Cluster>()
        val queueX = IntArray(maxRow * GRID)
        val queueY = IntArray(maxRow * GRID)

        for (sy in 0 until maxRow) {
            for (sx in 0 until GRID) {
                val startIdx = sy * GRID + sx
                if (visited[startIdx] || skinMap[startIdx] < 0.40f) continue
                var head = 0
                var tail = 0
                queueX[tail] = sx; queueY[tail] = sy; tail++
                visited[startIdx] = true

                var sumW = 0f; var sumX = 0f; var sumY = 0f
                var minX = sx; var maxX = sx; var minY = sy; var maxY = sy
                val cells = mutableListOf<Pair<Int, Int>>()
                while (head < tail) {
                    val x = queueX[head]; val y = queueY[head]; head++
                    val v = skinMap[y * GRID + x]
                    sumW += v
                    sumX += (x + 0.5f) / GRID * v
                    sumY += (y + 0.5f) / GRID * v
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    cells += x to y
                    // 4-connected neighbors
                    if (x > 0 && !visited[y * GRID + x - 1] && skinMap[y * GRID + x - 1] >= 0.40f) {
                        visited[y * GRID + x - 1] = true; queueX[tail] = x - 1; queueY[tail] = y; tail++
                    }
                    if (x + 1 < GRID && !visited[y * GRID + x + 1] && skinMap[y * GRID + x + 1] >= 0.40f) {
                        visited[y * GRID + x + 1] = true; queueX[tail] = x + 1; queueY[tail] = y; tail++
                    }
                    if (y > 0 && !visited[(y - 1) * GRID + x] && skinMap[(y - 1) * GRID + x] >= 0.40f) {
                        visited[(y - 1) * GRID + x] = true; queueX[tail] = x; queueY[tail] = y - 1; tail++
                    }
                    if (y + 1 < maxRow && !visited[(y + 1) * GRID + x] && skinMap[(y + 1) * GRID + x] >= 0.40f) {
                        visited[(y + 1) * GRID + x] = true; queueX[tail] = x; queueY[tail] = y + 1; tail++
                    }
                }
                if (sumW < 2.2f) continue
                val cx = sumX / sumW
                val cy = sumY / sumW
                var varX = 0f; var varY = 0f
                for ((cxCell, cyCell) in cells) {
                    val v = skinMap[cyCell * GRID + cxCell]
                    val dx = (cxCell + 0.5f) / GRID - cx
                    val dy = (cyCell + 0.5f) / GRID - cy
                    varX += dx * dx * v
                    varY += dy * dy * v
                }
                clusters += Cluster(sumW, cx, cy, minX, maxX, minY, maxY, varX / sumW, varY / sumW)
            }
        }
        val best = clusters.maxByOrNull { c ->
            val topBias = (1.05f - c.cy * 0.65f).coerceAtLeast(0.25f)
            val widthNorm = (c.maxX - c.minX + 1).toFloat() / GRID
            val heightNorm = (c.maxY - c.minY + 1).toFloat() / GRID
            // Penalize huge horizontally merged two-body blobs so we lock onto a crisp head cluster.
            val compactnessPenalty = if (widthNorm > 0.55f) 0.55f else 1.0f
            val torsoPenalty = if (c.minY > (GRID * 0.35f).toInt() && heightNorm > 0.20f) 0.6f else 1.0f
            kotlin.math.min(c.sumW, 18f) * topBias * compactnessPenalty * torsoPenalty
        } ?: return null

        val boxLeftRaw = best.minX.toFloat() / GRID
        val boxRightRaw = (best.maxX + 1).toFloat() / GRID
        val boxTopRaw = best.minY.toFloat() / GRID
        val boxBottomRaw = (best.maxY + 1).toFloat() / GRID
        val widthNorm = boxRightRaw - boxLeftRaw
        val heightNorm = boxBottomRaw - boxTopRaw
        // If a face seamlessly merges into bare neck/chest/torso below, crop to the upper head core.
        val targetBottom = if (heightNorm > 0.32f || boxBottomRaw > 0.50f) {
            (boxTopRaw + heightNorm.coerceAtMost(0.28f)).coerceAtLeast(boxTopRaw + 0.14f)
        } else {
            boxBottomRaw
        }
        val centerX = if (widthNorm > 0.52f) {
            // Merged dual-character shoulder/torso region: use variance-clamped focus around cluster top centroid.
            best.cx
        } else {
            (boxLeftRaw + boxRightRaw) * 0.5f
        }
        val rx = (kotlin.math.sqrt(best.varX) * 1.45f).coerceIn(0.12f, 0.26f)
        val halfSpanX = if (widthNorm > 0.52f) rx else (widthNorm * 0.56f).coerceIn(0.12f, 0.28f)
        val l = (centerX - halfSpanX).coerceIn(0f, 0.84f)
        val t = (boxTopRaw - 0.02f).coerceIn(0f, 0.84f)
        val r = (centerX + halfSpanX).coerceIn((l + 0.14f).coerceAtMost(1f), 1f)
        val b = (targetBottom + 0.02f).coerceIn((t + 0.14f).coerceAtMost(1f), 1f)
        return NormalizedMaskBox(l, t, r, b)
    }

    /**
     * 脱卸/半褪镜头动态裁剪纯头部肖像 PNG，供 ComfyUI 与云端图床非直传路径共用，阻断全身穿衣定妆照泄露。
     */
    fun cropCharacterHeadPortrait(sourceFile: File, outputDir: File): File? = runCatching {
        if (!sourceFile.isFile || sourceFile.length() == 0L) return@runCatching null
        val opts = android.graphics.BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val src = android.graphics.BitmapFactory.decodeFile(sourceFile.absolutePath, opts) ?: return@runCatching null
        try {
            if (src.width < 64 || src.height < 64) return@runCatching null
            val detected = detectPrimaryFaceBox(src)
            val (left, top, cropW, cropH) = if (detected != null) {
                val fw = (detected.right - detected.left) * src.width
                val fh = (detected.bottom - detected.top) * src.height
                val l = (detected.left * src.width - fw * 0.28f).toInt().coerceIn(0, src.width - 32)
                val t = (detected.top * src.height - fh * 0.35f).toInt().coerceIn(0, src.height - 32)
                val r = (detected.right * src.width + fw * 0.28f).toInt().coerceIn(l + 32, src.width)
                val b = (detected.bottom * src.height + fh * 0.20f).toInt().coerceIn(t + 32, src.height)
                listOf(l, t, r - l, b - t)
            } else if (src.width.toFloat() / src.height.toFloat() >= 1.55f) {
                // 16:9 多视图定妆表（正面/侧面/背面/特写）回退时裁切最左侧正面视图头部，避免跨视图截断。
                val cw = (src.width * 0.28f).toInt().coerceIn(32, src.width)
                val ch = (src.height * 0.40f).toInt().coerceIn(32, src.height)
                listOf(0, 0, cw, ch)
            } else {
                val cw = (src.width * 0.70f).toInt().coerceIn(32, src.width)
                val ch = (src.height * 0.42f).toInt().coerceIn(32, src.height)
                listOf(((src.width - cw) / 2).coerceAtLeast(0), 0, cw, ch)
            }
            val cropped = Bitmap.createBitmap(src, left, top, cropW, cropH)
            try {
                outputDir.mkdirs()
                val out = File.createTempFile(".head_crop_", ".png", outputDir)
                out.outputStream().use { fos -> cropped.compress(Bitmap.CompressFormat.PNG, 95, fos) }
                out
            } finally {
                if (cropped !== src && !cropped.isRecycled) cropped.recycle()
            }
        } finally {
            if (!src.isRecycled) src.recycle()
        }
    }.getOrNull()

    /** 将归一化语义修图框导出为匹配原图尺寸的透明底红色选区 PNG 遮罩。 */
    fun renderSemanticMaskPng(imageFile: File, box: NormalizedMaskBox, outputFile: File): Boolean = runCatching {
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(imageFile.absolutePath, opts)
        val srcW = opts.outWidth
        val srcH = opts.outHeight
        if (srcW <= 0 || srcH <= 0) return@runCatching false
        val maxSide = max(srcW, srcH)
        val scale = if (maxSide > 2048) 2048f / maxSide.toFloat() else 1f
        val w = (srcW * scale).toInt().coerceIn(64, 2048)
        val h = (srcH * scale).toInt().coerceIn(64, 2048)
        val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val bounds = box.toPixelBounds(w, h)
            val canvas = Canvas(mask)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.argb(255, 255, 0, 0)
                style = Paint.Style.FILL
            }
            val rx = ((bounds[2] - bounds[0]) * 0.18f).coerceAtLeast(8f)
            val ry = ((bounds[3] - bounds[1]) * 0.18f).coerceAtLeast(8f)
            canvas.drawRoundRect(
                android.graphics.RectF(bounds[0].toFloat(), bounds[1].toFloat(), bounds[2].toFloat(), bounds[3].toFloat()),
                rx, ry, paint
            )
            val parent = outputFile.parentFile ?: return@runCatching false
            parent.mkdirs()
            val tmp = File.createTempFile(".semantic_mask_", ".tmp", parent)
            val ok = try {
                tmp.outputStream().use { mask.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } catch (_: Exception) {
                false
            }
            if (ok && tmp.isFile && tmp.length() > 0L) {
                com.huangguo.drama.media.moveFileAtomically(tmp, outputFile)
                true
            } else {
                runCatching { tmp.delete() }
                false
            }
        } finally {
            if (!mask.isRecycled) mask.recycle()
        }
    }.getOrDefault(false)

    /** 计算肤色高占比区域比例（用于判断大面积露肤特写格是否建议自动外移至留白带）。 */
    internal fun computeSkinCoverage(skinPenalty: FloatArray): Float {
        if (skinPenalty.isEmpty()) return 0f
        return skinPenalty.count { it >= 0.45f }.toFloat() / skinPenalty.size.toFloat()
    }

    /** Face boxes are normalized to the visible crop. Keep the real collision solver as final authority. */
    fun place(
        bubbles: List<ComicSpeechBubble>,
        width: Float,
        height: Float,
        faces: List<PanelRectF>,
        detail: FloatArray = FloatArray(GRID * GRID),
        skinPenalty: FloatArray = FloatArray(GRID * GRID),
        allowGutterFallback: Boolean = false
    ): List<ComicSpeechBubble> {
        require(width > 0 && height > 0 && detail.size == GRID * GRID && skinPenalty.size == GRID * GRID)
        val rects = ComicLayoutEngine.resolveBubbleRects(bubbles, width, height)
        fun normalized(r: PanelRectF) = PanelRectF(r.left / width, r.top / height, r.right / width, r.bottom / height)
        val occupied = bubbles.indices.filterNot { movable(bubbles[it]) }.map { normalized(rects[it]) }.toMutableList()
        val gap = (height * 0.016f).coerceIn(6f, 18f)
        val padX = (width * 0.035f).coerceIn(8f, 32f) / width
        val padY = (height * 0.035f).coerceIn(8f, 32f) / height
        val skinCoverage = computeSkinCoverage(skinPenalty)
        val usePortraitCenterPrior = faces.isEmpty() && skinCoverage >= 0.12f
        val shouldOffloadToGutter = allowGutterFallback && skinCoverage >= 0.42f
        val totalOffloadable = if (shouldOffloadToGutter) {
            bubbles.count { b ->
                movable(b) &&
                    b.placementZone == ComicBubblePlacementZone.IN_PANEL &&
                    b.targetSubPanel != ComicBubbleSubPanel.SECONDARY &&
                    b.type != ComicBubbleType.NARRATION
            }
        } else 0
        val aboveQuota = if (totalOffloadable >= 2) totalOffloadable / 2 else 0
        var offloadedCount = 0
        return bubbles.mapIndexed { i, bubble ->
            if (!movable(bubble)) return@mapIndexed bubble
            // 已经显式绑定留白带或副格的气泡保持原意图，不强制拉回格内覆盖人物。
            if (bubble.placementZone != ComicBubblePlacementZone.IN_PANEL ||
                bubble.targetSubPanel == ComicBubbleSubPanel.SECONDARY) {
                return@mapIndexed bubble
            }
            if (shouldOffloadToGutter && bubble.type != ComicBubbleType.NARRATION) {
                // 按从上到下的阅读顺序分配留白带：前半入上留白，后半入下留白（单条气泡默认放下方承接画面）。
                val zone = if (offloadedCount < aboveQuota) {
                    ComicBubblePlacementZone.GUTTER_ABOVE
                } else {
                    ComicBubblePlacementZone.GUTTER_BELOW
                }
                offloadedCount++
                return@mapIndexed bubble.copy(
                    placementZone = zone,
                    anchor = if (zone == ComicBubblePlacementZone.GUTTER_ABOVE) ComicBubbleAnchor.GUTTER_TOP else ComicBubbleAnchor.GUTTER_BOTTOM
                )
            }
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
                // Android FaceDetector 对韩漫厚涂检出率偏低时，增加中央上半部肖像热区软惩罚。
                if (usePortraitCenterPrior) {
                    val portraitOverlap = max(0f, min(rect.right, 0.74f) - max(rect.left, 0.26f)) *
                        max(0f, min(rect.bottom, 0.52f) - max(rect.top, 0.14f))
                    if (portraitOverlap > 0f) cost += 18f + 42f * portraitOverlap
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
                cost += 10f * busy / max(1, cells) + 28f * skin / max(1, cells)
                if (cost < lowest) { best = rect; lowest = cost }
            }
            occupied += best
            bubble.copy(anchor = ComicBubbleAnchor.CUSTOM, normalizedX = best.centerX, normalizedY = best.centerY)
        }
    }
}
