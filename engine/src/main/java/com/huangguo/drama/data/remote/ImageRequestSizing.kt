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

/** Keep exact comic ratios on the model grid. Coprime custom sizes may need rounding. */
private fun fitSize(w: Int, h: Int, target: Double, grid: Int, min: Long, max: Long, edge: Int, limit: Int): String {
    val ratio = w.toDouble() / h
    val cap = minOf(max.toDouble(), edge.toDouble() * edge * minOf(ratio, 1 / ratio))
    val area = target.coerceIn(min.toDouble(), cap)
    var a = w
    var b = h
    while (b != 0) { val r = a % b; a = b; b = r }
    val x = w / a * grid
    val y = h / a * grid
    val unit = x.toDouble() * y
    val step = minOf(ceil(sqrt(area / unit)), floor(sqrt(cap / unit))).toInt()
    if (step > 0 && step * step.toDouble() * unit >= min && unit <= area / 16) {
        return "${x * step}x${y * step}"
    }
    val width = sqrt(area * ratio) / grid
    val height = sqrt(area / ratio) / grid
    val up = floor(width) * floor(height) * grid * grid < min
    fun align(v: Double) = (if (up) ceil(v) else floor(v)).toInt() * grid
    val outW = align(width)
    val outH = align(height)
    return "${minOf(outW, outH * limit)}x${minOf(outH, outW * limit)}"
}

internal fun modelCompatibleImageSize(config: ImageModelConfig, requestedSize: String): String =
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

internal fun sizedForAspect(config: ImageModelConfig, requestedSize: String, panelSize: String?): String {
    if (config.providerType == ImageProviderType.COMFYUI) {
        val raw = panelSize ?: requestedSize
        val (w, h) = pixels(raw) ?: return raw
        return comfySdxlBucketSize(w, h)
    }
    if (config.providerType != ImageProviderType.OPENAI_COMPAT) return panelSize ?: requestedSize
    val model = config.modelName.trim().lowercase().replace('.', '-')
    val version = seedream.find(model)?.groupValues?.get(1)
    val generation = config.gptImageGeneration()
    val isAgnes = model.contains("agnes-image") || model.startsWith("agnes-") || model.contains("/agnes-")
    val tier = if (config.usesMagpie()) when (requestedSize.trim().uppercase()) {
        "1K" -> 1024
        "2K" -> 2048
        "4K" -> 4096
        else -> null
    } else null
    val requested = pixels(requestedSize) ?: tier?.let { it to it }
    require(!config.usesMagpie() || requested != null) { "Magpie 分辨率请填写 1K、2K、4K 或有效的宽x高" }
    val (w, h) = panelSize?.let(::pixels) ?: requested ?: return requestedSize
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
    val limit = if (usesModernGrid) 3 else 16
    require(maxOf(w, h) <= minOf(w, h) * limit) { "当前模型不支持该宽高比，请选择 1:$limit 到 $limit:1 的尺寸" }
    val area = w.toLong() * h
    val target = requested?.let { it.first.toLong() * it.second }?.takeIf { panelSize == null || it >= min } ?: area
    if (target == area && area in min..max && maxOf(w, h) <= edge &&
        (!usesModernGrid || (w % grid == 0 && h % grid == 0))) return "${w}x$h"
    val desired = if (target < min && min == 921600L) 960L * 1280 else target
    return fitSize(w, h, desired.toDouble(), grid, min, max, edge, limit)
}
