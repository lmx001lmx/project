package com.huangguo.drama.media

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow

/**
 * 人声出现时 BGM 的目标增益比例。
 *
 * 预演播放器与最终 Media3 混剪必须共用同一口径，避免「预演所听非成片所得」。
 */
const val VOICE_DUCK_GAIN_RATIO: Float = 0.45f

/**
 * 人声闪避时间包络的默认压低比例（与 [VOICE_DUCK_GAIN_RATIO] 保持一致）。
 */
const val DUCKED_GAIN_RATIO: Float = VOICE_DUCK_GAIN_RATIO

/**
 * 单段人声闪避时间区间（毫秒，半开/闭区间 `[startMs, endMs]`）。
 */
data class DuckingInterval(
    val startMs: Long,
    val endMs: Long
)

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

/**
 * BGM 动态时间包络人声闪避算法（Attack / Sustain / Release）。
 */
object BgmDucking {

    /** 人声区间内 BGM 相对原始增益的默认压低比例。 */
    const val DUCKED_GAIN_RATIO: Float = VOICE_DUCK_GAIN_RATIO

    /** 进入人声区间前的默认感知下压时长（毫秒）。 */
    const val DEFAULT_ATTACK_MS: Long = 250L

    /** 离开人声区间后的默认感知回升时长（毫秒）。 */
    const val DEFAULT_RELEASE_MS: Long = 350L

    /** 对数包络在极端静音边界（0.0f）时使用的 -60 dB 过渡底值。 */
    private const val LOG_ENVELOPE_FLOOR_GAIN: Double = 1e-3

    /**
     * 规范化并合并重叠或相邻的人声闪避区间。
     *
     * - 负起止时间会被裁剪至 `0L`；
     * - 无效区间（`endMs <= startMs`）会被剔除；
     * - 重叠或首尾相接（`next.startMs <= current.endMs`）的区间自动合并。
     */
    fun mergeDuckingIntervals(intervals: List<DuckingInterval>): List<DuckingInterval> {
        if (intervals.isEmpty()) return emptyList()

        val valid = ArrayList<DuckingInterval>(intervals.size)
        for (interval in intervals) {
            val start = interval.startMs.coerceAtLeast(0L)
            val end = interval.endMs.coerceAtLeast(0L)
            if (end > start) {
                valid += DuckingInterval(startMs = start, endMs = end)
            }
        }
        if (valid.isEmpty()) return emptyList()
        if (valid.size == 1) return valid

        valid.sortWith(compareBy<DuckingInterval> { it.startMs }.thenBy { it.endMs })

        val merged = ArrayList<DuckingInterval>(valid.size)
        var currentStart = valid[0].startMs
        var currentEnd = valid[0].endMs
        for (i in 1 until valid.size) {
            val next = valid[i]
            if (next.startMs <= currentEnd) {
                if (next.endMs > currentEnd) {
                    currentEnd = next.endMs
                }
            } else {
                merged += DuckingInterval(startMs = currentStart, endMs = currentEnd)
                currentStart = next.startMs
                currentEnd = next.endMs
            }
        }
        merged += DuckingInterval(startMs = currentStart, endMs = currentEnd)
        return merged
    }

    /**
     * 计算指定时间点 [positionMs] 的 BGM 动态包络增益系数（范围 `[duckedGainRatio, 1.0f]`）。
     *
     * - 区间外返回 `1.0f`；
     * - 进入区间前 [attackMs] 内按感知对数/等功率余弦包络从 `1.0f` 平滑下降至 [duckedGainRatio]；
     * - 区间内 `[startMs, endMs]` 维持 [duckedGainRatio]；
     * - 离开区间后 [releaseMs] 内按感知对数/等功率余弦包络从 [duckedGainRatio] 平滑回升至 `1.0f`；
     * - 若相邻区间的 Release 与下一区间的 Attack 重叠，取较小增益以保证平滑过渡。
     */
    fun computeEnvelopeGain(
        positionMs: Long,
        intervals: List<DuckingInterval>,
        duckedGainRatio: Float = DUCKED_GAIN_RATIO,
        attackMs: Long = DEFAULT_ATTACK_MS,
        releaseMs: Long = DEFAULT_RELEASE_MS
    ): Float {
        if (intervals.isEmpty() || positionMs < 0L) return 1.0f

        val targetRatio = if (duckedGainRatio.isNaN()) {
            DUCKED_GAIN_RATIO
        } else {
            duckedGainRatio.coerceIn(0f, 1f)
        }
        if (targetRatio >= 1.0f) return 1.0f

        val normalized = if (isAlreadyMerged(intervals)) {
            intervals
        } else {
            mergeDuckingIntervals(intervals)
        }
        if (normalized.isEmpty()) return 1.0f

        val safeAttackMs = attackMs.coerceAtLeast(0L)
        val safeReleaseMs = releaseMs.coerceAtLeast(0L)
        var minGain = 1.0f

        for (interval in normalized) {
            if (positionMs in interval.startMs..interval.endMs) {
                return targetRatio
            }
            if (safeAttackMs > 0L && positionMs < interval.startMs) {
                val attackStart = interval.startMs - safeAttackMs
                if (positionMs >= attackStart) {
                    val progress = ((positionMs - attackStart).toFloat() / safeAttackMs.toFloat())
                        .coerceIn(0f, 1f)
                    val gain = computePerceptualDuckGain(progress = progress, targetRatio = targetRatio)
                    if (gain < minGain) minGain = gain
                }
            } else if (safeReleaseMs > 0L && positionMs > interval.endMs) {
                val elapsed = positionMs - interval.endMs
                if (elapsed <= safeReleaseMs) {
                    val progress = (elapsed.toFloat() / safeReleaseMs.toFloat())
                        .coerceIn(0f, 1f)
                    val gain = computePerceptualDuckGain(progress = 1.0f - progress, targetRatio = targetRatio)
                    if (gain < minGain) minGain = gain
                }
            }
        }
        return minGain.coerceIn(targetRatio, 1.0f)
    }

    /**
     * 感知对数 + 等功率余弦 S 曲线包络插值：
     * - `progress = 0.0` -> `1.0f`（全音量）
     * - `progress = 1.0` -> `targetRatio`（完全闪避）
     * - 端点一阶导数为 0，在 dB 域平滑过渡且对 `targetRatio in 0.0..1.0` 全边界合法单调。
     */
    private fun computePerceptualDuckGain(progress: Float, targetRatio: Float): Float {
        val p = progress.coerceIn(0f, 1f).toDouble()
        if (p <= 0.0) return 1.0f
        if (p >= 1.0) return targetRatio
        if (targetRatio >= 1.0f) return 1.0f

        val shaped = 0.5 * (1.0 - cos(PI * p))
        val ratio = targetRatio.toDouble().coerceIn(0.0, 1.0)
        val gain = if (ratio >= LOG_ENVELOPE_FLOOR_GAIN) {
            ratio.pow(shaped)
        } else {
            val raw = LOG_ENVELOPE_FLOOR_GAIN.pow(shaped)
            val normalized = (raw - LOG_ENVELOPE_FLOOR_GAIN) / (1.0 - LOG_ENVELOPE_FLOOR_GAIN)
            ratio + (1.0 - ratio) * normalized
        }
        return if (gain.isFinite()) gain.toFloat().coerceIn(targetRatio, 1.0f) else targetRatio
    }

    private fun isAlreadyMerged(intervals: List<DuckingInterval>): Boolean {
        var prevEnd = -1L
        for (interval in intervals) {
            if (interval.startMs < 0L || interval.endMs <= interval.startMs) return false
            if (prevEnd >= 0L && interval.startMs <= prevEnd) return false
            prevEnd = interval.endMs
        }
        return true
    }
}

/**
 * 顶层便捷函数：规范化并合并重叠或相邻的人声闪避区间。
 */
fun mergeDuckingIntervals(intervals: List<DuckingInterval>): List<DuckingInterval> =
    BgmDucking.mergeDuckingIntervals(intervals)

/**
 * 顶层便捷函数：计算指定时间点的 BGM 动态包络增益系数。
 */
fun computeEnvelopeGain(
    positionMs: Long,
    intervals: List<DuckingInterval>,
    duckedGainRatio: Float = BgmDucking.DUCKED_GAIN_RATIO,
    attackMs: Long = BgmDucking.DEFAULT_ATTACK_MS,
    releaseMs: Long = BgmDucking.DEFAULT_RELEASE_MS
): Float = BgmDucking.computeEnvelopeGain(
    positionMs = positionMs,
    intervals = intervals,
    duckedGainRatio = duckedGainRatio,
    attackMs = attackMs,
    releaseMs = releaseMs
)
