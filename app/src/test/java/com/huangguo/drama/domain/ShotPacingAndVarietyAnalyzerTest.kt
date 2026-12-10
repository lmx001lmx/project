package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShotPacingAndVarietyAnalyzerTest {

    private fun shot(
        id: String,
        index: Int,
        scale: ShotScale = ShotScale.MS,
        movement: CameraMovement = CameraMovement.FIXED,
        durationSeconds: Int = 5
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = index,
        scale = scale,
        cameraMovement = movement,
        visualPrompt = "镜头 $index 画面",
        dialogue = "台词 $index",
        durationSeconds = durationSeconds
    )

    @Test
    fun `analyze flags monotonous 6-shot MS FIXED 5s sequence with warnings and low score`() {
        val shots = (1..6).map { i ->
            shot(
                id = "s$i",
                index = i,
                scale = ShotScale.MS,
                movement = CameraMovement.FIXED,
                durationSeconds = 5
            )
        }

        val report = ShotPacingAndVarietyAnalyzer.analyze(shots)

        assertEquals(6, report.totalShots)
        assertEquals(30, report.totalDurationSeconds)
        assertEquals(mapOf(ShotScale.MS to 6), report.scaleDistribution)
        assertEquals(0.0, report.movementChangeRate, 1e-6)
        assertEquals(6, report.maxConsecutiveSameScale)
        assertEquals(6, report.maxConsecutiveSameMovement)
        assertTrue("Expected low rhythmScore for monotonous sequence, got ${report.rhythmScore}", report.rhythmScore < 30)

        val issueCodes = report.issues.map { it.code }.toSet()
        assertTrue("CONSECUTIVE_SAME_SCALE" in issueCodes)
        assertTrue("CONSECUTIVE_SAME_MOVEMENT" in issueCodes)
        assertTrue("LOW_SCALE_VARIETY" in issueCodes)
        assertTrue("LOW_MOVEMENT_CHANGE_RATE" in issueCodes)
        assertTrue("UNIFORM_DURATION" in issueCodes)
        assertTrue(report.summaryText.contains("共 6 镜"))
        assertTrue(report.summaryText.contains("预警"))
    }

    @Test
    fun `optimizeMonotonousShots significantly raises score and strictly skips locked shots`() {
        val shots = (1..6).map { i ->
            shot(
                id = "s$i",
                index = i,
                scale = ShotScale.MS,
                movement = CameraMovement.FIXED,
                durationSeconds = 5
            )
        }
        val lockedIds = setOf("s2", "s4")

        val result = ShotPacingAndVarietyAnalyzer.optimizeMonotonousShots(
            shots = shots,
            lockedShotIds = lockedIds
        )

        assertEquals(shots.size, result.updatedShots.size)
        assertTrue(
            "Expected afterScore (${result.afterScore}) > beforeScore (${result.beforeScore})",
            result.afterScore > result.beforeScore
        )
        assertTrue(
            "Expected significant score gain (>= 40), before=${result.beforeScore}, after=${result.afterScore}",
            result.afterScore - result.beforeScore >= 40
        )
        assertTrue("Expected modifiedCount > 0", result.modifiedCount > 0)
        assertTrue("Expected skippedLockedCount > 0", result.skippedLockedCount > 0)

        // 严格校验锁定镜头未被改动
        val originalById = shots.associateBy { it.id }
        val updatedById = result.updatedShots.associateBy { it.id }
        for (lockedId in lockedIds) {
            assertEquals(originalById[lockedId], updatedById[lockedId])
        }

        // 优化后的序列应不再存在连续 >= 3 的单调景别或运镜
        val afterReport = ShotPacingAndVarietyAnalyzer.analyze(result.updatedShots)
        assertTrue(afterReport.maxConsecutiveSameScale < 3)
        assertTrue(afterReport.maxConsecutiveSameMovement < 3)
        assertTrue(afterReport.movementChangeRate > 0.5)
    }

    @Test
    fun `analyze rewards diverse well-paced storyboard with high score and zero issues`() {
        val shots = listOf(
            shot("s1", 1, ShotScale.WS, CameraMovement.PULL_OUT, 6),
            shot("s2", 2, ShotScale.MS, CameraMovement.FOLLOW, 4),
            shot("s3", 3, ShotScale.CU, CameraMovement.PUSH_IN, 3),
            shot("s4", 4, ShotScale.OTS, CameraMovement.FIXED, 5),
            shot("s5", 5, ShotScale.ECU, CameraMovement.ORBIT, 2),
            shot("s6", 6, ShotScale.WS, CameraMovement.PAN_UP, 7)
        )

        val report = ShotPacingAndVarietyAnalyzer.analyze(shots)

        assertEquals(6, report.totalShots)
        assertEquals(27, report.totalDurationSeconds)
        assertEquals(1.0, report.movementChangeRate, 1e-6)
        assertEquals(1, report.maxConsecutiveSameScale)
        assertEquals(1, report.maxConsecutiveSameMovement)
        assertTrue(report.issues.isEmpty())
        assertTrue("Expected high score (>= 85), got ${report.rhythmScore}", report.rhythmScore >= 85)
    }

    @Test
    fun `analyze and optimize handle empty list and single shot boundaries safely`() {
        val emptyReport = ShotPacingAndVarietyAnalyzer.analyze(emptyList())
        assertEquals(0, emptyReport.totalShots)
        assertEquals(0, emptyReport.totalDurationSeconds)
        assertEquals(0, emptyReport.rhythmScore)
        assertTrue(emptyReport.scaleDistribution.isEmpty())
        assertEquals(0.0, emptyReport.movementChangeRate, 1e-6)
        assertEquals(0, emptyReport.maxConsecutiveSameScale)
        assertEquals(0, emptyReport.maxConsecutiveSameMovement)
        assertTrue(emptyReport.issues.isEmpty())
        assertTrue(emptyReport.summaryText.isNotBlank())

        val emptyOpt = ShotPacingAndVarietyAnalyzer.optimizeMonotonousShots(emptyList())
        assertTrue(emptyOpt.updatedShots.isEmpty())
        assertEquals(0, emptyOpt.modifiedCount)
        assertEquals(0, emptyOpt.skippedLockedCount)
        assertEquals(0, emptyOpt.beforeScore)
        assertEquals(0, emptyOpt.afterScore)

        val singleShot = listOf(shot("s1", 1, ShotScale.CU, CameraMovement.PUSH_IN, 4))
        val singleReport = ShotPacingAndVarietyAnalyzer.analyze(singleShot)
        assertEquals(1, singleReport.totalShots)
        assertEquals(4, singleReport.totalDurationSeconds)
        assertEquals(mapOf(ShotScale.CU to 1), singleReport.scaleDistribution)
        assertEquals(0.0, singleReport.movementChangeRate, 1e-6)
        assertEquals(1, singleReport.maxConsecutiveSameScale)
        assertEquals(1, singleReport.maxConsecutiveSameMovement)
        assertTrue(singleReport.issues.isEmpty())
        assertTrue(singleReport.rhythmScore in 1..100)

        val singleOpt = ShotPacingAndVarietyAnalyzer.optimizeMonotonousShots(singleShot, setOf("s1"))
        assertEquals(singleShot, singleOpt.updatedShots)
        assertEquals(0, singleOpt.modifiedCount)
        assertEquals(0, singleOpt.skippedLockedCount)
        assertEquals(singleReport.rhythmScore, singleOpt.beforeScore)
        assertEquals(singleReport.rhythmScore, singleOpt.afterScore)
    }
}
