package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.RemoteErrorClassifier
import com.huangguo.drama.domain.model.ImageModelConfig

/** Thread-safe per-batch consecutive failure counter. A success resets the streak. */
internal class ImageGenerationFailureGate(maxConsecutiveFailures: Int) {
    private val limit = maxConsecutiveFailures.coerceIn(1, ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT)
    private var consecutiveFailures = 0
    private var tripped = false

    @Synchronized
    fun isTripped(): Boolean = tripped

    @Synchronized
    fun consecutiveFailures(): Int = consecutiveFailures

    @Synchronized
    fun recordSuccess() {
        if (!tripped) consecutiveFailures = 0
    }

    @Synchronized
    fun recordFailure(): Boolean {
        if (!tripped) {
            consecutiveFailures++
            if (consecutiveFailures >= limit) tripped = true
        }
        return tripped
    }
}

internal class ImageFailureThresholdExceeded(
    val threshold: Int,
    val completedCount: Int,
    val failedCount: Int,
    lastError: Throwable?
) : IllegalStateException(
    "连续生图失败达到 $threshold 次，已停止提交后续图片；已完成 $completedCount 张、失败 $failedCount 张。" +
        lastError?.message?.takeIf(String::isNotBlank)?.let { "最近错误：$it" }.orEmpty()
)

internal fun isModerationRefusalMessage(message: String?): Boolean =
    RemoteErrorClassifier.isModerationRefusalMessage(message)

internal fun Throwable.isModerationRefusal(): Boolean =
    classifyRemoteError().isModerationRefusal

/** HTTP 4xx responses are rejected requests and should not be blindly resubmitted. */
internal fun Throwable.isDeterministicImageRejection(): Boolean =
    isDeterministicEngineRejection()
