package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 同场景色彩/亮度均值-方差温和对齐器（Reinhard 风格轻度色调统一）：
 * 解决同一话混用 gpt-image-2.6-sunburst 与 agnes-image-2.5-flash 时肤色冷暖、高光强度与画面明暗的割裂感。
 * - 增益与偏移均做保守钳制（gain 0.82..1.18，shift ±24），避免破坏原有光影氛围。
 * - 提供纯 JVM `IntArray` 方法，便于单测直接验证数值行为。
 */
object ComicToneHarmonizer {

    data class ChannelStats(
        val meanR: Float,
        val meanG: Float,
        val meanB: Float,
        val stdR: Float,
        val stdG: Float,
        val stdB: Float
    )

    /**
     * 为同场景色调对齐选择最佳参考格下标（纯函数）：
     * 优先选择非占位 `READY` 且 实际模型（旧图回退到 `modelOverride`）指向 `gpt-image`/`sunburst` 的分格，
     * 其次为未显式降级的中性 `READY` 分格，最后才是 `agnes-image`/`flash`；若无 `READY` 格则回退至 [fallbackIndex]。
     */
    fun selectBestReferencePanelIndex(
        panels: List<ComicPanel>,
        fallbackIndex: Int = 0,
        modelFamilyByOverride: Map<String, com.huangguo.drama.domain.model.ImageModelFamily> = emptyMap()
    ): Int {
        if (panels.isEmpty()) return fallbackIndex
        var bestIndex = -1
        var bestScore = Int.MIN_VALUE
        for (i in panels.indices) {
            val panel = panels[i]
            if (panel.status != ComicPanelStatus.READY) continue
            val model = panel.actualModelName.ifBlank { panel.modelOverride }.trim().lowercase(Locale.ROOT)
            val family = modelFamilyByOverride[model] ?: com.huangguo.drama.domain.model.ImageModelFamily.AUTO
            val modelScore = com.huangguo.drama.domain.model.ImageModelCapabilityRegistry.toneReferenceScore(model, family)
            val score = (if (panel.isPlaceholder) 0 else 1000) + modelScore * 101 + panel.qualityScore.coerceIn(0, 100)
            if (score > bestScore || (score == bestScore && i == fallbackIndex)) {
                bestScore = score
                bestIndex = i
            }
        }
        return if (bestIndex >= 0) bestIndex else fallbackIndex
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * 连续肤色保护权重（0.35f..1.0f）：使用平滑斜坡替代硬二值阈值，避免颈部/肩部边缘出现色带断层。
     */
    private fun skinHarmonizeScale(r: Int, g: Int, b: Int): Float {
        val rb = (r - b).toFloat()
        val wLum = smoothstep(95f, 135f, r.toFloat())
        val wRg = smoothstep(0f, 18f, (r - g).toFloat())
        val wGb = smoothstep(-8f, 16f, (g - b).toFloat())
        val wRbLow = smoothstep(8f, 28f, rb)
        val wRbHigh = 1f - smoothstep(125f, 160f, rb)
        val skinWeight = (wLum * wRg * wGb * wRbLow * wRbHigh).coerceIn(0f, 1f)
        return 1f - 0.65f * skinWeight
    }

    fun computeStats(pixels: IntArray): ChannelStats? {
        if (pixels.isEmpty()) return null
        var sr = 0.0
        var sg = 0.0
        var sb = 0.0
        var sr2 = 0.0
        var sg2 = 0.0
        var sb2 = 0.0
        var count = 0
        for (px in pixels) {
            val a = (px ushr 24) and 0xFF
            if (a < 16) continue
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            sr += r
            sg += g
            sb += b
            sr2 += (r * r).toDouble()
            sg2 += (g * g).toDouble()
            sb2 += (b * b).toDouble()
            count++
        }
        if (count == 0) return null
        val mr = sr / count
        val mg = sg / count
        val mb = sb / count
        return ChannelStats(
            meanR = mr.toFloat(),
            meanG = mg.toFloat(),
            meanB = mb.toFloat(),
            stdR = sqrt((sr2 / count - mr * mr).coerceAtLeast(1.0)).toFloat(),
            stdG = sqrt((sg2 / count - mg * mg).coerceAtLeast(1.0)).toFloat(),
            stdB = sqrt((sb2 / count - mb * mb).coerceAtLeast(1.0)).toFloat()
        )
    }

    /**
     * 按参考格的通道统计量温和对齐目标像素数组（原地修改并返回统计差异摘要）。
     * strength: 0f..1f，默认 0.45f（保留目标格自身明暗层次的同时消除跨模型偏色）。
     */
    fun harmonizePixelsInPlace(
        targetPixels: IntArray,
        refStats: ChannelStats,
        strength: Float = 0.45f
    ): Boolean {
        val alphaStrength = strength.coerceIn(0f, 1f)
        if (alphaStrength <= 0.01f || targetPixels.isEmpty()) return false
        val tgt = computeStats(targetPixels) ?: return false

        val meanDelta = (abs(tgt.meanR - refStats.meanR) +
            abs(tgt.meanG - refStats.meanG) +
            abs(tgt.meanB - refStats.meanB)) / 3f
        // 已经高度一致时跳过，避免无意义有损重编码。
        if (meanDelta < 4.5f) return false

        fun channelGain(refStd: Float, tgtStd: Float): Float {
            val raw = if (tgtStd > 1f) refStd / tgtStd else 1f
            val blended = 1f + (raw.coerceIn(0.82f, 1.18f) - 1f) * alphaStrength
            return blended.coerceIn(0.82f, 1.18f)
        }

        fun channelShift(refMean: Float, tgtMean: Float): Float =
            ((refMean - tgtMean) * alphaStrength).coerceIn(-24f, 24f)

        val gR = channelGain(refStats.stdR, tgt.stdR)
        val gG = channelGain(refStats.stdG, tgt.stdG)
        val gB = channelGain(refStats.stdB, tgt.stdB)
        val sR = channelShift(refStats.meanR, tgt.meanR)
        val sG = channelShift(refStats.meanG, tgt.meanG)
        val sB = channelShift(refStats.meanB, tgt.meanB)

        for (i in targetPixels.indices) {
            val px = targetPixels[i]
            val a = px and 0xFF000000.toInt()
            if ((px ushr 24) < 16) continue
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            // 连续肤色保护阻尼：平滑减弱暖肤色区域的全局色彩迁移（最高减弱 65%），避免边缘色带断层。
            val pScale = skinHarmonizeScale(r, g, b)
            val tr = (r - tgt.meanR) * gR + tgt.meanR + sR
            val tg = (g - tgt.meanG) * gG + tgt.meanG + sG
            val tb = (b - tgt.meanB) * gB + tgt.meanB + sB
            val nr = (r + (tr - r) * pScale).roundToInt().coerceIn(0, 255)
            val ng = (g + (tg - g) * pScale).roundToInt().coerceIn(0, 255)
            val nb = (b + (tb - b) * pScale).roundToInt().coerceIn(0, 255)
            targetPixels[i] = a or (nr shl 16) or (ng shl 8) or nb
        }
        return true
    }

    /**
     * 判断两格是否适合进行同场景色调统一（同时校验场景名、lightingKey 与 director.lightingPreset，
     * 避免把 DARK_ROOM_RIM / CURTAIN_BACKLIGHT / FLUSHED_CLOSEUP 等氛围格强行拉平）。
     */
    fun canHarmonizePair(reference: ComicPanel, target: ComicPanel): Boolean {
        if (reference.id == target.id) return false
        if (reference.sceneName.isBlank() || target.sceneName.isBlank()) return false
        if (!reference.sceneName.trim().equals(target.sceneName.trim(), ignoreCase = true)) return false
        if (reference.lightingKey != null && target.lightingKey != null && reference.lightingKey != target.lightingKey) {
            return false
        }
        val refPreset = reference.director?.lightingPreset?.trim()?.uppercase().orEmpty()
        val tgtPreset = target.director?.lightingPreset?.trim()?.uppercase().orEmpty()
        val moodPresets = setOf("DARK_ROOM_RIM", "CURTAIN_BACKLIGHT", "FLUSHED_CLOSEUP")
        if (tgtPreset in moodPresets && tgtPreset != refPreset) return false
        if (refPreset in moodPresets && refPreset != tgtPreset) return false
        return true
    }

    /**
     * 非破坏性对齐：生成独立色调统一副本文件（保留原图文件不被覆写），
     * 返回实际写出的文件；无需调整或失败时返回 null。
     */
    fun harmonizeFileToReferenceCopy(
        targetFile: File,
        referenceFile: File,
        outputFile: File? = null,
        strength: Float = 0.45f
    ): File? {
        if (!targetFile.isFile || !referenceFile.isFile || targetFile.canonicalPath == referenceFile.canonicalPath) {
            return null
        }
        val ext = targetFile.extension.lowercase(java.util.Locale.ROOT).takeIf { it in setOf("png", "jpg", "jpeg", "webp") } ?: "png"
        val dest = outputFile ?: File(
            targetFile.parentFile ?: return null,
            "${targetFile.nameWithoutExtension}_harmonized.$ext"
        )
        if (dest.canonicalPath == targetFile.canonicalPath) {
            return if (harmonizeFileToReference(targetFile, referenceFile, strength)) dest else null
        }
        val parentDir = dest.parentFile ?: return null
        if (!parentDir.exists()) parentDir.mkdirs()
        val tempFile = File.createTempFile(".harmonize_copy_", ".${dest.extension.ifBlank { ext }}", parentDir)
        return try {
            targetFile.copyTo(tempFile, overwrite = true)
            val applied = harmonizeFileToReference(tempFile, referenceFile, strength)
            if (!applied) {
                runCatching { tempFile.delete() }
                null
            } else {
                com.huangguo.drama.media.moveFileAtomically(tempFile, dest)
                dest
            }
        } catch (_: Exception) {
            runCatching { tempFile.delete() }
            null
        }
    }

    /**
     * 将目标图片文件的色彩/亮度统计量温和对齐至同场景参考首格（原地原子替换）。
     */
    fun harmonizeFileToReference(
        targetFile: File,
        referenceFile: File,
        strength: Float = 0.45f
    ): Boolean {
        if (!targetFile.isFile || !referenceFile.isFile || targetFile.canonicalPath == referenceFile.canonicalPath) {
            return false
        }
        val refSample = ComicExporter.decodeBitmapSafely(referenceFile, 256, 256) ?: return false
        val refStats = try {
            val buf = IntArray(refSample.width * refSample.height)
            refSample.getPixels(buf, 0, refSample.width, 0, 0, refSample.width, refSample.height)
            computeStats(buf)
        } finally {
            if (!refSample.isRecycled) refSample.recycle()
        } ?: return false

        val maxSide = 8192
        val maxPixels = 16_000_000L
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(targetFile.absolutePath, boundsOpts)
        if (boundsOpts.outWidth !in 1..maxSide || boundsOpts.outHeight !in 1..maxSide ||
            boundsOpts.outWidth.toLong() * boundsOpts.outHeight.toLong() > maxPixels
        ) {
            return false
        }
        val opts = BitmapFactory.Options().apply {
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeFile(targetFile.absolutePath, opts) ?: return false
        var changed = false
        try {
            val total = bmp.width.toLong() * bmp.height.toLong()
            if (total <= 0L || total > maxPixels) return false
            val row = IntArray(bmp.width)
            // Compute stats via downsampled stride so high-res panels stay memory-friendly.
            val sampleStep = max(1, min(bmp.width, bmp.height) / 160)
            val sampled = IntArray(((bmp.height + sampleStep - 1) / sampleStep) * ((bmp.width + sampleStep - 1) / sampleStep))
            var si = 0
            var y = 0
            while (y < bmp.height) {
                bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
                var x = 0
                while (x < bmp.width) {
                    if (si < sampled.size) sampled[si++] = row[x]
                    x += sampleStep
                }
                y += sampleStep
            }
            val tgt = computeStats(sampled.copyOf(si)) ?: return false
            val alphaStrength = strength.coerceIn(0f, 1f)
            val meanDelta = (abs(tgt.meanR - refStats.meanR) +
                abs(tgt.meanG - refStats.meanG) +
                abs(tgt.meanB - refStats.meanB)) / 3f
            if (alphaStrength <= 0.01f || meanDelta < 4.5f) return false
            fun g(rs: Float, ts: Float) = (1f + ((if (ts > 1f) rs / ts else 1f).coerceIn(0.82f, 1.18f) - 1f) * alphaStrength).coerceIn(0.82f, 1.18f)
            fun s(rm: Float, tm: Float) = ((rm - tm) * alphaStrength).coerceIn(-24f, 24f)
            val gR = g(refStats.stdR, tgt.stdR); val gG = g(refStats.stdG, tgt.stdG); val gB = g(refStats.stdB, tgt.stdB)
            val sR = s(refStats.meanR, tgt.meanR); val sG = s(refStats.meanG, tgt.meanG); val sB = s(refStats.meanB, tgt.meanB)
            for (ry in 0 until bmp.height) {
                bmp.getPixels(row, 0, bmp.width, 0, ry, bmp.width, 1)
                for (rx in 0 until bmp.width) {
                    val px = row[rx]
                    if ((px ushr 24) < 16) continue
                    val r = (px ushr 16) and 0xFF
                    val gr = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    // 连续肤色保护阻尼：与像素数组路径一致，平滑减弱暖肤色区域全局色彩迁移。
                    val pScale = skinHarmonizeScale(r, gr, b)
                    val tr = ((r - tgt.meanR) * gR + tgt.meanR + sR)
                    val tg = ((gr - tgt.meanG) * gG + tgt.meanG + sG)
                    val tb = ((b - tgt.meanB) * gB + tgt.meanB + sB)
                    val nr = (r + (tr - r) * pScale).roundToInt().coerceIn(0, 255)
                    val ng = (gr + (tg - gr) * pScale).roundToInt().coerceIn(0, 255)
                    val nb = (b + (tb - b) * pScale).roundToInt().coerceIn(0, 255)
                    row[rx] = (px and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
                }
                bmp.setPixels(row, 0, bmp.width, 0, ry, bmp.width, 1)
            }
            val tmp = File(targetFile.parentFile ?: return false, ".harmonize_${targetFile.name}")
            val compressFormat = when (targetFile.extension.lowercase(java.util.Locale.ROOT)) {
                "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
                "webp" -> Bitmap.CompressFormat.WEBP
                else -> Bitmap.CompressFormat.PNG
            }
            val compressed = tmp.outputStream().use { out ->
                bmp.compress(compressFormat, 95, out)
            }
            if (compressed && tmp.isFile && tmp.length() > 0L) {
                com.huangguo.drama.media.moveFileAtomically(tmp, targetFile)
                changed = true
            } else {
                runCatching { tmp.delete() }
            }
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
        return changed
    }
}
