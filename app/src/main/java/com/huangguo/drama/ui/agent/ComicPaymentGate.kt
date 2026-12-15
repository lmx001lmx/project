package com.huangguo.drama.ui.agent

import com.huangguo.drama.agent.AgentApprovalRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Each session owns one confirmation dialog, shared by foreground work and queue preparation. */
internal class ComicPaymentGate {
    class Prompt(val request: AgentApprovalRequest) {
        internal val answer = CompletableDeferred<Boolean>()
        fun respond(approved: Boolean) = answer.complete(approved)
    }

    private val active = MutableStateFlow<Prompt?>(null)
    val pending = active.asStateFlow()

    suspend fun confirm(request: AgentApprovalRequest): Boolean {
        currentCoroutineContext().ensureActive()
        val prompt = Prompt(request)
        check(active.compareAndSet(null, prompt)) { "请先处理当前漫画费用确认" }
        try {
            return prompt.answer.await()
        } finally {
            prompt.answer.cancel()
            active.compareAndSet(prompt, null)
        }
    }
}
