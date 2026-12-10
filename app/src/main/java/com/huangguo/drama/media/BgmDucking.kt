package com.huangguo.drama.media

/**
 * 人声出现时 BGM 的目标增益比例。
 *
 * 预演播放器与最终 Media3 混剪必须共用同一口径，避免「预演所听非成片所得」。
 */
const val VOICE_DUCK_GAIN_RATIO: Float = 0.45f

/**
 * 计算人声闪避后的 BGM 增益。
 *
 * @param baseVolume 用户设置的 BGM 基础音量（0..1）。
 * @return 压低后的增益，限制在可听但不抢人声的区间内。
 */
fun resolveVoiceDuckedBgmGain(baseVolume: Float): Float {
    val base = baseVolume.coerceIn(0f, 1f)
    if (base <= 0f) return 0f
    return (base * VOICE_DUCK_GAIN_RATIO).coerceIn(0.03f, 0.5f)
}
