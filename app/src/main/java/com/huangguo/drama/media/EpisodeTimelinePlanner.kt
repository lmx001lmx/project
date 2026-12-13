package com.huangguo.drama.media

import java.io.File

data class EpisodeBoundaryClip(val file: File, val durationMs: Long)

data class EpisodeBoundaryClips(
    val intro: EpisodeBoundaryClip? = null,
    val outro: EpisodeBoundaryClip? = null
)

/**
 * 成片时间线规划器：合成器、字幕导出（SRT/ASS）与剪辑工程导出（剪映/FCPXML）
 * 共用的唯一“镜头时长 + 源裁剪区间 + 循环衔接”来源。
 *
 * 此前字幕与剪辑工程各自估算时长，既没有考虑配音扩展、循环衔接与最小裁剪时长约束，
 * 也可能把未进成片的镜头算进时间线，导致字幕时间码与工程片段边界偏离成片。
 * 这里把成片的全部时长规则集中在一处，导出方只允许消费这里的计划。
 */
object EpisodeTimelinePlanner {

    /** 单个视频片段的最小裁剪时长：过短的片段会让 Media3 Transformer 崩溃。 */
    const val MIN_TRIM_DURATION_MS = 200L

    /**
     * 单镜时间线计划。
     *
     * @param sourceDurationMs 探测到的源视频时长；0 表示源文件不可用。
     * @param clipRanges 视频轨实际使用的源区间（循环时多段），总时长等于 [durationMs]。
     * @param durationMs 视频轨时长（已按最小裁剪时长向上取整到可实现值）。
     * @param startMs 该镜在成片时间线中的起点（已含片头）。
     */
    data class ShotTimelineEntry(
        val shotId: String,
        val sourceDurationMs: Long,
        val trimStartMs: Long,
        val trimEndMs: Long,
        val clipRanges: List<Pair<Long, Long>>,
        val durationMs: Long,
        val startMs: Long
    )

    /** 规划输入：与成片合成器使用的字段一一对应。 */
    data class ShotTimelineInput(
        val shotId: String,
        val sourceDurationMs: Long,
        val trimStartMs: Long,
        val trimEndMs: Long,
        val audioDurationMs: Long,
        val fallbackDurationMs: Long
    )

    fun computeEffectiveTrimRange(
        trimStartMs: Long,
        trimEndMs: Long,
        clipDurationMs: Long
    ): Pair<Long, Long> {
        if (clipDurationMs <= 0L) return 0L to 0L
        if (clipDurationMs <= MIN_TRIM_DURATION_MS) return 0L to clipDurationMs

        val safeStart = trimStartMs.coerceIn(0L, clipDurationMs)
        val rawEnd = if (trimEndMs <= 0L) {
            clipDurationMs
        } else {
            trimEndMs.coerceAtMost(clipDurationMs)
        }

        if (rawEnd - safeStart >= MIN_TRIM_DURATION_MS) {
            return safeStart to rawEnd
        }

        return if (safeStart + MIN_TRIM_DURATION_MS <= clipDurationMs) {
            safeStart to (safeStart + MIN_TRIM_DURATION_MS)
        } else {
            (clipDurationMs - MIN_TRIM_DURATION_MS) to clipDurationMs
        }
    }

    /**
     * 在“每段都不短于 [MIN_TRIM_DURATION_MS]、且不超过源裁剪区间”的约束下，
     * 向上取整到可实现的视频轨时长。视频轨与音频轨必须使用同一个值。
     */
    fun resolveAchievableClipTargetMs(
        trimStartMs: Long,
        trimEndMs: Long,
        targetDurationMs: Long
    ): Long {
        val safeStart = trimStartMs.coerceAtLeast(0L)
        val baseDurMs = (trimEndMs - safeStart).coerceAtLeast(1L)
        val safeTargetMs = targetDurationMs.coerceAtLeast(baseDurMs)
        val chunkCount = (safeTargetMs - 1L) / baseDurMs + 1L
        if (baseDurMs < MIN_TRIM_DURATION_MS) return chunkCount * baseDurMs
        return maxOf(safeTargetMs, chunkCount * MIN_TRIM_DURATION_MS)
    }

    /**
     * 循环衔接原视频裁剪区间，使视频轨总时长严格等于可实现的目标时长。
     * 尾段不再被丢弃（丢弃会让视频轨短于音频轨，多镜累计后音画错位）。
     */
    fun buildClipPlan(
        trimStartMs: Long,
        trimEndMs: Long,
        targetDurationMs: Long
    ): List<Pair<Long, Long>> {
        val safeStart = trimStartMs.coerceAtLeast(0L)
        val baseDurMs = (trimEndMs - safeStart).coerceAtLeast(1L)
        val safeEnd = safeStart + baseDurMs
        if (targetDurationMs <= baseDurMs) {
            return listOf(safeStart to safeEnd)
        }
        val achievableMs = resolveAchievableClipTargetMs(
            trimStartMs = trimStartMs,
            trimEndMs = trimEndMs,
            targetDurationMs = targetDurationMs
        )
        val chunkCount = ((achievableMs - 1L) / baseDurMs + 1L).toInt()
        val minimumChunkMs = minOf(baseDurMs, MIN_TRIM_DURATION_MS)
        var remainingMs = achievableMs
        return List(chunkCount) { index ->
            val remainingChunks = chunkCount - index - 1
            val durationMs = minOf(baseDurMs, remainingMs - remainingChunks * minimumChunkMs)
            remainingMs -= durationMs
            safeStart to (safeStart + durationMs)
        }
    }

    /** 循环计划的实际总时长。 */
    fun plannedDurationMs(plan: List<Pair<Long, Long>>): Long =
        plan.sumOf { (start, end) -> (end - start).coerceAtLeast(0L) }

    /**
     * 按成片规则生成整集时间线。
     *
     * 规则与合成器一致：裁剪区间 → 配音扩展（配音长于视频时补尾部留白）→
     * 循环衔接并向上取整到可实现时长 → 累加得到各镜起点。
     *
     * @param introDurationMs 片头时长（成片确实存在片头时传入）。
     */
    fun planShots(
        inputs: List<ShotTimelineInput>,
        introDurationMs: Long = 0L,
        alignedDurationsMs: List<Long> = emptyList()
    ): List<ShotTimelineEntry> {
        var cursorMs = introDurationMs.coerceAtLeast(0L)
        return inputs.mapIndexed { index, input ->
            val hasSource = input.sourceDurationMs > 0L
            val (trimStartMs, trimEndMs) = if (hasSource) {
                computeEffectiveTrimRange(
                    trimStartMs = input.trimStartMs,
                    trimEndMs = input.trimEndMs,
                    clipDurationMs = input.sourceDurationMs
                )
            } else {
                0L to input.fallbackDurationMs.coerceAtLeast(MIN_TRIM_DURATION_MS)
            }
            val baseDurationMs = (trimEndMs - trimStartMs).coerceAtLeast(1L)
            val targetDurationMs = alignedDurationsMs.getOrNull(index) ?: EpisodeAudioMixPipeline.computeEffectiveShotDurationMs(
                videoDurationMs = baseDurationMs,
                audioDurationMs = input.audioDurationMs
            )
            val clipRanges = buildClipPlan(
                trimStartMs = trimStartMs,
                trimEndMs = trimEndMs,
                targetDurationMs = targetDurationMs
            )
            val durationMs = plannedDurationMs(clipRanges).coerceAtLeast(1L)
            val entry = ShotTimelineEntry(
                shotId = input.shotId,
                sourceDurationMs = input.sourceDurationMs,
                trimStartMs = trimStartMs,
                trimEndMs = trimEndMs,
                clipRanges = clipRanges,
                durationMs = durationMs,
                startMs = cursorMs
            )
            cursorMs += durationMs
            entry
        }
    }
}
