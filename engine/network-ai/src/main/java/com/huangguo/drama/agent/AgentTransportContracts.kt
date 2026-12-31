package com.huangguo.drama.agent

import java.io.IOException
import java.util.Locale

/**
 * 不可重试的 HTTP 客户端错误（如 400 / 401 / 403 / 404），故意不继承 [IOException] 以避免被退避重试。
 */
class NonRetryableHttpException(
    val statusCode: Int,
    message: String
) : RuntimeException(message)

/** The transport already used its retry allowance; do not start another outer retry loop. */
class AgentTransportExhaustedException(message: String) : IOException(message)

fun AgentLlmTurnResult.incompleteReason(): String? {
    val reason = finishReason.trim().lowercase(Locale.ROOT)
    return when {
        reason in setOf("length", "max_tokens", "model_context_window_exceeded") -> "模型输出已截断"
        reason !in setOf("", "stop", "end_turn", "stop_sequence", "tool_calls", "tool_use", "function_call") ->
            "模型受限或中止（${reason.take(64)}）"
        toolCalls.isNotEmpty() -> null
        reason in setOf("tool_calls", "tool_use", "function_call") -> "模型未返回有效工具调用"
        content.isBlank() -> "模型未返回有效正文"
        else -> null
    }
}
