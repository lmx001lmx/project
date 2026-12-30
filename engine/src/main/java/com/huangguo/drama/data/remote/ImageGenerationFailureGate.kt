package com.huangguo.drama.data.remote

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

private val UNIFIED_MODERATION_REFUSAL_REGEX = Regex(
    """content[_ -]?(?:policy|filter)|policy[_ -]?violation|sensitive[_ -]?content|moderation(?:[_ -]?(?:block(?:ed)?|flagged|reject(?:ed)?))?|safety[_ -]?(?:violation|block|system|filter)|rejected\s+by\s+(?:the\s+)?safety|prohibited|refused|nsfw|sexually?\s+explicit|\bsexual\b|explicit\s+content|inappropriate|审核未通过|审核拒绝|审核拦截|安全策略|敏感内容|敏感词?|内容违规|违规内容|违禁词|违规|色情|低俗|涉黄|拒图|风控|被拒绝生成|不符合[^\n。]{0,16}(?:规范|政策)""",
    RegexOption.IGNORE_CASE
)

internal fun isModerationRefusalMessage(message: String?): Boolean {
    val text = message?.trim().orEmpty()
    return text.isNotEmpty() && UNIFIED_MODERATION_REFUSAL_REGEX.containsMatchIn(text)
}

internal fun Throwable.isModerationRefusal(): Boolean {
    val chain = generateSequence(this) { it.cause }.take(6).toList()
    if (chain.any { it is kotlinx.coroutines.CancellationException || it.javaClass.simpleName == "BudgetExceededException" }) {
        return false
    }
    val httpCode = chain.filterIsInstance<AdapterException>()
        .firstOrNull { it.httpCode in 400..599 }?.httpCode ?: 0
    if (httpCode == 451) return true
    return chain.any { isModerationRefusalMessage(it.message) }
}

/** HTTP 4xx responses are rejected requests and should not be blindly resubmitted. */
internal fun Throwable.isDeterministicImageRejection(): Boolean =
    generateSequence(this) { it.cause }
        .filterIsInstance<AdapterException>()
        .any { it.httpCode in 400..499 && it.httpCode !in setOf(408, 425, 429) }
