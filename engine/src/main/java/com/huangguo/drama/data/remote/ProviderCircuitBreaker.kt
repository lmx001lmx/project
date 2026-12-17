package com.huangguo.drama.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal suspend fun ProviderCircuitBreaker?.withProviderRequest(
    providerId: String,
    support: HttpAdapterSupport,
    request: suspend () -> HttpCallResult
): HttpCallResult {
    val breaker = this ?: return request()
    val permit = breaker.tryAcquireRequest(providerId)
        ?: throw AdapterException(503, "模型服务熔断中，请稍后重试 ($providerId)")
    var success = false
    var fatalReason: String? = null
    try {
        val result = request()
        success = result.isSuccessful
        if (!success && breaker.isFatalCircuitFailure(result.code, result.body)) {
            fatalReason = support.extractErrorMessage(result)
        }
        return result
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (error: Exception) {
        if (breaker.isFatalCircuitFailure((error as? AdapterException)?.httpCode, error.message)) {
            fatalReason = error.message ?: "网络请求失败"
        }
        throw error
    } finally {
        breaker.finishRequest(permit, success, fatalReason)
    }
}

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
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val halfOpenProbeTimeoutMs: Long = DEFAULT_HALF_OPEN_PROBE_TIMEOUT_MS
) {

    private data class CircuitEntry(
        var state: CircuitState = CircuitState.CLOSED,
        var consecutiveFailures: Int = 0,
        var openUntilMs: Long = 0L,
        var lastError: String = "",
        var halfOpenProbeInFlight: Boolean = false,
        var halfOpenProbeStartedAtMs: Long = 0L,
        var probeOwner: RequestPermit? = null
    )

    class RequestPermit(val providerId: String, val probe: Boolean)

    @Serializable
    private data class PersistedCircuitEntry(
        val providerId: String,
        val state: String,
        val consecutiveFailures: Int = 0,
        val openUntilMs: Long = 0L,
        val lastError: String = ""
    )

    @Serializable
    private data class PersistedCircuitSnapshot(
        val version: Int = 1,
        val savedAtMs: Long = 0L,
        val entries: List<PersistedCircuitEntry> = emptyList()
    )

    private data class PersistSnapshot(
        val target: File,
        val payload: String,
        val generation: Long
    )

    private val lock = Any()
    private val persistLock = Any()
    private var persistSequence: Long = 0L
    private var lastWrittenGeneration: Long = 0L
    private val entries = mutableMapOf<String, CircuitEntry>()
    private var persistenceFile: File? = null
    private val persistenceJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val effectiveFailureThreshold: Int
        get() = failureThreshold.coerceAtLeast(1)

    private val effectiveCooldownMs: Long
        get() = cooldownMs.coerceAtLeast(0L)

    private val effectiveHalfOpenProbeTimeoutMs: Long
        get() = halfOpenProbeTimeoutMs.coerceAtLeast(1L)

    fun attachPersistenceFile(file: File) {
        val snapshot = readPersistedSnapshot(file)
        synchronized(lock) {
            persistenceFile = file
            if (snapshot != null) {
                applyPersistedSnapshotLocked(snapshot)
            }
        }
    }

    // Keep the slot until the owning attempt finishes or expires, even across dispatcher changes.
    fun tryAcquireRequest(providerId: String): RequestPermit? {
        val key = providerId.trim()
        var persistSnapshot: PersistSnapshot? = null
        val permit = synchronized(lock) {
            val (allowed, snapshot) = if (key.isEmpty()) {
                true to null
            } else {
                isAllowingRequestLocked(key)
            }
            persistSnapshot = snapshot
            if (!allowed) return@synchronized null
            val entry = entries[key]
            val acquired = RequestPermit(key, entry?.state == CircuitState.HALF_OPEN)
            if (acquired.probe && entry != null) {
                entry.probeOwner = acquired
                entry.halfOpenProbeInFlight = true
                entry.halfOpenProbeStartedAtMs = clockMs()
            }
            acquired
        }
        writePersistSnapshot(persistSnapshot)
        return permit
    }

    fun finishRequest(permit: RequestPermit, success: Boolean, fatalReason: String? = null) {
        val persistSnapshot = synchronized(lock) {
            val entry = entries[permit.providerId]
            if (permit.probe) {
                if (entry == null || entry.probeOwner !== permit) return
                entry.probeOwner = null
                if (entry.state == CircuitState.HALF_OPEN && entry.halfOpenProbeInFlight) {
                    entry.halfOpenProbeInFlight = false
                    entry.halfOpenProbeStartedAtMs = 0L
                }
            } else if (entry != null && entry.state != CircuitState.CLOSED) {
                // An older concurrent request cannot settle a newer circuit or probe.
                return
            }
            when {
                success -> recordSuccessLocked(permit.providerId)
                fatalReason != null -> recordFatalFailureLocked(permit.providerId, fatalReason)
                else -> null
            }
        }
        writePersistSnapshot(persistSnapshot)
    }

    fun isAllowingRequest(providerId: String): Boolean {
        val key = providerId.trim()
        if (key.isEmpty()) return true
        val (allowed, persistSnapshot) = synchronized(lock) {
            isAllowingRequestLocked(key)
        }
        writePersistSnapshot(persistSnapshot)
        return allowed
    }

    private fun isAllowingRequestLocked(key: String): Pair<Boolean, PersistSnapshot?> {
        val entry = entries[key] ?: return true to null
        val now = clockMs()
        return when (entry.state) {
            CircuitState.CLOSED -> true to null
            CircuitState.OPEN -> {
                if (now >= entry.openUntilMs) {
                    entry.state = CircuitState.HALF_OPEN
                    entry.openUntilMs = 0L
                    entry.probeOwner = null
                    entry.halfOpenProbeInFlight = true
                    entry.halfOpenProbeStartedAtMs = now
                    true to preparePersistSnapshotLocked(now)
                } else {
                    false to null
                }
            }
            CircuitState.HALF_OPEN -> {
                if (entry.probeOwner != null) {
                    val elapsed = now - entry.halfOpenProbeStartedAtMs
                    if (elapsed >= effectiveHalfOpenProbeTimeoutMs) {
                        entry.probeOwner = null
                        entry.halfOpenProbeInFlight = true
                        entry.halfOpenProbeStartedAtMs = now
                        true to null
                    } else {
                        false to null
                    }
                } else if (entry.halfOpenProbeInFlight) {
                    val elapsed = now - entry.halfOpenProbeStartedAtMs
                    if (elapsed >= effectiveHalfOpenProbeTimeoutMs) {
                        entry.halfOpenProbeStartedAtMs = now
                        true to null
                    } else {
                        false to null
                    }
                } else {
                    entry.halfOpenProbeInFlight = true
                    entry.halfOpenProbeStartedAtMs = now
                    true to null
                }
            }
        }
    }

    fun releaseHalfOpenProbe(providerId: String) {
        val key = providerId.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            val entry = entries[key] ?: return
            if (entry.state == CircuitState.HALF_OPEN && entry.halfOpenProbeInFlight && entry.probeOwner == null) {
                entry.halfOpenProbeInFlight = false
                entry.halfOpenProbeStartedAtMs = 0L
            }
        }
    }

    fun recordSuccess(providerId: String) {
        val key = providerId.trim()
        if (key.isEmpty()) return
        val persistSnapshot = synchronized(lock) {
            recordSuccessLocked(key)
        }
        writePersistSnapshot(persistSnapshot)
    }

    private fun recordSuccessLocked(key: String): PersistSnapshot? {
        if (key.isEmpty()) return null
        entries[key] = CircuitEntry(
            state = CircuitState.CLOSED,
            consecutiveFailures = 0,
            openUntilMs = 0L,
            lastError = "",
            halfOpenProbeInFlight = false,
            halfOpenProbeStartedAtMs = 0L
        )
        return preparePersistSnapshotLocked(clockMs())
    }

    fun recordFatalFailure(providerId: String, reason: String) {
        val key = providerId.trim()
        if (key.isEmpty()) return
        val persistSnapshot = synchronized(lock) {
            recordFatalFailureLocked(key, reason)
        }
        writePersistSnapshot(persistSnapshot)
    }

    private fun recordFatalFailureLocked(key: String, reason: String): PersistSnapshot? {
        if (key.isEmpty()) return null
        val now = clockMs()
        val entry = entries.getOrPut(key) { CircuitEntry() }
        if (entry.state == CircuitState.OPEN && now >= entry.openUntilMs) {
            entry.state = CircuitState.HALF_OPEN
            entry.openUntilMs = 0L
        }
        entry.consecutiveFailures += 1
        entry.lastError = redactSensitiveText(reason).trim().take(MAX_ERROR_LENGTH)
        entry.probeOwner = null
        entry.halfOpenProbeInFlight = false
        entry.halfOpenProbeStartedAtMs = 0L
        if (entry.state == CircuitState.HALF_OPEN || entry.consecutiveFailures >= effectiveFailureThreshold) {
            entry.state = CircuitState.OPEN
            entry.openUntilMs = now + effectiveCooldownMs
        }
        return preparePersistSnapshotLocked(now)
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

    fun snapshotTrackedStatuses(): List<ProviderHealthStatus> {
        synchronized(lock) {
            val now = clockMs()
            return entries.keys.sorted().map { key ->
                readStatusLocked(key, key, now)
            }
        }
    }

    fun reset(providerId: String) {
        val key = providerId.trim()
        if (key.isEmpty()) return
        val persistSnapshot = synchronized(lock) {
            entries.remove(key)
            preparePersistSnapshotLocked(clockMs())
        }
        writePersistSnapshot(persistSnapshot)
    }

    fun resetAll() {
        val persistSnapshot = synchronized(lock) {
            entries.clear()
            preparePersistSnapshotLocked(clockMs())
        }
        writePersistSnapshot(persistSnapshot)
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
        val effectiveState = if (entry.state == CircuitState.OPEN && now >= entry.openUntilMs) {
            CircuitState.HALF_OPEN
        } else {
            entry.state
        }
        val remaining = if (effectiveState == CircuitState.OPEN) {
            (entry.openUntilMs - now).coerceAtLeast(0L)
        } else {
            0L
        }
        return ProviderHealthStatus(
            providerId = rawProviderId,
            state = effectiveState,
            consecutiveFailures = entry.consecutiveFailures,
            remainingCooldownMs = remaining,
            lastError = entry.lastError
        )
    }

    private fun readPersistedSnapshot(file: File): PersistedCircuitSnapshot? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return runCatching {
            persistenceJson.decodeFromString<PersistedCircuitSnapshot>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun applyPersistedSnapshotLocked(snapshot: PersistedCircuitSnapshot) {
        val now = clockMs()
        for (item in snapshot.entries) {
            val key = item.providerId.trim()
            if (key.isEmpty() || entries.containsKey(key)) continue
            val parsedState = runCatching { CircuitState.valueOf(item.state) }.getOrNull() ?: continue
            when (parsedState) {
                CircuitState.OPEN -> {
                    if (item.openUntilMs > now) {
                        entries[key] = CircuitEntry(
                            state = CircuitState.OPEN,
                            consecutiveFailures = item.consecutiveFailures.coerceAtLeast(1),
                            openUntilMs = item.openUntilMs,
                            lastError = redactSensitiveText(item.lastError).trim().take(MAX_ERROR_LENGTH),
                            halfOpenProbeInFlight = false,
                            halfOpenProbeStartedAtMs = 0L
                        )
                    }
                }
                CircuitState.HALF_OPEN -> {
                    entries[key] = CircuitEntry(
                        state = CircuitState.HALF_OPEN,
                        consecutiveFailures = item.consecutiveFailures.coerceAtLeast(1),
                        openUntilMs = 0L,
                        lastError = redactSensitiveText(item.lastError).trim().take(MAX_ERROR_LENGTH),
                        halfOpenProbeInFlight = false,
                        halfOpenProbeStartedAtMs = 0L
                    )
                }
                CircuitState.CLOSED -> {
                    if (item.consecutiveFailures > 0) {
                        entries[key] = CircuitEntry(
                            state = CircuitState.CLOSED,
                            consecutiveFailures = item.consecutiveFailures,
                            openUntilMs = 0L,
                            lastError = redactSensitiveText(item.lastError).trim().take(MAX_ERROR_LENGTH),
                            halfOpenProbeInFlight = false,
                            halfOpenProbeStartedAtMs = 0L
                        )
                    }
                }
            }
        }
    }

    private fun preparePersistSnapshotLocked(now: Long): PersistSnapshot? {
        val target = persistenceFile ?: return null
        val persistedEntries = entries.entries.mapNotNull { (key, entry) ->
            when (entry.state) {
                CircuitState.OPEN -> {
                    if (entry.openUntilMs <= now) {
                        null
                    } else {
                        PersistedCircuitEntry(
                            providerId = key,
                            state = CircuitState.OPEN.name,
                            consecutiveFailures = entry.consecutiveFailures,
                            openUntilMs = entry.openUntilMs,
                            lastError = redactSensitiveText(entry.lastError).trim().take(MAX_ERROR_LENGTH)
                        )
                    }
                }
                CircuitState.HALF_OPEN -> {
                    PersistedCircuitEntry(
                        providerId = key,
                        state = CircuitState.HALF_OPEN.name,
                        consecutiveFailures = entry.consecutiveFailures,
                        openUntilMs = 0L,
                        lastError = redactSensitiveText(entry.lastError).trim().take(MAX_ERROR_LENGTH)
                    )
                }
                CircuitState.CLOSED -> {
                    if (entry.consecutiveFailures <= 0 && entry.lastError.isEmpty()) {
                        null
                    } else {
                        PersistedCircuitEntry(
                            providerId = key,
                            state = CircuitState.CLOSED.name,
                            consecutiveFailures = entry.consecutiveFailures,
                            openUntilMs = 0L,
                            lastError = redactSensitiveText(entry.lastError).trim().take(MAX_ERROR_LENGTH)
                        )
                    }
                }
            }
        }
        val payload = persistenceJson.encodeToString(
            PersistedCircuitSnapshot(
                version = 1,
                savedAtMs = now,
                entries = persistedEntries
            )
        )
        return PersistSnapshot(
            target = target,
            payload = payload,
            generation = ++persistSequence
        )
    }

    private fun writePersistSnapshot(snapshot: PersistSnapshot?) {
        if (snapshot == null) return
        synchronized(persistLock) {
            if (snapshot.generation <= lastWrittenGeneration) return
            val target = snapshot.target
            val tmp = File(target.parentFile ?: File("."), "${target.name}.tmp")
            try {
                target.parentFile?.mkdirs()
                tmp.writeText(snapshot.payload, Charsets.UTF_8)
                try {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
                lastWrittenGeneration = snapshot.generation
            } catch (_: Exception) {
                runCatching {
                    if (tmp.exists()) {
                        tmp.delete()
                    }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_FAILURE_THRESHOLD = 3
        const val DEFAULT_COOLDOWN_MS = 10 * 60_000L
        const val DEFAULT_HALF_OPEN_PROBE_TIMEOUT_MS = 60_000L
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
            "鉴权失败",
            "超时"
        )

        val shared: ProviderCircuitBreaker = ProviderCircuitBreaker()
    }
}

private const val REDACTED_PLACEHOLDER = "[REDACTED]"

private val OKHTTP_HEADER_VALUE_REGEX = Regex(
    """(?i)\b(in\s+(?:Authorization|Proxy-Authorization|X-Api-Key|Api-Key|X-Auth-Token|[^\s]*key[^\s]*|[^\s]*token[^\s]*|[^\s]*auth[^\s]*)\s+value\s*:\s*)(.+)""",
    RegexOption.DOT_MATCHES_ALL
)

private val AUTH_HEADER_REGEX = Regex(
    """(?i)\b(Authorization|Proxy-Authorization|X-Api-Key|Api-Key|X-Auth-Token)\s*[:=]\s*(?:(Bearer|Key|Basic|Token)\s+)?([^\r\n,;]+)"""
)

private val KEY_SCHEME_REGEX = Regex(
    """(?i)\b(Key)\s+((?=[A-Za-z0-9._~+/=:-]*[0-9_:/+=.-])[A-Za-z0-9._~+/=:-]{6,})"""
)

private val KV_SECRET_REGEX = Regex(
    """(?i)\b((?:api[_-]?key|access[_-]?token|auth[_-]?token|secret[_-]?key|token)\s*=\s*)([^\s&;,'"]+)"""
)

internal fun redactSensitiveText(raw: String): String {
    if (raw.isEmpty()) return raw
    var result = SecretRedactor.redact(raw)
    result = OKHTTP_HEADER_VALUE_REGEX.replace(result) { match ->
        "${match.groupValues[1]}$REDACTED_PLACEHOLDER"
    }
    result = AUTH_HEADER_REGEX.replace(result) { match ->
        val headerName = match.groupValues[1]
        val scheme = match.groupValues[2]
        if (scheme.isNotEmpty()) {
            "$headerName: $scheme $REDACTED_PLACEHOLDER"
        } else {
            "$headerName: $REDACTED_PLACEHOLDER"
        }
    }
    result = KEY_SCHEME_REGEX.replace(result) { match ->
        "${match.groupValues[1]} $REDACTED_PLACEHOLDER"
    }
    result = KV_SECRET_REGEX.replace(result) { match ->
        "${match.groupValues[1]}$REDACTED_PLACEHOLDER"
    }
    return result
}
