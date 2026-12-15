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

    @Test
    fun `job spec round trips through work tags without a power bypass`() {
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
    fun `local exports retain only the storage guard`() {
        val constraints = BackgroundWorkPolicy(
            network = BackgroundNetworkPolicy.ANY_CONNECTED,
            requireCharging = true,
            requireBatteryNotLow = true,
            minBatteryPercent = 95
        ).toLocalOnlyConstraints()
        constraints.assertNoNetworkOrPowerRestrictions()
        assertTrue(constraints.requiresStorageNotLow())

        val mergeConstraints = BatchGenerationScheduler.resolveConstraintsForSpec(
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_MERGE_LONG_FILM,
                projectId = "proj_long_1"
            ),
            policy = BackgroundWorkPolicy(
                network = BackgroundNetworkPolicy.UNMETERED_ONLY,
                requireCharging = true,
                requireBatteryNotLow = true,
                minBatteryPercent = 95
            ),
            ignorePowerLimits = false
        )
        mergeConstraints.assertNoNetworkOrPowerRestrictions()
        assertTrue(mergeConstraints.requiresStorageNotLow())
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

    @Test(timeout = 30_000L)
    fun `queued legacy work is rebuilt once without network or power restrictions`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setTaskExecutor(Dispatchers.IO.asExecutor())
                .setWorkerCoroutineContext(Dispatchers.IO)
                .build()
        )
        val manager = WorkManager.getInstance(context)
        val spec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
            projectId = "proj_legacy_constraints",
            episodeIds = listOf("ep_1", "ep_2"),
            burnSubtitles = false,
            enableAutoLipSync = true,
            maxBudgetCny = 42.5,
            targetShotCount = 11
        )
        val legacyRequest = OneTimeWorkRequestBuilder<BatchGenerationWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.UNMETERED)
                    .setRequiresCharging(true)
                    .setRequiresBatteryNotLow(true)
                    .setRequiresDeviceIdle(true)
                    .build()
            )
            .apply {
                addTag(BatchGenerationScheduler.TAG_GENERATION_WORK)
                spec.toTags().forEach(::addTag)
            }
            .build()
        manager.enqueueUniqueWork(spec.uniqueWorkName, ExistingWorkPolicy.REPLACE, legacyRequest).result.get()
        val checkpointStore = WorkerCheckpointStore(context)
        checkpointStore.save(
            WorkerCheckpoint(
                workName = spec.workName,
                mode = spec.mode,
                projectId = spec.projectId,
                episodeIds = spec.episodeIds,
                completedEpisodeIds = listOf("ep_1"),
                currentIndex = 1,
                progressPercent = 50,
                burnSubtitles = spec.burnSubtitles,
                enableAutoLipSync = spec.enableAutoLipSync,
                maxBudgetCny = spec.maxBudgetCny,
                accumulatedCostCny = 7.25,
                targetShotCount = spec.targetShotCount,
                requestId = legacyRequest.id.toString()
            )
        )
        val checkpointBefore = checkNotNull(checkpointStore.load(spec.workName))

        assertEquals(1, BatchGenerationScheduler.relaxQueuedWorkConstraints(context))

        val migrated = manager.getWorkInfosForUniqueWork(spec.uniqueWorkName).get()
            .single { !it.state.isFinished }
        assertNotEquals(legacyRequest.id, migrated.id)
        assertEquals(spec, BackgroundJobSpec.fromTags(migrated.tags))
        assertEquals(NetworkType.NOT_REQUIRED, migrated.constraints.requiredNetworkType)
        assertFalse(migrated.constraints.requiresCharging())
        assertFalse(migrated.constraints.requiresBatteryNotLow())
        assertFalse(migrated.constraints.requiresDeviceIdle())
        assertFalse(migrated.constraints.requiresStorageNotLow())
        val checkpointAfter = checkNotNull(checkpointStore.load(spec.workName))
        assertEquals(checkpointBefore.completedEpisodeIds, checkpointAfter.completedEpisodeIds)
        assertEquals(checkpointBefore.currentIndex, checkpointAfter.currentIndex)
        assertEquals(checkpointBefore.progressPercent, checkpointAfter.progressPercent)
        assertEquals(checkpointBefore.accumulatedCostCny, checkpointAfter.accumulatedCostCny, 0.0)
        assertEquals(migrated.id.toString(), checkpointAfter.requestId)

        // The replacement is already unrestricted and must remain stable on later app starts.
        assertEquals(0, BatchGenerationScheduler.relaxQueuedWorkConstraints(context))
        assertEquals(migrated.id, manager.getWorkInfoById(migrated.id).get()?.id)
        assertEquals(checkpointAfter, checkpointStore.load(spec.workName))
        checkpointStore.delete(spec.workName)
        manager.cancelAllWork().result.get()
    }

    @Test(timeout = 30_000L)
    fun `running and finished legacy work keeps its original request`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setTaskExecutor(Dispatchers.IO.asExecutor())
                .setWorkerCoroutineContext(Dispatchers.IO)
                .build()
        )
        val manager = WorkManager.getInstance(context)
        val driver = checkNotNull(WorkManagerTestInitHelper.getTestDriver(context))
        val spec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_SHOTS_ONLY,
            episodeId = "ep_running_legacy"
        )
        val request = OneTimeWorkRequestBuilder<BlockingMigrationTestWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.UNMETERED)
                    .setRequiresCharging(true)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .apply {
                addTag(BatchGenerationScheduler.TAG_GENERATION_WORK)
                spec.toTags().forEach(::addTag)
            }
            .build()
        BlockingMigrationTestWorker.reset()
        manager.enqueueUniqueWork(spec.uniqueWorkName, ExistingWorkPolicy.REPLACE, request).result.get()
        driver.setAllConstraintsMet(request.id)
        val running = withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(10_000L) {
                manager.getWorkInfoByIdFlow(request.id).filterNotNull().first { it.state == WorkInfo.State.RUNNING }
            }
        }
        assertEquals(request.id, running.id)

        assertEquals(0, BatchGenerationScheduler.relaxQueuedWorkConstraints(context))
        assertEquals(request.id, manager.getWorkInfoById(request.id).get()?.id)
        assertTrue(manager.getWorkInfosForUniqueWork(spec.uniqueWorkName).get().none { it.id != request.id })

        BlockingMigrationTestWorker.release()
        val finished = withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(10_000L) {
                manager.getWorkInfoByIdFlow(request.id).filterNotNull().first { it.state.isFinished }
            }
        }
        assertEquals(WorkInfo.State.SUCCEEDED, finished.state)
        assertEquals(0, BatchGenerationScheduler.relaxQueuedWorkConstraints(context))
        assertEquals(request.id, manager.getWorkInfoById(request.id).get()?.id)
        assertTrue(manager.getWorkInfosForUniqueWork(spec.uniqueWorkName).get().none { it.id != request.id })
        manager.cancelAllWork().result.get()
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
