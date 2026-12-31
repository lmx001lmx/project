package com.huangguo.drama.domain

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeoutException

/**
 * 统一远端错误类别，保留与 BatchGenerationWorker.ERROR_CATEGORY_* 完全一致的 wireKey。
 */
enum class RemoteErrorCategory(
    val wireKey: String,
    val defaultRetryable: Boolean,
    val isBatchFatal: Boolean
) {
    BUDGET_EXCEEDED("budget_exceeded", defaultRetryable = false, isBatchFatal = true),
    AUTH_ERROR("auth_error", defaultRetryable = false, isBatchFatal = true),
    QUOTA_EXCEEDED("quota_exceeded", defaultRetryable = false, isBatchFatal = true),
    INVALID_INPUT("invalid_input", defaultRetryable = false, isBatchFatal = false),
    RATE_LIMIT("rate_limit", defaultRetryable = true, isBatchFatal = false),
    TIMEOUT("timeout", defaultRetryable = true, isBatchFatal = false),
    NETWORK_ERROR("network_error", defaultRetryable = true, isBatchFatal = false),
    SERVER_ERROR("server_error", defaultRetryable = true, isBatchFatal = false),
    MODERATION_BLOCKED("moderation_blocked", defaultRetryable = false, isBatchFatal = false),
    UNKNOWN_ERROR("unknown_error", defaultRetryable = true, isBatchFatal = false);

    companion object {
        fun fromWireKey(wireKey: String?): RemoteErrorCategory =
            entries.firstOrNull { it.wireKey == wireKey } ?: UNKNOWN_ERROR
    }
}

/**
 * 描述调用场景下的重试语义，避免付费提交、免费轮询 GET、图床上传与 LLM 请求混用同一 HTTP 集合。
 */
enum class RetryScope {
    NONE,
    IMAGE_SUBMIT_PROVIDER,
    IMAGE_POLL_GET,
    ASSET_UPLOAD,
    PRE_CONNECT_NETWORK,
    LLM_REQUEST,
    WORKER_RETRY
}

data class RemoteErrorClassification(
    val category: RemoteErrorCategory,
    val retryable: Boolean = category.defaultRetryable,
    val httpCode: Int = 0,
    val retryScope: RetryScope = if (retryable) RetryScope.WORKER_RETRY else RetryScope.NONE,
    val isModerationRefusal: Boolean = category == RemoteErrorCategory.MODERATION_BLOCKED,
    val isBatchFatal: Boolean = category.isBatchFatal,
    val isCancelled: Boolean = false
)

/**
 * 纯 Kotlin 远端错误/审核分类器（零外部框架依赖）。
 */
object RemoteErrorClassifier {

    private const val MAX_CAUSE_DEPTH = 6

    private val HTTP_401_403_REGEX = Regex("(?:http|status|code|error|err|响应|状态码)[\\s:=(\\[_-]*(401|403)(?![\\dxX]|ms|px|kb|mb|gb|s\\b)", RegexOption.IGNORE_CASE)
    private val HTTP_402_REGEX = Regex("(?:http|status|code|error|err|响应|状态码)[\\s:=(\\[_-]*402(?![\\dxX]|ms|px|kb|mb|gb|s\\b)", RegexOption.IGNORE_CASE)
    private val HTTP_429_REGEX = Regex("(?:http|status|code|error|err|响应|状态码)[\\s:=(\\[_-]*429(?![\\dxX]|ms|px|kb|mb|gb|s\\b)", RegexOption.IGNORE_CASE)
    private val HTTP_5XX_REGEX = Regex("(?:http|status|code|error|err|响应|状态码)[\\s:=(\\[_-]*5\\d{2}(?![\\dxX]|ms|px|kb|mb|gb|s\\b)", RegexOption.IGNORE_CASE)

    /**
     * 合并 ImageGenerationFailureGate、ScriptResponseGuard、NovelAgentClient 与 BatchGenerationWorker
     * 的全部审核/风控拒绝特征。
     */
    val UNIFIED_MODERATION_REFUSAL_REGEX = Regex(
        """content[_ -]?(?:policy|filter(?:ed)?)|policy[_ -]?violation|sensitive[_ -]?(?:content|word)|moderation(?:[_ -]?(?:block(?:ed)?|flagged|reject(?:ed)?))?|safety[_ -]?(?:violation|block|system|filter|policy)|rejected\s+by\s+(?:the\s+)?safety|blocked\s+by\s+(?:the\s+)?(?:content\s+policy|safety)|prohibited|refused|nsfw|unsafe\s+content|sexually?\s+explicit|explicit\s+sexual|\bsexual\b|explicit\s+content|inappropriate|cannot\s+evaluate|can't\s+evaluate|unable\s+to\s+evaluate|unable\s+to\s+assist|i\s+(?:cannot|can't|can’t)\s+assist|can(?:'|’)?t\s+analyze\s+this\s+image|cannot\s+analyze\s+this\s+image|审核未通过|审核拒绝|审核拦截|无法审核|安全策略|内容安全|敏感内容|敏感词?|内容违规|违规内容|违禁词|违规|色情|低俗|涉黄|拒图|风控(?:拦截|拒答)?|被拒绝生成|模型拒绝生成|服务商已过滤内容|违反.{0,8}内容政策|内容(?:已被|被)?(?:拦截|过滤|审核未通过)|不符合[^\n。]{0,16}(?:规范|政策)""",
        RegexOption.IGNORE_CASE
    )

    val SCRIPT_FILTER_REASONS: Set<String> = setOf(
        "content_filter",
        "content_filtered",
        "content_policy_violation",
        "safety",
        "blocklist",
        "prohibited_content",
        "recitation",
        "image_safety",
        "spii",
        "sensitive_word",
        "responsibleaipolicyviolation"
    )

    val LLM_RETRYABLE_HTTP_CODES: Set<Int> = setOf(408, 429, 500, 502, 503, 504)
    val UPLOAD_RETRYABLE_HTTP_CODES: Set<Int> = setOf(429, 502, 503, 504)
    val IMAGE_SUBMIT_RETRYABLE_HTTP_CODES: Set<Int> = setOf(429, 503)

    fun isRetryableImageSubmitStatus(code: Int): Boolean = code in IMAGE_SUBMIT_RETRYABLE_HTTP_CODES
    fun isTransientPollStatus(code: Int): Boolean = code == 429 || code in 500..599
    fun isRetryableUploadStatus(code: Int): Boolean = code in UPLOAD_RETRYABLE_HTTP_CODES
    fun isRetryableLlmStatus(code: Int): Boolean = code in LLM_RETRYABLE_HTTP_CODES

    fun isDeterministicImageRejectionStatus(code: Int): Boolean =
        code in 400..499 && code !in setOf(408, 425, 429)

    fun isScriptBlockedReason(reason: String): Boolean =
        reason.lowercase(Locale.ROOT) in SCRIPT_FILTER_REASONS || reason.equals("refusal", ignoreCase = true)

    fun isPreConnectFailure(throwable: Throwable): Boolean =
        throwable is ConnectException || throwable is UnknownHostException || throwable is NoRouteToHostException

    fun isModerationRefusalMessage(message: String?): Boolean {
        val text = message?.trim().orEmpty()
        return text.isNotEmpty() && UNIFIED_MODERATION_REFUSAL_REGEX.containsMatchIn(text)
    }

    fun classify(
        throwable: Throwable,
        httpCodeExtractor: (Throwable) -> Int? = { null },
        budgetExceededPredicate: (Throwable) -> Boolean = { it.javaClass.simpleName == "BudgetExceededException" }
    ): RemoteErrorClassification {
        val chain = generateSequence(throwable) { it.cause }.take(MAX_CAUSE_DEPTH).toList()

        if (chain.any { it is CancellationException }) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.UNKNOWN_ERROR,
                retryable = false,
                retryScope = RetryScope.NONE,
                isModerationRefusal = false,
                isBatchFatal = false,
                isCancelled = true
            )
        }

        if (chain.any(budgetExceededPredicate)) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.BUDGET_EXCEEDED,
                retryScope = RetryScope.NONE
            )
        }

        val combinedMessage = chain
            .mapNotNull { it.message?.trim()?.takeIf(String::isNotEmpty) }
            .joinToString(" | ")
        val lower = combinedMessage.lowercase(Locale.ROOT)

        val httpCode = chain.firstNotNullOfOrNull { item ->
            httpCodeExtractor(item)?.takeIf { it in 400..599 }
        } ?: 0

        // 审核/风控拒绝必须优先于 IllegalArgumentException 和泛化 HTTP 4xx，
        // 避免 ScriptResponseGuard.require(...) 或 HTTP 400/422 拒图被误判为 invalid_input。
        if (httpCode == 451 || chain.any { isModerationRefusalMessage(it.message) }) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.MODERATION_BLOCKED,
                httpCode = httpCode,
                retryScope = RetryScope.NONE
            )
        }

        if (httpCode in 400..599) {
            return classifyHttpCode(httpCode)
        }

        if (isBudgetExceededMessage(lower)) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.BUDGET_EXCEEDED,
                retryScope = RetryScope.NONE
            )
        }

        if (chain.any { it is IllegalArgumentException }) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.INVALID_INPUT,
                retryScope = RetryScope.NONE
            )
        }

        if (HTTP_401_403_REGEX.containsMatchIn(lower) ||
            lower.contains("unauthorized") ||
            lower.contains("forbidden") ||
            lower.contains("invalid api key") ||
            lower.contains("invalid_api_key") ||
            lower.contains("authentication") ||
            lower.contains("鉴权") ||
            lower.contains("未授权")
        ) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.AUTH_ERROR,
                retryScope = RetryScope.NONE
            )
        }

        if (HTTP_402_REGEX.containsMatchIn(lower) ||
            lower.contains("payment required") ||
            lower.contains("insufficient_quota") ||
            lower.contains("insufficient balance") ||
            lower.contains("quota exceeded") ||
            lower.contains("余额不足") ||
            lower.contains("欠费") ||
            lower.contains("额度不足")
        ) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.QUOTA_EXCEEDED,
                retryScope = RetryScope.NONE
            )
        }

        if (HTTP_429_REGEX.containsMatchIn(lower) ||
            lower.contains("too many requests") ||
            lower.contains("rate limit") ||
            lower.contains("rate_limit") ||
            lower.contains("限流")
        ) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.RATE_LIMIT,
                retryScope = RetryScope.LLM_REQUEST
            )
        }

        if (chain.any { it is SocketTimeoutException || it is TimeoutException } ||
            lower.contains("timeout") ||
            lower.contains("timed out") ||
            lower.contains("超时")
        ) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.TIMEOUT,
                retryScope = RetryScope.WORKER_RETRY
            )
        }

        if (HTTP_5XX_REGEX.containsMatchIn(lower) ||
            lower.contains("internal server error") ||
            lower.contains("bad gateway") ||
            lower.contains("service unavailable") ||
            lower.contains("gateway timeout")
        ) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.SERVER_ERROR,
                retryScope = RetryScope.IMAGE_POLL_GET
            )
        }

        if (chain.any(::isPreConnectFailure)) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.NETWORK_ERROR,
                retryScope = RetryScope.PRE_CONNECT_NETWORK
            )
        }

        if (chain.any { it is IOException } ||
            lower.contains("network") ||
            lower.contains("connection reset") ||
            lower.contains("unable to resolve host") ||
            lower.contains("网络")
        ) {
            return RemoteErrorClassification(
                category = RemoteErrorCategory.NETWORK_ERROR,
                retryScope = RetryScope.WORKER_RETRY
            )
        }

        return RemoteErrorClassification(
            category = RemoteErrorCategory.UNKNOWN_ERROR,
            retryScope = RetryScope.WORKER_RETRY
        )
    }

    fun classifyHttpCode(httpCode: Int): RemoteErrorClassification = when (httpCode) {
        451 -> RemoteErrorClassification(
            category = RemoteErrorCategory.MODERATION_BLOCKED,
            httpCode = httpCode,
            retryScope = RetryScope.NONE
        )
        401, 403 -> RemoteErrorClassification(
            category = RemoteErrorCategory.AUTH_ERROR,
            httpCode = httpCode,
            retryScope = RetryScope.NONE
        )
        402 -> RemoteErrorClassification(
            category = RemoteErrorCategory.QUOTA_EXCEEDED,
            httpCode = httpCode,
            retryScope = RetryScope.NONE
        )
        408 -> RemoteErrorClassification(
            category = RemoteErrorCategory.TIMEOUT,
            httpCode = httpCode,
            retryScope = RetryScope.LLM_REQUEST
        )
        429 -> RemoteErrorClassification(
            category = RemoteErrorCategory.RATE_LIMIT,
            httpCode = httpCode,
            retryScope = RetryScope.IMAGE_SUBMIT_PROVIDER
        )
        in 400..499 -> RemoteErrorClassification(
            category = RemoteErrorCategory.INVALID_INPUT,
            httpCode = httpCode,
            retryScope = RetryScope.NONE
        )
        503 -> RemoteErrorClassification(
            category = RemoteErrorCategory.SERVER_ERROR,
            httpCode = httpCode,
            retryScope = RetryScope.IMAGE_SUBMIT_PROVIDER
        )
        502, 504 -> RemoteErrorClassification(
            category = RemoteErrorCategory.SERVER_ERROR,
            httpCode = httpCode,
            retryScope = RetryScope.ASSET_UPLOAD
        )
        in 500..599 -> RemoteErrorClassification(
            category = RemoteErrorCategory.SERVER_ERROR,
            httpCode = httpCode,
            retryScope = RetryScope.IMAGE_POLL_GET
        )
        else -> RemoteErrorClassification(
            category = RemoteErrorCategory.UNKNOWN_ERROR,
            httpCode = httpCode,
            retryScope = RetryScope.WORKER_RETRY
        )
    }

    private fun isBudgetExceededMessage(lower: String): Boolean =
        lower.contains("预算熔断") ||
            lower.contains("超出预算") ||
            lower.contains("预算超限") ||
            lower.contains("预算已超限") ||
            lower.contains("budget exceeded")
}
