package com.huangguo.drama.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ForegroundTimeBudgetTest {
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
}
