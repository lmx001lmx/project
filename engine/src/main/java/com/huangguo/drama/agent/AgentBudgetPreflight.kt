package com.huangguo.drama.agent

import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.outstandingAfter
import com.huangguo.drama.data.readActualCostLedgerEntriesImpl
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import kotlinx.coroutines.CancellationException

suspend fun DramaRepository.inspectAgentBudget(
    projectId: String, session: AgentSessionState
): List<InspectionIssue> = buildList {
    val guidance = "可在费用明细中核对未结请求。"
    fun issue(code: String, detail: String) = InspectionIssue(
        AgentQualityInspector.SEVERITY_WARNING,
        code, projectId, "$detail。$guidance", guidance
    )
    try {
        BudgetLedgerCoordinator.withLedgerLock {
            val pending = BudgetLedgerCoordinator.pendingReservations(costLedgerFile)
                .outstandingAfter(readActualCostLedgerEntriesImpl(strict = true))
            val reserved = pending.filter { it.projectId == projectId }.sumOf { it.amountCny }
            val total = pending.sumOf { it.amountCny }
            if (total > 0) add(issue("PENDING_CHARGES", "未结预留合计 ¥$total，其中本项目 ¥$reserved"))
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        add(issue("LEDGER_UNAVAILABLE", e.message ?: "无法读取费用账本"))
    }
}
