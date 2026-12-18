package com.huangguo.drama.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class BackgroundWorkPolicyTest {

    @Test
    fun `safe default policy has no network charging or battery guards`() {
        val policy = BackgroundWorkPolicy.SAFE_DEFAULT
        assertEquals(BackgroundNetworkPolicy.NOT_REQUIRED, policy.network)
        assertFalse(policy.requireCharging)
        assertFalse(policy.requireBatteryNotLow)
        assertEquals(20, policy.minBatteryPercent)

        val constraints = policy.toConstraints()
        constraints.assertNoNetworkOrPowerRestrictions()
        assertFalse(constraints.requiresStorageNotLow())

        val localOnly = policy.toLocalOnlyConstraints()
        localOnly.assertNoNetworkOrPowerRestrictions()
        assertTrue(localOnly.requiresStorageNotLow())
    }

    @Test
    fun `strict policy maps network and power gates and power bypass keeps network`() {
        val policy = BackgroundWorkPolicy(
            network = BackgroundNetworkPolicy.UNMETERED_ONLY,
            requireCharging = true,
            requireBatteryNotLow = true,
            minBatteryPercent = 95
        )

        val full = policy.toConstraints(ignorePowerLimits = false)
        assertEquals(NetworkType.UNMETERED, full.requiredNetworkType)
        assertTrue(full.requiresCharging())
        assertTrue(full.requiresBatteryNotLow())
        assertFalse(full.requiresStorageNotLow())
        assertFalse(full.requiresDeviceIdle())

        val powerBypass = policy.toConstraints(ignorePowerLimits = true)
        assertEquals(NetworkType.UNMETERED, powerBypass.requiredNetworkType)
        assertFalse(powerBypass.requiresCharging())
        assertFalse(powerBypass.requiresBatteryNotLow())

        val local = policy.toLocalOnlyConstraints(ignorePowerLimits = false)
        assertEquals(NetworkType.NOT_REQUIRED, local.requiredNetworkType)
        assertTrue(local.requiresStorageNotLow())
        assertTrue(local.requiresCharging())
        assertTrue(local.requiresBatteryNotLow())

        val localBypass = policy.toLocalOnlyConstraints(ignorePowerLimits = true)
        assertEquals(NetworkType.NOT_REQUIRED, localBypass.requiredNetworkType)
        assertTrue(localBypass.requiresStorageNotLow())
        assertFalse(localBypass.requiresCharging())
        assertFalse(localBypass.requiresBatteryNotLow())

        val sanitized = policy.sanitized()
        assertEquals(BackgroundNetworkPolicy.UNMETERED_ONLY, sanitized.network)
        assertTrue(sanitized.requireCharging)
        assertTrue(sanitized.requireBatteryNotLow)
        assertEquals(
            BackgroundWorkPolicy.MAX_BATTERY_PERCENT,
            policy.copy(minBatteryPercent = 500).sanitized().minBatteryPercent
        )
        assertEquals(
            BackgroundWorkPolicy.MIN_BATTERY_PERCENT,
            policy.copy(minBatteryPercent = -10).sanitized().minBatteryPercent
        )
    }

    @Test
    fun `battery level threshold honors charging and clamps configured minimum`() {
        val batteryOnly = BackgroundWorkPolicy(requireBatteryNotLow = true, minBatteryPercent = 30)
        assertTrue(batteryOnly.isBatteryLevelSafe(29, 100, charging = true))
        assertFalse(batteryOnly.isBatteryLevelSafe(29, 100, charging = false))
        assertTrue(batteryOnly.isBatteryLevelSafe(30, 100, charging = false))
        assertTrue(batteryOnly.isBatteryLevelSafe(60, 200, charging = false))
        assertFalse(batteryOnly.isBatteryLevelSafe(59, 200, charging = false))
        assertTrue(batteryOnly.isBatteryLevelSafe(-1, 100, charging = false))
        assertTrue(batteryOnly.isBatteryLevelSafe(50, 0, charging = false))

        val chargingRequired = BackgroundWorkPolicy(requireCharging = true, minBatteryPercent = 95)
        assertTrue(chargingRequired.isBatteryLevelSafe(0, 100, charging = true))
        assertFalse(chargingRequired.isBatteryLevelSafe(100, 100, charging = false))

        val noPowerGate = BackgroundWorkPolicy(minBatteryPercent = 95)
        listOf(
            Triple(-1, 100, false),
            Triple(0, 100, false),
            Triple(1, 100, false),
            Triple(19, 100, false),
            Triple(50, 0, false),
            Triple(5, 100, true)
        ).forEach { (level, scale, charging) ->
            assertTrue(noPowerGate.isBatteryLevelSafe(level, scale, charging))
            assertTrue(BatchGenerationWorker.isBatteryLevelSafe(level, scale, charging, noPowerGate))
        }

        assertFalse(BatchGenerationWorker.isBatteryLevelSafe(29, 100, charging = false, policy = batteryOnly))
        assertTrue(BatchGenerationWorker.isBatteryLevelSafe(30, 100, charging = false, policy = batteryOnly))
        assertFalse(BatchGenerationWorker.isBatteryLevelSafe(100, 100, charging = false, policy = chargingRequired))

        val clamped = BackgroundWorkPolicy(requireBatteryNotLow = true, minBatteryPercent = 500)
        assertEquals(BackgroundWorkPolicy.MAX_BATTERY_PERCENT, clamped.sanitized().minBatteryPercent)
        assertFalse(clamped.isBatteryLevelSafe(94, 100, charging = false))
        assertTrue(clamped.isBatteryLevelSafe(95, 100, charging = false))
    }

    @Test
    fun `network ids decode and map to required network constraints`() {
        assertEquals(BackgroundNetworkPolicy.UNMETERED_ONLY, BackgroundNetworkPolicy.fromId(null))
        assertEquals(BackgroundNetworkPolicy.UNMETERED_ONLY, BackgroundNetworkPolicy.fromId("  "))
        assertEquals(BackgroundNetworkPolicy.UNMETERED_ONLY, BackgroundNetworkPolicy.fromId("bogus"))
        assertEquals(BackgroundNetworkPolicy.ANY_CONNECTED, BackgroundNetworkPolicy.fromId(" connected "))
        assertEquals(BackgroundNetworkPolicy.NOT_REQUIRED, BackgroundNetworkPolicy.fromId("none"))

        assertEquals(NetworkType.UNMETERED, BackgroundNetworkPolicy.UNMETERED_ONLY.networkType)
        assertEquals(NetworkType.CONNECTED, BackgroundNetworkPolicy.ANY_CONNECTED.networkType)
        assertEquals(NetworkType.NOT_REQUIRED, BackgroundNetworkPolicy.NOT_REQUIRED.networkType)

        BackgroundNetworkPolicy.entries.forEach { networkPolicy ->
            val constraints = BackgroundWorkPolicy(network = networkPolicy).toConstraints()
            assertEquals(networkPolicy.networkType, constraints.requiredNetworkType)
            assertFalse(constraints.requiresCharging())
            assertFalse(constraints.requiresBatteryNotLow())
            assertFalse(constraints.requiresDeviceIdle())
        }
    }

    @Test
    fun `waiting reasons explain configured network charging and battery gates`() {
        val strict = BackgroundWorkPolicy(
            network = BackgroundNetworkPolicy.UNMETERED_ONLY,
            requireCharging = true,
            requireBatteryNotLow = true,
            minBatteryPercent = 80
        )
        val offline = BackgroundDeviceState(
            isCharging = false,
            batteryPercent = 10,
            isBatteryLow = true,
            hasNetwork = false,
            isMeteredNetwork = false,
            isNetworkKnown = true
        )
        assertEquals(
            listOf(
                QueueWaitingReasonResolver.REASON_WAITING_UNMETERED,
                QueueWaitingReasonResolver.REASON_WAITING_CHARGING
            ),
            QueueWaitingReasonResolver.resolveBlockingReasons(strict, offline)
        )
        assertEquals(
            QueueWaitingReasonResolver.REASON_WAITING_UNMETERED,
            QueueWaitingReasonResolver.resolvePrimaryReason(strict, offline)
        )
        assertEquals(
            listOf(QueueWaitingReasonResolver.REASON_WAITING_UNMETERED),
            QueueWaitingReasonResolver.resolveBlockingReasons(strict, offline, ignorePowerLimits = true)
        )

        val meteredCharging = BackgroundDeviceState(
            isCharging = true,
            batteryPercent = 10,
            isBatteryLow = true,
            hasNetwork = true,
            isMeteredNetwork = true,
            isNetworkKnown = true
        )
        assertEquals(
            listOf(QueueWaitingReasonResolver.REASON_WAITING_UNMETERED),
            QueueWaitingReasonResolver.resolveBlockingReasons(strict, meteredCharging)
        )

        val anyConnected = BackgroundWorkPolicy(network = BackgroundNetworkPolicy.ANY_CONNECTED)
        assertEquals(
            listOf(QueueWaitingReasonResolver.REASON_WAITING_NETWORK),
            QueueWaitingReasonResolver.resolveBlockingReasons(anyConnected, offline)
        )
        val connectedCharging = BackgroundDeviceState(
            isCharging = true,
            batteryPercent = 80,
            isBatteryLow = false,
            hasNetwork = true,
            isMeteredNetwork = true,
            isNetworkKnown = true
        )
        assertTrue(QueueWaitingReasonResolver.resolveBlockingReasons(anyConnected, connectedCharging).isEmpty())
        assertEquals(
            QueueWaitingReasonResolver.REASON_SYSTEM_SCHEDULING,
            QueueWaitingReasonResolver.resolvePrimaryReason(anyConnected, connectedCharging)
        )

        val batteryOnly = BackgroundWorkPolicy(requireBatteryNotLow = true, minBatteryPercent = 30)
        val lowBattery = BackgroundDeviceState(
            isCharging = false,
            batteryPercent = 20,
            isBatteryLow = false,
            hasNetwork = true,
            isMeteredNetwork = false,
            isNetworkKnown = true
        )
        assertEquals(
            listOf("等待电量充足（至少 30%）"),
            QueueWaitingReasonResolver.resolveBlockingReasons(batteryOnly, lowBattery)
        )
        assertTrue(
            QueueWaitingReasonResolver.resolveBlockingReasons(batteryOnly, lowBattery, ignorePowerLimits = true)
                .isEmpty()
        )
        val lowBatteryFlag = BackgroundDeviceState(
            isCharging = false,
            batteryPercent = -1,
            isBatteryLow = true,
            hasNetwork = true,
            isMeteredNetwork = false,
            isNetworkKnown = true
        )
        assertEquals(
            listOf("等待电量充足（至少 30%）"),
            QueueWaitingReasonResolver.resolveBlockingReasons(batteryOnly, lowBatteryFlag)
        )

        assertTrue(QueueWaitingReasonResolver.resolveBlockingReasons(strict, BackgroundDeviceState.UNKNOWN).isEmpty())
        assertEquals(
            QueueWaitingReasonResolver.REASON_SYSTEM_SCHEDULING,
            QueueWaitingReasonResolver.resolvePrimaryReason(strict, BackgroundDeviceState.UNKNOWN)
        )
    }



    private fun Constraints.assertNoNetworkOrPowerRestrictions() {
        assertEquals(NetworkType.NOT_REQUIRED, requiredNetworkType)
        assertFalse(requiresCharging())
        assertFalse(requiresBatteryNotLow())
        assertFalse(requiresDeviceIdle())
    }
}


class BlockingMigrationTestWorker(
    context: Context,
    parameters: WorkerParameters
) : Worker(context, parameters) {
    override fun doWork(): Result {
        started.countDown()
        check(release.await(10, TimeUnit.SECONDS)) { "Test worker was not released" }
        return Result.success()
    }

    companion object {
        private var started = CountDownLatch(1)
        private var release = CountDownLatch(1)

        fun reset() {
            started = CountDownLatch(1)
            release = CountDownLatch(1)
        }

        fun release() {
            release.countDown()
        }
    }
}
