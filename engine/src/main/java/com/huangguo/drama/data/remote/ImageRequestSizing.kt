package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Seedream 5.5 accepts explicit sizes from 1280*720 to 2880*2880 total pixels.
 * https://docs.volcengine.com/docs/ark/seedream-5-5?lang=zh
 * Raise legacy sub-minimum sizes without changing their aspect ratio. Already valid
 * custom sizes and resolution tiers are passed through. Other models keep their sizing.
 */
internal fun modelCompatibleImageSize(config: ImageModelConfig, requestedSize: String): String {
    if (config.providerType != ImageProviderType.OPENAI_COMPAT ||
        !Regex("(?:^|[/:])(?:doubao-)?seedream-5[.-]5(?:[-/:]|$)", RegexOption.IGNORE_CASE)
            .containsMatchIn(config.modelName.trim())
    ) return requestedSize

    val parts = requestedSize.trim().lowercase().split('x', '*')
    if (parts.size != 2) return requestedSize
    val width = parts[0].trim().toIntOrNull()?.takeIf { it > 0 } ?: return requestedSize
    val height = parts[1].trim().toIntOrNull()?.takeIf { it > 0 } ?: return requestedSize
    if (width.toLong() * height >= 1280L * 720L) return requestedSize

    var a = width
    var b = height
    while (b != 0) {
        val remainder = a % b
        a = b
        b = remainder
    }
    val ratioWidth = width / a
    val ratioHeight = height / a
    // 960x1280 is a valid 3:4 baseline; align both axes to 8 pixels.
    val scale = (ceil(sqrt(960.0 * 1280.0 / (ratioWidth.toDouble() * ratioHeight)) / 8.0) * 8).toInt()
    val scaledWidth = ratioWidth.toLong() * scale
    val scaledHeight = ratioHeight.toLong() * scale
    if (scaledWidth * scaledHeight <= 2880L * 2880L) return "${scaledWidth}x${scaledHeight}"

    // Coprime custom dimensions can require an excessive exact-ratio multiple.
    // In that case preserve the ratio to the nearest 8-pixel grid instead.
    val factor = sqrt(960.0 * 1280.0 / (width.toDouble() * height))
    val roundedWidth = (ceil(width * factor / 8.0) * 8).toInt()
    val roundedHeight = (ceil(height * factor / 8.0) * 8).toInt()
    return "${roundedWidth}x${roundedHeight}"
}
