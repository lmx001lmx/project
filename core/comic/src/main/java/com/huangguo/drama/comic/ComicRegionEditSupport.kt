package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import java.util.zip.Deflater

enum class ComicRegionEditMode(val label: String) {
    MASK_NATIVE("蒙版原生编辑"),
    REFERENCE_REDRAW("参考重绘")
}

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
    private const val MAX_PIXELS = 40_000_000L

    private data class DecodedPixels(
        val width: Int,
        val height: Int,
        val pixels: IntArray
    )

    /**
     * Returns the painted/selected ratio of [maskFile], or null when the mask cannot be decoded.
     * A ratio of 0f means no selection was painted (full-frame refinement).
     */
    fun maskSelectionRatio(maskFile: File): Float? {
        if (!maskFile.isFile || maskFile.length() <= 0L) return null
        val mask = decodePixels(maskFile) ?: return null
        val total = mask.width.toLong() * mask.height.toLong()
        if (total <= 0L) return null
        var selected = 0L
        for (pixel in mask.pixels) {
            if (isMaskSelected(pixel)) selected++
        }
        return selected.toDouble().toFloat() / total.toDouble().toFloat()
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
        val original = decodePixels(originalFile)
            ?: return failed("无法解码原图，未执行选区外像素合成")
        val generated = decodePixels(generatedFile)
            ?: return failed("无法解码重绘结果，未执行选区外像素合成")
        val mask = decodePixels(maskFile)
            ?: return failed("无法解码涂抹蒙版，未执行选区外像素合成")

        val width = original.width
        val height = original.height
        val total = width.toLong() * height.toLong()
        val output = IntArray(original.pixels.size)
        var selectedCount = 0L
        for (y in 0 until height) {
            val rowStart = y * width
            for (x in 0 until width) {
                val originalPixel = original.pixels[rowStart + x]
                if (sampleMask(mask, x, y, width, height)) {
                    selectedCount++
                    output[rowStart + x] = sampleGenerated(generated, x, y, width, height, originalPixel)
                } else {
                    output[rowStart + x] = originalPixel
                }
            }
        }
        val ratio = if (total > 0L) selectedCount.toDouble().toFloat() / total.toDouble().toFloat() else 0f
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
            writePngAtomically(outputFile, width, height, output)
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

    /**
     * Builds an OpenAI `/images/edits` compatible mask: transparent pixels mark editable regions,
     * opaque pixels preserve the original image, sized to match the original image exactly.
     * Returns null when the files cannot be decoded or normalized.
     */
    fun prepareOpenAiMask(originalFile: File, maskFile: File, outputFile: File): File? {
        val original = decodePixels(originalFile) ?: return null
        val mask = decodePixels(maskFile) ?: return null
        val out = IntArray(original.width * original.height)
        for (y in 0 until original.height) {
            val rowStart = y * original.width
            for (x in 0 until original.width) {
                val masked = sampleMask(mask, x, y, original.width, original.height)
                out[rowStart + x] = if (masked) 0x00000000 else 0xFF000000.toInt()
            }
        }
        return try {
            writePngAtomically(outputFile, original.width, original.height, out)
            outputFile
        } catch (_: Exception) {
            null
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
        return (r + g + b) >= 192
    }

    /** Nearest-center resampling keeps hard mask edges aligned when mask and image dimensions differ. */
    private fun sampleMask(mask: DecodedPixels, x: Int, y: Int, dstWidth: Int, dstHeight: Int): Boolean {
        if (mask.width == dstWidth && mask.height == dstHeight) {
            return isMaskSelected(mask.pixels[y * mask.width + x])
        }
        val sx = (((x + 0.5f) * mask.width) / dstWidth).toInt().coerceIn(0, mask.width - 1)
        val sy = (((y + 0.5f) * mask.height) / dstHeight).toInt().coerceIn(0, mask.height - 1)
        return isMaskSelected(mask.pixels[sy * mask.width + sx])
    }

    private fun sampleGenerated(
        generated: DecodedPixels,
        x: Int,
        y: Int,
        dstWidth: Int,
        dstHeight: Int,
        fallback: Int
    ): Int {
        if (generated.width == dstWidth && generated.height == dstHeight) {
            return generated.pixels[y * generated.width + x]
        }
        val gx = (((x + 0.5f) * generated.width) / dstWidth).toInt().coerceIn(0, generated.width - 1)
        val gy = (((y + 0.5f) * generated.height) / dstHeight).toInt().coerceIn(0, generated.height - 1)
        val sampled = generated.pixels[gy * generated.width + gx]
        return if (((sampled ushr 24) and 0xFF) <= 8) fallback else sampled
    }

    private fun decodePixels(file: File): DecodedPixels? {
        if (!file.isFile || file.length() <= 0L) return null
        decodeWithAndroid(file)?.let { return it }
        return decodeWithImageIo(file)
    }

    private fun decodeWithAndroid(file: File): DecodedPixels? {
        return try {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = file.inputStream().use { input ->
                BitmapFactory.decodeStream(input, null, opts)
            } ?: return null
            try {
                val width = bitmap.width
                val height = bitmap.height
                if (width !in 1..MAX_SIDE || height !in 1..MAX_SIDE || width.toLong() * height > MAX_PIXELS) {
                    return null
                }
                val pixels = IntArray(width * height)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                DecodedPixels(width, height, pixels)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        } catch (_: Throwable) {
            null
        }
    }

    // Avoid compile-time java.desktop references in Android production code.
    private fun decodeWithImageIo(file: File): DecodedPixels? {
        return try {
            val imageIo = Class.forName("javax.imageio.ImageIO")
            val image = imageIo.getMethod("read", File::class.java).invoke(null, file) ?: return null
            val width = image.javaClass.getMethod("getWidth").invoke(image) as? Int ?: return null
            val height = image.javaClass.getMethod("getHeight").invoke(image) as? Int ?: return null
            if (width !in 1..MAX_SIDE || height !in 1..MAX_SIDE || width.toLong() * height > MAX_PIXELS) {
                return null
            }
            val pixels = IntArray(width * height)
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
            getRgb.invoke(image, 0, 0, width, height, pixels, 0, width)
            DecodedPixels(width, height, pixels)
        } catch (_: Throwable) {
            null
        }
    }

    private fun writePngAtomically(outputFile: File, width: Int, height: Int, pixels: IntArray) {
        val parent = outputFile.parentFile ?: File(".")
        if (!parent.exists()) parent.mkdirs()
        val temp = File.createTempFile(".region-composite-", ".tmp", parent)
        try {
            FileOutputStream(temp).buffered().use { out ->
                out.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
                fun writeChunk(type: String, data: ByteArray) {
                    writeIntBigEndian(out, data.size)
                    val typeBytes = type.toByteArray(Charsets.US_ASCII)
                    out.write(typeBytes)
                    out.write(data)
                    val crc = CRC32().apply {
                        update(typeBytes)
                        update(data)
                    }.value
                    writeIntBigEndian(out, crc.toInt())
                }
                val ihdr = ByteArray(13)
                putIntBigEndian(ihdr, 0, width)
                putIntBigEndian(ihdr, 4, height)
                ihdr[8] = 8
                ihdr[9] = 6
                ihdr[10] = 0
                ihdr[11] = 0
                ihdr[12] = 0
                writeChunk("IHDR", ihdr)

                val scanlines = ByteArray((width * 4 + 1) * height)
                var cursor = 0
                for (y in 0 until height) {
                    scanlines[cursor++] = 0
                    val rowStart = y * width
                    for (x in 0 until width) {
                        val color = pixels[rowStart + x]
                        scanlines[cursor++] = ((color ushr 16) and 0xFF).toByte()
                        scanlines[cursor++] = ((color ushr 8) and 0xFF).toByte()
                        scanlines[cursor++] = (color and 0xFF).toByte()
                        scanlines[cursor++] = ((color ushr 24) and 0xFF).toByte()
                    }
                }
                val compressed = ByteArrayOutputStream()
                val deflater = Deflater(Deflater.BEST_SPEED)
                try {
                    deflater.setInput(scanlines)
                    deflater.finish()
                    val buffer = ByteArray(16 * 1024)
                    while (!deflater.finished()) {
                        val count = deflater.deflate(buffer)
                        if (count > 0) compressed.write(buffer, 0, count)
                    }
                } finally {
                    deflater.end()
                }
                writeChunk("IDAT", compressed.toByteArray())
                writeChunk("IEND", ByteArray(0))
                out.flush()
            }
            try {
                Files.move(
                    temp.toPath(),
                    outputFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: Throwable) {
            runCatching { if (temp.exists()) temp.delete() }
            throw error
        } finally {
            runCatching { if (temp.exists()) temp.delete() }
        }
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
