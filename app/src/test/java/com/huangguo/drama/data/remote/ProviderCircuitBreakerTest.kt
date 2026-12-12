package com.huangguo.drama.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ProviderCircuitBreakerTest {

    @Test
    fun `three consecutive fatal failures trip circuit to open then half open after cooldown and recover on success`() {
        var nowMs = 1_000_000L
        val cooldownMs = 60_000L
        val breaker = ProviderCircuitBreaker(
            failureThreshold = 3,
            cooldownMs = cooldownMs,
            clockMs = { nowMs }
        )

        assertTrue(breaker.isAllowingRequest("seedance"))
        assertEquals(CircuitState.CLOSED, breaker.getStatus("seedance").state)

        // 1st failure: still CLOSED
        breaker.recordFatalFailure("seedance", "HTTP 503 Service Unavailable")
        val afterFirst = breaker.getStatus("seedance")
        assertEquals(CircuitState.CLOSED, afterFirst.state)
        assertEquals(1, afterFirst.consecutiveFailures)
        assertEquals(0L, afterFirst.remainingCooldownMs)
        assertTrue(breaker.isAllowingRequest("seedance"))

        // 2nd failure: still CLOSED
        breaker.recordFatalFailure("seedance", "HTTP 429 Too Many Requests")
        val afterSecond = breaker.getStatus("seedance")
        assertEquals(CircuitState.CLOSED, afterSecond.state)
        assertEquals(2, afterSecond.consecutiveFailures)
        assertTrue(breaker.isAllowingRequest("seedance"))

        // 3rd failure: trips to OPEN
        breaker.recordFatalFailure("seedance", "HTTP 402 余额不足")
        val afterThird = breaker.getStatus("seedance")
        assertEquals(CircuitState.OPEN, afterThird.state)
        assertEquals(3, afterThird.consecutiveFailures)
        assertEquals(cooldownMs, afterThird.remainingCooldownMs)
        assertEquals("HTTP 402 余额不足", afterThird.lastError)
        assertFalse(breaker.isAllowingRequest("seedance"))

        // Mid-cooldown: still OPEN and blocking
        nowMs += 25_000L
        assertFalse(breaker.isAllowingRequest("seedance"))
        val midCooldown = breaker.getStatus("seedance")
        assertEquals(CircuitState.OPEN, midCooldown.state)
        assertEquals(35_000L, midCooldown.remainingCooldownMs)

        // Cooldown expires: transitions to HALF_OPEN and allows probe
        nowMs += 35_000L
        assertTrue(breaker.isAllowingRequest("seedance"))
        val halfOpen = breaker.getStatus("seedance")
        assertEquals(CircuitState.HALF_OPEN, halfOpen.state)
        assertEquals(0L, halfOpen.remainingCooldownMs)

        // Probe succeeds: resets to CLOSED
        breaker.recordSuccess("seedance")
        val recovered = breaker.getStatus("seedance")
        assertEquals(CircuitState.CLOSED, recovered.state)
        assertEquals(0, recovered.consecutiveFailures)
        assertEquals(0L, recovered.remainingCooldownMs)
        assertEquals("", recovered.lastError)
        assertTrue(breaker.isAllowingRequest("seedance"))
    }

    @Test
    fun `half open probe failure immediately reopens circuit for another cooldown window`() {
        var nowMs = 500_000L
        val cooldownMs = 30_000L
        val breaker = ProviderCircuitBreaker(
            failureThreshold = 3,
            cooldownMs = cooldownMs,
            clockMs = { nowMs }
        )

        repeat(3) {
            breaker.recordFatalFailure("kling", "HTTP 502 Bad Gateway")
        }
        assertFalse(breaker.isAllowingRequest("kling"))

        nowMs += cooldownMs
        assertTrue(breaker.isAllowingRequest("kling"))
        assertEquals(CircuitState.HALF_OPEN, breaker.getStatus("kling").state)

        // Probe fails again -> back to OPEN with fresh cooldown
        breaker.recordFatalFailure("kling", "HTTP 504 Gateway Timeout")
        val reopened = breaker.getStatus("kling")
        assertEquals(CircuitState.OPEN, reopened.state)
        assertEquals(4, reopened.consecutiveFailures)
        assertEquals(cooldownMs, reopened.remainingCooldownMs)
        assertEquals("HTTP 504 Gateway Timeout", reopened.lastError)
        assertFalse(breaker.isAllowingRequest("kling"))
    }

    @Test
    fun `manual reset and resetAll immediately restore tripped providers`() {
        var nowMs = 2_000_000L
        val breaker = ProviderCircuitBreaker(
            failureThreshold = 3,
            cooldownMs = 120_000L,
            clockMs = { nowMs }
        )

        repeat(3) {
            breaker.recordFatalFailure("seedance", "HTTP 401 Unauthorized")
            breaker.recordFatalFailure("hailuo", "HTTP 429 rate limit")
        }
        assertFalse(breaker.isAllowingRequest("seedance"))
        assertFalse(breaker.isAllowingRequest("hailuo"))

        // reset only seedance
        breaker.reset("seedance")
        assertTrue(breaker.isAllowingRequest("seedance"))
        assertEquals(CircuitState.CLOSED, breaker.getStatus("seedance").state)
        assertEquals(0, breaker.getStatus("seedance").consecutiveFailures)
        assertFalse(breaker.isAllowingRequest("hailuo"))

        // resetAll restores hailuo as well
        breaker.resetAll()
        assertTrue(breaker.isAllowingRequest("hailuo"))
        assertEquals(CircuitState.CLOSED, breaker.getStatus("hailuo").state)
        assertEquals(0, breaker.getStatus("hailuo").consecutiveFailures)
        assertEquals("", breaker.getStatus("hailuo").lastError)
    }

    @Test
    fun `isFatalCircuitFailure distinguishes fatal provider faults from normal business errors`() {
        val breaker = ProviderCircuitBreaker()

        // Fatal HTTP status codes
        assertTrue(breaker.isFatalCircuitFailure(401, "Unauthorized"))
        assertTrue(breaker.isFatalCircuitFailure(402, "Payment Required"))
        assertTrue(breaker.isFatalCircuitFailure(403, "Forbidden"))
        assertTrue(breaker.isFatalCircuitFailure(429, "Too Many Requests"))
        assertTrue(breaker.isFatalCircuitFailure(500, "Internal Server Error"))
        assertTrue(breaker.isFatalCircuitFailure(502, "Bad Gateway"))
        assertTrue(breaker.isFatalCircuitFailure(503, "Service Unavailable"))
        assertTrue(breaker.isFatalCircuitFailure(504, "Gateway Timeout"))

        // Fatal keywords without HTTP status code
        assertTrue(breaker.isFatalCircuitFailure(null, "账户余额不足，请充值后重试"))
        assertTrue(breaker.isFatalCircuitFailure(null, "账号已欠费停服"))
        assertTrue(breaker.isFatalCircuitFailure(null, "API quota exceeded for model"))
        assertTrue(breaker.isFatalCircuitFailure(null, "Insufficient balance in workspace"))
        assertTrue(breaker.isFatalCircuitFailure(null, "Request failed: unauthorized api key"))
        assertTrue(breaker.isFatalCircuitFailure(null, "Socket timeout while connecting"))
        assertTrue(breaker.isFatalCircuitFailure(0, "上游返回 503 过载"))
        assertTrue(breaker.isFatalCircuitFailure(0, "接口触发 429 限流"))

        // Non-fatal business / validation / quality errors
        assertFalse(breaker.isFatalCircuitFailure(400, "Invalid parameter: duration must be 5 or 10"))
        assertFalse(breaker.isFatalCircuitFailure(404, "Task id not found"))
        assertFalse(breaker.isFatalCircuitFailure(200, "云端渲染完成但未返回视频下载地址"))
        assertFalse(breaker.isFatalCircuitFailure(null, "提示词触发内容安全审核，请修改后重试"))
        assertFalse(breaker.isFatalCircuitFailure(null, "下载视频质检失败：文件大小异常"))
        assertFalse(breaker.isFatalCircuitFailure(null, ""))
        assertFalse(breaker.isFatalCircuitFailure(null, null))
    }

    @Test
    fun `snapshotAllStatuses aggregates multi-provider health accurately`() {
        var nowMs = 100_000L
        val breaker = ProviderCircuitBreaker(
            failureThreshold = 3,
            cooldownMs = 50_000L,
            clockMs = { nowMs }
        )

        // seedance: OPEN (tripped at t=100_000, expires at 150_000)
        repeat(3) {
            breaker.recordFatalFailure("seedance", "HTTP 402 余额不足")
        }

        // kling: 1 failure (still CLOSED)
        breaker.recordFatalFailure("kling", "HTTP 503 临时过载")

        // wanx: tripped at t=100_000, then let's advance clock so wanx is HALF_OPEN while seedance gets re-tripped
        repeat(3) {
            breaker.recordFatalFailure("wanx", "HTTP 429 限流")
        }
        nowMs += 50_000L
        // At t=150_000, both seedance and wanx expired -> re-trip seedance so seedance is OPEN and wanx is HALF_OPEN
        breaker.recordFatalFailure("seedance", "HTTP 503 依然不可用")

        val statuses = breaker.snapshotAllStatuses(
            listOf("seedance", "kling", "wanx", "hailuo", "seedance")
        )
        assertEquals(4, statuses.size)

        val byId = statuses.associateBy { it.providerId }

        val seedance = byId.getValue("seedance")
        assertEquals(CircuitState.OPEN, seedance.state)
        assertEquals("冷却熔断", seedance.state.label)
        assertEquals(4, seedance.consecutiveFailures)
        assertEquals(50_000L, seedance.remainingCooldownMs)
        assertEquals("HTTP 503 依然不可用", seedance.lastError)

        val kling = byId.getValue("kling")
        assertEquals(CircuitState.CLOSED, kling.state)
        assertEquals("健康", kling.state.label)
        assertEquals(1, kling.consecutiveFailures)
        assertEquals(0L, kling.remainingCooldownMs)

        val wanx = byId.getValue("wanx")
        assertEquals(CircuitState.HALF_OPEN, wanx.state)
        assertEquals("半开试探", wanx.state.label)
        assertEquals(3, wanx.consecutiveFailures)
        assertEquals(0L, wanx.remainingCooldownMs)

        val hailuo = byId.getValue("hailuo")
        assertEquals(CircuitState.CLOSED, hailuo.state)
        assertEquals(0, hailuo.consecutiveFailures)
        assertEquals(0L, hailuo.remainingCooldownMs)
        assertEquals("", hailuo.lastError)
    }

    @Test
    fun `concurrent updates remain thread safe`() {
        val breaker = ProviderCircuitBreaker(failureThreshold = 3, cooldownMs = 60_000L)
        val pool = Executors.newFixedThreadPool(6)
        val latch = CountDownLatch(6)
        val failureRef = AtomicReference<Throwable?>(null)

        try {
            repeat(6) { worker ->
                pool.submit {
                    try {
                        repeat(100) { idx ->
                            val id = "provider_${idx % 3}"
                            if ((worker + idx) % 4 == 0) {
                                breaker.recordSuccess(id)
                            } else {
                                breaker.recordFatalFailure(id, "HTTP 503 worker=$worker")
                            }
                            breaker.isAllowingRequest(id)
                            breaker.getStatus(id)
                        }
                    } catch (t: Throwable) {
                        failureRef.compareAndSet(null, t)
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(null, failureRef.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `success from an older request cannot close a circuit opened by newer failures`() {
        val breaker = ProviderCircuitBreaker(failureThreshold = 2, cooldownMs = 60_000L)
        val olderRequest = breaker.tryAcquireRequest("seedance")!!

        breaker.recordFatalFailure("seedance", "HTTP 503 first failure")
        breaker.recordFatalFailure("seedance", "HTTP 503 second failure")
        assertEquals(CircuitState.OPEN, breaker.getStatus("seedance").state)

        breaker.finishRequest(olderRequest, success = true)

        assertEquals(CircuitState.OPEN, breaker.getStatus("seedance").state)
        assertEquals(2, breaker.getStatus("seedance").consecutiveFailures)
    }
}
