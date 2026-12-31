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
    // 会话累计费用与账本无关：账本不可读时仍要提示，且只报 WARNING（费用仅统计，不阻断生产）。
    val spent = session.spentCny.safeCny()
    val cap = session.approvalPolicy.budgetCapCny.safeCny()
    if (cap > 0.0) {
        when {
            spent >= cap -> add(
                issue(
                    "SESSION_BUDGET_EXCEEDED",
                    "本会话累计估算费用 ¥$spent 已达或超过费用上限 ¥$cap，继续生产前请确认是否放宽上限"
                )
            )
            spent >= cap * 0.8 -> add(
                issue(
                    "SESSION_BUDGET_NEAR_LIMIT",
                    "本会话累计估算费用 ¥$spent 已接近费用上限 ¥$cap"
                )
            )
        }
    }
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
