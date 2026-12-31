package com.huangguo.drama.data.remote

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ModelRequestResubmissionTest {
    @Test fun providerWrapperAlwaysExecutesRequestAndReturnsActualServerResponse() = runBlocking {
        val tracker = ProviderCircuitBreaker()
        val support = HttpAdapterSupport(OkHttpClient())
        var calls = 0
        repeat(5) {
            val result = tracker.withProviderRequest("openai_compat_img", support) {
                calls++
                HttpCallResult(503, false, "service unavailable", null)
            }
            assertEquals(503, result.code)
        }
        val result = tracker.withProviderRequest("openai_compat_img", support) {
            calls++
            HttpCallResult(200, true, "ok", null)
        }
        assertEquals(6, calls)
        assertEquals(200, result.code)
        assertEquals(0, tracker.getStatus("openai_compat_img").consecutiveFailures)
    }

    private suspend fun reserve(ledger: File) = BudgetLedgerCoordinator.reserveBudget(
        ledgerFile = ledger, projectId = "project", estimatedCostCny = 0.5, label = "漫画生图", checkBudget = {}
    ).copy(requestFingerprint = "same-request", attemptFingerprint = "same-attempt")

    @Test fun unresolvedChargeDoesNotBlockExplicitResubmission() = runBlocking {
        val directory = Files.createTempDirectory("resubmit-ledger").toFile()
        try {
            val ledger = directory.resolve("costs.json")
            val first = reserve(ledger)
            BudgetLedgerCoordinator.beginDispatch(first)
            BudgetLedgerCoordinator.markAwaitingReconciliation(first)
            val second = reserve(ledger)
            BudgetLedgerCoordinator.beginDispatch(second)
            val pending = BudgetLedgerCoordinator.pendingReservations(ledger)
            assertEquals(2, pending.size)
            assertEquals(1.0, pending.sumOf { it.amountCny }, 0.0001)
            assertTrue(pending.first { it.id == first.id }.awaitingReconciliation)
            assertTrue(pending.all { it.dispatchStarted })
            assertNotEquals(first.id, second.id)
        } finally { directory.deleteRecursively() }
    }

    @Test fun concurrentIdenticalRequestsKeepIndependentReceipts() = runBlocking {
        val directory = Files.createTempDirectory("parallel-ledger").toFile()
        try {
            val ledger = directory.resolve("costs.json")
            val requests = (1..4).map { reserve(ledger) }
            coroutineScope { requests.map { async { BudgetLedgerCoordinator.beginDispatch(it) } }.forEach { it.await() } }
            assertEquals(4, BudgetLedgerCoordinator.pendingReservations(ledger).count { it.dispatchStarted })
            BudgetLedgerCoordinator.releaseReservation(requests.first())
            val remaining = BudgetLedgerCoordinator.pendingReservations(ledger)
            assertEquals(requests.drop(1).map { it.id }.toSet(), remaining.map { it.id }.toSet())
        } finally { directory.deleteRecursively() }
    }

    @Test fun oldUnfingerprintedReceiptWithSameLabelDoesNotBlock() = runBlocking {
        val directory = Files.createTempDirectory("legacy-retry-ledger").toFile()
        try {
            val ledger = directory.resolve("costs.json")
            val old = reserve(ledger).copy(requestFingerprint = "", attemptFingerprint = "")
            BudgetLedgerCoordinator.beginDispatch(old)
            BudgetLedgerCoordinator.beginDispatch(reserve(ledger))
            assertEquals(2, BudgetLedgerCoordinator.pendingReservations(ledger).size)
        } finally { directory.deleteRecursively() }
    }
}
