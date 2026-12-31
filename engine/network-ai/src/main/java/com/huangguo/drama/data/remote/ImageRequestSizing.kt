package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

private val dimensions = Regex("""(\d{1,5})\s*[xX×*]\s*(\d{1,5})""")
private val seedream = Regex("""(?:^|[/:])(?:doubao-)?seedream-(4-0|4-5|5-0-pro|5-0-flash|5-(?:0-)?lite|5-5)(?:[-/:]|$)""")

private fun pixels(text: String): Pair<Int, Int>? {
    val (w, h) = dimensions.matchEntire(text.trim())?.destructured ?: return null
    return (w.toInt() to h.toInt()).takeIf { it.first > 0 && it.second > 0 }
}

private fun gcdLong(a0: Long, b0: Long): Long {
    var a = kotlin.math.abs(a0)
    var b = kotlin.math.abs(b0)
    while (b != 0L) { val r = a % b; a = b; b = r }
    return a.coerceAtLeast(1L)
}

private fun lcmLong(a: Long, b: Long): Long = a / gcdLong(a, b) * b

private fun bestScaledSize(
    bw: Long, bh: Long, targetArea: Double, minArea: Long, maxArea: Long, edge: Int
): Pair<Int, Int>? {
    val edgeL = edge.toLong()
    if (bw <= 0L || bh <= 0L || bw > edgeL || bh > edgeL) return null
    val unit = bw * bh
    if (unit > maxArea) return null
    var sHi = minOf(edgeL / bw, edgeL / bh, floor(sqrt(maxArea.toDouble() / unit)).toLong()).toInt()
    while (sHi > 0 && (sHi.toLong() * sHi.toLong() * unit > maxArea || bw * sHi.toLong() > edgeL || bh * sHi.toLong() > edgeL)) sHi--
    var sLo = maxOf(1L, ceil(sqrt(minArea.toDouble() / unit)).toLong()).toInt()
    while (sLo > 1 && (sLo - 1).toLong() * (sLo - 1).toLong() * unit >= minArea) sLo--
    while (sLo <= sHi && sLo.toLong() * sLo.toLong() * unit < minArea) sLo++
    if (sLo > sHi || sHi < 1) return null
    var s = minOf(maxOf(ceil(sqrt(targetArea / unit)).toInt(), sLo), sHi)
    while (s > sLo && s.toLong() * s.toLong() * unit > maxArea) s--
    while (s < sHi && (s + 1).toLong() * (s + 1).toLong() * unit <= targetArea) s++
    val outW = (bw * s.toLong()).toInt()
    val outH = (bh * s.toLong()).toInt()
    return outW to outH
}

/**
 * Returns a grid-aligned size honoring the model's max aspect ratio [aspectLimit], pixel range [minArea, maxArea],
 * and physical side cap [edge]. Ultra-long webtoon ratios beyond [aspectLimit] are clamped to the model limit
 * instead of throwing. [minArea] is kept whenever physically achievable under [edge] and [aspectLimit].
 */
private fun fitSize(
    w: Int, h: Int, target: Double, grid: Int, minArea: Long, maxArea: Long, edge: Int, aspectLimit: Int
): String {
    require(w > 0 && h > 0) { "图片尺寸必须为正整数" }
    require(grid >= 1 && edge > 0 && aspectLimit >= 1 && minArea > 0L && maxArea >= minArea && target.isFinite() && target > 0.0) {
        "图片尺寸约束无效"
    }
    val g = maxOf(1, grid)
    val rawRatio = w.toDouble() / h
    val ratio = rawRatio.coerceIn(1.0 / aspectLimit, aspectLimit.toDouble())
    val targetArea = target.coerceIn(minArea.toDouble(), maxArea.toDouble())

    // 1) Exact-ratio grid-aligned sizes when the requested ratio itself is within the model limit.
    if (rawRatio <= aspectLimit && rawRatio >= 1.0 / aspectLimit) {
        val d = gcdLong(w.toLong(), h.toLong())
        val rw = (w.toLong() / d).toInt()
        val rh = (h.toLong() / d).toInt()
        val s0 = lcmLong(g.toLong() / gcdLong(rw.toLong(), g.toLong()), g.toLong() / gcdLong(rh.toLong(), g.toLong())).toInt()
        val fit = bestScaledSize(rw.toLong() * s0.toLong(), rh.toLong() * s0.toLong(), targetArea, minArea, maxArea, edge)
        if (fit != null && fit.first % g == 0 && fit.second % g == 0) {
            return "${fit.first}x${fit.second}"
        }
    }

    // 2) Clamped-limit exact ratio (e.g. 1:3 or 3:1 for ultra-long webtoon cross-cells).
    if (rawRatio > aspectLimit || rawRatio < 1.0 / aspectLimit) {
        val crw = if (rawRatio > aspectLimit) aspectLimit.toLong() else 1L
        val crh = if (rawRatio > aspectLimit) 1L else aspectLimit.toLong()
        val s0 = lcmLong(g.toLong() / gcdLong(crw, g.toLong()), g.toLong() / gcdLong(crh, g.toLong())).toInt()
        val fit = bestScaledSize(crw * s0.toLong(), crh * s0.toLong(), targetArea, minArea, maxArea, edge)
        if (fit != null && fit.first % g == 0 && fit.second % g == 0) {
            return "${fit.first}x${fit.second}"
        }
    }

    // 3) General grid-aligned integer-unit search: guarantees grid alignment, edge/limit caps and area >= minArea
    // whenever any grid-aligned candidate satisfies them (never breaks constraints via post-hoc minOf).
    val edgeUnits = edge / g
    val limitG = aspectLimit.toLong() * g
    var bestGeneralScore = Double.POSITIVE_INFINITY
    var bestGeneralW = 0
    var bestGeneralH = 0
    var bestFallbackScore = Double.POSITIVE_INFINITY
    var bestFallbackW = 0
    var bestFallbackH = 0
    for (wu in 1..edgeUnits) {
        val outW = wu * g
        val hLoLim = ((outW.toLong() + limitG - 1L) / limitG).toInt()
        val hHiLim = (outW.toLong() * aspectLimit / g).toInt()
        val hHiArea = (maxArea / (outW.toLong() * g)).toInt()
        val hLo = maxOf(1, hLoLim)
        val hHi = minOf(edgeUnits, hHiLim, hHiArea)
        if (hLo > hHi) continue
        for (hu in intArrayOf(hLo, hHi)) {
            val outH = hu * g
            val area = outW.toLong() * outH
            val score = kotlin.math.abs(kotlin.math.ln(area.toDouble() / targetArea)) +
                2.0 * kotlin.math.abs(kotlin.math.ln((outW.toDouble() / outH.toDouble()) / ratio))
            if (score < bestFallbackScore) {
                bestFallbackScore = score
                bestFallbackW = outW
                bestFallbackH = outH
            }
        }
        val hLoMin = ((minArea + outW.toLong() * g - 1L) / (outW.toLong() * g)).toInt()
        val lo = maxOf(hLo, hLoMin)
        if (lo > hHi) continue
        val idealHu = (targetArea / outW.toDouble()) / g.toDouble()
        val options = intArrayOf(lo, hHi, floor(idealHu).toInt(), ceil(idealHu).toInt())
        for (hu in options) {
            if (hu < lo || hu > hHi) continue
            val outH = hu * g
            val area = outW.toLong() * outH
            if (area < minArea || area > maxArea) continue
            val score = kotlin.math.abs(kotlin.math.ln((outW.toDouble() / outH.toDouble()) / ratio)) * 4.0 +
                kotlin.math.abs(kotlin.math.ln(area.toDouble() / targetArea))
            if (score < bestGeneralScore) {
                bestGeneralScore = score
                bestGeneralW = outW
                bestGeneralH = outH
            }
        }
    }
    if (bestGeneralW > 0 && bestGeneralH > 0) return "${bestGeneralW}x${bestGeneralH}"
    if (bestFallbackW > 0 && bestFallbackH > 0) return "${bestFallbackW}x${bestFallbackH}"
    val lastW = maxOf(g, minOf(edge, g))
    val lastH = maxOf(g, ((g.toLong() + limitG - 1L) / limitG).toInt() * g).coerceAtMost(maxOf(g, edge / g * g))
    return "${lastW}x${lastH}"
}

fun modelCompatibleImageSize(config: ImageModelConfig, requestedSize: String): String =
    sizedForAspect(config, requestedSize, null)

internal fun comfySdxlBucketSize(w: Int, h: Int): String {
    if (w <= 0 || h <= 0) return "1024x1024"
    val ratio = w.toDouble() / h.toDouble()
    return when {
        ratio < 0.52 -> "640x1280"   // 1:2 / 超长竖格条漫
        ratio < 0.60 -> "768x1344"   // 9:16
        ratio < 0.70 -> "832x1216"   // 2:3
        ratio < 0.90 -> "896x1152"   // 3:4 / 4:5
        ratio <= 1.12 -> "1024x1024" // 1:1
        ratio <= 1.42 -> "1152x896"  // 4:3 / 5:4
        ratio <= 1.65 -> "1216x832"  // 3:2
        ratio <= 2.05 -> "1344x768"  // 16:9
        else -> "1536x640"           // 21:9
    }
}

fun sizedForAspect(config: ImageModelConfig, requestedSize: String, panelSize: String?): String {
    if (config.providerType == ImageProviderType.COMFYUI) {
        val raw = panelSize ?: requestedSize
        val (w, h) = pixels(raw) ?: return raw
        return comfySdxlBucketSize(w, h)
    }
    if (config.providerType != ImageProviderType.OPENAI_COMPAT) return panelSize ?: requestedSize
    val model = config.modelName.trim().lowercase().replace('.', '-')
    val version = seedream.find(model)?.groupValues?.get(1)
    val generation = config.gptImageGeneration()
    val isAgnes = config.isAgnesImage()
    val normalizedRequested = requestedSize.trim().uppercase()
    // Magpie speaks 1K/2K/4K tiers directly. Non-Magpie pixel-grid models keep bare K-tiers untouched
    // unless a concrete panel aspect (panelSize) is supplied, where 4K must map to the model's legal
    // max pixel budget along the panel ratio instead of silently collapsing to 1024/2K.
    val tier = when (normalizedRequested) {
        "1K" -> if (config.usesMagpie() || (panelSize != null && (version != null || isAgnes || generation != null))) 1024 else null
        "1.5K" -> if (!config.usesMagpie() && panelSize != null && (version != null || isAgnes || generation != null)) 1536 else null
        "2K" -> if (config.usesMagpie() || (panelSize != null && (version != null || isAgnes || generation != null))) 2048 else null
        "3K" -> if (config.usesMagpie() || (panelSize != null && (version != null || isAgnes || generation != null))) 3072 else null
        "4K" -> if (config.usesMagpie() || (panelSize != null && (version != null || isAgnes || generation != null))) 4096 else null
        else -> null
    }
    val requested = pixels(requestedSize) ?: tier?.let { it to it }
    require(!config.usesMagpie() || requested != null) { "Magpie 分辨率请填写 1K、2K、3K、4K 或有效的宽x高" }
    val panelPixels = panelSize?.let(::pixels)
    val (w, h) = panelPixels ?: requested ?: return requestedSize
    if (generation == "1") return when {
        w == h -> "1024x1024"
        w > h -> "1536x1024"
        else -> "1024x1536"
    }
    if (generation == null && version == null && !isAgnes && !config.usesMagpie()) return "${w}x$h"
    val usesModernGrid = generation != null || isAgnes
    val grid = if (usesModernGrid) 16 else 8
    val edge = if (usesModernGrid) 3840 else 65535
    val min = when {
        usesModernGrid -> 655360L
        version == "4-5" || version == "5-0-lite" || version == "5-lite" -> 3686400L
        else -> 921600L
    }
    val max = when (version) {
        "4-0", "4-5", "5-0-lite", "5-lite" -> 16777216L
        "5-0-pro", "5-0-flash" -> 4624220L
        else -> 8294400L
    }
    // Maximum aspect ratio supported by the model (distinct from grid alignment or edge cap).
    val aspectLimit = if (usesModernGrid) 3 else 16
    val area = w.toLong() * h
    val reqArea = requested?.let { it.first.toLong() * it.second }
    // Tier requests (1K/2K/4K) request a resolution budget along the panel aspect ratio, not a literal square.
    val target = reqArea?.takeIf { panelPixels == null || it >= min || tier != null } ?: area
    if (target == area && area in min..max && maxOf(w, h) <= edge &&
        maxOf(w, h) <= minOf(w, h) * aspectLimit &&
        (!usesModernGrid || (w % grid == 0 && h % grid == 0))) return "${w}x$h"
    val desired = if (tier == null && target < min && min == 921600L) 960L * 1280 else target
    return fitSize(w, h, desired.toDouble(), grid, min, max, edge, aspectLimit)
}
