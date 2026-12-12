package com.huangguo.drama.work

import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundWorkPolicyTest {

    @Test
    fun `safe default policy keeps unmetered charging and battery guards`() {
        val policy = BackgroundWorkPolicy.SAFE_DEFAULT
        assertEquals(BackgroundNetworkPolicy.UNMETERED_ONLY, policy.network)
        assertTrue(policy.requireCharging)
        assertTrue(policy.requireBatteryNotLow)
        assertEquals(20, policy.minBatteryPercent)

        val constraints = policy.toConstraints()
        assertEquals(NetworkType.UNMETERED, constraints.requiredNetworkType)
        assertTrue(constraints.requiresCharging())
        assertTrue(constraints.requiresBatteryNotLow())
    }

    @Test
    fun `ignoring power limits only relaxes charging and battery but keeps network policy`() {
        val policy = BackgroundWorkPolicy(
            network = BackgroundNetworkPolicy.ANY_CONNECTED,
            requireCharging = true,
            requireBatteryNotLow = true,
            minBatteryPercent = 30
        )

        val relaxed = policy.toConstraints(ignorePowerLimits = true)
        assertEquals(NetworkType.CONNECTED, relaxed.requiredNetworkType)
        assertFalse(relaxed.requiresCharging())
        assertFalse(relaxed.requiresBatteryNotLow())
    }

    @Test
    fun `battery guard honours configured threshold and tolerates unknown telemetry`() {
        val strict = BackgroundWorkPolicy(minBatteryPercent = 50)
        assertFalse(strict.isBatteryLevelSafe(level = 49, scale = 100, charging = false))
        assertTrue(strict.isBatteryLevelSafe(level = 50, scale = 100, charging = false))
        assertTrue(strict.isBatteryLevelSafe(level = 5, scale = 100, charging = true))
        assertTrue(strict.isBatteryLevelSafe(level = -1, scale = 100, charging = false))
        assertTrue(strict.isBatteryLevelSafe(level = 50, scale = 0, charging = false))

        val lenient = BackgroundWorkPolicy(minBatteryPercent = 5)
        assertTrue(lenient.isBatteryLevelSafe(level = 10, scale = 100, charging = false))

        // 越界阈值被钳制到安全区间
        assertEquals(BackgroundWorkPolicy.MIN_BATTERY_PERCENT, BackgroundWorkPolicy(minBatteryPercent = -10).sanitized().minBatteryPercent)
        assertEquals(BackgroundWorkPolicy.MAX_BATTERY_PERCENT, BackgroundWorkPolicy(minBatteryPercent = 500).sanitized().minBatteryPercent)
    }

    @Test
    fun `network policy id falls back to safe default for unknown values`() {
        assertEquals(BackgroundNetworkPolicy.UNMETERED_ONLY, BackgroundNetworkPolicy.fromId(null))
        assertEquals(BackgroundNetworkPolicy.UNMETERED_ONLY, BackgroundNetworkPolicy.fromId("  "))
        assertEquals(BackgroundNetworkPolicy.UNMETERED_ONLY, BackgroundNetworkPolicy.fromId("bogus"))
        assertEquals(BackgroundNetworkPolicy.ANY_CONNECTED, BackgroundNetworkPolicy.fromId(" connected "))
        assertEquals(BackgroundNetworkPolicy.NOT_REQUIRED, BackgroundNetworkPolicy.fromId("none"))
        assertEquals(NetworkType.NOT_REQUIRED, BackgroundNetworkPolicy.NOT_REQUIRED.networkType)
    }

    @Test
    fun `waiting reasons explain charging battery and network blockers`() {
        val policy = BackgroundWorkPolicy.SAFE_DEFAULT

        val idle = BackgroundDeviceState(
            isCharging = false,
            batteryPercent = 55,
            isBatteryLow = false,
            hasNetwork = true,
            isMeteredNetwork = false,
            isNetworkKnown = true
        )
        assertEquals(listOf("等待充电（后台策略要求充电中）"), QueueWaitingReasonResolver.resolveBlockingReasons(policy, idle))
        assertEquals("等待充电（后台策略要求充电中）", QueueWaitingReasonResolver.resolvePrimaryReason(policy, idle))
        assertTrue(QueueWaitingReasonResolver.canRunNowByIgnoringPowerLimits(policy, idle))

        val chargingOnCellular = idle.copy(isCharging = true, isMeteredNetwork = true)
        assertEquals(
            listOf("等待 Wi-Fi（当前为计费网络）"),
            QueueWaitingReasonResolver.resolveBlockingReasons(policy, chargingOnCellular)
        )
        assertFalse(QueueWaitingReasonResolver.canRunNowByIgnoringPowerLimits(policy, chargingOnCellular))

        val lowBattery = idle.copy(isCharging = true, batteryPercent = 12, isBatteryLow = true)
        val lowReasons = QueueWaitingReasonResolver.resolveBlockingReasons(policy, lowBattery)
        assertTrue(lowReasons.any { it.contains("电量过低") })
        assertFalse(lowReasons.any { it.contains("12%") })
        assertTrue(QueueWaitingReasonResolver.resolveBlockingReasons(
            policy, lowBattery.copy(isCharging = false)
        ).any { it.contains("12%") })

        val allClear = idle.copy(isCharging = true)
        assertTrue(QueueWaitingReasonResolver.resolveBlockingReasons(policy, allClear).isEmpty())
        assertEquals(QueueWaitingReasonResolver.REASON_SYSTEM_SCHEDULING, QueueWaitingReasonResolver.resolvePrimaryReason(policy, allClear))

        // 已忽略充电限制的任务不再报告电量类阻塞
        assertTrue(
            QueueWaitingReasonResolver.resolveBlockingReasons(policy, idle, ignorePowerLimits = true).isEmpty()
        )
    }

    @Test
    fun `job spec round trips through work tags for run now`() {
        val spec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
            projectId = "proj_1",
            episodeIds = listOf("ep_1", "ep_2"),
            burnSubtitles = false,
            enableAutoLipSync = true,
            maxBudgetCny = 12.5
        )

        val restored = BackgroundJobSpec.fromTags(spec.toTags())
        assertEquals(spec, restored)

        val episodeSpec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE,
            episodeId = "ep_9"
        )
        assertEquals(episodeSpec, BackgroundJobSpec.fromTags(episodeSpec.toTags()))
        assertEquals("auto_produce_ep_9", episodeSpec.workName)

        // 旧任务（仅有 workName tag）也能还原
        val legacy = BackgroundJobSpec.fromTags(listOf("batch_ep_ep_legacy", "com.huangguo.drama.work.BatchGenerationWorker"))
        assertEquals(BatchGenerationWorker.MODE_SHOTS_ONLY, legacy?.mode)
        assertEquals("ep_legacy", legacy?.episodeId)

        assertNull(BackgroundJobSpec.fromTags(emptyList()))
        assertNull(BackgroundJobSpec.fromTags(listOf("unrelated_tag")))
    }

    @Test
    fun `worker battery guard delegates to policy`() {
        assertFalse(BatchGenerationWorker.isBatteryLevelSafe(level = 19, scale = 100, charging = false))
        assertTrue(BatchGenerationWorker.isBatteryLevelSafe(level = 20, scale = 100, charging = false))
        assertTrue(
            BatchGenerationWorker.isBatteryLevelSafe(
                level = 19,
                scale = 100,
                charging = false,
                policy = BackgroundWorkPolicy(minBatteryPercent = 10)
            )
        )
    }

    @Test
    fun localOnlyConstraintsDisableNetworkRequirementAndRequireStorageNotLow() {
        val constraints = BackgroundWorkPolicy.SAFE_DEFAULT.toLocalOnlyConstraints()
        assertEquals(NetworkType.NOT_REQUIRED, constraints.requiredNetworkType)
        assertTrue(constraints.requiresStorageNotLow())
        assertTrue(constraints.requiresCharging())

        val mergeConstraints = BatchGenerationScheduler.resolveConstraintsForSpec(
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_MERGE_LONG_FILM,
                projectId = "proj_long_1"
            ),
            policy = BackgroundWorkPolicy.SAFE_DEFAULT,
            ignorePowerLimits = false
        )
        assertEquals(NetworkType.NOT_REQUIRED, mergeConstraints.requiredNetworkType)
        assertTrue(mergeConstraints.requiresStorageNotLow())
    }
}
