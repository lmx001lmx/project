package com.huangguo.drama.data.remote

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ProviderCircuitBreakerTest {
    @Test fun repeatedFailuresNeverBlockSubsequentRequests() {
        val tracker = ProviderCircuitBreaker()
        repeat(20) {
            val permit = tracker.tryAcquireRequest("openai_compat_img")
            tracker.finishRequest(permit, false, "HTTP 503 Service Unavailable")
        }
        val next = tracker.tryAcquireRequest("openai_compat_img")
        assertEquals("openai_compat_img", next.providerId)
        val status = tracker.getStatus(next.providerId)
        assertEquals(CircuitState.CLOSED, status.state)
        assertEquals(0L, status.remainingCooldownMs)
        assertEquals(20, status.consecutiveFailures)
    }

    @Test fun successClearsFailureDiagnostics() {
        val tracker = ProviderCircuitBreaker()
        tracker.recordFatalFailure("image", "HTTP 429")
        tracker.finishRequest(tracker.tryAcquireRequest("image"), true)
        assertEquals(0, tracker.getStatus("image").consecutiveFailures)
        assertEquals("", tracker.getStatus("image").lastError)
    }

    @Test fun concurrentRequestsAreNeverRestrictedToOneProbe() {
        val tracker = ProviderCircuitBreaker()
        repeat(3) { tracker.recordFatalFailure("image", "timeout") }
        val pool = Executors.newFixedThreadPool(8)
        try {
            val permits = pool.invokeAll((1..32).map {
                Callable { tracker.tryAcquireRequest("image") }
            }).map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(32, permits.size)
            permits.forEach { tracker.finishRequest(it, false, "HTTP 503") }
            assertEquals(35, tracker.getStatus("image").consecutiveFailures)
        } finally { pool.shutdownNow() }
    }

    @Test fun legacyOpenAndHalfOpenSnapshotsDoNotRestoreCooldowns() {
        val directory = Files.createTempDirectory("provider-legacy").toFile()
        try {
            val file = directory.resolve("health.json")
            file.writeText("""{"version":1,"entries":[
                {"providerId":"image","state":"OPEN","consecutiveFailures":3,"openUntilMs":9999999999999,"lastError":"HTTP 429"},
                {"providerId":"agent","state":"HALF_OPEN","consecutiveFailures":4,"lastError":"timeout"}
            ]}""")
            val tracker = ProviderCircuitBreaker()
            tracker.attachPersistenceFile(file)
            listOf("image", "agent").forEach { id ->
                repeat(3) { assertEquals(id, tracker.tryAcquireRequest(id).providerId) }
                assertEquals(CircuitState.CLOSED, tracker.getStatus(id).state)
                assertEquals(0L, tracker.getStatus(id).remainingCooldownMs)
            }
            assertEquals(3, tracker.getStatus("image").consecutiveFailures)
            tracker.recordFatalFailure("image", "HTTP 503")
            assertFalse(file.readText().contains("HALF_OPEN"))
            assertFalse(file.readText().contains("OPEN"))
            val restored = ProviderCircuitBreaker().also { it.attachPersistenceFile(file) }
            assertEquals(4, restored.getStatus("image").consecutiveFailures)
        } finally { directory.deleteRecursively() }
    }

    @Test fun resetOnlyClearsSelectedProviderRecords() {
        val tracker = ProviderCircuitBreaker()
        tracker.recordFatalFailure("image", "timeout")
        tracker.recordFatalFailure("agent", "HTTP 503")
        tracker.reset("image")
        assertEquals(0, tracker.getStatus("image").consecutiveFailures)
        assertEquals(1, tracker.getStatus("agent").consecutiveFailures)
        tracker.resetAll()
        assertTrue(tracker.snapshotTrackedStatuses().isEmpty())
    }

    @Test fun diagnosticsRedactCredentialsAndSurviveRestart() {
        val directory = Files.createTempDirectory("provider-health").toFile()
        try {
            val file = directory.resolve("health.json")
            val tracker = ProviderCircuitBreaker().also { it.attachPersistenceFile(file) }
            tracker.recordFatalFailure("image", "HTTP 401 Authorization: Bearer sk-secret-test-123456789")
            assertFalse(file.readText().contains("sk-secret-test-123456789"))
            val restored = ProviderCircuitBreaker().also { it.attachPersistenceFile(file) }
            assertEquals(1, restored.getStatus("image").consecutiveFailures)
            assertEquals(CircuitState.CLOSED, restored.getStatus("image").state)
        } finally { directory.deleteRecursively() }
    }

    @Test fun errorClassificationRemainsAvailableForDiagnostics() {
        val tracker = ProviderCircuitBreaker()
        listOf(401, 402, 403, 429, 500, 503, 504).forEach { assertTrue(tracker.isFatalCircuitFailure(it, null)) }
        assertTrue(tracker.isFatalCircuitFailure(null, "connection timed out"))
        assertFalse(tracker.isFatalCircuitFailure(400, "invalid prompt"))
    }

}
