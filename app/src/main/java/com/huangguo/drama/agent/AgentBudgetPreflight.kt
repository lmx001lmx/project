package com.huangguo.drama.agent

import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.outstandingAfter
import com.huangguo.drama.data.projectBudgetUsageCny
import com.huangguo.drama.data.readActualCostLedgerEntriesImpl
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import kotlinx.coroutines.CancellationException

internal suspend fun DramaRepository.inspectAgentBudget(
    projectId: String, session: AgentSessionState
): List<InspectionIssue> = buildList {
    val guidance = "本地原文阅读与质检可继续；付费请求须先核对预算、预留和审批，提交前会再次核价。"
    fun issue(code: String, detail: String, blocking: Boolean = true) = InspectionIssue(
        if (blocking) AgentQualityInspector.SEVERITY_BLOCKER else AgentQualityInspector.SEVERITY_WARNING,
        code, projectId, "$detail。$guidance", guidance
    )
    try {
        BudgetLedgerCoordinator.withLedgerLock {
            val pending = BudgetLedgerCoordinator.pendingReservations(costLedgerFile)
                .outstandingAfter(readActualCostLedgerEntriesImpl(strict = true))
            val reserved = pending.filter { it.projectId == projectId }.sumOf { it.amountCny }
            val total = pending.sumOf { it.amountCny }
            if (total > 0) add(issue("PENDING_CHARGES", "未结预留合计 ¥$total，其中本项目 ¥$reserved", false))
            val spent = maxOf(session.spentCny, projectBudgetUsageCny(projectId))
            // A positive probe uses the same strict configuration and ledger checks as submission.
            if (RepositoryNovelToolExecutor.shouldTriggerBudgetGate(session.approvalPolicy, spent, 0.01)) {
                add(issue("SESSION_CAP", "${session.approvalPolicy.budgetApprovalLabel()}，新增 ¥0.01 也需先确认（当前审批计入 ¥$spent）"))
            }
            assertWithinBudget(projectId, 0.01, "生产预检（最低 ¥0.01）")
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        add(issue("BUDGET_BLOCKED", "付费生产暂停：${e.message ?: "无法核实预算配置或费用账本"}"))
    }
}
