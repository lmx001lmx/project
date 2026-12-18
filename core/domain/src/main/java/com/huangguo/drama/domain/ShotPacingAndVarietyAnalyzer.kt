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

    private data class Framing(val shotIndex: Int, val scale: String?)

    fun analyze(shots: List<StoryboardShot>): ShotPacingReport =
        analyzeFraming(shots.sortedBy { it.shotIndex }.map { Framing(it.shotIndex, it.scale.name) })

    fun analyzeComic(angles: List<Pair<Int, String>>): ShotPacingReport {
        val frames = angles.sortedBy { it.first }.map { (index, raw) ->
            val angle = raw.trim().lowercase().replace('-', ' ')
            val scale = when {
                angle == "medium shot" -> null
                "大特写" in angle || "extreme close" in angle || angle == "ecu" -> "ECU"
                "特写" in angle || "close up" in angle || angle == "cu" -> "CU"
                "近景" in angle || "medium close" in angle -> "MCU"
                "中景" in angle || "medium shot" in angle || angle == "ms" -> "MS"
                "远景" in angle || "long shot" in angle -> "LS"
                "全景" in angle || "wide shot" in angle || angle == "ws" -> "WS"
                "过肩" in angle || "over the shoulder" in angle || angle == "ots" -> "OTS"
                else -> null
            }
            Framing(index, scale)
        }
        return analyzeFraming(frames)
    }

    private fun analyzeFraming(shots: List<Framing>): ShotPacingReport {
        if (shots.isEmpty()) {
            return ShotPacingReport(0, 0, 0, 100, emptyList(), "暂无漫画分格")
        }
        val issues = mutableListOf<PacingIssue>()
        var maxRun = 0
        var curRun = 0
        val repeatedIndexes = mutableListOf<Int>()
        for ((i, shot) in shots.withIndex()) {
            curRun = when {
                shot.scale == null -> 0
                shot.scale == shots.getOrNull(i - 1)?.scale -> curRun + 1
                else -> 1
            }
            maxRun = maxOf(maxRun, curRun)
            if (curRun > MAX_CONSECUTIVE_SCALE) repeatedIndexes.add(shot.shotIndex)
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
        val distinctScales = shots.mapNotNull { it.scale }.toSet().size
        if (shots.size >= 4 && maxRun == shots.size) {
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
            summary = when {
                issues.isNotEmpty() -> "发现 ${issues.size} 项构图节奏建议"
                distinctScales == 0 -> "暂无明确景别"
                else -> "漫画分格构图节奏良好（${distinctScales} 种景别）"
            }
        )
    }

    fun autoDiversify(shots: List<StoryboardShot>, lockedShotIds: Set<String> = emptySet()): List<StoryboardShot> {
        if (shots.size < 3) return shots
        val scales = ShotScale.entries
        val result = shots.toMutableList()
        var run = 1
        val indexes = shots.indices.sortedBy { shots[it].shotIndex }
        for (position in 1 until indexes.size) {
            val i = indexes[position]
            val previous = result[indexes[position - 1]]
            if (result[i].scale == previous.scale) {
                run++
                if (run > MAX_CONSECUTIVE_SCALE && result[i].id !in lockedShotIds) {
                    val nextScale = indexes.getOrNull(position + 1)?.let { result[it].scale }
                    val alt = scales.firstOrNull { it != previous.scale && it != nextScale }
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
