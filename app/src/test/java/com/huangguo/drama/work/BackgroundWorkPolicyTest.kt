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

        policy.toConstraints().assertNoNetworkOrPowerRestrictions()
    }

    @Test
    fun `legacy strict policy and power bypass flag cannot restrict execution`() {
        val policy = BackgroundWorkPolicy(
            network = BackgroundNetworkPolicy.UNMETERED_ONLY,
            requireCharging = true,
            requireBatteryNotLow = true,
            minBatteryPercent = 95
        )

        policy.toConstraints(ignorePowerLimits = false).assertNoNetworkOrPowerRestrictions()
        policy.toConstraints(ignorePowerLimits = true).assertNoNetworkOrPowerRestrictions()
        assertEquals(BackgroundNetworkPolicy.NOT_REQUIRED, policy.sanitized().network)
        assertFalse(policy.sanitized().requireCharging)
        assertFalse(policy.sanitized().requireBatteryNotLow)
    }

    @Test
    fun `battery level and legacy threshold never block work`() {
        val strict = BackgroundWorkPolicy(minBatteryPercent = 95)
        listOf(
            Triple(-1, 100, false),
            Triple(0, 100, false),
            Triple(1, 100, false),
            Triple(19, 100, false),
            Triple(50, 0, false),
            Triple(5, 100, true)
        ).forEach { (level, scale, charging) ->
            assertTrue(strict.isBatteryLevelSafe(level, scale, charging))
            assertTrue(BatchGenerationWorker.isBatteryLevelSafe(level, scale, charging, strict))
        }

        // Legacy backup fields remain bounded and decodable, but are not scheduling thresholds.
        assertEquals(BackgroundWorkPolicy.MIN_BATTERY_PERCENT, BackgroundWorkPolicy(minBatteryPercent = -10).sanitized().minBatteryPercent)
        assertEquals(BackgroundWorkPolicy.MAX_BATTERY_PERCENT, BackgroundWorkPolicy(minBatteryPercent = 500).sanitized().minBatteryPercent)
    }

    @Test
    fun `legacy network ids remain decodable without affecting constraints`() {
        assertEquals(BackgroundNetworkPolicy.UNMETERED_ONLY, BackgroundNetworkPolicy.fromId(null))
        assertEquals(BackgroundNetworkPolicy.UNMETERED_ONLY, BackgroundNetworkPolicy.fromId("  "))
        assertEquals(BackgroundNetworkPolicy.UNMETERED_ONLY, BackgroundNetworkPolicy.fromId("bogus"))
        assertEquals(BackgroundNetworkPolicy.ANY_CONNECTED, BackgroundNetworkPolicy.fromId(" connected "))
        assertEquals(BackgroundNetworkPolicy.NOT_REQUIRED, BackgroundNetworkPolicy.fromId("none"))
        BackgroundNetworkPolicy.entries.forEach { legacyPolicy ->
            BackgroundWorkPolicy(network = legacyPolicy).toConstraints().assertNoNetworkOrPowerRestrictions()
        }
    }

    @Test
    fun `waiting reasons never blame charging battery or network and offer no power bypass`() {
        val policy = BackgroundWorkPolicy(
            network = BackgroundNetworkPolicy.UNMETERED_ONLY,
            requireCharging = true,
            requireBatteryNotLow = true,
            minBatteryPercent = 95
        )
        val devices = listOf(
            BackgroundDeviceState(
                isCharging = false,
                batteryPercent = 1,
                isBatteryLow = true,
                hasNetwork = false,
                isMeteredNetwork = true,
                isNetworkKnown = true
            ),
            BackgroundDeviceState.UNKNOWN,
            BackgroundDeviceState(isCharging = true, batteryPercent = 100, hasNetwork = true)
        )

        devices.forEach { device ->
            assertTrue(QueueWaitingReasonResolver.resolveBlockingReasons(policy, device).isEmpty())
            assertTrue(QueueWaitingReasonResolver.resolveBlockingReasons(policy, device, ignorePowerLimits = true).isEmpty())
            assertEquals(
                QueueWaitingReasonResolver.REASON_SYSTEM_SCHEDULING,
                QueueWaitingReasonResolver.resolvePrimaryReason(policy, device)
            )
            assertFalse(
                QueueWaitingReasonResolver.resolveBlockingReasons(policy, device).any {
                    "充电" in it || "电量" in it || "网络" in it || "Wi-Fi" in it
                }
            )
        }
    }



    private fun Constraints.assertNoNetworkOrPowerRestrictions() {
        assertEquals(NetworkType.NOT_REQUIRED, requiredNetworkType)
        assertFalse(requiresCharging())
        assertFalse(requiresBatteryNotLow())
        assertFalse(requiresDeviceIdle())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackgroundWorkConstraintMigrationTest {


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
