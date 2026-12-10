package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class PacingIssue(
    val code: String,
    val severity: String,
    val title: String,
    val detail: String,
    val affectedShotIds: List<String>
)

data class EpisodePacingReport(
    val totalShots: Int,
    val totalDurationSeconds: Int,
    val rhythmScore: Int,
    val scaleDistribution: Map<ShotScale, Int>,
    val movementChangeRate: Double,
    val maxConsecutiveSameScale: Int,
    val maxConsecutiveSameMovement: Int,
    val issues: List<PacingIssue>,
    val summaryText: String
)

data class PacingOptimizeResult(
    val updatedShots: List<StoryboardShot>,
    val modifiedCount: Int,
    val skippedLockedCount: Int,
    val beforeScore: Int,
    val afterScore: Int
)

object ShotPacingAndVarietyAnalyzer {

    private const val MONOTONOUS_RUN_THRESHOLD = 3
    private const val UNIFORM_DURATION_MIN_SHOTS = 5
    private const val MIN_DURATION_SECONDS = 2
    private const val MAX_DURATION_SECONDS = 12

    private data class ConsecutiveRun<T>(
        val value: T,
        val startIndex: Int,
        val endIndex: Int
    ) {
        val length: Int get() = endIndex - startIndex + 1
    }

    fun analyze(shots: List<StoryboardShot>): EpisodePacingReport {
        if (shots.isEmpty()) {
            return EpisodePacingReport(
                totalShots = 0,
                totalDurationSeconds = 0,
                rhythmScore = 0,
                scaleDistribution = emptyMap(),
                movementChangeRate = 0.0,
                maxConsecutiveSameScale = 0,
                maxConsecutiveSameMovement = 0,
                issues = emptyList(),
                summaryText = "暂无分镜数据，无法评估节奏与景别多样性"
            )
        }

        val totalShots = shots.size
        val durations = shots.map { it.durationSeconds.coerceAtLeast(0) }
        val totalDurationSeconds = durations.sum()

        val scaleDistribution = linkedMapOf<ShotScale, Int>()
        for (shot in shots) {
            scaleDistribution[shot.scale] = (scaleDistribution[shot.scale] ?: 0) + 1
        }

        if (totalShots == 1) {
            return EpisodePacingReport(
                totalShots = 1,
                totalDurationSeconds = totalDurationSeconds,
                rhythmScore = 75,
                scaleDistribution = scaleDistribution,
                movementChangeRate = 0.0,
                maxConsecutiveSameScale = 1,
                maxConsecutiveSameMovement = 1,
                issues = emptyList(),
                summaryText = "共 1 镜（${totalDurationSeconds}秒），单镜分镜暂不判定节奏单调，建议补充后续镜头构建视觉呼吸感"
            )
        }

        val scaleRuns = findConsecutiveRuns(shots) { it.scale }
        val movementRuns = findConsecutiveRuns(shots) { it.cameraMovement }

        val maxConsecutiveSameScale = scaleRuns.maxOfOrNull { it.length } ?: 1
        val maxConsecutiveSameMovement = movementRuns.maxOfOrNull { it.length } ?: 1

        var movementChanges = 0
        val unchangedMovementShotIds = mutableListOf<String>()
        for (i in 1 until totalShots) {
            if (shots[i].cameraMovement != shots[i - 1].cameraMovement) {
                movementChanges++
            } else {
                unchangedMovementShotIds += shots[i].id
            }
        }
        val movementChangeRate = movementChanges.toDouble() / (totalShots - 1).toDouble()

        val meanDuration = durations.average()
        val durationVariance = durations
            .map { d ->
                val diff = d - meanDuration
                diff * diff
            }
            .average()
        val distinctDurations = durations.toSet().size

        val issues = mutableListOf<PacingIssue>()

        val longScaleRuns = scaleRuns.filter { it.length >= MONOTONOUS_RUN_THRESHOLD }
        if (longScaleRuns.isNotEmpty()) {
            val worstRun = longScaleRuns.maxBy { it.length }
            val affectedIds = longScaleRuns.flatMap { run ->
                (run.startIndex..run.endIndex).map { shots[it].id }
            }
            issues += PacingIssue(
                code = "CONSECUTIVE_SAME_SCALE",
                severity = if (maxConsecutiveSameScale >= 5) "ERROR" else "WARNING",
                title = "连续景别单调",
                detail = "出现连续 ${maxConsecutiveSameScale} 镜相同景别（${worstRun.value.label}），建议交错穿插特写、近景或全景拉开视觉层次",
                affectedShotIds = affectedIds
            )
        }

        val longMovementRuns = movementRuns.filter { it.length >= MONOTONOUS_RUN_THRESHOLD }
        if (longMovementRuns.isNotEmpty()) {
            val worstRun = longMovementRuns.maxBy { it.length }
            val affectedIds = longMovementRuns.flatMap { run ->
                (run.startIndex..run.endIndex).map { shots[it].id }
            }
            issues += PacingIssue(
                code = "CONSECUTIVE_SAME_MOVEMENT",
                severity = if (maxConsecutiveSameMovement >= 5) "ERROR" else "WARNING",
                title = "连续运镜重复",
                detail = "出现连续 ${maxConsecutiveSameMovement} 镜相同运镜（${worstRun.value.label}），画面动态层次偏弱",
                affectedShotIds = affectedIds
            )
        }

        if ((totalShots >= 4 && scaleDistribution.size <= 1) || (totalShots >= 6 && scaleDistribution.size <= 2)) {
            issues += PacingIssue(
                code = "LOW_SCALE_VARIETY",
                severity = if (scaleDistribution.size == 1) "ERROR" else "WARNING",
                title = "景别多样性不足",
                detail = "全集 $totalShots 镜仅覆盖 ${scaleDistribution.size} 种景别，缺少远中近景的视觉呼吸感",
                affectedShotIds = shots.map { it.id }
            )
        }

        if (totalShots >= 4 && movementChangeRate < 0.35) {
            val ratePercent = (movementChangeRate * 100.0).roundToInt()
            issues += PacingIssue(
                code = "LOW_MOVEMENT_CHANGE_RATE",
                severity = if (movementChangeRate == 0.0) "ERROR" else "WARNING",
                title = "运镜变化率偏低",
                detail = "相邻镜头运镜变化率仅 $ratePercent%，建议增加推镜、拉镜、跟拍等动态交替",
                affectedShotIds = unchangedMovementShotIds
            )
        }

        if (totalShots >= UNIFORM_DURATION_MIN_SHOTS && distinctDurations == 1) {
            issues += PacingIssue(
                code = "UNIFORM_DURATION",
                severity = "WARNING",
                title = "镜头时长单一，节奏呆板",
                detail = "全部 $totalShots 镜均为 ${durations.first()} 秒（方差 0.00），缺少长短交替的剪辑呼吸感",
                affectedShotIds = shots.map { it.id }
            )
        }

        val rhythmScore = calculateRhythmScore(
            totalShots = totalShots,
            uniqueScaleCount = scaleDistribution.size,
            maxConsecutiveSameScale = maxConsecutiveSameScale,
            movementChangeRate = movementChangeRate,
            maxConsecutiveSameMovement = maxConsecutiveSameMovement,
            durationVariance = durationVariance,
            distinctDurations = distinctDurations
        )

        val summaryText = buildSummaryText(
            totalShots = totalShots,
            totalDurationSeconds = totalDurationSeconds,
            rhythmScore = rhythmScore,
            uniqueScaleCount = scaleDistribution.size,
            movementChangeRate = movementChangeRate,
            issueCount = issues.size
        )

        return EpisodePacingReport(
            totalShots = totalShots,
            totalDurationSeconds = totalDurationSeconds,
            rhythmScore = rhythmScore,
            scaleDistribution = scaleDistribution,
            movementChangeRate = movementChangeRate,
            maxConsecutiveSameScale = maxConsecutiveSameScale,
            maxConsecutiveSameMovement = maxConsecutiveSameMovement,
            issues = issues,
            summaryText = summaryText
        )
    }

    fun optimizeMonotonousShots(
        shots: List<StoryboardShot>,
        lockedShotIds: Set<String> = emptySet()
    ): PacingOptimizeResult {
        val beforeScore = analyze(shots).rhythmScore
        if (shots.size < 2) {
            return PacingOptimizeResult(
                updatedShots = shots,
                modifiedCount = 0,
                skippedLockedCount = 0,
                beforeScore = beforeScore,
                afterScore = beforeScore
            )
        }

        val mutableShots = shots.toMutableList()
        val modifiedIndices = mutableSetOf<Int>()
        val skippedLockedIds = mutableSetOf<String>()

        // 1. 打破连续 >= 3 个相同景别
        val scaleRuns = findConsecutiveRuns(mutableShots) { it.scale }
            .filter { it.length >= MONOTONOUS_RUN_THRESHOLD }
        var scaleCursor = 0
        for (run in scaleRuns) {
            val adjustedInRun = mutableSetOf<Int>()
            var pos = run.startIndex + 1
            while (pos <= run.endIndex) {
                val targetIndex = resolveEditableIndex(
                    preferredIndex = pos,
                    runStart = run.startIndex,
                    runEnd = run.endIndex,
                    shots = mutableShots,
                    lockedShotIds = lockedShotIds,
                    alreadyAdjusted = adjustedInRun,
                    skippedLockedIds = skippedLockedIds
                )
                if (targetIndex != null) {
                    val currentScale = mutableShots[targetIndex].scale
                    val prevScale = mutableShots.getOrNull(targetIndex - 1)?.scale
                    val nextScale = mutableShots.getOrNull(targetIndex + 1)?.scale
                    val newScale = pickAlternativeScale(
                        current = currentScale,
                        avoidPrev = prevScale,
                        avoidNext = nextScale,
                        cursor = scaleCursor++
                    )
                    if (newScale != currentScale) {
                        mutableShots[targetIndex] = mutableShots[targetIndex].copy(scale = newScale)
                        modifiedIndices += targetIndex
                        adjustedInRun += targetIndex
                    }
                }
                pos += 2
            }
        }

        // 2. 打破连续 >= 3 个相同运镜
        val movementRuns = findConsecutiveRuns(mutableShots) { it.cameraMovement }
            .filter { it.length >= MONOTONOUS_RUN_THRESHOLD }
        var movementCursor = 0
        for (run in movementRuns) {
            val adjustedInRun = mutableSetOf<Int>()
            var pos = run.startIndex + 1
            while (pos <= run.endIndex) {
                val targetIndex = resolveEditableIndex(
                    preferredIndex = pos,
                    runStart = run.startIndex,
                    runEnd = run.endIndex,
                    shots = mutableShots,
                    lockedShotIds = lockedShotIds,
                    alreadyAdjusted = adjustedInRun,
                    skippedLockedIds = skippedLockedIds
                )
                if (targetIndex != null) {
                    val currentMovement = mutableShots[targetIndex].cameraMovement
                    val prevMovement = mutableShots.getOrNull(targetIndex - 1)?.cameraMovement
                    val nextMovement = mutableShots.getOrNull(targetIndex + 1)?.cameraMovement
                    val newMovement = pickAlternativeMovement(
                        current = currentMovement,
                        avoidPrev = prevMovement,
                        avoidNext = nextMovement,
                        cursor = movementCursor++
                    )
                    if (newMovement != currentMovement) {
                        mutableShots[targetIndex] = mutableShots[targetIndex].copy(cameraMovement = newMovement)
                        modifiedIndices += targetIndex
                        adjustedInRun += targetIndex
                    }
                }
                pos += 2
            }
        }

        // 3. 微调呆板单一时长，恢复长短交替呼吸感
        val distinctDurations = mutableShots.map { it.durationSeconds.coerceAtLeast(0) }.toSet()
        if (mutableShots.size >= UNIFORM_DURATION_MIN_SHOTS && distinctDurations.size == 1) {
            val rhythmDeltas = listOf(-1, 1, -2, 1, 0, 2)
            var durationChanged = false
            for (i in mutableShots.indices) {
                val delta = rhythmDeltas[i % rhythmDeltas.size]
                if (delta == 0) continue
                val shot = mutableShots[i]
                if (shot.id in lockedShotIds) {
                    skippedLockedIds += shot.id
                    continue
                }
                val newDuration = (shot.durationSeconds + delta)
                    .coerceIn(MIN_DURATION_SECONDS, MAX_DURATION_SECONDS)
                if (newDuration != shot.durationSeconds) {
                    mutableShots[i] = shot.copy(durationSeconds = newDuration)
                    modifiedIndices += i
                    durationChanged = true
                }
            }
            if (!durationChanged) {
                val fallbackIndex = mutableShots.indices.firstOrNull { mutableShots[it].id !in lockedShotIds }
                if (fallbackIndex != null) {
                    val shot = mutableShots[fallbackIndex]
                    val fallbackDuration = if (shot.durationSeconds > MIN_DURATION_SECONDS) {
                        shot.durationSeconds - 1
                    } else {
                        shot.durationSeconds + 1
                    }
                    mutableShots[fallbackIndex] = shot.copy(durationSeconds = fallbackDuration)
                    modifiedIndices += fallbackIndex
                }
            }
        }

        val updatedShots = mutableShots.toList()
        val afterScore = analyze(updatedShots).rhythmScore

        return PacingOptimizeResult(
            updatedShots = updatedShots,
            modifiedCount = modifiedIndices.size,
            skippedLockedCount = skippedLockedIds.size,
            beforeScore = beforeScore,
            afterScore = afterScore
        )
    }

    private fun <T> findConsecutiveRuns(
        shots: List<StoryboardShot>,
        selector: (StoryboardShot) -> T
    ): List<ConsecutiveRun<T>> {
        if (shots.isEmpty()) return emptyList()
        val runs = mutableListOf<ConsecutiveRun<T>>()
        var runStart = 0
        var currentValue = selector(shots[0])
        for (i in 1 until shots.size) {
            val value = selector(shots[i])
            if (value != currentValue) {
                runs += ConsecutiveRun(currentValue, runStart, i - 1)
                runStart = i
                currentValue = value
            }
        }
        runs += ConsecutiveRun(currentValue, runStart, shots.lastIndex)
        return runs
    }

    private fun resolveEditableIndex(
        preferredIndex: Int,
        runStart: Int,
        runEnd: Int,
        shots: List<StoryboardShot>,
        lockedShotIds: Set<String>,
        alreadyAdjusted: Set<Int>,
        skippedLockedIds: MutableSet<String>
    ): Int? {
        if (shots[preferredIndex].id !in lockedShotIds) {
            return preferredIndex
        }
        skippedLockedIds += shots[preferredIndex].id
        val neighbors = listOf(preferredIndex + 1, preferredIndex - 1)
            .filter { it in runStart..runEnd && it !in alreadyAdjusted }
        return neighbors.firstOrNull { shots[it].id !in lockedShotIds }
    }

    private fun pickAlternativeScale(
        current: ShotScale,
        avoidPrev: ShotScale?,
        avoidNext: ShotScale?,
        cursor: Int
    ): ShotScale {
        val candidates = when (current) {
            ShotScale.MS -> listOf(ShotScale.CU, ShotScale.WS, ShotScale.ECU, ShotScale.OTS)
            ShotScale.CU -> listOf(ShotScale.MS, ShotScale.WS, ShotScale.ECU, ShotScale.OTS)
            ShotScale.WS -> listOf(ShotScale.MS, ShotScale.CU, ShotScale.OTS, ShotScale.ECU)
            ShotScale.ECU -> listOf(ShotScale.MS, ShotScale.WS, ShotScale.CU, ShotScale.OTS)
            ShotScale.OTS -> listOf(ShotScale.CU, ShotScale.MS, ShotScale.WS, ShotScale.ECU)
        }
        val rotated = List(candidates.size) { idx -> candidates[(cursor + idx) % candidates.size] }
        return rotated.firstOrNull { it != avoidPrev && it != avoidNext }
            ?: rotated.firstOrNull { it != avoidPrev }
            ?: rotated.first()
    }

    private fun pickAlternativeMovement(
        current: CameraMovement,
        avoidPrev: CameraMovement?,
        avoidNext: CameraMovement?,
        cursor: Int
    ): CameraMovement {
        val candidates = when (current) {
            CameraMovement.FIXED -> listOf(
                CameraMovement.PUSH_IN,
                CameraMovement.FOLLOW,
                CameraMovement.PULL_OUT,
                CameraMovement.ORBIT,
                CameraMovement.PAN_UP
            )
            CameraMovement.PUSH_IN -> listOf(
                CameraMovement.PULL_OUT,
                CameraMovement.FOLLOW,
                CameraMovement.FIXED,
                CameraMovement.ORBIT,
                CameraMovement.PAN_UP
            )
            CameraMovement.PULL_OUT -> listOf(
                CameraMovement.PUSH_IN,
                CameraMovement.FOLLOW,
                CameraMovement.ORBIT,
                CameraMovement.FIXED,
                CameraMovement.PAN_UP
            )
            CameraMovement.FOLLOW -> listOf(
                CameraMovement.PUSH_IN,
                CameraMovement.FIXED,
                CameraMovement.PULL_OUT,
                CameraMovement.ORBIT,
                CameraMovement.PAN_UP
            )
            CameraMovement.ORBIT -> listOf(
                CameraMovement.PUSH_IN,
                CameraMovement.FOLLOW,
                CameraMovement.PULL_OUT,
                CameraMovement.FIXED,
                CameraMovement.PAN_UP
            )
            CameraMovement.PAN_UP -> listOf(
                CameraMovement.PUSH_IN,
                CameraMovement.FOLLOW,
                CameraMovement.PULL_OUT,
                CameraMovement.FIXED,
                CameraMovement.ORBIT
            )
        }
        val rotated = List(candidates.size) { idx -> candidates[(cursor + idx) % candidates.size] }
        return rotated.firstOrNull { it != avoidPrev && it != avoidNext }
            ?: rotated.firstOrNull { it != avoidPrev }
            ?: rotated.first()
    }

    private fun calculateRhythmScore(
        totalShots: Int,
        uniqueScaleCount: Int,
        maxConsecutiveSameScale: Int,
        movementChangeRate: Double,
        maxConsecutiveSameMovement: Int,
        durationVariance: Double,
        distinctDurations: Int
    ): Int {
        // 1. 景别多样性与连续性（35分）
        val targetScales = minOf(totalShots, 4).toDouble()
        val scaleVarietyPts = (uniqueScaleCount.toDouble() / targetScales).coerceIn(0.0, 1.0) * 20.0
        val scaleStreakPts = (15.0 - maxOf(0, maxConsecutiveSameScale - 2) * 5.0).coerceIn(0.0, 15.0)
        val scaleScore = if (totalShots >= 3 && uniqueScaleCount == 1) {
            minOf(scaleVarietyPts + scaleStreakPts, 5.0)
        } else {
            scaleVarietyPts + scaleStreakPts
        }

        // 2. 运镜变化率与连续性（35分）
        val movementChangePts = (movementChangeRate / 0.75).coerceIn(0.0, 1.0) * 20.0
        val movementStreakPts = (15.0 - maxOf(0, maxConsecutiveSameMovement - 2) * 5.0).coerceIn(0.0, 15.0)
        val movementScore = movementChangePts + movementStreakPts

        // 3. 时长呼吸感（30分）
        val durationScore = when {
            totalShots < 3 -> if (distinctDurations > 1) 24.0 else 16.0
            distinctDurations == 1 -> if (totalShots >= UNIFORM_DURATION_MIN_SHOTS) 4.0 else 12.0
            else -> {
                val stdDev = sqrt(durationVariance)
                val variancePts = (stdDev / 1.2).coerceIn(0.0, 1.0) * 20.0
                val varietyPts = (minOf(distinctDurations, 3).toDouble() / 3.0) * 10.0
                variancePts + varietyPts
            }
        }

        return (scaleScore + movementScore + durationScore).roundToInt().coerceIn(0, 100)
    }

    private fun buildSummaryText(
        totalShots: Int,
        totalDurationSeconds: Int,
        rhythmScore: Int,
        uniqueScaleCount: Int,
        movementChangeRate: Double,
        issueCount: Int
    ): String {
        val grade = when {
            rhythmScore >= 85 -> "电影呼吸感出色"
            rhythmScore >= 65 -> "节奏尚可，仍有优化空间"
            rhythmScore >= 40 -> "节奏偏平，建议丰富景别与运镜"
            else -> "分镜高度单调，建议立即执行节奏优化"
        }
        val ratePercent = (movementChangeRate * 100.0).roundToInt()
        val issueHint = if (issueCount == 0) "未发现明显单调问题" else "检测到 $issueCount 项节奏预警"
        return "共 $totalShots 镜（${totalDurationSeconds}秒），呼吸感评分 $rhythmScore/100（$grade） · 覆盖 $uniqueScaleCount 种景别 · 运镜变化率 $ratePercent% · $issueHint"
    }
}
