package com.huangguo.drama.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 成片时间线规划器的纯函数单测。
 *
 * 该规划器是合成器、字幕导出（SRT/ASS）与剪辑工程导出（剪映/FCPXML）共用的唯一时长来源，
 * 因此这里锁定的是"成片到底多长、每段取源文件哪一段"的规则本身。
 */
class EpisodeTimelinePlannerTest {

    private fun input(
        shotId: String,
        sourceDurationMs: Long,
        trimStartMs: Long = 0L,
        trimEndMs: Long = 0L,
        audioDurationMs: Long = 0L,
        fallbackDurationMs: Long = 3000L
    ) = EpisodeTimelinePlanner.ShotTimelineInput(
        shotId = shotId,
        sourceDurationMs = sourceDurationMs,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        audioDurationMs = audioDurationMs,
        fallbackDurationMs = fallbackDurationMs
    )

    @Test
    fun planShotsAccumulatesStartFromIntroAndKeepsClipSumEqualToDuration() {
        val entries = EpisodeTimelinePlanner.planShots(
            inputs = listOf(
                input(shotId = "s1", sourceDurationMs = 4000L),
                input(shotId = "s2", sourceDurationMs = 3000L, trimStartMs = 500L, trimEndMs = 2500L)
            ),
            introDurationMs = 2000L
        )

        assertEquals(2, entries.size)
        assertEquals(2000L, entries[0].startMs)
        assertEquals(4000L, entries[0].durationMs)
        assertEquals(2000L + 4000L, entries[1].startMs)
        assertEquals(2000L, entries[1].durationMs)
        entries.forEach { entry ->
            assertEquals(entry.durationMs, EpisodeTimelinePlanner.plannedDurationMs(entry.clipRanges))
            assertEquals(entry.durationMs, entry.clipRanges.sumOf { (s, e) -> e - s })
        }
    }

    @Test
    fun planShotsExtendsShotWhenVoiceoverIsLongerThanVideo() {
        val entries = EpisodeTimelinePlanner.planShots(
            inputs = listOf(
                input(shotId = "s1", sourceDurationMs = 5000L, audioDurationMs = 8400L)
            )
        )

        val entry = entries.single()
        // 配音 8400ms 长于视频 5000ms：补 250ms 尾部留白 => 8650ms
        assertEquals(8650L, entry.durationMs)
        assertEquals(2, entry.clipRanges.size)
        assertEquals(8650L, entry.clipRanges.sumOf { (s, e) -> e - s })
        entry.clipRanges.forEach { (start, end) ->
            assertEquals(0L, start)
            assertTrue(end - start >= EpisodeTimelinePlanner.MIN_TRIM_DURATION_MS)
            assertTrue(end - start <= 5000L)
        }
    }

    @Test
    fun planShotsNeverDropsTailSegmentBelowMinimumTrimDuration() {
        val entries = EpisodeTimelinePlanner.planShots(
            inputs = listOf(
                // 目标 10150ms 会被向上取整为可实现时长，旧实现只排到 10000ms（丢掉 150ms 尾段）
                input(shotId = "s1", sourceDurationMs = 5000L, audioDurationMs = 9900L)
            )
        )

        val entry = entries.single()
        assertEquals(10150L, entry.durationMs)
        assertEquals(entry.durationMs, entry.clipRanges.sumOf { (s, e) -> e - s })
        entry.clipRanges.forEach { (_, end) ->
            assertTrue(end <= 5000L)
        }
        assertTrue(entry.clipRanges.all { (s, e) -> e - s >= EpisodeTimelinePlanner.MIN_TRIM_DURATION_MS })
    }

    @Test
    fun planShotsFallsBackToEstimatedDurationWhenSourceIsUnavailable() {
        val entries = EpisodeTimelinePlanner.planShots(
            inputs = listOf(input(shotId = "s1", sourceDurationMs = 0L, fallbackDurationMs = 3200L))
        )

        val entry = entries.single()
        assertEquals(3200L, entry.durationMs)
        assertEquals(listOf(0L to 3200L), entry.clipRanges)
        assertEquals(0L, entry.startMs)
    }

    @Test
    fun computeEffectiveTrimRangeKeepsAtLeastMinimumTrimDuration() {
        // 裁剪区间只有 100ms：向前扩展到最小裁剪时长
        assertEquals(800L to 1000L, EpisodeTimelinePlanner.computeEffectiveTrimRange(900L, 1000L, 1000L))

        // 区间足够长时保持原样
        assertEquals(100L to 900L, EpisodeTimelinePlanner.computeEffectiveTrimRange(100L, 900L, 1000L))

        // 裁剪结束值越界时收敛到源时长
        assertEquals(0L to 1000L, EpisodeTimelinePlanner.computeEffectiveTrimRange(0L, 5000L, 1000L))

        // 源时长本身不足最小裁剪时长：整体使用
        assertEquals(0L to 120L, EpisodeTimelinePlanner.computeEffectiveTrimRange(0L, 0L, 120L))

        // 源文件不可用
        assertEquals(0L to 0L, EpisodeTimelinePlanner.computeEffectiveTrimRange(0L, 0L, 0L))
    }

    @Test
    fun buildClipPlanRepeatsTheFullSourceWhenItIsShorterThanMinimumTrimDuration() {
        val plan = EpisodeTimelinePlanner.buildClipPlan(
            trimStartMs = 0L,
            trimEndMs = 100L,
            targetDurationMs = 450L
        )

        assertEquals(List(5) { 0L to 100L }, plan)
        assertEquals(500L, EpisodeTimelinePlanner.plannedDurationMs(plan))
    }

    @Test
    fun buildClipPlanUsesSingleSegmentWhenTargetFitsInTrimRange() {
        val plan = EpisodeTimelinePlanner.buildClipPlan(
            trimStartMs = 1000L,
            trimEndMs = 4000L,
            targetDurationMs = 2000L
        )

        assertEquals(listOf(1000L to 4000L), plan)
    }

    @Test
    fun resolveAchievableClipTargetMsRoundsUpOnlyWhenNeeded() {
        // 目标短于源区间：收敛到源区间时长（成片不会比源片段更短）
        assertEquals(
            5000L,
            EpisodeTimelinePlanner.resolveAchievableClipTargetMs(0L, 5000L, 2000L)
        )
        // 目标超过源区间：向上取整到"每段都不短于最小裁剪时长"的可实现值
        assertEquals(
            10150L,
            EpisodeTimelinePlanner.resolveAchievableClipTargetMs(0L, 5000L, 10150L)
        )
        // 源区间不足最小裁剪时长时，按整段循环。
        assertEquals(
            500L,
            EpisodeTimelinePlanner.resolveAchievableClipTargetMs(0L, 100L, 450L)
        )
    }
}
