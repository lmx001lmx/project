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

/** Records provider failures for diagnostics without blocking requests. */
class ProviderCircuitBreaker(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class CircuitEntry(
        val consecutiveFailures: Int = 0,
        val lastError: String = ""
    )

    class RequestPermit(val providerId: String)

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

    fun attachPersistenceFile(file: File) {
        val snapshot = readPersistedSnapshot(file)
        synchronized(lock) {
            persistenceFile = file
            if (snapshot != null) {
                applyPersistedSnapshotLocked(snapshot)
            }
        }
    }

    // A permit is a diagnostic handle, never a concurrency or cooldown gate.
    fun tryAcquireRequest(providerId: String): RequestPermit = RequestPermit(providerId.trim())

    fun finishRequest(permit: RequestPermit, success: Boolean, fatalReason: String? = null) {
        when {
            success -> recordSuccess(permit.providerId)
            fatalReason != null -> recordFatalFailure(permit.providerId, fatalReason)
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
        entries.remove(key)
        entries[key] = CircuitEntry()
        trimEntriesLocked()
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
        val entry = entries.remove(key) ?: CircuitEntry()
        entries[key] = CircuitEntry(
            consecutiveFailures = (entry.consecutiveFailures.toLong() + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            lastError = redactSensitiveText(reason).trim().take(MAX_ERROR_LENGTH)
        )
        trimEntriesLocked()
        return preparePersistSnapshotLocked(now)
    }

    fun isFatalCircuitFailure(httpCode: Int?, errorMessage: String?): Boolean {
        if (httpCode != null && (httpCode == 401 || httpCode == 402 || httpCode == 403 || httpCode == 429 || httpCode in 500..599)) {
            return true
        }
        val normalized = errorMessage.orEmpty().lowercase()
        if (normalized.isBlank()) return false
        if (FATAL_HTTP_CODE_REGEX.containsMatchIn(normalized)) return true
        return FATAL_ERROR_KEYWORDS.any { keyword -> normalized.contains(keyword) }
    }

    fun getStatus(providerId: String): ProviderHealthStatus {
        val key = providerId.trim()
        synchronized(lock) {
            return readStatusLocked(providerId, key)
        }
    }

    fun snapshotAllStatuses(providerIds: Collection<String>): List<ProviderHealthStatus> {
        synchronized(lock) {
            return providerIds.distinct().map { id ->
                readStatusLocked(id, id.trim())
            }
        }
    }

    fun snapshotTrackedStatuses(): List<ProviderHealthStatus> {
        synchronized(lock) {
            return entries.keys.sorted().map { key ->
                readStatusLocked(key, key)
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

    private fun readStatusLocked(rawProviderId: String, key: String): ProviderHealthStatus {
        val entry = entries[key]
        return ProviderHealthStatus(
            providerId = rawProviderId,
            state = CircuitState.CLOSED,
            consecutiveFailures = entry?.consecutiveFailures ?: 0,
            remainingCooldownMs = 0L,
            lastError = entry?.lastError.orEmpty()
        )
    }

    private fun readPersistedSnapshot(file: File): PersistedCircuitSnapshot? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return runCatching {
            persistenceJson.decodeFromString<PersistedCircuitSnapshot>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun applyPersistedSnapshotLocked(snapshot: PersistedCircuitSnapshot) {
        for (item in snapshot.entries) {
            val key = item.providerId.trim()
            if (key.isEmpty() || entries.containsKey(key)) continue
            // Import old OPEN/HALF_OPEN snapshots as diagnostics; their cooldown is retired.
            entries[key] = CircuitEntry(
                consecutiveFailures = item.consecutiveFailures.coerceAtLeast(0),
                lastError = redactSensitiveText(item.lastError).trim().take(MAX_ERROR_LENGTH)
            )
        }
        trimEntriesLocked()
    }

    private fun trimEntriesLocked() {
        val iterator = entries.entries.iterator()
        while (entries.size > MAX_ENTRIES && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    private fun preparePersistSnapshotLocked(now: Long): PersistSnapshot? {
        val target = persistenceFile ?: return null
        val persistedEntries = entries.entries.mapNotNull { (key, entry) ->
            if (entry.consecutiveFailures <= 0 && entry.lastError.isEmpty()) null
            else PersistedCircuitEntry(
                providerId = key,
                state = CircuitState.CLOSED.name,
                consecutiveFailures = entry.consecutiveFailures,
                openUntilMs = 0L,
                lastError = entry.lastError
            )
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
        private const val MAX_ERROR_LENGTH = 240
        private const val MAX_ENTRIES = 64
        private val FATAL_HTTP_CODE_REGEX = Regex("""\b(?:401|402|429|502|503|504)\b""")

        private val FATAL_ERROR_KEYWORDS = listOf(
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

internal fun redactSensitiveText(raw: String): String = SecretRedactor.redact(raw)
