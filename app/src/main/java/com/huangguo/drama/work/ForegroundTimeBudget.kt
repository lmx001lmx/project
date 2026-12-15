package com.huangguo.drama.work

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Android 15 shares time between all workers of one service type. Count overlapping runs once. */
internal class ForegroundTimeBudget(
    private val elapsedClock: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val monitorDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    companion object {
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val CHECKPOINT_MS = 60_000L
        val shared = ForegroundTimeBudget()
    }
    private val active = mutableMapOf<Int, Int>()
    private val resetGenerations = mutableMapOf<Int, MutableStateFlow<Long>>()
    private val processSessionId = UUID.randomUUID().toString()

    @Synchronized
    private fun resetFlowLocked(type: Int): MutableStateFlow<Long> =
        resetGenerations.getOrPut(type) { MutableStateFlow(0L) }

    /** Android 15 resets the service-type allowance when the user brings the app to the foreground. */
    @Synchronized
    fun onForeground(context: Context, type: Int) {
        update(context, type, reset = true)
        resetFlowLocked(type).value += 1L
    }

    suspend fun <T : Any> runWithinBudget(context: Context, type: Int, run: suspend () -> T): T? {
        val initialRemaining = begin(context, type)
        if (initialRemaining <= 0L) {
            end(context, type)
            return null
        }
        val resetFlow = synchronized(this) { resetFlowLocked(type) }
        val expired = AtomicBoolean(false)
        try {
            return coroutineScope {
                val work = async { run() }
                val monitor = launch(monitorDispatcher) {
                    while (work.isActive) {
                        val (remaining, seenGeneration) = synchronized(this@ForegroundTimeBudget) {
                            update(context, type) to resetFlow.value
                        }
                        if (remaining <= 0L) {
                            expired.set(true)
                            work.cancel(CancellationException("foreground_time_budget_exhausted"))
                            break
                        }
                        val waitDuration = remaining.coerceAtMost(CHECKPOINT_MS)
                        withTimeoutOrNull(waitDuration) {
                            resetFlow.first { it != seenGeneration }
                        }
                    }
                }
                try {
                    work.await()
                } catch (ce: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    if (expired.get()) null else throw ce
                } finally {
                    monitor.cancel()
                }
            }
        } finally {
            end(context, type)
        }
    }

    @Synchronized
    internal fun checkpoint(context: Context, type: Int) {
        if ((active[type] ?: 0) > 0) update(context, type)
    }

    @Synchronized
    fun begin(context: Context, type: Int): Long {
        val remaining = update(context, type, starting = true)
        active[type] = (active[type] ?: 0) + 1
        return remaining
    }

    @Synchronized
    fun end(context: Context, type: Int) {
        active[type] = ((active[type] ?: 1) - 1).coerceAtLeast(0)
        update(context, type)
    }

    private fun update(context: Context, type: Int, starting: Boolean = false, reset: Boolean = false): Long {
        val prefs = context.getSharedPreferences("foreground_time_$type", Context.MODE_PRIVATE)
        val nowElapsed = elapsedClock()
        val nowWall = wallClock()
        val windowStart = prefs.getLong("window_start_wall", -1L)
        val sameWindow = !reset && windowStart > 0L &&
            (nowWall < windowStart || nowWall - windowStart < DAY_MS)
        val previousUsed = if (sameWindow) prefs.getLong("used", 0L).coerceAtLeast(0L) else 0L
        val previousLast = prefs.getLong("last_elapsed", -1L)
        val previouslyRunning = sameWindow &&
            prefs.getBoolean("running", false) &&
            prefs.getString("process_session", null) == processSessionId
        val accrued = if (previouslyRunning && previousLast >= 0L && nowElapsed >= previousLast) {
            nowElapsed - previousLast
        } else {
            0L
        }
        val elapsed = (previousUsed + accrued).coerceAtMost(BatchGenerationWorker.SAFE_TIMEOUT_MS)
        val remaining = (BatchGenerationWorker.SAFE_TIMEOUT_MS - elapsed).coerceAtLeast(0L)
        prefs.edit()
            .putLong("window_start_wall", if (sameWindow) windowStart else nowWall)
            .putLong("last_elapsed", nowElapsed)
            .putLong("used", elapsed)
            .putBoolean("running", starting || (active[type] ?: 0) > 0)
            .putString("process_session", processSessionId)
            .apply()
        return remaining
    }
}
