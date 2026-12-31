package com.huangguo.drama.data

import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.BudgetReservation
import com.huangguo.drama.data.remote.HttpCallResult
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import java.io.File
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Child calls inherit this operation; unrelated work against the same ledger does not. */
class OperationCosts(val id: String = UUID.randomUUID().toString()) : AbstractCoroutineContextElement(Key) {
    init {
        require(id.isNotBlank())
    }
    companion object Key : CoroutineContext.Key<OperationCosts>

    private var total = 0.0

    @Synchronized fun record(amount: Double) {
        if (amount.isFinite() && amount > 0.0) total += amount
    }

    @Synchronized fun amountCny(): Double = total
}

/** A resumed worker retains the batch's ledger identity, including unsettled requests. */
class BatchCostContext(val operationId: String) : AbstractCoroutineContextElement(Key) {
    init {
        require(operationId.isNotBlank()) { "漫画批次身份无效" }
    }
    companion object Key : CoroutineContext.Key<BatchCostContext>
}

fun List<BudgetReservation>.outstandingAfter(entries: List<ActualCostLedgerEntry>): List<BudgetReservation> {
    val payments = entries.filter { !it.historicalCopy && it.reservationId.isNotBlank() }.groupBy { it.reservationId }
    return map { item ->
        val linked = payments[item.id].orEmpty().filter { it.projectId.trim() == item.projectId }
        val released = (BudgetLedgerCoordinator.canReconcileModel(item) || BudgetLedgerCoordinator.canReconcileVideo(item)) && linked.any {
            it.id == "model_resolution_${item.id}" && it.action == "MODEL_CONFIRMED_UNCHARGED"
        }
        item.copy(amountCny = if (released) 0.0 else (item.amountCny - linked.sumOf { it.amountCny }).coerceAtLeast(0.0))
    }
}

class ScriptRequestBudget(
    val checkpointDir: File? = null,
    val post: suspend (Double, String, String, suspend () -> HttpCallResult) -> HttpCallResult
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ScriptRequestBudget>
}

fun estimateModelRequestCny(chars: Int): Double = (chars.coerceAtLeast(0) * 0.000015).coerceAtLeast(0.02)
