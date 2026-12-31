package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * 漫画多格式导出器（PDF / CBZ）。
 */
object ComicExporter {

    fun imageExtension(file: File): String? {
        if (!file.isFile || file.length() !in 24L..(96L * 1024 * 1024)) return null
        val header = ByteArray(24)
        java.io.RandomAccessFile(file, "r").use { input ->
            input.readFully(header)
            // Cameras and exporters can append padding or metadata after the image terminator.
            val tail = ByteArray(minOf(input.length(), 64L * 1024).toInt())
            input.seek(input.length() - tail.size)
            input.readFully(tail)
            fun containsEnd(vararg marker: Byte): Boolean = (tail.size - marker.size downTo 0).any { start ->
                tail[start] == marker[0] && marker.indices.all { tail[start + it] == marker[it] }
            }
            return when {
                header.copyOf(8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) &&
                    String(header, 12, 4, Charsets.US_ASCII) == "IHDR" &&
                    containsEnd(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126) -> "png"
                header[0] == (-1).toByte() && header[1] == (-40).toByte() && header[2] == (-1).toByte() &&
                    containsEnd(-1, -39) -> "jpg"
                String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(header, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"
                else -> null
            }
        }
    }

    fun isDecodableImage(file: File): Boolean = try {
        withPixels(file, 512) { _, _, _ -> true }
    } catch (_: IOException) { false }

    // ImageIO is only present on desktop JVMs. Keep java.desktop out of Android's class references.
    private fun <T> withPixels(file: File, size: Int, use: (Int, Int, (Int, IntArray) -> Unit) -> T): T {
        checkRenderActive()
        if (imageExtension(file) == null) throw IOException("图片缺失或格式错误：${file.name}")
        val bitmap = decodeBitmapSafely(file, size, size)
        if (bitmap != null) {
            try {
                val w = bitmap.width
                return use(w, bitmap.height) { y, pixels -> bitmap.getPixels(pixels, 0, w, 0, y, w, 1) }
            } finally { bitmap.recycle() }
        }
        try {
            val imageIO = Class.forName("javax.imageio.ImageIO")
            val stream = Class.forName("javax.imageio.stream.FileImageInputStream")
                .getConstructor(File::class.java).newInstance(file) as java.io.Closeable
            stream.use { input ->
                val readers = imageIO.getMethod("getImageReaders", Any::class.java).invoke(null, input) as Iterator<*>
                if (!readers.hasNext()) throw IOException("没有可用的图片解码器：${file.name}")
                val reader = readers.next()
                val type = Class.forName("javax.imageio.ImageReader")
                val int = Integer.TYPE
                try {
                    type.getMethod("setInput", Any::class.java).invoke(reader, input)
                    val width = type.getMethod("getWidth", int).invoke(reader, 0) as Int
                    val height = type.getMethod("getHeight", int).invoke(reader, 0) as Int
                    if (width !in 1..MAX_BITMAP_SIDE || height !in 1..MAX_BITMAP_SIDE ||
                        width.toLong() * height > MAX_BITMAP_PIXELS) throw IOException("图片尺寸超限：${file.name}")
                    val image = type.getMethod("read", int).invoke(reader, 0) ?: throw IOException("图片解码失败")
                    val rgb = image.javaClass.getMethod("getRGB", int, int, int, int, IntArray::class.java, int, int)
                    return use(width, height) { y, pixels -> rgb.invoke(image, 0, y, width, 1, pixels, 0, width) }
                } finally { type.getMethod("dispose").invoke(reader) }
            }
        } catch (error: ReflectiveOperationException) {
            throw IOException("图片解码失败：${file.name}", error)
        }
    }

    private fun readImageDimensions(file: File): Pair<Int, Int> {
        checkRenderActive()
        if (imageExtension(file) == null) throw IOException("图片缺失或格式错误：${file.name}")
        try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            file.inputStream().use { BitmapFactory.decodeStream(it, null, opts) }
            if (opts.outWidth > 0 && opts.outHeight > 0) {
                val w = opts.outWidth
                val h = opts.outHeight
                if (w !in 1..MAX_BITMAP_SIDE || h !in 1..MAX_STRIP_SIDE ||
                    w.toLong() * h > MAX_STRIP_PIXELS) {
                    throw IOException("图片尺寸超限：${file.name}")
                }
                return w to h
            }
        } catch (error: IOException) {
            throw error
        } catch (error: Exception) {
            error.rethrowComicStop()
        }
        try {
            val imageIO = Class.forName("javax.imageio.ImageIO")
            val stream = Class.forName("javax.imageio.stream.FileImageInputStream")
                .getConstructor(File::class.java).newInstance(file) as java.io.Closeable
            stream.use { input ->
                val readers = imageIO.getMethod("getImageReaders", Any::class.java).invoke(null, input) as Iterator<*>
                if (!readers.hasNext()) throw IOException("没有可用的图片解码器：${file.name}")
                val reader = readers.next()
                val type = Class.forName("javax.imageio.ImageReader")
                val int = Integer.TYPE
                try {
                    type.getMethod("setInput", Any::class.java).invoke(reader, input)
                    val width = type.getMethod("getWidth", int).invoke(reader, 0) as Int
                    val height = type.getMethod("getHeight", int).invoke(reader, 0) as Int
                    if (width !in 1..MAX_BITMAP_SIDE || height !in 1..MAX_STRIP_SIDE ||
                        width.toLong() * height > MAX_STRIP_PIXELS) {
                        throw IOException("图片尺寸超限：${file.name}")
                    }
                    return width to height
                } finally { type.getMethod("dispose").invoke(reader) }
            }
        } catch (error: ReflectiveOperationException) {
            throw IOException("图片解码失败：${file.name}", error)
        }
    }

    /** Returns true only for baseline 8-bit 3-component YCbCr JPEGs safe to embed via /DCTDecode. */
    private fun isSafeBaselineRgbJpeg(file: File, expectedW: Int, expectedH: Int): Boolean {
        if (imageExtension(file) != "jpg") return false
        return try {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen < 4 || raf.readUnsignedByte() != 0xFF || raf.readUnsignedByte() != 0xD8) {
                    return false
                }
                var foundSof0 = false
                while (raf.filePointer < fileLen) {
                    var prefix = raf.readUnsignedByte()
                    while (prefix != 0xFF) {
                        if (raf.filePointer >= fileLen) return false
                        prefix = raf.readUnsignedByte()
                    }
                    var marker = raf.readUnsignedByte()
                    while (marker == 0xFF) {
                        if (raf.filePointer >= fileLen) return false
                        marker = raf.readUnsignedByte()
                    }
                    if (marker == 0xD9 || marker == 0xDA) break
                    if (marker in 0xD0..0xD7 || marker == 0x01) continue
                    if (raf.filePointer + 2 > fileLen) return false
                    val length = raf.readUnsignedShort()
                    if (length < 2 || raf.filePointer + length - 2 > fileLen) return false
                    val bodyStart = raf.filePointer
                    when (marker) {
                        // Skip DCTDecode pass-through if EXIF orientation or metadata could affect display.
                        0xE1 -> return false
                        0xEE -> {
                            if (length >= 14) {
                                val app14 = ByteArray(12)
                                raf.readFully(app14)
                                val isAdobe = app14[0] == 'A'.code.toByte() && app14[1] == 'd'.code.toByte() &&
                                    app14[2] == 'o'.code.toByte() && app14[3] == 'b'.code.toByte() && app14[4] == 'e'.code.toByte()
                                if (isAdobe && (app14[11].toInt() and 0xFF) != 1) return false
                            }
                        }
                        0xC0 -> {
                            if (length < 17) return false
                            val sof = ByteArray(15)
                            raf.readFully(sof)
                            val precision = sof[0].toInt() and 0xFF
                            val h = ((sof[1].toInt() and 0xFF) shl 8) or (sof[2].toInt() and 0xFF)
                            val w = ((sof[3].toInt() and 0xFF) shl 8) or (sof[4].toInt() and 0xFF)
                            val comps = sof[5].toInt() and 0xFF
                            val id1 = sof[6].toInt() and 0xFF
                            val id2 = sof[9].toInt() and 0xFF
                            val id3 = sof[12].toInt() and 0xFF
                            if (precision != 8 || comps != 3 || w != expectedW || h != expectedH ||
                                id1 != 1 || id2 != 2 || id3 != 3) {
                                return false
                            }
                            foundSof0 = true
                        }
                        0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF -> return false
                    }
                    raf.seek(bodyStart + length - 2)
                }
                foundSof0
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun findTallStripCutRow(
        totalHeight: Int,
        width: Int,
        sliceStart: Int,
        maxSliceHeight: Int,
        readRow: (Int, IntArray) -> Unit,
        sampleBandBitmap: ((bandStart: Int, bandEndExclusive: Int) -> Bitmap?)? = null
    ): Int {
        val remaining = totalHeight - sliceStart
        if (remaining <= maxSliceHeight) return totalHeight
        val remainingPages = (remaining + maxSliceHeight - 1) / maxSliceHeight
        val balancedStep = ((remaining + remainingPages - 1) / remainingPages).coerceIn(1, maxSliceHeight)
        val searchWindow = min(180, max(16, maxSliceHeight / 8))
        val targetRow = (sliceStart + balancedStep - 1).coerceIn(sliceStart, sliceStart + maxSliceHeight - 1)
        val bandStart = max(sliceStart, targetRow - searchWindow)
        val bandEnd = min(min(totalHeight - 1, sliceStart + maxSliceHeight - 1), targetRow + searchWindow)
        val bandH = bandEnd - bandStart + 1
        val means = FloatArray(bandH)
        val ranges = FloatArray(bandH)
        val sampled = sampleBandBitmap?.invoke(bandStart, bandEnd + 1)
        if (sampled != null && sampled.width > 0 && sampled.height > 0) {
            try {
                val sw = sampled.width
                val sh = sampled.height
                val rowBuf = IntArray(sw)
                for (idx in 0 until bandH) {
                    checkRenderActive()
                    val sy = ((idx.toLong() * sh) / bandH).toInt().coerceIn(0, sh - 1)
                    sampled.getPixels(rowBuf, 0, sw, 0, sy, sw, 1)
                    var sum = 0f
                    var minLuma = 255f
                    var maxLuma = 0f
                    for (x in 0 until sw) {
                        val px = rowBuf[x]
                        val luma = 0.299f * ((px ushr 16) and 0xFF) +
                            0.587f * ((px ushr 8) and 0xFF) +
                            0.114f * (px and 0xFF)
                        sum += luma
                        if (luma < minLuma) minLuma = luma
                        if (luma > maxLuma) maxLuma = luma
                    }
                    means[idx] = sum / sw
                    ranges[idx] = maxLuma - minLuma
                }
            } finally {
                if (!sampled.isRecycled) sampled.recycle()
            }
        } else {
            val stride = 4.coerceIn(1, max(1, width))
            val pixels = IntArray(width)
            for (idx in 0 until bandH) {
                checkRenderActive()
                readRow(bandStart + idx, pixels)
                var sum = 0f
                var count = 0
                var minLuma = 255f
                var maxLuma = 0f
                var x = 0
                while (x < width) {
                    val px = pixels[x]
                    val luma = 0.299f * ((px ushr 16) and 0xFF) +
                        0.587f * ((px ushr 8) and 0xFF) +
                        0.114f * (px and 0xFF)
                    sum += luma
                    if (luma < minLuma) minLuma = luma
                    if (luma > maxLuma) maxLuma = luma
                    count++
                    x += stride
                }
                means[idx] = if (count > 0) sum / count else 255f
                ranges[idx] = if (count > 0) (maxLuma - minLuma) else 0f
            }
        }
        val localBest = ComicLayoutEngine.findSmartWhitespaceCutY(
            rowLumaMeans = means,
            rowLumaRanges = ranges,
            targetY = targetRow - bandStart,
            minCutY = 0,
            maxCutY = bandH - 1,
            searchWindowPx = searchWindow
        )
        return (bandStart + localBest + 1).coerceIn(sliceStart + 1, min(totalHeight, sliceStart + maxSliceHeight))
    }

    /**
     * Slices images taller than [maxSliceHeight] along whitespace gutters without downsampling.
     * Uses BitmapRegionDecoder on Android (1024-row rolling buffer) and ImageIO on desktop JVM.
     */
    private fun forEachTallImageSlice(
        file: File,
        width: Int,
        height: Int,
        maxSliceHeight: Int,
        onSlice: (Int, Int, (Int, IntArray) -> Unit) -> Unit
    ) {
        val decoder = try {
            file.inputStream().use {
                @Suppress("DEPRECATION")
                android.graphics.BitmapRegionDecoder.newInstance(it, false)
            }
        } catch (error: Exception) {
            error.rethrowComicStop()
            null
        }
        if (decoder != null) {
            val regionOpts = BitmapFactory.Options().apply {
                inSampleSize = 1
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            var bandTop = -1
            var bandBottom = -1
            var bandBitmap: Bitmap? = null
            try {
                val readRow: (Int, IntArray) -> Unit = { absY, pixels ->
                    if (absY < bandTop || absY >= bandBottom || bandBitmap == null) {
                        bandBitmap?.takeIf { !it.isRecycled }?.recycle()
                        bandBitmap = null
                        bandTop = absY
                        bandBottom = min(height, absY + 1024)
                        val decoded = decoder.decodeRegion(
                            android.graphics.Rect(0, bandTop, width, bandBottom),
                            regionOpts
                        ) ?: throw IOException("长图分片解码失败：${file.name}")
                        if (decoded.width != width || decoded.height != bandBottom - bandTop) {
                            decoded.recycle()
                            throw IOException("长图分片尺寸异常：${file.name}")
                        }
                        bandBitmap = decoded
                    }
                    bandBitmap!!.getPixels(pixels, 0, width, 0, absY - bandTop, width, 1)
                }
                val probeOpts = BitmapFactory.Options().apply {
                    inSampleSize = 4
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val sampleBandBitmap: (Int, Int) -> Bitmap? = { bStart, bEndExclusive ->
                    runCatching {
                        decoder.decodeRegion(android.graphics.Rect(0, bStart, width, bEndExclusive), probeOpts)
                    }.getOrNull()
                }
                var sliceStart = 0
                while (sliceStart < height) {
                    checkRenderActive()
                    val cutY = findTallStripCutRow(height, width, sliceStart, maxSliceHeight, readRow, sampleBandBitmap)
                    val currentStart = sliceStart
                    onSlice(width, cutY - currentStart) { localY, pixels ->
                        readRow(currentStart + localY, pixels)
                    }
                    sliceStart = cutY
                }
                return
            } finally {
                bandBitmap?.takeIf { !it.isRecycled }?.recycle()
                if (!decoder.isRecycled) decoder.recycle()
            }
        }
        try {
            val imageIO = Class.forName("javax.imageio.ImageIO")
            val stream = Class.forName("javax.imageio.stream.FileImageInputStream")
                .getConstructor(File::class.java).newInstance(file) as java.io.Closeable
            stream.use { input ->
                val readers = imageIO.getMethod("getImageReaders", Any::class.java).invoke(null, input) as Iterator<*>
                if (!readers.hasNext()) throw IOException("没有可用的图片解码器：${file.name}")
                val reader = readers.next()
                val type = Class.forName("javax.imageio.ImageReader")
                val int = Integer.TYPE
                try {
                    type.getMethod("setInput", Any::class.java).invoke(reader, input)
                    val rw = type.getMethod("getWidth", int).invoke(reader, 0) as Int
                    val rh = type.getMethod("getHeight", int).invoke(reader, 0) as Int
                    if (rw !in 1..MAX_BITMAP_SIDE || rh !in 1..MAX_STRIP_SIDE ||
                        rw.toLong() * rh > MAX_STRIP_PIXELS) {
                        throw IOException("图片尺寸超限：${file.name}")
                    }
                    val image = type.getMethod("read", int).invoke(reader, 0) ?: throw IOException("图片解码失败")
                    val rgb = image.javaClass.getMethod("getRGB", int, int, int, int, IntArray::class.java, int, int)
                    var sliceStart = 0
                    while (sliceStart < rh) {
                        checkRenderActive()
                        val cutY = findTallStripCutRow(rh, rw, sliceStart, maxSliceHeight, readRow = { absY, pixels ->
                            rgb.invoke(image, 0, absY, rw, 1, pixels, 0, rw)
                        })
                        val currentStart = sliceStart
                        onSlice(rw, cutY - currentStart) { localY, pixels ->
                            rgb.invoke(image, 0, currentStart + localY, rw, 1, pixels, 0, rw)
                        }
                        sliceStart = cutY
                    }
                } finally { type.getMethod("dispose").invoke(reader) }
            }
        } catch (error: ReflectiveOperationException) {
            throw IOException("图片解码失败：${file.name}", error)
        }
    }

    /** PDF 1.4, one RGB XObject per page. Tall strips (>8192px) slice on whitespace without downsampling. */
    fun exportImagesToPdf(imageFiles: List<File>, outputPdf: File, rightToLeft: Boolean = false): File {
        require(imageFiles.isNotEmpty()) { "导出的漫画图片列表不能为空" }
        writeFallbackComicPdfAtomically(imageFiles, outputPdf, rightToLeft)
        return outputPdf
    }

    private fun writeFallbackComicPdfAtomically(images: List<File>, output: File, rightToLeft: Boolean) = writeFileAtomically(output) { out ->
        var position = 0L
        val offsets = mutableListOf<Long>()
        val sink = object : OutputStream() {
            override fun write(b: Int) { out.write(b); position++ }
            override fun write(bytes: ByteArray, off: Int, len: Int) { out.write(bytes, off, len); position += len }
        }
        fun ascii(value: String) = sink.write(value.toByteArray(StandardCharsets.US_ASCII))
        fun begin() {
            offsets.add(position)
            ascii("${offsets.size} 0 obj\n")
        }
        fun obj(body: String) {
            begin()
            ascii("$body\nendobj\n")
        }
        fun writeFlateRgbStream(w: Int, h: Int, row: (Int, IntArray) -> Unit) {
            val pixels = IntArray(w)
            val rgb = ByteArray(w * 3)
            DeflaterOutputStream(sink).use { compressed ->
                for (y in 0 until h) {
                    checkRenderActive()
                    row(y, pixels)
                    var offset = 0
                    for (color in pixels) {
                        val alpha = color ushr 24
                        for (shift in 16 downTo 0 step 8) {
                            val channel = (color ushr shift) and 255
                            rgb[offset++] = (255 - (255 - channel) * alpha / 255).toByte()
                        }
                    }
                    compressed.write(rgb)
                }
            }
        }
        ascii("%PDF-1.4\n")
        val direction = if (rightToLeft) " /ViewerPreferences << /Direction /R2L >>" else ""
        obj("<< /Type /Catalog /Pages 2 0 R$direction >>")
        // Reserve object 2 (/Pages) slot so tall strips can split into multiple crisp PDF pages.
        offsets.add(0L)
        var pageCount = 0
        fun writePdfPage(w: Int, h: Int, filter: String, writeStream: () -> Unit) {
            val id = 3 + pageCount * 4
            pageCount++
            obj("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $w $h] " +
                "/Resources << /XObject << /Im0 ${id + 2} 0 R >> >> /Contents ${id + 1} 0 R >>")
            val commands = "q\n$w 0 0 $h 0 0 cm\n/Im0 Do\nQ\n"
            obj("<< /Length ${commands.length} >>\nstream\n${commands}endstream")
            begin()
            ascii("<< /Type /XObject /Subtype /Image /Width $w /Height $h /ColorSpace /DeviceRGB " +
                "/BitsPerComponent 8 /Filter /$filter /Length ${id + 3} 0 R >>\nstream\n")
            val start = position
            writeStream()
            val length = position - start
            if (length <= 0) throw IOException("PDF 图片流为空")
            ascii("\nendstream\nendobj\n")
            obj(length.toString())
        }
        for (image in images) {
            checkRenderActive()
            val (imgW, imgH) = readImageDimensions(image)
            val maxPdfSliceHeight = min(MAX_BITMAP_SIDE, (MAX_BITMAP_PIXELS / imgW).coerceAtLeast(1))
            if (imgH > maxPdfSliceHeight) {
                forEachTallImageSlice(image, imgW, imgH, maxPdfSliceHeight) { w, h, row ->
                    writePdfPage(w, h, "FlateDecode") { writeFlateRgbStream(w, h, row) }
                }
            } else if (isSafeBaselineRgbJpeg(image, imgW, imgH)) {
                writePdfPage(imgW, imgH, "DCTDecode") {
                    val buffer = ByteArray(16_384)
                    FileInputStream(image).use { input ->
                        while (true) {
                            checkRenderActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            sink.write(buffer, 0, read)
                        }
                    }
                }
            } else {
                withPixels(image, MAX_BITMAP_SIDE) { w, h, row ->
                    writePdfPage(w, h, "FlateDecode") { writeFlateRgbStream(w, h, row) }
                }
            }
        }
        offsets[1] = position
        val kids = (0 until pageCount).joinToString(" ") { "${3 + 4 * it} 0 R" }
        ascii("2 0 obj\n<< /Type /Pages /Kids [ $kids ] /Count $pageCount >>\nendobj\n")
        check(pageCount > 0 && offsets.size == 2 + pageCount * 4 && position < 10_000_000_000L)
        val xref = position
        ascii("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { ascii(String.format(Locale.ROOT, "%010d 00000 n \n", it)) }
        ascii("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    }

    /**
     * 使用纯 Java [ZipOutputStream] 将漫画图片序列打包为标准 CBZ（001.png, 002.png, ... + ComicInfo.xml）。
     * 零 Android Framework 依赖，可在 JVM 单元测试中直接运行验证。
     */
    fun exportImagesToCbz(
        imageFiles: List<File>,
        outputCbz: File
    ): File {
        val fallbackChapter = ComicChapter(
            id = outputCbz.nameWithoutExtension,
            projectId = "",
            chapterNumber = 1,
            title = outputCbz.nameWithoutExtension
        )
        return exportImagesToCbz(
            chapter = fallbackChapter,
            imageFiles = imageFiles,
            outputCbz = outputCbz
        )
    }

    fun exportImagesToCbz(
        chapter: ComicChapter,
        imageFiles: List<File>,
        outputCbz: File,
        rightToLeft: Boolean = chapter.rightToLeft,
        series: String = "",
        writer: String = "",
        publishConfig: ComicBookPublishConfig? = null
    ): File {
        val validFiles = imageFiles
        require(validFiles.isNotEmpty()) { "导出的漫画图片列表不能为空" }

        val comicInfoXml = buildComicInfoXml(
            chapter = chapter,
            pageCount = validFiles.size,
            rightToLeft = rightToLeft,
            series = series,
            writer = writer,
            publishConfig = publishConfig
        )

        writeFileAtomically(outputCbz) { rawOut ->
            ZipOutputStream(object : java.io.FilterOutputStream(rawOut) {
                override fun close() = flush()
                override fun write(bytes: ByteArray, off: Int, len: Int) = rawOut.write(bytes, off, len)
            }).use { zip ->
                val buffer = ByteArray(16_384)
                val pageDigits = maxOf(3, validFiles.size.toString().length)
                for (index in validFiles.indices) {
                    checkRenderActive()
                    val file = validFiles[index]
                    if (!isDecodableImage(file)) throw IOException("漫画缺页或损坏：${file.name}")
                    val ext = imageExtension(file) ?: throw IOException("图片格式错误：${file.name}")
                    val entryName = String.format(Locale.ROOT, "%0${pageDigits}d.%s", index + 1, ext)
                    zip.putNextEntry(ZipEntry(entryName))
                    FileInputStream(file).use { input ->
                        while (true) {
                            checkRenderActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            zip.write(buffer, 0, read)
                        }
                    }
                    zip.closeEntry()
                }

                zip.putNextEntry(ZipEntry("ComicInfo.xml"))
                zip.write(comicInfoXml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
                zip.finish()
            }
        }
        return outputCbz
    }

    fun buildComicInfoXml(
        chapter: ComicChapter,
        pageCount: Int,
        rightToLeft: Boolean = chapter.rightToLeft,
        series: String = "",
        writer: String = "",
        publishConfig: ComicBookPublishConfig? = null
    ): String {
        val config = publishConfig
        val baseTitle = chapter.title.trim().ifEmpty { "Chapter ${chapter.chapterNumber}" }
        val title = escapeXml(
            if (config != null) config.seriesTitle.trim().ifEmpty { baseTitle } else baseTitle
        )
        val resolvedSeries = series.trim().ifEmpty {
            if (config != null) {
                config.seriesTitle.trim().ifEmpty { chapter.projectId.trim() }
            } else {
                chapter.projectId.trim()
            }
        }
        val resolvedWriter = writer.trim().ifEmpty {
            if (config != null) {
                config.authorName.trim().ifEmpty { chapter.authorName.trim() }
            } else {
                chapter.authorName.trim()
            }
        }
        val styleLabel = escapeXml(chapter.artStyle.label.trim())
        val isManga = chapter.format.isPaged
        val strictMono = chapter.artStyle.isMonochrome && chapter.panels.none { panel ->
            panel.preservesOriginal || chapter.isFullPage(panel) || panel.bubbles.any { it.caption != null }
        }
        val blackAndWhite = if (strictMono) "Yes" else "No"
        val formatTag = if (isManga) "Manga Page" else "Webtoon Strip"
        val mangaTag = if (rightToLeft) "YesAndRightToLeft" else "Yes"
        val baseNotes = "Generated by Huangguo Comic Studio | Style: $styleLabel | Format: $formatTag"
        val notes = escapeXml(
            if (config != null) {
                listOfNotNull(
                    baseNotes,
                    config.publisher.trim().takeIf { it.isNotEmpty() }?.let { "Publisher: $it" },
                    config.copyrightNotice.trim().takeIf { it.isNotEmpty() }
                ).joinToString(" | ")
            } else {
                baseNotes
            }
        )

        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<ComicInfo xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\">\n")
            append("  <Title>").append(title).append("</Title>\n")
            if (resolvedSeries.isNotEmpty()) {
                append("  <Series>").append(escapeXml(resolvedSeries)).append("</Series>\n")
            }
            if (config != null) {
                append("  <Volume>").append(config.volumeNumber.coerceAtLeast(1)).append("</Volume>\n")
            }
            append("  <Number>").append(chapter.chapterNumber).append("</Number>\n")
            if (resolvedWriter.isNotEmpty()) {
                append("  <Writer>").append(escapeXml(resolvedWriter)).append("</Writer>\n")
            }
            if (config != null && config.publisher.isNotBlank()) {
                append("  <Publisher>").append(escapeXml(config.publisher.trim())).append("</Publisher>\n")
            }
            if (config != null && config.synopsis.isNotBlank()) {
                append("  <Summary>").append(escapeXml(config.synopsis.trim())).append("</Summary>\n")
            }
            append("  <PageCount>").append(pageCount).append("</PageCount>\n")
            append("  <Format>").append(formatTag).append("</Format>\n")
            append("  <BlackAndWhite>").append(blackAndWhite).append("</BlackAndWhite>\n")
            append("  <Manga>").append(mangaTag).append("</Manga>\n")
            append("  <Notes>").append(notes).append("</Notes>\n")
            append("</ComicInfo>\n")
        }
    }

    internal fun escapeXml(input: String): String {
        val sb = StringBuilder(input.length + 16)
        for (code in input.codePoints().toArray()) {
            if (code in 0x10000..0x10ffff) {
                sb.appendCodePoint(code)
                continue
            }
            if (code !in 0x20..0xd7ff && code !in 0xe000..0xfffd && code != 9 && code != 10 && code != 13) continue
            val ch = code.toChar()
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun exportImagesToOfflineHtml(
        imageFiles: List<File>,
        outputHtml: File,
        title: String,
        isWebtoon: Boolean = true,
        rightToLeft: Boolean = false,
        author: String = ""
    ): File {
        if (imageFiles.isEmpty()) throw IOException("没有可导出的有效漫画图片")
        val validFiles = imageFiles.map { file ->
            val unreadable = !file.isFile || !file.canRead() || file.length() <= 0L
            if (unreadable || !isDecodableImage(file)) {
                throw IOException("离线导出中止：图片缺失、不可读或已损坏（${file.name}）")
            }
            file
        }
        val safeTitle = escapeXml(title.ifBlank { "未命名漫画" })
        val safeAuthor = escapeXml(author.trim())
        val initialMode = if (isWebtoon) "webtoon" else "page"
        val initialDir = if (rightToLeft) "rtl" else "ltr"
        writeFileAtomically(outputHtml) { out ->
            fun writeUtf8(text: String) {
                out.write(text.toByteArray(java.nio.charset.StandardCharsets.UTF_8))
            }
            writeUtf8(
                """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>$safeTitle</title>
<style>
*{box-sizing:border-box;margin:0;padding:0}
html,body{background:#0f1115;color:#e8eaf0;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;min-height:100%}
.bar{position:sticky;top:0;z-index:20;display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:8px;padding:10px 14px;background:rgba(15,17,21,.92);border-bottom:1px solid #262a34;backdrop-filter:blur(8px)}
.meta{display:flex;flex-direction:column;min-width:0}
.title{font-size:15px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:52vw}
.sub{font-size:12px;color:#9aa3b2}
.ctrls{display:flex;align-items:center;gap:6px;flex-wrap:wrap}
button{background:#1d222c;color:#e8eaf0;border:1px solid #303746;border-radius:6px;padding:6px 10px;font-size:12px;cursor:pointer}
button:hover{background:#283040}
button:disabled{opacity:.45;cursor:default}
#reader{width:100%;max-width:960px;margin:0 auto;padding:12px 0 48px}
#reader.mode-webtoon .page{display:block;margin:0 auto}
#reader.mode-webtoon .page img{display:block;width:100%;height:auto}
#reader.mode-page{display:flex;flex-direction:column;align-items:center;padding:16px 12px 64px}
#reader.mode-page .page{display:none;width:100%;text-align:center}
#reader.mode-page .page.active{display:block}
#reader.mode-page .page img{max-width:100%;max-height:82vh;width:auto;height:auto;margin:0 auto;border-radius:4px;box-shadow:0 8px 30px rgba(0,0,0,.45)}
.pager{display:none;position:fixed;bottom:14px;left:50%;transform:translateX(-50%);z-index:20;align-items:center;gap:10px;padding:8px 14px;background:rgba(20,24,32,.92);border:1px solid #303746;border-radius:999px}
body.mode-page .pager{display:flex}
.ind{font-size:12px;color:#cbd3e1;min-width:64px;text-align:center}
</style>
</head>
<body class="mode-$initialMode">
<header class="bar">
  <div class="meta">
    <div class="title">$safeTitle</div>
    <div class="sub">${if (safeAuthor.isNotEmpty()) "$safeAuthor · " else ""}共 ${validFiles.size} 页 · 离线阅读包</div>
  </div>
  <div class="ctrls">
    <button type="button" id="btnMode"></button>
    <button type="button" id="btnDir"></button>
    <span class="ind" id="topInd">1 / ${validFiles.size}</span>
  </div>
</header>
<main id="reader" class="mode-$initialMode">
"""
            )
            val encoder = java.util.Base64.getEncoder()
            val chunkBuf = ByteArray(24 * 1024)
            validFiles.forEachIndexed { idx, file ->
                checkRenderActive()
                val mime = when (imageExtension(file)) {
                    "jpg" -> "image/jpeg"
                    "webp" -> "image/webp"
                    else -> "image/png"
                }
                val activeCls = if (idx == 0) " active" else ""
                writeUtf8("<figure class=\"page$activeCls\" data-idx=\"$idx\"><img alt=\"P${idx + 1}\" loading=\"lazy\" src=\"data:$mime;base64,")
                java.io.BufferedInputStream(java.io.FileInputStream(file), 24 * 1024).use { input ->
                    var filled = 0
                    while (true) {
                        val read = input.read(chunkBuf, filled, chunkBuf.size - filled)
                        if (read < 0) break
                        filled += read
                        if (filled == chunkBuf.size) {
                            checkRenderActive()
                            out.write(encoder.encode(chunkBuf))
                            filled = 0
                        }
                    }
                    if (filled > 0) {
                        out.write(encoder.encode(chunkBuf.copyOf(filled)))
                    }
                }
                writeUtf8("\"></figure>\n")
            }
            writeUtf8(
                """</main>
<nav class="pager" aria-label="翻页控制">
  <button type="button" id="btnPrev">上一页</button>
  <span class="ind" id="botInd">1 / ${validFiles.size}</span>
  <button type="button" id="btnNext">下一页</button>
</nav>
<script>
(function(){
  var reader=document.getElementById("reader");
  var pages=Array.prototype.slice.call(reader.querySelectorAll(".page"));
  var btnMode=document.getElementById("btnMode");
  var btnDir=document.getElementById("btnDir");
  var btnPrev=document.getElementById("btnPrev");
  var btnNext=document.getElementById("btnNext");
  var topInd=document.getElementById("topInd");
  var botInd=document.getElementById("botInd");
  var mode="$initialMode";
  var dir="$initialDir";
  var idx=0;
  function render(){
    document.body.className="mode-"+mode;
    reader.className="mode-"+mode;
    btnMode.textContent=mode==="webtoon"?"切换单页翻页":"切换条漫纵滑";
    btnDir.textContent=dir==="rtl"?"方向: 右→左":"方向: 左→右";
    btnDir.style.display=mode==="page"?"inline-block":"none";
    for(var i=0;i<pages.length;i++){pages[i].classList.toggle("active",i===idx);}
    var label=(idx+1)+" / "+pages.length;
    topInd.textContent=label;
    botInd.textContent=label;
    btnPrev.disabled=idx<=0;
    btnNext.disabled=idx>=pages.length-1;
  }
  function step(delta){
    var next=idx+delta;
    if(next<0||next>=pages.length)return;
    idx=next;
    render();
    window.scrollTo(0,0);
  }
  btnMode.onclick=function(){mode=mode==="webtoon"?"page":"webtoon";render();};
  btnDir.onclick=function(){dir=dir==="rtl"?"ltr":"rtl";render();};
  btnPrev.onclick=function(){step(-1);};
  btnNext.onclick=function(){step(1);};
  document.addEventListener("keydown",function(e){
    if(mode!=="page")return;
    if(e.key==="ArrowLeft"){step(dir==="rtl"?1:-1);}
    else if(e.key==="ArrowRight"){step(dir==="rtl"?-1:1);}
  });
  window.addEventListener("scroll",function(){
    if(mode!=="webtoon"||!pages.length)return;
    var mid=window.innerHeight*0.35;
    for(var i=0;i<pages.length;i++){
      var r=pages[i].getBoundingClientRect();
      if(r.bottom>=mid){idx=i;topInd.textContent=(idx+1)+" / "+pages.length;break;}
    }
  },{passive:true});
  render();
})();
</script>
</body>
</html>"""
            )
        }
        return outputHtml
    }

    internal fun normalizeBitmapToSrgb(bitmap: Bitmap): Bitmap {
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        if (bitmap.colorSpace == null || bitmap.colorSpace == srgb) return bitmap
        var converted: Bitmap? = null
        return try {
            val allocated = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888, true, srgb)
            converted = allocated
            Canvas(allocated).drawBitmap(bitmap, 0f, 0f, null)
            allocated
        } catch (_: RuntimeException) {
            converted?.takeIf { !it.isRecycled }?.recycle()
            bitmap
        } catch (_: OutOfMemoryError) {
            converted?.takeIf { !it.isRecycled }?.recycle()
            bitmap
        }
    }

    internal fun decodeBitmapSafely(file: File, reqWidth: Int, reqHeight: Int): Bitmap? = try {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        file.inputStream().use { BitmapFactory.decodeStream(it, null, boundsOpts) }
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
            throw IOException("图片尺寸无效")
        }
        var sampleSize = 1
        val width = boundsOpts.outWidth.toLong()
        val height = boundsOpts.outHeight.toLong()
        if (width > 131072 || height > 131072) throw IOException("图片尺寸超限")
        while (true) {
            val w = (width + sampleSize - 1) / sampleSize
            val h = (height + sampleSize - 1) / sampleSize
            if (w <= MAX_BITMAP_SIDE && h <= MAX_BITMAP_SIDE && w * h <= MAX_BITMAP_PIXELS &&
                (w / 2 < reqWidth.coerceAtLeast(1) || h / 2 < reqHeight.coerceAtLeast(1))) break
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        file.inputStream().use { BitmapFactory.decodeStream(it, null, decodeOpts) }
            ?.also { bitmap ->
                if (bitmap.width !in 1..MAX_BITMAP_SIDE || bitmap.height !in 1..MAX_BITMAP_SIDE ||
                    bitmap.width.toLong() * bitmap.height > MAX_BITMAP_PIXELS) {
                    bitmap.recycle()
                    throw IOException("图片解码尺寸超限")
                }
            }
    } catch (error: Exception) {
        error.rethrowComicStop()
        null
    }

    fun writeFileAtomically(outputFile: File, writer: (BufferedOutputStream) -> Unit) {
        writeFileAtomically(outputFile, { commit -> commit() }, writer)
    }

    internal fun writeFileAtomically(
        outputFile: File,
        withCommit: (() -> Unit) -> Unit,
        writer: (BufferedOutputStream) -> Unit
    ) {
        com.huangguo.drama.media.writeFileAtomically(
            outputFile,
            validate = { temporary ->
                checkRenderActive()
                if (temporary.length() == 0L) throw IOException("漫画导出为空")
            },
            withCommit = { commit ->
                withCommit {
                    checkRenderActive()
                    commit()
                }
            },
            writer = writer
        )
    }
}
