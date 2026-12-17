package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot

enum class PacingIssueKind(val label: String) {
    CONSECUTIVE_SAME_SCALE("连续景别重复"),
    LOW_SCALE_VARIETY("景别层次单一")
}

data class PacingIssue(
    val kind: PacingIssueKind,
    val affectedShotIndexes: List<Int>,
    val message: String,
    val suggestion: String
)

data class ShotPacingReport(
    val totalShots: Int,
    val distinctScaleCount: Int,
    val maxConsecutiveSameScale: Int,
    val varietyScore: Int,
    val issues: List<PacingIssue>,
    val summary: String
) {
    val isHealthy: Boolean get() = issues.isEmpty()
    val rhythmScore: Int get() = varietyScore
    val summaryText: String get() = summary
}

typealias EpisodePacingReport = ShotPacingReport

data class PacingOptimizeResult(
    val updatedShots: List<StoryboardShot>,
    val modifiedCount: Int,
    val beforeScore: Int,
    val afterScore: Int
)

object ShotPacingAndVarietyAnalyzer {

    private const val MAX_CONSECUTIVE_SCALE = 3

    fun analyze(shots: List<StoryboardShot>): ShotPacingReport {
        if (shots.isEmpty()) {
            return ShotPacingReport(0, 0, 0, 100, emptyList(), "暂无漫画分格")
        }
        val issues = mutableListOf<PacingIssue>()
        var maxRun = 1
        var curRun = 1
        val repeatedIndexes = mutableListOf<Int>()
        for (i in 1 until shots.size) {
            if (shots[i].scale == shots[i - 1].scale) {
                curRun++
                if (curRun > maxRun) maxRun = curRun
                if (curRun > MAX_CONSECUTIVE_SCALE) repeatedIndexes.add(shots[i].shotIndex)
            } else {
                curRun = 1
            }
        }
        if (repeatedIndexes.isNotEmpty()) {
            issues.add(
                PacingIssue(
                    kind = PacingIssueKind.CONSECUTIVE_SAME_SCALE,
                    affectedShotIndexes = repeatedIndexes,
                    message = "连续超过 $MAX_CONSECUTIVE_SCALE 格使用相同景别",
                    suggestion = "在特写、中景与全景之间交替切换以增强漫画阅读节奏"
                )
            )
        }
        val distinctScales = shots.map { it.scale }.toSet().size
        if (shots.size >= 4 && distinctScales <= 1) {
            issues.add(
                PacingIssue(
                    kind = PacingIssueKind.LOW_SCALE_VARIETY,
                    affectedShotIndexes = shots.map { it.shotIndex },
                    message = "整话所有分格均为同一景别",
                    suggestion = "至少使用 2-3 种景别构图丰富画面层次"
                )
            )
        }
        val score = (100 - issues.size * 20).coerceIn(20, 100)
        return ShotPacingReport(
            totalShots = shots.size,
            distinctScaleCount = distinctScales,
            maxConsecutiveSameScale = maxRun,
            varietyScore = score,
            issues = issues,
            summary = if (issues.isEmpty()) "漫画分格构图节奏良好（${distinctScales} 种景别）" else "发现 ${issues.size} 项构图节奏建议"
        )
    }

    fun autoDiversify(shots: List<StoryboardShot>, lockedShotIds: Set<String> = emptySet()): List<StoryboardShot> {
        if (shots.size < 3) return shots
        val scales = ShotScale.entries
        val result = shots.toMutableList()
        var run = 1
        for (i in 1 until result.size) {
            if (result[i].scale == result[i - 1].scale) {
                run++
                if (run > MAX_CONSECUTIVE_SCALE && result[i].id !in lockedShotIds) {
                    val alt = scales.firstOrNull { it != result[i - 1].scale && it != result.getOrNull(i + 1)?.scale }
                        ?: ShotScale.MS
                    result[i] = result[i].copy(scale = alt)
                    run = 1
                }
            } else {
                run = 1
            }
        }
        return result
    }

    fun optimizeMonotonousShots(
        shots: List<StoryboardShot>,
        lockedShotIds: Set<String> = emptySet()
    ): PacingOptimizeResult {
        if (shots.isEmpty()) {
            return PacingOptimizeResult(
                updatedShots = emptyList(),
                modifiedCount = 0,
                beforeScore = 100,
                afterScore = 100
            )
        }
        val beforeReport = analyze(shots)
        val diversified = autoDiversify(shots, lockedShotIds)
        val modifiedCount = shots.zip(diversified).count { (orig, upd) -> orig != upd }
        val afterReport = analyze(diversified)
        return PacingOptimizeResult(
            updatedShots = diversified,
            modifiedCount = modifiedCount,
            beforeScore = beforeReport.varietyScore,
            afterScore = afterReport.varietyScore
        )
    }
}
