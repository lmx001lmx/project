package com.huangguo.drama.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ForegroundTimeBudgetTest {
    @Test
    fun onlyAbsentComicBudgetInheritsTheSavedCap() {
        val key = BatchGenerationWorker.KEY_MAX_BUDGET_CNY
        fun payload(value: Double) = androidx.work.Data.Builder().putDouble(key, value).build()
        assertEquals(2.0, androidx.work.Data.EMPTY.comicBudget(2.0), 0.0)
        assertEquals(0.0, payload(0.0).comicBudget(0.0), 0.0)
        assertEquals(3.0, payload(3.0).comicBudget(2.0), 0.0)
        for (value in listOf(0.0, 1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertTrue(runCatching { payload(value).comicBudget(2.0) }.isFailure)
        }
        val malformed = androidx.work.Data.Builder().putString(key, "3").build()
        assertTrue(runCatching { malformed.comicBudget(2.0) }.isFailure)
    }

    @Test
    fun missingComicLedgerCanSupplyDisplaySpendButCannotAuthorizeResume() = runTest {
        val offline = object : android.content.ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getApplicationContext(): Context = this
        }
        val checkpoint = WorkerCheckpoint("batch_comic_book", BatchGenerationWorker.MODE_BATCH_COMIC,
            projectId = "book", batchId = "a".repeat(32), paused = true, accumulatedCostCny = 2.75)
        assertEquals(2.75, BatchGenerationScheduler.latestCumulativeSpendCny(offline, checkpoint), 0.0)
        val error = runCatching {
            BatchGenerationScheduler.latestCumulativeSpendCny(offline, checkpoint, strict = true)
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException && error.message.orEmpty().contains("账本"))
    }

    @Test fun overlappingWorkersShareOneClockAndRestartCountsOnlyCheckpointedActivity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val limit = BatchGenerationWorker.SAFE_TIMEOUT_MS
        var time = 10_000L
        fun process() = ForegroundTimeBudget({ time }, { time })
        val first = process()
        first.onForeground(context, 1)
        first.onForeground(context, 2)
        assertEquals(limit, first.begin(context, 1))
        time += 60_000L
        assertEquals(limit - 60_000L, first.begin(context, 1))
        time += 60_000L
        first.end(context, 1)
        time += 60_000L
        first.checkpoint(context, 1)
        time += 600_000L // killed without end(), followed by idle time
        val restarted = process()
        assertEquals(limit - 180_000L, restarted.begin(context, 1))
        time += limit
        restarted.end(context, 1)
        assertEquals(0L, restarted.begin(context, 1))
        restarted.end(context, 1)
        assertEquals(limit, restarted.begin(context, 2))
        time += 1000L
        restarted.onForeground(context, 1)
        assertEquals(limit, restarted.begin(context, 1))
        assertEquals(limit - 1000L, restarted.begin(context, 2))
    }

    @Test
    fun onForegroundExtendsActiveWorkersAndNewQuotaEventuallyExpires() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val limit = BatchGenerationWorker.SAFE_TIMEOUT_MS
        val dispatcher = StandardTestDispatcher(testScheduler)
        val budget = ForegroundTimeBudget(
            elapsedClock = { testScheduler.currentTime },
            wallClock = { testScheduler.currentTime },
            monitorDispatcher = dispatcher
        )
        // Seed shared prefs with only 120s remaining before reset.
        val prefs = context.getSharedPreferences("foreground_time_41", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putLong("window_start_wall", 0L)
            .putLong("last_elapsed", 0L)
            .putLong("used", limit - 120_000L)
            .putBoolean("running", false)
            .apply()

        val worker1 = async(dispatcher) {
            budget.runWithinBudget(context, 41) {
                delay(180_000L)
                "worker1_ok"
            }
        }
        val worker2 = async(dispatcher) {
            delay(30_000L)
            budget.runWithinBudget(context, 41) {
                delay(180_000L)
                "worker2_ok"
            }
        }
        val resetTrigger = async(dispatcher) {
            delay(90_000L)
            budget.onForeground(context, 41)
        }

        // Advance past old 120s deadline after foreground reset at 90s; both workers must keep running.
        advanceTimeBy(125_000L)
        runCurrent()
        assertTrue(resetTrigger.isCompleted)
        assertTrue(worker1.isActive)
        assertTrue(worker2.isActive)

        advanceTimeBy(100_000L)
        runCurrent()
        assertEquals("worker1_ok", worker1.await())
        assertEquals("worker2_ok", worker2.await())

        // Once the newly reset quota runs out completely, an overlong worker pauses cleanly with null.
        val pausedResult = budget.runWithinBudget(context, 41) {
            delay(limit + 30_000L)
            "should_not_finish"
        }
        assertNull(pausedResult)
    }
}
