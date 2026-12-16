package com.huangguo.drama.data.remote

import com.huangguo.drama.data.ActualCostLedgerStore
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

import com.huangguo.drama.data.BatchCostLimit
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.outstandingAfter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

data class BudgetReservation(
    val id: String,
    val ledgerKey: String,
    val projectId: String,
    val amountCny: Double,
    val label: String,
    val createdAtMs: Long = System.currentTimeMillis(),
    val processId: String = "",
    // Legacy records are ambiguous: never treat them as definitely unsent.
    val dispatchStarted: Boolean = true,
    val operationId: String = "",
    val videoShotId: String = "",
    val requestFingerprint: String = "",
    val attemptFingerprint: String = "",
    val awaitingReconciliation: Boolean = false,
    val videoProviderId: String = "",
    val videoModel: String = "",
    val videoInputDigest: String = "",
    val acceptedTaskId: String = "",
    val batchOperationId: String = ""
)

@Serializable

object BudgetLedgerCoordinator {
    val ledgerMutex: Mutex = Mutex()
    private val processId = UUID.randomUUID().toString()
    private val journalJson = Json { encodeDefaults = true }

    private object LockHeldKey : CoroutineContext.Key<LockHeldElement>
    private class LockHeldElement : AbstractCoroutineContextElement(LockHeldKey) {
        lateinit var owner: Job
    }

    private val ledgerVersions = ConcurrentHashMap<String, AtomicLong>()
    private val changes = MutableStateFlow(0L)
    val ledgerChanges: StateFlow<Long> = changes.asStateFlow()

    fun ledgerKey(file: File): String = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

    fun currentLedgerVersion(file: File): Long = ledgerVersions[ledgerKey(file)]?.get() ?: 0L

    fun bumpLedgerVersion(file: File): Long =
        ledgerVersions.computeIfAbsent(ledgerKey(file)) { AtomicLong(0L) }.incrementAndGet()
            .also { changes.update { value -> value + 1L } }

    suspend fun <T> withLedgerLock(block: suspend () -> T): T {
        val held = coroutineContext[LockHeldKey]
        if (held != null) {
            // A child inherits the marker, but cannot enter its parent's critical section.
            // Waiting here would deadlock a parent awaiting that child.
            check(held.owner === coroutineContext[Job]) { "账本操作不可在持锁期间启动并行读写" }
            return block()
        }
        return ledgerMutex.withLock {
            val marker = LockHeldElement()
            withContext(marker) {
                marker.owner = checkNotNull(coroutineContext[Job])
                block()
            }
        }
    }

    private fun reservationsDir(ledgerKey: String): File = File("$ledgerKey.reservations")

    private fun acceptedTasksDir(ledgerKey: String): File = File("$ledgerKey.accepted_tasks")

    private fun acceptedTaskFile(ledgerKey: String, shotId: String): File =
        File(acceptedTasksDir(ledgerKey), "${shotId.encodeUtf8().sha256().hex()}.json")

    suspend fun recordAcceptedVideoTask(ledgerFile: File, record: AcceptedVideoTaskRecord) = withLedgerLock {
        require(record.projectId.isNotBlank() && record.shotId.isNotBlank() && record.taskId.isNotBlank())
        val key = ledgerKey(ledgerFile)
        withContext(Dispatchers.IO) {
            val directory = acceptedTasksDir(key)
            Files.createDirectories(directory.toPath())
            val target = acceptedTaskFile(key, record.shotId)
            val temporary = File(directory, "${target.nameWithoutExtension}.tmp")
            try {
                FileOutputStream(temporary).use { stream ->
                    stream.write(journalJson.encodeToString(record).toByteArray(Charsets.UTF_8))
                    stream.fd.sync()
                }
                Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                )
            } finally {
                temporary.delete()
            }
        }
    }

    suspend fun findAcceptedVideoTask(
        ledgerFile: File,
        projectId: String,
        shotId: String
    ): AcceptedVideoTaskRecord? = withLedgerLock {
        val cleanShotId = shotId.trim()
        val cleanProjectId = projectId.trim()
        if (cleanShotId.isEmpty() || cleanProjectId.isEmpty()) return@withLedgerLock null
        val key = ledgerKey(ledgerFile)
        withContext(Dispatchers.IO) {
            val target = acceptedTaskFile(key, cleanShotId)
            if (Files.notExists(target.toPath())) return@withContext null
            val record = Json.decodeFromString<AcceptedVideoTaskRecord>(target.readText())
            check(record.shotId == cleanShotId && record.taskId.isNotBlank()) { "已接单任务恢复记录无效" }
            record.takeIf { it.projectId == cleanProjectId }
        }
    }

    suspend fun clearAcceptedVideoTask(
        ledgerFile: File,
        shotId: String,
        expectedTaskId: String? = null
    ) = withLedgerLock {
        val cleanShotId = shotId.trim()
        if (cleanShotId.isEmpty()) return@withLedgerLock
        val key = ledgerKey(ledgerFile)
        withContext(Dispatchers.IO) {
            val target = acceptedTaskFile(key, cleanShotId)
            if (Files.notExists(target.toPath())) return@withContext
            if (!expectedTaskId.isNullOrBlank()) {
                val record = runCatching { Json.decodeFromString<AcceptedVideoTaskRecord>(target.readText()) }.getOrNull()
                if (record != null && record.taskId != expectedTaskId) return@withContext
            }
            check(Files.deleteIfExists(target.toPath()) || Files.notExists(target.toPath())) {
                "无法清理已接单任务恢复记录"
            }
        }
    }

    suspend fun pendingReservations(ledgerFile: File): List<BudgetReservation> = withLedgerLock {
        withContext(Dispatchers.IO) {
            val directory = reservationsDir(ledgerKey(ledgerFile))
            if (Files.notExists(directory.toPath())) return@withContext emptyList()
            val files = directory.listFiles() ?: throw IOException("无法读取预算预留")
            files.filter { it.extension == "json" }.map { file ->
                Json.decodeFromString<BudgetReservation>(file.readText()).also {
                    check(it.id == file.nameWithoutExtension && it.ledgerKey == ledgerKey(ledgerFile) &&
                        it.amountCny.isFinite() && it.amountCny >= 0.0) { "预算预留记录无效" }
                }
            }
        }
    }

    suspend fun reserveBudget(
        ledgerFile: File,
        projectId: String,
        estimatedCostCny: Double,
        label: String,
        videoShotId: String = "",
        videoProviderId: String = "",
        videoModel: String = "",
        videoInputDigest: String = "",
        checkBudget: suspend () -> Unit
    ): BudgetReservation = withLedgerLock {
        require(estimatedCostCny.isFinite() && estimatedCostCny >= 0.0) { "预算预留金额无效" }
        if (videoShotId.isNotBlank() && pendingReservations(ledgerFile).any {
                it.videoShotId == videoShotId && it.projectId == projectId.trim()
            }) throw UnconfirmedVideoSubmission()
        checkBudget()
        val safeAmount = estimatedCostCny
        val reservation = BudgetReservation(
            id = UUID.randomUUID().toString(),
            ledgerKey = ledgerKey(ledgerFile),
            projectId = projectId.trim(),
            amountCny = safeAmount,
            label = label,
            processId = processId,
            operationId = coroutineContext[OperationCosts]?.id.orEmpty(),
            batchOperationId = coroutineContext[BatchCostLimit]?.operationId.orEmpty(),
            videoShotId = videoShotId,
            videoProviderId = videoProviderId,
            videoModel = videoModel,
            videoInputDigest = videoInputDigest,
            dispatchStarted = false
        )
        if (safeAmount > 0.0) {
            try {
                persist(reservation)
                changes.update { it + 1L }
                coroutineContext.ensureActive()
            } catch (ce: CancellationException) {
                // Dispatchers.IO can finish the rename and then discard the result on cancellation.
                // The caller never received the reservation, so it cannot release it in its finally.
                withContext(NonCancellable + Dispatchers.IO) { removeFile(reservation) }
                throw ce
            }
        }
        reservation
    }

    private suspend fun persist(reservation: BudgetReservation) = withContext(Dispatchers.IO) {
        val directory = reservationsDir(reservation.ledgerKey)
        Files.createDirectories(directory.toPath())
        val target = File(directory, "${reservation.id}.json")
        val temporary = File(directory, "${reservation.id}.tmp")
        try {
            FileOutputStream(temporary).use { stream ->
                stream.write(journalJson.encodeToString(reservation).toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            Files.move(temporary.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }

    suspend fun beginDispatch(reservation: BudgetReservation) {
        if (reservation.amountCny <= 0.0) return
        val submission = coroutineContext[ModelSubmission]?.takeIf { reservation.videoShotId.isBlank() }
        val dispatch = reservation.copy(dispatchStarted = true,
            requestFingerprint = submission?.requestFingerprint ?: reservation.requestFingerprint,
            attemptFingerprint = submission?.attemptFingerprint ?: reservation.attemptFingerprint)
        withLedgerLock {
            if (dispatch.requestFingerprint.isNotBlank()) {
                val fingerprints = setOf(dispatch.requestFingerprint, dispatch.attemptFingerprint) - ""
                val pending = try {
                    pendingReservations(File(dispatch.ledgerKey))
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    throw BudgetExceededException("无法核实预算预留，已暂停模型提交")
                }
                val conflict = pending.firstOrNull { item ->
                    item.id != dispatch.id && item.projectId == dispatch.projectId &&
                        (item.dispatchStarted || (item.processId == processId && item.requestFingerprint.isNotEmpty())) &&
                        item.videoShotId.isBlank() && (item.requestFingerprint in fingerprints ||
                        item.attemptFingerprint in fingerprints || (item.requestFingerprint.isBlank() && item.label == dispatch.label))
                }
                if (conflict != null) {
                    throw BudgetExceededException("同一模型请求正在执行或费用待核实，已阻止重复提交，请检查预算预留（${conflict.id}）")
                }
            }
            persist(dispatch)
        }
    }

    internal suspend fun rememberAcceptedTask(reservation: BudgetReservation, taskId: String) = withLedgerLock {
        check(reservation.videoShotId.isNotBlank() && taskId.isNotBlank())
        persist(reservation.copy(dispatchStarted = true, acceptedTaskId = taskId))
    }

    /** Called only after dispatch and automatic settlement have ended. */
    suspend fun markAwaitingReconciliation(reservation: BudgetReservation) = withLedgerLock {
        val saved = pendingReservations(File(reservation.ledgerKey)).single { it.id == reservation.id }
        check(saved.processId == processId)
        persist(saved.copy(dispatchStarted = true, awaitingReconciliation = true))
        changes.update { it + 1L }
    }

    internal fun canReconcileModel(item: BudgetReservation): Boolean = item.dispatchStarted &&
        item.videoShotId.isBlank() && !item.label.startsWith("视频生成") &&
        (item.processId != processId || item.awaitingReconciliation)

    internal fun canReconcileVideo(item: BudgetReservation): Boolean = item.dispatchStarted &&
        item.videoShotId.isNotBlank() && (item.processId != processId || item.awaitingReconciliation)

    internal fun notifyVideoFinished() { changes.update { it + 1L } }

    internal suspend fun markRejected(reservation: BudgetReservation) {
        // Keep the amount reserved during backoff, but a process restart can safely discard it.
        if (reservation.amountCny > 0.0) withLedgerLock {
            val saved = if (reservation.videoShotId.isBlank()) {
                pendingReservations(File(reservation.ledgerKey)).single { it.id == reservation.id }
            } else reservation
            persist(saved.copy(dispatchStarted = false))
        }
    }

    /** Only an old process's PREPARED record or a fully settled request is safe to discard. */
    suspend fun reconcile(ledger: File, entries: List<ActualCostLedgerEntry>): List<BudgetReservation> = withLedgerLock {
        pendingReservations(ledger).filter { it.processId != processId }.outstandingAfter(entries).mapNotNull { item ->
            if (!item.dispatchStarted || item.amountCny <= 1e-9) {
                releaseReservation(item)
                null
            } else item
        }
    }

    suspend fun releaseReservation(reservation: BudgetReservation) {
        withLedgerLock {
            withContext(Dispatchers.IO) { removeFile(reservation) }
        }
    }

    private fun removeFile(reservation: BudgetReservation) {
        if (Files.deleteIfExists(File(reservationsDir(reservation.ledgerKey), "${reservation.id}.json").toPath())) {
            changes.update { it + 1L }
        }
    }
}

