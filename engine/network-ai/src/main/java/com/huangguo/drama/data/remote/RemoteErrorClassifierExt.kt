package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.AgentTransportExhaustedException
import com.huangguo.drama.agent.NonRetryableHttpException
import com.huangguo.drama.domain.RemoteErrorCategory
import com.huangguo.drama.domain.RemoteErrorClassification
import com.huangguo.drama.domain.RemoteErrorClassifier
import com.huangguo.drama.domain.RetryScope

internal fun extractEngineHttpCode(throwable: Throwable): Int? = when (throwable) {
    is AdapterException -> throwable.httpCode
    is NonRetryableHttpException -> throwable.statusCode
    else -> null
}

fun Throwable.classifyRemoteError(): RemoteErrorClassification {
    val base = RemoteErrorClassifier.classify(
        throwable = this,
        httpCodeExtractor = ::extractEngineHttpCode,
        budgetExceededPredicate = { it is BudgetExceededException }
    )
    if (base.isCancelled || base.category == RemoteErrorCategory.BUDGET_EXCEEDED) {
        return base
    }
    val chain = generateSequence(this) { it.cause }.take(6).toList()
    if (chain.any { it is AgentTransportExhaustedException } && base.retryable) {
        return base.copy(retryable = false, retryScope = RetryScope.NONE)
    }
    return base
}

fun Throwable.classifyForWorker(): Pair<String, Boolean> {
    val result = classifyRemoteError()
    return result.category.wireKey to result.retryable
}

fun Throwable.isDeterministicEngineRejection(): Boolean =
    generateSequence(this) { it.cause }.take(6).any { error ->
        val code = extractEngineHttpCode(error) ?: return@any false
        RemoteErrorClassifier.isDeterministicImageRejectionStatus(code)
    }
