package com.huangguo.drama.data.remote

enum class CircuitState(val label: String) {
    CLOSED("健康"),
    OPEN("冷却熔断"),
    HALF_OPEN("半开试探")
}

data class ProviderHealthStatus(
    val providerId: String,
    val state: CircuitState,
    val consecutiveFailures: Int,
    val remainingCooldownMs: Long,
    val lastError: String
)

class ProviderCircuitBreaker(
    private val failureThreshold: Int = DEFAULT_FAILURE_THRESHOLD,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    private data class CircuitEntry(
        var state: CircuitState = CircuitState.CLOSED,
        var consecutiveFailures: Int = 0,
        var openUntilMs: Long = 0L,
        var lastError: String = ""
    )

    private val lock = Any()
    private val entries = mutableMapOf<String, CircuitEntry>()

    private val effectiveFailureThreshold: Int
        get() = failureThreshold.coerceAtLeast(1)

    private val effectiveCooldownMs: Long
        get() = cooldownMs.coerceAtLeast(0L)

    fun isAllowingRequest(providerId: String): Boolean {
        val key = providerId.trim()
        if (key.isEmpty()) return true
        synchronized(lock) {
            val entry = entries[key] ?: return true
            if (entry.state == CircuitState.OPEN) {
                val now = clockMs()
                if (now >= entry.openUntilMs) {
                    entry.state = CircuitState.HALF_OPEN
                    entry.openUntilMs = 0L
                    return true
                }
                return false
            }
            return true
        }
    }

    fun recordSuccess(providerId: String) {
        val key = providerId.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            entries[key] = CircuitEntry(
                state = CircuitState.CLOSED,
                consecutiveFailures = 0,
                openUntilMs = 0L,
                lastError = ""
            )
        }
    }

    fun recordFatalFailure(providerId: String, reason: String) {
        val key = providerId.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            val now = clockMs()
            val entry = entries.getOrPut(key) { CircuitEntry() }
            if (entry.state == CircuitState.OPEN && now >= entry.openUntilMs) {
                entry.state = CircuitState.HALF_OPEN
                entry.openUntilMs = 0L
            }
            entry.consecutiveFailures += 1
            entry.lastError = reason.trim().take(MAX_ERROR_LENGTH)
            if (entry.state == CircuitState.HALF_OPEN || entry.consecutiveFailures >= effectiveFailureThreshold) {
                entry.state = CircuitState.OPEN
                entry.openUntilMs = now + effectiveCooldownMs
            }
        }
    }

    fun isFatalCircuitFailure(httpCode: Int?, errorMessage: String?): Boolean {
        if (httpCode != null && (httpCode == 401 || httpCode == 402 || httpCode == 403 || httpCode == 429 || httpCode in 500..599)) {
            return true
        }
        val normalized = errorMessage.orEmpty().lowercase()
        if (normalized.isBlank()) return false
        return FATAL_ERROR_KEYWORDS.any { keyword -> normalized.contains(keyword) }
    }

    fun getStatus(providerId: String): ProviderHealthStatus {
        val key = providerId.trim()
        synchronized(lock) {
            return readStatusLocked(providerId, key, clockMs())
        }
    }

    fun snapshotAllStatuses(providerIds: Collection<String>): List<ProviderHealthStatus> {
        synchronized(lock) {
            val now = clockMs()
            return providerIds.distinct().map { id ->
                readStatusLocked(id, id.trim(), now)
            }
        }
    }

    fun reset(providerId: String) {
        val key = providerId.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            entries.remove(key)
        }
    }

    fun resetAll() {
        synchronized(lock) {
            entries.clear()
        }
    }

    private fun readStatusLocked(
        rawProviderId: String,
        key: String,
        now: Long
    ): ProviderHealthStatus {
        val entry = entries[key]
            ?: return ProviderHealthStatus(
                providerId = rawProviderId,
                state = CircuitState.CLOSED,
                consecutiveFailures = 0,
                remainingCooldownMs = 0L,
                lastError = ""
            )
        if (entry.state == CircuitState.OPEN && now >= entry.openUntilMs) {
            entry.state = CircuitState.HALF_OPEN
            entry.openUntilMs = 0L
        }
        val remaining = if (entry.state == CircuitState.OPEN) {
            (entry.openUntilMs - now).coerceAtLeast(0L)
        } else {
            0L
        }
        return ProviderHealthStatus(
            providerId = rawProviderId,
            state = entry.state,
            consecutiveFailures = entry.consecutiveFailures,
            remainingCooldownMs = remaining,
            lastError = entry.lastError
        )
    }

    companion object {
        const val DEFAULT_FAILURE_THRESHOLD = 3
        const val DEFAULT_COOLDOWN_MS = 10 * 60_000L
        private const val MAX_ERROR_LENGTH = 240

        private val FATAL_ERROR_KEYWORDS = listOf(
            "401",
            "402",
            "429",
            "502",
            "503",
            "504",
            "quota",
            "insufficient",
            "balance",
            "unauthorized",
            "timeout",
            "timed out",
            "rate limit",
            "too many requests",
            "service unavailable",
            "bad gateway",
            "gateway timeout",
            "余额",
            "欠费",
            "额度不足",
            "配额",
            "未授权",
            "鉴权失败"
        )

        val shared: ProviderCircuitBreaker = ProviderCircuitBreaker()
    }
}
