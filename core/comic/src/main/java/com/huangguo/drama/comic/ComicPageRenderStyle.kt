package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 可配置的漫画页面渲染样式（配色、字体、描边粗细与拟声字旋转角度）。
 * 所有字段默认值与历史硬编码保持一致，默认样式输出等价。
 */
data class ComicPageRenderStyle(
    val paperWarm: Int = 0xFFF6EFE2.toInt(),
    val paperMono: Int = 0xFFF3F3F1.toInt(),
    val narrationBg: Int = 0xFFFAF4E4.toInt(),
    val narrationMono: Int = 0xFFF2F2F2.toInt(),
    val shoutBg: Int = 0xFFFFFBF0.toInt(),
    val ink: Int = 0xFF141418.toInt(),
    val sfxAccent: Int = 0xFFC81E1E.toInt(),
    val mutedText: Int = 0xFF6B655C.toInt(),
    val stripBg: Int = 0xFFFAF9F6.toInt(),
    val whisperInk: Int = 0xFF3A3A44.toInt(),
    val bubbleFill: Int = Color.WHITE,
    val whisperFill: Int = 0xF5FFFFFF.toInt(),
    val sfxOutlineColor: Int = Color.WHITE,
    val bodyTypeface: Typeface? = null,
    val serifTypeface: Typeface? = null,
    val sfxTypeface: Typeface? = null,
    val panelBorderWidthScale: Float = 1f,
    val pageBorderWidthScale: Float = 1f,
    val bubbleStrokeWidthScale: Float = 1f,
    val sfxStrokeWidthScale: Float = 1f,
    val sfxRotationDegrees: Float = -11f
) {
    companion object {
        val DEFAULT = ComicPageRenderStyle()

        fun fromTypography(config: ComicTypographyConfig?): ComicPageRenderStyle {
            if (config == null) return DEFAULT
            return DEFAULT.copy(
                sfxAccent = parseHexColorOrNull(config.sfxAccentHex) ?: DEFAULT.sfxAccent,
                ink = parseHexColorOrNull(config.inkHex) ?: DEFAULT.ink,
                bodyTypeface = loadTypefaceSafely(config.bodyFontPath),
                serifTypeface = loadTypefaceSafely(config.serifFontPath),
                sfxTypeface = loadTypefaceSafely(config.sfxFontPath),
                panelBorderWidthScale = config.panelBorderWidthScale.coerceIn(0.25f, 3f),
                pageBorderWidthScale = config.pageBorderWidthScale.coerceIn(0.25f, 3f),
                bubbleStrokeWidthScale = config.bubbleStrokeWidthScale.coerceIn(0.25f, 3f),
                sfxStrokeWidthScale = config.sfxStrokeWidthScale.coerceIn(0.25f, 3f),
                sfxRotationDegrees = config.sfxRotationDegrees.coerceIn(-45f, 45f)
            )
        }

        internal fun parseHexColorOrNull(raw: String): Int? {
            val clean = raw.trim().removePrefix("#")
            if (clean.length != 6 && clean.length != 8) return null
            return try {
                Color.parseColor("#$clean")
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        internal fun loadTypefaceSafely(rawPath: String): Typeface? {
            val path = rawPath.trim().removePrefix("file://")
            if (path.isEmpty()) return null
            val lower = path.lowercase(Locale.ROOT)
            if (!lower.endsWith(".ttf") && !lower.endsWith(".otf") && !lower.endsWith(".ttc")) return null
            val file = File(path)
            if (!file.isFile || !file.canRead() || file.length() <= 0L) return null
            return try {
                Typeface.createFromFile(file)
            } catch (_: RuntimeException) {
                null
            }
        }
    }
}

/**
 * 连续灰阶、局部点缀色保留、对比度/黑白场、暗角、底端渐暗与纸纹颗粒纯像素后处理。
 * 无额外整幅 Bitmap 拷贝，仅按行分配缓冲，兼容 Android 与 Robolectric JVM。
 */
internal object ComicToneProcessor {

    fun applyInPlace(bitmap: Bitmap, config: ComicTonePostProcess) {
        if (!config.hasEffect() || bitmap.width <= 0 || bitmap.height <= 0 || !bitmap.isMutable) return
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)

        val mode = config.mode
        val bp = config.blackPoint.coerceIn(0f, 0.45f)
        val wp = config.whitePoint.coerceIn(bp + 0.05f, 1.0f)
        val invRange = 1f / (wp - bp)
        val contrast = when (mode) {
            ComicToneMode.MONO_HIGH_CONTRAST -> max(config.contrast.coerceIn(0.5f, 2.2f), 1.28f)
            else -> config.contrast.coerceIn(0.5f, 2.2f)
        }
        val spotThreshold = config.spotSaturationThreshold.coerceIn(0.05f, 0.95f)
        val spotLow = (spotThreshold * 0.72f).coerceIn(0f, 0.94f)
        val spotHigh = (spotThreshold * 1.25f).coerceIn(spotLow + 0.04f, 1.0f)
        val spotPreservation = config.spotPreservation.coerceIn(0f, 1f)
        val vigStrength = config.vignetteStrength.coerceIn(0f, 1f)
        val bottomFade = config.bottomFadeDarkness.coerceIn(0f, 1f)
        val grainStrength = config.grainStrength.coerceIn(0f, 0.25f)
        val warmGlow = config.warmGlowStrength.coerceIn(0f, 0.6f)
        val invW = 2f / w.toFloat()
        val invH = 2f / h.toFloat()

        fun curve(v: Float): Float {
            val leveled = ((v - bp) * invRange).coerceIn(0f, 1f)
            val linear = ((leveled - 0.5f) * contrast + 0.5f).coerceIn(0f, 1f)
            return if (mode == ComicToneMode.MONO_HIGH_CONTRAST) {
                val sCurve = linear * linear * (3f - 2f * linear)
                linear * 0.65f + sCurve * 0.35f
            } else {
                linear
            }
        }

        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            val yf = (y + 0.5f) / h.toFloat()
            val ny = (y + 0.5f) * invH - 1f
            val nySq = ny * ny
            val bottomFactor = if (bottomFade > 0.001f) {
                1f - smoothstep(0.60f, 1.0f, yf) * bottomFade
            } else {
                1f
            }

            for (x in 0 until w) {
                val px = row[x]
                val a = (px ushr 24) and 0xFF
                if (a == 0) continue
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF

                val rf = r / 255f
                val gf = g / 255f
                val bf = b / 255f

                var outR: Float
                var outG: Float
                var outB: Float

                when (mode) {
                    ComicToneMode.NONE -> {
                        outR = curve(rf)
                        outG = curve(gf)
                        outB = curve(bf)
                    }

                    ComicToneMode.SOFT_GRAYSCALE,
                    ComicToneMode.MONO_HIGH_CONTRAST -> {
                        val gray = curve(0.299f * rf + 0.587f * gf + 0.114f * bf)
                        outR = gray
                        outG = gray
                        outB = gray
                    }

                    ComicToneMode.GRAYSCALE_SPOT_COLOR -> {
                        val maxC = max(r, max(g, b))
                        val minC = min(r, min(g, b))
                        val sat = if (maxC > 0) (maxC - minC).toFloat() / maxC.toFloat() else 0f
                        val valMask = ((maxC - 16f) / 28f).coerceIn(0f, 1f)
                        val keepChroma = smoothstep(spotLow, spotHigh, sat) * valMask * spotPreservation
                        val gray = curve(0.299f * rf + 0.587f * gf + 0.114f * bf)
                        if (keepChroma <= 0.001f) {
                            outR = gray
                            outG = gray
                            outB = gray
                        } else {
                            outR = gray + (curve(rf) - gray) * keepChroma
                            outG = gray + (curve(gf) - gray) * keepChroma
                            outB = gray + (curve(bf) - gray) * keepChroma
                        }
                    }
                }

                var shade = bottomFactor
                if (vigStrength > 0.001f) {
                    val nx = (x + 0.5f) * invW - 1f
                    val dist = sqrt(nx * nx + nySq)
                    shade *= (1f - smoothstep(0.65f, 1.48f, dist) * vigStrength)
                }

                outR *= shade
                outG *= shade
                outB *= shade

                if (grainStrength > 0.001f) {
                    var hVal = x * 374761393 + y * 668265263
                    hVal = (hVal xor (hVal ushr 13)) * 1274126177
                    hVal = hVal xor (hVal ushr 16)
                    val noise = ((hVal and 0xFF) / 127.5f - 1f) * grainStrength
                    outR += noise
                    outG += noise
                    outB += noise
                }

                val ri = (outR * 255f).roundToInt().coerceIn(0, 255)
                val gi = (outG * 255f).roundToInt().coerceIn(0, 255)
                val bi = (outB * 255f).roundToInt().coerceIn(0, 255)
                row[x] = (a shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
            bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
        if (warmGlow > 0.001f && mode != ComicToneMode.MONO_HIGH_CONTRAST) {
            applySpatialWarmBloom(bitmap, warmGlow, warmTint = mode != ComicToneMode.SOFT_GRAYSCALE)
        }
    }

    /** 降采样可分离水平+垂直盒式模糊高光溢色（真实空间柔光 Bloom），避免仅逐像素提亮发白；软灰阶模式自动转为中性柔光。 */
    private fun applySpatialWarmBloom(bitmap: Bitmap, strength: Float, warmTint: Boolean = true) {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return
        val scale = max(1, max(w, h) / 160)
        val bw = max(4, w / scale)
        val bh = max(4, h / scale)
        val small = Bitmap.createScaledBitmap(bitmap, bw, bh, true)
        val tmp = FloatArray(bw * bh)
        val glow = FloatArray(bw * bh)
        val smallPx = IntArray(bw * bh)
        try {
            small.getPixels(smallPx, 0, bw, 0, 0, bw, bh)
            for (i in smallPx.indices) {
                val p = smallPx[i]
                val r = ((p ushr 16) and 0xFF) / 255f
                val g = ((p ushr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                val luma = 0.299f * r + 0.587f * g + 0.114f * b
                tmp[i] = smoothstep(0.56f, 1.0f, luma)
            }
            val radius = 3
            val win = radius * 2 + 1
            for (y in 0 until bh) {
                val base = y * bw
                for (x in 0 until bw) {
                    var sum = 0f
                    for (k in -radius..radius) {
                        sum += tmp[base + (x + k).coerceIn(0, bw - 1)]
                    }
                    glow[base + x] = sum / win
                }
            }
            for (x in 0 until bw) {
                for (y in 0 until bh) {
                    var sum = 0f
                    for (k in -radius..radius) {
                        sum += glow[(y + k).coerceIn(0, bh - 1) * bw + x]
                    }
                    tmp[y * bw + x] = (sum / win).coerceIn(0f, 1f)
                }
            }
            val row = IntArray(w)
            for (y in 0 until h) {
                bitmap.getPixels(row, 0, w, 0, y, w, 1)
                val sy = (y * bh / h).coerceIn(0, bh - 1)
                val rowBase = sy * bw
                for (x in 0 until w) {
                    val px = row[x]
                    val a = (px ushr 24) and 0xFF
                    if (a == 0) continue
                    val sx = (x * bw / w).coerceIn(0, bw - 1)
                    val bVal = tmp[rowBase + sx] * strength
                    if (bVal <= 0.002f) continue
                    val r = ((px ushr 16) and 0xFF) / 255f
                    val g = ((px ushr 8) and 0xFF) / 255f
                    val b = (px and 0xFF) / 255f
                    val rGain = if (warmTint) 0.48f else 0.32f
                    val gGain = if (warmTint) 0.30f else 0.32f
                    val bGain = if (warmTint) 0.16f else 0.32f
                    val nr = ((r + bVal * rGain * (1f - r * 0.3f)) * 255f).roundToInt().coerceIn(0, 255)
                    val ng = ((g + bVal * gGain * (1f - g * 0.3f)) * 255f).roundToInt().coerceIn(0, 255)
                    val nb = ((b + bVal * bGain * (1f - b * 0.3f)) * 255f).roundToInt().coerceIn(0, 255)
                    row[x] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
                bitmap.setPixels(row, 0, w, 0, y, w, 1)
            }
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
