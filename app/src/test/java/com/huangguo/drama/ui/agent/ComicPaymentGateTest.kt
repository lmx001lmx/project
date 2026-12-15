package com.huangguo.drama.ui.agent

import com.huangguo.drama.agent.AgentApprovalRequest
import com.huangguo.drama.agent.ApprovalKind
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPaymentGateTest {
    private fun request(id: String) = AgentApprovalRequest(id, ApprovalKind.BUDGET_LIMIT, "漫画付费", id)

    @Test
    fun overlappingApprovalsCannotReplaceTheCurrentPromptOrConsumeItsAnswer() = runTest {
        val gate = ComicPaymentGate()
        val first = async(start = CoroutineStart.UNDISPATCHED) { gate.confirm(request("前台")) }
        val prompt = checkNotNull(gate.pending.value)
        assertTrue(runCatching { gate.confirm(request("后台")) }.exceptionOrNull() is IllegalStateException)
        assertSame(prompt, gate.pending.value)
        assertTrue(prompt.respond(false))
        assertFalse(prompt.respond(true))
        assertFalse(first.await())
        assertNull(gate.pending.value)
        val next = async(start = CoroutineStart.UNDISPATCHED) { gate.confirm(request("后台")) }
        val current = checkNotNull(gate.pending.value)
        assertFalse(prompt.respond(true))
        assertSame(current, gate.pending.value)
        assertTrue(current.respond(true))
        assertTrue(next.await())
        assertNull(gate.pending.value)
    }

    @Test
    fun switchingSessionCancelsWaitAndLateConfirmationCannotEnqueue() = runTest {
        val gate = ComicPaymentGate()
        var queued = false
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            if (gate.confirm(request("同一批次"))) queued = true
        }
        val stale = checkNotNull(gate.pending.value)
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertNull(gate.pending.value)
        val retry = async(start = CoroutineStart.UNDISPATCHED) { gate.confirm(request("同一批次")) }
        assertFalse(stale.respond(true))
        assertFalse(queued)
        assertTrue(checkNotNull(gate.pending.value).respond(false))
        assertFalse(retry.await())
        assertNull(gate.pending.value)
    }
}
