package com.huangguo.drama.work

class ForegroundUpdateThrottle(
    private val minIntervalMs: Long = BatchGenerationWorker.FOREGROUND_UPDATE_MIN_INTERVAL_MS,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private var lastDispatchedAtMs: Long = Long.MIN_VALUE
    private var lastTitle: String? = null
    private var lastPercent: Int = -1

    fun shouldUpdate(title: String, progressPercent: Int, force: Boolean = false): Boolean {
        return synchronized(lock) {
            val clampedPercent = progressPercent.coerceIn(0, 100)
            val normalizedTitle = title.trim()
            val nowMs = nowProvider()

            if (force || lastDispatchedAtMs == Long.MIN_VALUE) {
                lastDispatchedAtMs = nowMs
                lastTitle = normalizedTitle
                lastPercent = clampedPercent
                return@synchronized true
            }

            val unchanged = normalizedTitle == lastTitle && clampedPercent == lastPercent
            if (unchanged) {
                return@synchronized false
            }

            val elapsed = nowMs - lastDispatchedAtMs
            if (elapsed >= minIntervalMs || clampedPercent == 100) {
                lastDispatchedAtMs = nowMs
                lastTitle = normalizedTitle
                lastPercent = clampedPercent
                return@synchronized true
            }
            false
        }
    }
}
