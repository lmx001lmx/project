package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater

@kotlinx.serialization.Serializable
enum class ComicRegionEditMode(val label: String) {
    MASK_NATIVE("蒙版原生编辑"),
    REFERENCE_REDRAW("参考重绘")
}

@kotlinx.serialization.Serializable
data class ComicRegionEditReport(
    val mode: ComicRegionEditMode,
    val maskNativeSupported: Boolean = false,
    val compositeApplied: Boolean = false,
    val outsideMaskPreserved: Boolean = false,
    val fullFrameRefinement: Boolean = false,
    val maskedPixelRatio: Float = 0f,
    val message: String = "",
    val succeeded: Boolean = true
)

data class ComicRegionCompositeResult(
    val applied: Boolean,
    val outsideMaskPreserved: Boolean,
    val fullFrameRefinement: Boolean,
    val maskedPixelRatio: Float,
    val reason: String = ""
)

/**
 * Cross-platform mask alignment and outside-mask pixel compositing for comic region edits.
 * Uses Android Bitmap when available and falls back to desktop ImageIO via reflection so plain
 * JVM tests can verify mask coordinates and preserved pixels without Robolectric.
 */
object ComicRegionMaskCompositor {
    private const val MAX_SIDE = 8192
    private const val MAX_PIXELS = 12_000_000L
    // A single 4K input can be converted in strips without lifting the multi-image edit limit.
    private const val MAX_CONVERSION_PIXELS = 4096L * 4096
    private const val FULL_BITMAP_PIXELS = 2_000_000L

    private interface PixelSource : AutoCloseable {
        val width: Int
        val height: Int
        fun readRow(y: Int, dst: IntArray)
    }

    private class RegionSource(
        private val decoder: BitmapRegionDecoder,
        override val width: Int,
        override val height: Int
    ) : PixelSource {
        private var stripe: Bitmap? = null
        private var top = -1
        private val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }

        override fun readRow(y: Int, dst: IntArray) {
            val start = y / 128 * 128
            if (start != top) {
                stripe?.recycle()
                stripe = null
                stripe = checkNotNull(decoder.decodeRegion(Rect(0, start, width, minOf(start + 128, height)), options)) {
                    "无法读取局部重绘图像"
                }
                top = start
            }
            checkNotNull(stripe).getPixels(dst, 0, width, 0, y - top, width, 1)
        }

        override fun close() {
            stripe?.recycle()
            decoder.recycle()
        }
    }

    private class AndroidBitmapSource(
        val bitmap: Bitmap,
        override val width: Int,
        override val height: Int
    ) : PixelSource {
        override fun readRow(y: Int, dst: IntArray) {
            bitmap.getPixels(dst, 0, width, 0, y, width, 1)
        }

        override fun close() {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private class ImageIoSource(
        private val image: Any,
        private val getRgb: java.lang.reflect.Method,
        override val width: Int,
        override val height: Int
    ) : PixelSource {
        override fun readRow(y: Int, dst: IntArray) {
            getRgb.invoke(image, 0, y, width, 1, dst, 0, width)
        }

        override fun close() = Unit
    }

    /**
     * Returns the painted/selected ratio of [maskFile], or null when the mask cannot be decoded.
     * A ratio of 0f means no selection was painted (full-frame refinement).
     */
    fun maskSelectionRatio(maskFile: File): Float? {
        if (!maskFile.isFile || maskFile.length() <= 0L) return null
        val mask = openPixelSource(maskFile) ?: return null
        return mask.use { source ->
            val total = source.width.toLong() * source.height.toLong()
            if (total <= 0L) return@use null
            val row = IntArray(source.width)
            var selected = 0L
            for (y in 0 until source.height) {
                source.readRow(y, row)
                for (x in 0 until source.width) {
                    if (isMaskSelected(row[x])) selected++
                }
            }
            selected.toDouble().toFloat() / total.toDouble().toFloat()
        }
    }

    /**
     * Composites [generatedFile] inside the mask with [originalFile] outside the mask, aligned and
     * resized to the original image dimensions, then writes the result to [outputFile].
     */
    fun composite(
        originalFile: File,
        generatedFile: File,
        maskFile: File,
        outputFile: File
    ): ComicRegionCompositeResult {
        val original = openPixelSource(originalFile, mutableAndroid = true)
            ?: return failed("无法解码原图，未执行选区外像素合成")
        return original.use { orig ->
            val generated = openPixelSource(generatedFile)
                ?: return@use failed("无法解码重绘结果，未执行选区外像素合成")
            generated.use { gen ->
                val mask = openPixelSource(maskFile)
                    ?: return@use failed("无法解码涂抹蒙版，未执行选区外像素合成")
                mask.use { msk ->
                    compositeStreaming(orig, gen, msk, outputFile)
                }
            }
        }
    }

    /**
     * 低内存（单 `ByteArray` + 行级滑窗缓冲）可分离内羽化蒙版：
     * - 相比 3 份全尺寸 `FloatArray`（2K 竖图约 75 MB），堆内存峰值降至 1/12；
     * - 按半径自适应保护细窄遮罩（眼睛/嘴唇/手指）：半径上限保守且对距外边界 >= r 的核区域强制锁定 `alpha = 255`，
     *   消除 `gpt-image-2.6-sunburst` 原生遮罩编辑下细窄选区中心半透明重影。
     * - 小于 64px 的微图（如单元测试夹具）自动跳过羽化保持像素精确。
     */
    private fun buildFeatheredMaskAlpha(
        mask: PixelSource,
        targetWidth: Int,
        targetHeight: Int,
        featherRadiusPx: Int = if (minOf(targetWidth, targetHeight) < 64) 0 else (minOf(targetWidth, targetHeight) / 140).coerceIn(2, 8)
    ): Pair<ByteArray, Long> {
        val totalLong = targetWidth.toLong() * targetHeight.toLong()
        require(totalLong in 1L..MAX_PIXELS) { "遮罩目标尺寸越界：${targetWidth}x${targetHeight}" }
        val total = totalLong.toInt()
        val alpha = ByteArray(total)
        val maskRow = IntArray(mask.width)
        var lastMaskY = -1
        var rawSelectedCount = 0L
        for (y in 0 until targetHeight) {
            val sy = mapCoord(y, targetHeight, mask.height)
            if (sy != lastMaskY) {
                mask.readRow(sy, maskRow)
                lastMaskY = sy
            }
            val rowOff = y * targetWidth
            for (x in 0 until targetWidth) {
                val sx = mapCoord(x, targetWidth, mask.width)
                if (isMaskSelected(maskRow[sx])) {
                    alpha[rowOff + x] = 255.toByte()
                    rawSelectedCount++
                }
            }
        }
        val r = featherRadiusPx.coerceIn(0, 10)
        if (r == 0 || rawSelectedCount == 0L) return alpha to rawSelectedCount

        // Distance-to-boundary inward ramp (4-neighbor Chamfer-like 2-pass over single ByteArray):
        // preserves 255 solid core for narrow masks while feathering outer edges smoothly.
        val inf = (r + 1).coerceAtMost(127)
        val dist = ByteArray(total) { i -> if (alpha[i] != 0.toByte()) inf.toByte() else 0 }
        // Forward pass
        for (y in 0 until targetHeight) {
            val off = y * targetWidth
            for (x in 0 until targetWidth) {
                val idx = off + x
                val cur = dist[idx].toInt()
                if (cur == 0) continue
                var best = cur
                if (x > 0) {
                    val left = dist[idx - 1].toInt() + 1
                    if (left < best) best = left
                }
                if (y > 0) {
                    val up = dist[idx - targetWidth].toInt() + 1
                    if (up < best) best = up
                }
                dist[idx] = best.coerceAtMost(inf).toByte()
            }
        }
        // Backward pass + detect narrow local max so eye/lip/finger centers stay solid opaque (255)
        var maxDistInMask = 1
        for (y in targetHeight - 1 downTo 0) {
            val off = y * targetWidth
            for (x in targetWidth - 1 downTo 0) {
                val idx = off + x
                val cur = dist[idx].toInt()
                if (cur == 0) continue
                var best = cur
                if (x + 1 < targetWidth) {
                    val right = dist[idx + 1].toInt() + 1
                    if (right < best) best = right
                }
                if (y + 1 < targetHeight) {
                    val down = dist[idx + targetWidth].toInt() + 1
                    if (down < best) best = down
                }
                dist[idx] = best.coerceAtMost(inf).toByte()
                if (best > maxDistInMask) maxDistInMask = best
            }
        }
        val effectiveRamp = maxDistInMask.coerceIn(1, r).toFloat()
        for (i in 0 until total) {
            val d = dist[i].toInt()
            if (d == 0) {
                alpha[i] = 0
            } else if (d >= effectiveRamp || (maxDistInMask <= 3 && d >= maxDistInMask)) {
                alpha[i] = 255.toByte()
            } else {
                // Smoothstep curve for natural skin/edge blend without erasing narrow mask cores
                val t = (d.toFloat() / effectiveRamp).coerceIn(0f, 1f)
                val smooth = t * t * (3f - 2f * t)
                alpha[i] = (smooth * 255f).toInt().coerceIn(1, 255).toByte()
            }
        }
        return alpha to rawSelectedCount
    }

    fun blendArgbWithAlpha(orig: Int, edited: Int, alpha: Float): Int {
        val a = alpha.coerceIn(0f, 1f)
        if (a <= 0.004f) return orig
        val editedA = (edited ushr 24) and 0xFF
        if (editedA <= 8) return orig
        val effA = a * (editedA / 255f)
        if (effA >= 0.996f) return edited
        val inv = 1f - effA
        val origA = (orig ushr 24) and 0xFF
        val outA = (origA * inv + 255f * effA).toInt().coerceIn(0, 255)
        val outR = (((orig ushr 16) and 0xFF) * inv + ((edited ushr 16) and 0xFF) * effA).toInt().coerceIn(0, 255)
        val outG = (((orig ushr 8) and 0xFF) * inv + ((edited ushr 8) and 0xFF) * effA).toInt().coerceIn(0, 255)
        val outB = ((orig and 0xFF) * inv + (edited and 0xFF) * effA).toInt().coerceIn(0, 255)
        return (outA shl 24) or (outR shl 16) or (outG shl 8) or outB
    }

    private fun compositeStreaming(
        original: PixelSource,
        generated: PixelSource,
        mask: PixelSource,
        outputFile: File
    ): ComicRegionCompositeResult {
        val width = original.width
        val height = original.height
        val total = width.toLong() * height.toLong()
        val origRow = IntArray(width)
        val genRow = IntArray(generated.width)
        var lastGenY = -1
        val (featheredAlpha, selectedCount) = buildFeatheredMaskAlpha(mask, width, height)

        if (original is AndroidBitmapSource && original.bitmap.isMutable) {
            if (selectedCount == 0L) {
                return ComicRegionCompositeResult(
                    applied = false,
                    outsideMaskPreserved = false,
                    fullFrameRefinement = true,
                    maskedPixelRatio = 0f,
                    reason = "未检测到有效涂抹选区，按整图重绘处理"
                )
            }
            for (y in 0 until height) {
                val rowOff = y * width
                var rowModified = false
                for (x in 0 until width) {
                    val alpha = (featheredAlpha[rowOff + x].toInt() and 0xFF) / 255f
                    if (alpha > 0.004f) {
                        if (!rowModified) {
                            original.readRow(y, origRow)
                            rowModified = true
                        }
                        val gy = mapCoord(y, height, generated.height)
                        if (gy != lastGenY) {
                            generated.readRow(gy, genRow)
                            lastGenY = gy
                        }
                        val gx = mapCoord(x, width, generated.width)
                        origRow[x] = blendArgbWithAlpha(origRow[x], genRow[gx], alpha)
                    }
                }
                if (rowModified) {
                    original.bitmap.setPixels(origRow, 0, width, 0, y, width, 1)
                }
            }
            val ratio = if (total > 0L) selectedCount.toDouble().toFloat() / total.toDouble().toFloat() else 0f
            return try {
                writeBitmapPngAtomically(outputFile, original.bitmap)
                ComicRegionCompositeResult(
                    applied = true,
                    outsideMaskPreserved = true,
                    fullFrameRefinement = false,
                    maskedPixelRatio = ratio,
                    reason = "已按羽化蒙版在本地柔边合成，选区外像素保持原图"
                )
            } catch (error: Exception) {
                failed("写入选区合成结果失败：${error.message.orEmpty().take(80)}")
            }
        }

        if (selectedCount == 0L) {
            return ComicRegionCompositeResult(
                applied = false,
                outsideMaskPreserved = false,
                fullFrameRefinement = true,
                maskedPixelRatio = 0f,
                reason = "未检测到有效涂抹选区，按整图重绘处理"
            )
        }
        return try {
            val wrote = writePngStreamAtomically(outputFile, width, height) { y, rowBytes ->
                original.readRow(y, origRow)
                val rowOff = y * width
                rowBytes[0] = 0
                var cursor = 1
                for (x in 0 until width) {
                    val originalPixel = origRow[x]
                    val alpha = (featheredAlpha[rowOff + x].toInt() and 0xFF) / 255f
                    val outPixel = if (alpha > 0.004f) {
                        val gy = mapCoord(y, height, generated.height)
                        if (gy != lastGenY) {
                            generated.readRow(gy, genRow)
                            lastGenY = gy
                        }
                        val gx = mapCoord(x, width, generated.width)
                        blendArgbWithAlpha(originalPixel, genRow[gx], alpha)
                    } else {
                        originalPixel
                    }
                    rowBytes[cursor++] = ((outPixel ushr 16) and 0xFF).toByte()
                    rowBytes[cursor++] = ((outPixel ushr 8) and 0xFF).toByte()
                    rowBytes[cursor++] = (outPixel and 0xFF).toByte()
                    rowBytes[cursor++] = ((outPixel ushr 24) and 0xFF).toByte()
                }
            }

            val ratio = if (total > 0L) selectedCount.toDouble().toFloat() / total.toDouble().toFloat() else 0f
            ComicRegionCompositeResult(
                applied = true,
                outsideMaskPreserved = true,
                fullFrameRefinement = false,
                maskedPixelRatio = ratio,
                reason = "已按蒙版在本地合成，选区外像素保持原图"
            )
        } catch (error: Exception) {
            failed("写入选区合成结果失败：${error.message.orEmpty().take(80)}")
        }
    }

    /** Staging and comic checkpoint files are PNG by contract. Decode other formats a stripe at a time. */
    fun convertToPng(input: File, output: File): Boolean {
        val source = openPixelSource(input, maxPixels = MAX_CONVERSION_PIXELS) ?: return false
        return source.use {
            val row = IntArray(it.width)
            writePngStreamAtomically(output, it.width, it.height) { y, bytes ->
                it.readRow(y, row)
                bytes[0] = 0
                var cursor = 1
                for (pixel in row) {
                    bytes[cursor++] = (pixel ushr 16).toByte()
                    bytes[cursor++] = (pixel ushr 8).toByte()
                    bytes[cursor++] = pixel.toByte()
                    bytes[cursor++] = (pixel ushr 24).toByte()
                }
            }
        }
    }

    /**
     * Builds an OpenAI `/images/edits` compatible mask: transparent pixels mark editable regions,
     * opaque pixels preserve the original image, sized to match the original image exactly.
     * Returns null when the files cannot be decoded or normalized.
     */
    fun prepareOpenAiMask(originalFile: File, maskFile: File, outputFile: File): File? =
        prepareMask(originalFile, maskFile, outputFile, reference = false)

    fun prepareReferenceMask(originalFile: File, maskFile: File, outputFile: File): File? =
        prepareMask(originalFile, maskFile, outputFile, reference = true)

    private fun prepareMask(originalFile: File, maskFile: File, outputFile: File, reference: Boolean): File? {
        val (dstWidth, dstHeight) = readImageDimensions(originalFile) ?: return null
        val mask = openPixelSource(maskFile) ?: return null
        return mask.use { msk ->
            val maskRow = IntArray(msk.width)
            var lastMaskY = -1
            if (!reference && dstWidth.toLong() * dstHeight <= FULL_BITMAP_PIXELS &&
                tryWriteAndroidOpenAiMask(dstWidth, dstHeight, msk, maskRow, outputFile)) {
                return@use outputFile
            }
            try {
                writePngStreamAtomically(outputFile, dstWidth, dstHeight) { y, rowBytes ->
                    val sy = mapCoord(y, dstHeight, msk.height)
                    if (sy != lastMaskY) {
                        msk.readRow(sy, maskRow)
                        lastMaskY = sy
                    }
                    rowBytes[0] = 0
                    var cursor = 1
                    for (x in 0 until dstWidth) {
                        val sx = mapCoord(x, dstWidth, msk.width)
                        val selected = isMaskSelected(maskRow[sx])
                        val color = if (reference && selected) 0xFF.toByte() else 0.toByte()
                        rowBytes[cursor++] = color
                        rowBytes[cursor++] = color
                        rowBytes[cursor++] = color
                        rowBytes[cursor++] = if (!reference && selected) 0.toByte() else 0xFF.toByte()
                    }
                }
                outputFile
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun tryWriteAndroidOpenAiMask(
        dstWidth: Int,
        dstHeight: Int,
        mask: PixelSource,
        maskRow: IntArray,
        outputFile: File
    ): Boolean {
        val bitmap = try {
            Bitmap.createBitmap(dstWidth, dstHeight, Bitmap.Config.ARGB_8888) ?: return false
        } catch (_: Throwable) {
            return false
        }
        val srcBitmap = (mask as? AndroidBitmapSource)?.bitmap?.takeIf { !it.isRecycled }
        val scaledMask = if (srcBitmap != null) {
            runCatching {
                if (srcBitmap.width == dstWidth && srcBitmap.height == dstHeight) srcBitmap
                else Bitmap.createScaledBitmap(srcBitmap, dstWidth, dstHeight, true)
            }.getOrNull()
        } else null
        val ownsScaled = scaledMask != null && scaledMask !== srcBitmap
        return try {
            val outRow = IntArray(dstWidth)
            if (scaledMask != null) {
                val srcRow = IntArray(dstWidth)
                for (y in 0 until dstHeight) {
                    scaledMask.getPixels(srcRow, 0, dstWidth, 0, y, dstWidth, 1)
                    for (x in 0 until dstWidth) {
                        outRow[x] = if (isMaskSelected(srcRow[x])) 0x00000000 else 0xFF000000.toInt()
                    }
                    bitmap.setPixels(outRow, 0, dstWidth, 0, y, dstWidth, 1)
                }
            } else {
                var lastMaskY = -1
                for (y in 0 until dstHeight) {
                    val sy = mapCoord(y, dstHeight, mask.height)
                    if (sy != lastMaskY) {
                        mask.readRow(sy, maskRow)
                        lastMaskY = sy
                    }
                    for (x in 0 until dstWidth) {
                        val sx = mapCoord(x, dstWidth, mask.width)
                        outRow[x] = if (isMaskSelected(maskRow[sx])) 0x00000000 else 0xFF000000.toInt()
                    }
                    bitmap.setPixels(outRow, 0, dstWidth, 0, y, dstWidth, 1)
                }
            }
            writeBitmapPngAtomically(outputFile, bitmap)
            true
        } catch (_: Throwable) {
            false
        } finally {
            if (ownsScaled && !scaledMask.isRecycled) scaledMask.recycle()
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun failed(reason: String) = ComicRegionCompositeResult(
        applied = false,
        outsideMaskPreserved = false,
        fullFrameRefinement = false,
        maskedPixelRatio = 0f,
        reason = reason
    )

    private fun isMaskSelected(argb: Int): Boolean {
        val alpha = (argb ushr 24) and 0xFF
        if (alpha <= 8) return false
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return maxOf(r, g, b) >= 96 || (r + g + b) >= 128
    }

    private fun mapCoord(coord: Int, dstSize: Int, srcSize: Int): Int {
        if (dstSize == srcSize) return coord
        return (((coord + 0.5f) * srcSize) / dstSize).toInt().coerceIn(0, srcSize - 1)
    }

    private fun isValidDimensions(width: Int, height: Int, maxPixels: Long = MAX_PIXELS): Boolean =
        width in 1..MAX_SIDE && height in 1..MAX_SIDE && width.toLong() * height <= maxPixels

    private fun readImageDimensions(file: File): Pair<Int, Int>? {
        if (!file.isFile || file.length() <= 0L) return null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            file.inputStream().use { input -> BitmapFactory.decodeStream(input, null, bounds) }
            if (isValidDimensions(bounds.outWidth, bounds.outHeight)) {
                return bounds.outWidth to bounds.outHeight
            }
            if (bounds.outWidth > 0 && bounds.outHeight > 0) return null
        } catch (_: Throwable) {
            // Fall through to ImageIO in plain JVM unit tests.
        }
        return openImageIoSource(file)?.use { it.width to it.height }
    }

    private fun openPixelSource(file: File, mutableAndroid: Boolean = false, maxPixels: Long = MAX_PIXELS): PixelSource? {
        if (!file.isFile || file.length() <= 0L) return null
        openAndroidBitmapSource(file, mutableAndroid, maxPixels)?.let { return it }
        return openImageIoSource(file, maxPixels)
    }

    private fun openAndroidBitmapSource(file: File, mutable: Boolean, maxPixels: Long): PixelSource? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            file.inputStream().use { input -> BitmapFactory.decodeStream(input, null, bounds) }
            if (!isValidDimensions(bounds.outWidth, bounds.outHeight, maxPixels)) return null
            if (bounds.outWidth.toLong() * bounds.outHeight > FULL_BITMAP_PIXELS) {
                @Suppress("DEPRECATION")
                val decoder = BitmapRegionDecoder.newInstance(file.absolutePath, false) ?: return null
                return RegionSource(decoder, bounds.outWidth, bounds.outHeight)
            }

            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = mutable
            }
            val bitmap = file.inputStream().use { input ->
                BitmapFactory.decodeStream(input, null, opts)
            } ?: return null
            val width = bitmap.width
            val height = bitmap.height
            if (!isValidDimensions(width, height, maxPixels)) {
                if (!bitmap.isRecycled) bitmap.recycle()
                return null
            }
            AndroidBitmapSource(bitmap, width, height)
        } catch (_: Throwable) {
            null
        }
    }

    // Avoid compile-time java.desktop references in Android production code.
    private fun openImageIoSource(file: File, maxPixels: Long = MAX_PIXELS): ImageIoSource? {
        return try {
            val imageIo = Class.forName("javax.imageio.ImageIO")
            val image = imageIo.getMethod("read", File::class.java).invoke(null, file) ?: return null
            val width = image.javaClass.getMethod("getWidth").invoke(image) as? Int ?: return null
            val height = image.javaClass.getMethod("getHeight").invoke(image) as? Int ?: return null
            if (!isValidDimensions(width, height, maxPixels)) return null
            val getRgb = image.javaClass.getMethod(
                "getRGB",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                IntArray::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            ImageIoSource(image, getRgb, width, height)
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeBitmapPngAtomically(outputFile: File, bitmap: Bitmap) {
        com.huangguo.drama.media.writeFileAtomically(outputFile) { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG 压缩失败" }
        }
    }

    private fun writePngStreamAtomically(
        outputFile: File,
        width: Int,
        height: Int,
        fillRow: (y: Int, rowBytes: ByteArray) -> Unit
    ): Boolean {
        com.huangguo.drama.media.writeFileAtomically(outputFile) { out ->
            out.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            val crc32 = CRC32()
            val ihdrType = "IHDR".toByteArray(Charsets.US_ASCII)
            val idatType = "IDAT".toByteArray(Charsets.US_ASCII)
            val iendType = "IEND".toByteArray(Charsets.US_ASCII)
            fun writeChunk(typeBytes: ByteArray, data: ByteArray, length: Int = data.size) {
                writeIntBigEndian(out, length)
                out.write(typeBytes)
                out.write(data, 0, length)
                crc32.reset()
                crc32.update(typeBytes)
                crc32.update(data, 0, length)
                writeIntBigEndian(out, crc32.value.toInt())
            }
            val ihdr = ByteArray(13)
            putIntBigEndian(ihdr, 0, width)
            putIntBigEndian(ihdr, 4, height)
            ihdr[8] = 8
            ihdr[9] = 6
            ihdr[10] = 0
            ihdr[11] = 0
            ihdr[12] = 0
            writeChunk(ihdrType, ihdr)

            val rowBytes = ByteArray(width * 4 + 1)
            val deflater = Deflater(Deflater.BEST_SPEED)
            val buffer = ByteArray(16 * 1024)
            try {
                for (y in 0 until height) {
                    fillRow(y, rowBytes)
                    deflater.setInput(rowBytes)
                    while (!deflater.needsInput()) {
                        val count = deflater.deflate(buffer)
                        if (count > 0) writeChunk(idatType, buffer, count)
                    }
                }
                deflater.finish()
                while (!deflater.finished()) {
                    val count = deflater.deflate(buffer)
                    if (count > 0) writeChunk(idatType, buffer, count)
                }
            } finally {
                deflater.end()
            }
            writeChunk(iendType, ByteArray(0))
            out.flush()
        }
        return true
    }
    private fun writeIntBigEndian(out: java.io.OutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun putIntBigEndian(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value ushr 24) and 0xFF).toByte()
        target[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 3] = (value and 0xFF).toByte()
    }
}
