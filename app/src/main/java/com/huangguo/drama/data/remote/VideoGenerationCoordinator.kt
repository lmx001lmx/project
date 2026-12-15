package com.huangguo.drama.data.remote

import com.huangguo.drama.data.ActualCostLedgerWriter
import com.huangguo.drama.data.BatchCostLimit
import com.huangguo.drama.data.CorruptedProjectLifecycleException
import com.huangguo.drama.data.CorruptedProjectRoutingException
import com.huangguo.drama.data.MediaGenerationPlan
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.ProjectLifecycleStore
import com.huangguo.drama.data.outstandingAfter
import com.huangguo.drama.domain.hasPendingRemoteTask
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.ResolvedCharacterVariant
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.QaVerdict
import com.huangguo.drama.media.VideoQualityInspector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

data class ShotPromptContext(
    val effectiveProject: DramaProject? = null,
    val continuityDirectives: String = "",
    val turnaroundCharacterIds: Set<String> = emptySet(),
    val customNegativePrompt: String = "",
    val moodboardUrl: String = "",
    val globalSeed: Long? = null,
    val resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap()
)

class BudgetExceededException(message: String) : IllegalStateException(message)

internal class UnconfirmedVideoSubmission(cause: Exception? = null) :
    IllegalStateException("视频提交结果待核实，请先确认供应商是否接单，再决定是否重新生成", cause)

/** A receipt for an old prompt must not attach its output to an edited shot. */
internal fun StoryboardShot.videoInputDigest(): String = Json.encodeToString(copy(
    shotIndex = 0, status = ShotStatus.DRAFT, progressPercent = 0, updatedAt = 0L, errorMessage = "",
    providerId = "", modelName = "", remoteTaskId = "", remoteVideoUrl = "", remotePollEndpoint = ""
)).encodeUtf8().sha256().hex()

@Serializable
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
internal data class AcceptedVideoTaskRecord(
    val projectId: String,
    val shotId: String,
    val taskId: String,
    val pollEndpointHint: String = "",
    val immediateVideoUrl: String = "",
    val providerId: String,
    val modelName: String = "",
    val inputDigest: String,
    val acceptedAtMs: Long = System.currentTimeMillis()
)

/**
 * 统一的 `actual_cost_ledger.jsonl` 并发互斥锁与在途预算预留协调器。
 * 统一 VideoGenerationCoordinator 与 DramaRepositoryMediaDomain 的账本读写/清理锁，
 * 并通过原子化“校验+在途预留”消除并发预算硬熔断 TOCTOU 竞态。
 */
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

    internal suspend fun recordAcceptedVideoTask(ledgerFile: File, record: AcceptedVideoTaskRecord) = withLedgerLock {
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

    internal suspend fun findAcceptedVideoTask(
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

    internal suspend fun clearAcceptedVideoTask(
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
    internal suspend fun reconcile(ledger: File, entries: List<ActualCostLedgerEntry>): List<BudgetReservation> = withLedgerLock {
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

class VideoGenerationCoordinator(
    private val dao: DramaDao,
    private val configStore: SecureConfigStore,
    private val adapterRegistry: VideoModelAdapterRegistry,
    private val httpClient: OkHttpClient,
    private val shotsDir: File,
    private val imageHostUploader: ImageHostUploader? = ImageHostUploader(httpClient),
    private val circuitBreaker: ProviderCircuitBreaker = ProviderCircuitBreaker.shared
) {

    var shotPromptContextProvider: (suspend (projectId: String, shot: StoryboardShot, characters: List<CharacterAsset>, scene: SceneAsset?) -> ShotPromptContext)? = null
    var shotBudgetGuard: (suspend (projectId: String, providerType: VideoProviderType, durationSeconds: Int) -> Unit)? = null
    internal var isShotLocked: (String) -> Boolean = { false }
    var projectVideoRoutingProvider: (suspend (String) -> ProjectModelRoutingConfig?)? = null
    internal var archiveBeforeSubmit: (suspend (StoryboardShot) -> Unit)? = null

    internal var retryDelayAction: suspend (Long) -> Unit = { delay(it) }
    internal var retryJitterProvider: (Long) -> Long = { baseDelayMs ->
        val maxJitterMs = (baseDelayMs * RATE_LIMIT_JITTER_RATIO)
            .toLong()
            .coerceIn(MIN_RATE_LIMIT_JITTER_MS, MAX_RATE_LIMIT_JITTER_MS)
        Random.nextLong(0L, maxJitterMs + 1L)
    }

    private class VideoQualityException(
        val reportReason: String
    ) : IOException("下载视频质检失败：$reportReason")

    private class RemoteTaskTerminalException(val failure: AdapterException) : Exception(failure.message, failure)

    private class ImageHostConfigCache {
        var loaded: Boolean = false
        var config: ImageHostConfig? = null
    }

    private data class ResolvedFrameUrls(
        val shot: StoryboardShot,
        val firstFrameUrl: String,
        val lastFrameUrl: String
    )

    private data class ProviderRoute(
        val config: VideoModelConfig,
        val permit: ProviderCircuitBreaker.RequestPermit?
    )

    private class DynamicConcurrencyGate(initialLimit: Int) {
        private val lock = Any()
        private var limit: Int = initialLimit
        private var activeCount: Int = 0
        private val waiters = ArrayDeque<CompletableDeferred<Unit>>()

        fun getLimit(): Int = synchronized(lock) { limit }

        fun getActiveCount(): Int = synchronized(lock) { activeCount }

        fun setLimit(newLimit: Int) {
            val toComplete = mutableListOf<CompletableDeferred<Unit>>()
            synchronized(lock) {
                limit = newLimit
                while (activeCount < limit && waiters.isNotEmpty()) {
                    val waiter = waiters.removeFirst()
                    if (waiter.isActive) {
                        activeCount++
                        toComplete.add(waiter)
                    }
                }
            }
            toComplete.forEach { it.complete(Unit) }
        }

        suspend fun <T> withPermit(block: suspend () -> T): T {
            acquire()
            return try {
                block()
            } finally {
                release()
            }
        }

        private suspend fun acquire() {
            val waiter: CompletableDeferred<Unit> = synchronized(lock) {
                if (activeCount < limit && waiters.isEmpty()) {
                    activeCount++
                    return
                }
                CompletableDeferred<Unit>().also { waiters.addLast(it) }
            }
            try {
                waiter.await()
            } catch (ce: CancellationException) {
                val wasGranted = synchronized(lock) {
                    if (waiters.remove(waiter)) {
                        false
                    } else {
                        true
                    }
                }
                if (wasGranted) {
                    release()
                }
                throw ce
            }
        }

        private fun release() {
            var nextToComplete: CompletableDeferred<Unit>? = null
            synchronized(lock) {
                if (activeCount > 0) {
                    activeCount--
                }
                while (activeCount < limit && waiters.isNotEmpty()) {
                    val candidate = waiters.removeFirst()
                    if (candidate.isActive) {
                        activeCount++
                        nextToComplete = candidate
                        break
                    }
                }
            }
            nextToComplete?.complete(Unit)
        }
    }

    private val concurrencyGate = DynamicConcurrencyGate(DEFAULT_MAX_CONCURRENCY)

    /**
     * 分镜级在途认领：全局并发门只限制同时进行的任务数，无法阻止同一分镜被重复提交。
     * 这里按 shotId 原子占位，第二个调用直接失败，不产生第二个云端任务。
     */
    private val inFlightShotClaims = ConcurrentHashMap<String, String>()

    internal fun isGenerating(shotId: String) = inFlightShotClaims.containsKey(shotId)

    internal val downloadClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .readTimeout(180, TimeUnit.SECONDS)
            .callTimeout(300, TimeUnit.SECONDS)
            .build()
    }

    private val sidecarRootDir: File = shotsDir.parentFile ?: shotsDir
    private val characterVariantStore: CharacterVariantStore = CharacterVariantStore(sidecarRootDir)
    private val characterTurnaroundsDir: File = File(sidecarRootDir, "character_turnarounds")
    private val costLedgerFile = File(sidecarRootDir, "actual_cost_ledger.jsonl")
    private val costLedgerWriter = ActualCostLedgerWriter(costLedgerFile, json = Json { encodeDefaults = true })

    fun setMaxConcurrency(limit: Int) {
        val clamped = limit.coerceIn(MIN_MAX_CONCURRENCY, MAX_MAX_CONCURRENCY)
        concurrencyGate.setLimit(clamped)
    }

    fun getMaxConcurrency(): Int = concurrencyGate.getLimit()

    internal fun activeConcurrencyCount(): Int = concurrencyGate.getActiveCount()

    fun composeConsistencyPrompt(
        project: DramaProject,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset? = null,
        providerType: VideoProviderType = VideoProviderType.SEEDANCE
    ): String {
        return PromptCompiler.compileVideoPrompt(
            providerType = providerType,
            project = project,
            shot = shot,
            characters = characters,
            scene = scene
        )
    }

    suspend fun generateShot(
        shotId: String,
        forceNewSubmit: Boolean = false,
        enableFailover: Boolean = true,
        expected: StoryboardShot? = null
    ): Result<StoryboardShot> {
        val claimToken = UUID.randomUUID().toString()
        return try {
            // Serialize claims with manual reconciliation, including the Room task binding.
            if (BudgetLedgerCoordinator.withLedgerLock { inFlightShotClaims.putIfAbsent(shotId, claimToken) } != null) {
                return Result.failure(IllegalStateException("分镜 $shotId 已有生成任务在执行，已阻止重复提交"))
            }
            generateShotClaimed(shotId, forceNewSubmit, enableFailover, expected)
        } finally {
            if (inFlightShotClaims.remove(shotId, claimToken)) BudgetLedgerCoordinator.notifyVideoFinished()
        }
    }

    private suspend fun generateShotClaimed(
        shotId: String,
        forceNewSubmit: Boolean,
        enableFailover: Boolean,
        expected: StoryboardShot?
    ): Result<StoryboardShot> {
        var shotEntity = dao.getShot(shotId)
            ?: return Result.failure(IllegalArgumentException("未找到分镜 $shotId"))
        var shot = shotEntity.toDomain()
        val plan = coroutineContext[MediaGenerationPlan]
        if ((expected != null && expected != shot) || (plan != null && shot !in plan.shots)) {
            return Result.failure(IllegalStateException("分镜已变化，请重新检查生成计划"))
        }
        if (!forceNewSubmit && shot.status == ShotStatus.COMPLETED) {
            val completedVideo = shot.lipSyncedVideoPath.ifBlank { shot.localVideoPath }
                .takeIf { it.isNotBlank() }?.let(::File)
            if (completedVideo?.let { it.isFile && it.canRead() && it.length() >= AutoEpisodeDirector.MIN_VALID_VIDEO_BYTES } == true) {
                // Batch callers can hold a stale chapter snapshot while another entry point
                // completes this shot. Re-read after taking the per-shot claim and avoid a new billable job.
                return Result.success(shot)
            }
        }
        if (isShotLocked(shotId)) return Result.failure(IllegalStateException("分镜已锁定"))
        val project = dao.getProject(shot.projectId)?.toDomain()
            ?: return Result.failure(IllegalArgumentException("未找到所属短剧项目"))
        val characters = dao.getCharacters(project.id).map { it.toDomain() }
        val scene = shot.sceneId.takeIf { it.isNotBlank() }?.let { dao.getScene(it)?.toDomain() }

        val projectRouting = projectVideoRoutingProvider?.let { provider ->
            try {
                provider(shot.projectId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (corrupt: CorruptedProjectRoutingException) {
                val alreadyAccepted = !forceNewSubmit && shot.hasPendingRemoteTask()
                if (!alreadyAccepted || plan != null) return Result.failure(corrupt)
                null
            } catch (_: Exception) {
                null
            }
        }
        val automated = coroutineContext[OperationCosts] != null
        if (automated && forceNewSubmit && shot.hasPendingRemoteTask()) {
            return Result.failure(IllegalStateException("分镜已有云端任务，请先续接原任务"))
        }
        var resuming = !forceNewSubmit && shot.hasPendingRemoteTask()
        val unlinkedAccepted = try {
            BudgetLedgerCoordinator.findAcceptedVideoTask(costLedgerFile, shot.projectId, shot.id)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            return Result.failure(UnconfirmedVideoSubmission())
        }
        if (!resuming && unlinkedAccepted != null) {
            val providerValid = VideoProviderType.entries.any {
                it.id == unlinkedAccepted.providerId && it != VideoProviderType.LOCAL_DEMO
            }
            if (!forceNewSubmit && shot.status != ShotStatus.COMPLETED &&
                unlinkedAccepted.inputDigest == shot.videoInputDigest() && providerValid
            ) {
                val rebound = shot.copy(
                    providerId = unlinkedAccepted.providerId,
                    modelName = unlinkedAccepted.modelName,
                    status = if (unlinkedAccepted.immediateVideoUrl.isNotBlank() &&
                        unlinkedAccepted.pollEndpointHint.isBlank()
                    ) ShotStatus.DOWNLOADING else ShotStatus.POLLING,
                    remoteTaskId = unlinkedAccepted.taskId,
                    remotePollEndpoint = unlinkedAccepted.pollEndpointHint,
                    remoteVideoUrl = unlinkedAccepted.immediateVideoUrl,
                    progressPercent = 25,
                    errorMessage = "",
                    updatedAt = System.currentTimeMillis()
                )
                val reboundEntity = withContext(NonCancellable) {
                    dao.updateShotGeneration(rebound.toEntity(), expected = shotEntity)
                }
                if (reboundEntity != null) {
                    shotEntity = reboundEntity
                    shot = reboundEntity.toDomain()
                    resuming = true
                    onPersisted(shot)
                    withContext(NonCancellable) {
                        runCatching {
                            BudgetLedgerCoordinator.clearAcceptedVideoTask(costLedgerFile, shot.id, unlinkedAccepted.taskId)
                        }
                    }
                    logEvent(
                        providerName = unlinkedAccepted.providerId,
                        shotId = shot.id,
                        action = "REBOUND_ACCEPTED_TASK",
                        httpCode = 200,
                        success = true,
                        message = "已从持久接单记录恢复并绑定原任务 taskId=${unlinkedAccepted.taskId}"
                    )
                } else {
                    return Result.failure(IllegalStateException("分镜状态已变更，未能绑定未关联的已接单任务 ${unlinkedAccepted.taskId}"))
                }
            } else if (forceNewSubmit && automated) {
                return Result.failure(IllegalStateException("分镜已有未关联云端任务 ${unlinkedAccepted.taskId}，请先续接原任务"))
            } else if (!forceNewSubmit) {
                return Result.failure(IllegalStateException("检测到未关联的云端已接单任务（taskId=${unlinkedAccepted.taskId}），本地分镜或状态已变化；请核对后恢复原参数续接或强制重制"))
            }
        }
        if (!resuming) {
            val pending = try {
                BudgetLedgerCoordinator.pendingReservations(costLedgerFile)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                return Result.failure(BudgetExceededException("无法核实视频任务预留，请检查费用记录"))
            }
            if (pending.any { it.dispatchStarted && it.videoShotId == shot.id && it.projectId == shot.projectId }) {
                return Result.failure(UnconfirmedVideoSubmission())
            }
        }
        val routedProviderId = shot.providerId.takeIf { resuming }
            ?: projectRouting?.videoProviderId?.trim()?.takeIf { it.isNotBlank() }
            ?: shot.providerId
        val basePrimaryConfig = if (resuming) configStore.getResumeProviderConfig(routedProviderId)
            else configStore.getProviderConfig(routedProviderId)
        if (plan != null && (projectRouting != plan.routing || (!resuming && plan.videos?.contains(basePrimaryConfig) != true))) {
            return Result.failure(IllegalStateException("视频模型或路由已变化，请重新核价"))
        }
        if (resuming && basePrimaryConfig.providerType.id != shot.providerId) {
            return Result.failure(IllegalStateException("未找到原视频供应商配置，已保留云端任务等待续接"))
        }
        val primaryConfig = if (resuming) {
            basePrimaryConfig.copy(modelName = shot.modelName.ifBlank { basePrimaryConfig.modelName })
        } else basePrimaryConfig.copy(
            modelName = projectRouting?.videoModelName?.trim()?.takeIf {
                it.isNotBlank() && coroutineContext[com.huangguo.drama.agent.AgentExecutionConfig] == null
            }
                ?: basePrimaryConfig.modelName,
            defaultResolution = projectRouting?.videoResolution?.trim()?.takeIf { it.isNotBlank() }
                ?: basePrimaryConfig.defaultResolution
        )
        if (!primaryConfig.isReadyForRemote()) {
            val errMsg = "${primaryConfig.providerType.displayName} 未配置 API Key，请前往「模型与我」填写或切换为本地演练引擎"
            val failed = shot.copy(status = ShotStatus.FAILED, errorMessage = errMsg, updatedAt = System.currentTimeMillis())
            if (shot.status != ShotStatus.COMPLETED && !shot.hasPendingRemoteTask()) {
                dao.updateShotGeneration(failed.toEntity(), expected = shotEntity)
            }
            logEvent(primaryConfig.providerType.displayName, shotId, "VALIDATE", 0, false, errMsg)
            return Result.failure(IllegalStateException(errMsg))
        }

        val rawPromptContext = shotPromptContextProvider?.let { provider ->
            try {
                provider(project.id, shot, characters, scene)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
        }
        val resolvedCharacterVariants = resolveCharacterVariantsForShot(
            projectId = project.id,
            shot = shot,
            characters = characters,
            preResolved = rawPromptContext?.resolvedCharacterVariants.orEmpty()
        )
        val effectiveTurnaroundIds = buildSet {
            addAll(rawPromptContext?.turnaroundCharacterIds.orEmpty())
            characters.forEach { char ->
                if (resolveCharacterTurnaroundFile(char.id) != null) {
                    add(char.id)
                }
            }
        }
        val promptContext = when {
            rawPromptContext != null -> rawPromptContext.copy(
                turnaroundCharacterIds = effectiveTurnaroundIds,
                resolvedCharacterVariants = resolvedCharacterVariants
            )
            resolvedCharacterVariants.isNotEmpty() || effectiveTurnaroundIds.isNotEmpty() -> ShotPromptContext(
                turnaroundCharacterIds = effectiveTurnaroundIds,
                resolvedCharacterVariants = resolvedCharacterVariants
            )
            else -> null
        }
        return concurrencyGate.withPermit {
            val hostConfigCache = ImageHostConfigCache()
            var cachedReferences: List<String>? = null
            // 一旦云端接单（拿到 taskId），后续失败只能续接或终止，不能再次付费提交。
            var acceptedTaskId: String? = shot.remoteTaskId.takeIf { resuming }
            var ownedState = shot

            fun stillOwned(latest: StoryboardShot): Boolean = latest == ownedState.copy(
                shotIndex = latest.shotIndex, updatedAt = latest.updatedAt
            )

            suspend fun attempt(
                route: ProviderRoute,
                action: String,
                beforeAttempt: suspend () -> Unit
            ): StoryboardShot {
                val config = route.config
                var success = false
                var fatalReason: String? = null
                try {
                    beforeAttempt()
                    // 始终重读数据库：进入并发门之前读取的快照可能已过期，
                    // 用旧快照判断续接会把已接单任务当成新任务再次付费提交。
                    val current = dao.getShot(shotId)?.toDomain() ?: error("分镜已删除")
                    check(!isShotLocked(shotId)) { "分镜已锁定" }
                    plan?.verifyInputs?.invoke()
                    if (plan != null && config != primaryConfig) {
                        check(plan.videos?.contains(config) == true) { "备用视频模型不在本次生成计划内" }
                    }
                    if (action == "SUBMIT" || action == "CIRCUIT_FAILOVER_SUBMIT") {
                        check(current == shot) { "等待生成期间分镜已变更，请重新检查生成计划" }
                    } else {
                        check(stillOwned(current)) {
                            "重试前分镜素材已变更，已停止提交"
                        }
                    }
                    val remote = config.providerType != VideoProviderType.LOCAL_DEMO
                    val resume = remote && action == "SUBMIT" && !forceNewSubmit &&
                        current.status in setOf(ShotStatus.POLLING, ShotStatus.DOWNLOADING) &&
                        current.remoteTaskId.isNotBlank() && current.providerId == config.providerType.id
                    val references = if (remote && !resume) {
                        cachedReferences ?: run {
                            val urls = collectReferenceImageUrls(current, characters, scene, hostConfigCache, resolvedCharacterVariants)
                            val moodboard = promptContext?.moodboardUrl?.trim().orEmpty()
                            val result = if (isHttpUrl(moodboard) && moodboard !in urls) {
                                (urls + moodboard).take(MAX_REFERENCE_IMAGES)
                            } else urls
                            cachedReferences = result
                            result
                        }
                    } else emptyList()
                    val frames = if (remote && !resume) {
                        prepareRemoteFrameUrls(current, config.providerType.displayName, hostConfigCache)
                    } else {
                        ResolvedFrameUrls(current, current.firstFrameUrl.trim(), current.lastFrameUrl.trim())
                    }
                    ownedState = frames.shot
                    val result = executeWithConfig(
                        project = project,
                        shot = frames.shot,
                        shotForPrompt = frames.shot.copy(firstFrameUrl = frames.firstFrameUrl, lastFrameUrl = frames.lastFrameUrl),
                        characters = characters,
                        scene = scene,
                        firstFrame = frames.firstFrameUrl,
                        lastFrame = frames.lastFrameUrl,
                        referenceImageUrls = references,
                        config = config,
                        forceNewSubmit = forceNewSubmit || action != "SUBMIT",
                        submissionAction = action,
                        promptContext = promptContext,
                        onPersisted = { ownedState = it },
                        onTaskAccepted = { taskId -> acceptedTaskId = taskId }
                    )
                    success = true
                    return result
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e !is BudgetExceededException && circuitBreaker.isFatalCircuitFailure((e as? AdapterException)?.httpCode, e.message)) {
                        fatalReason = sanitizeErrorMessage(e.message.orEmpty().ifBlank { e.javaClass.simpleName })
                    }
                    throw e
                } finally {
                    route.permit?.let { circuitBreaker.finishRequest(it, success, fatalReason) }
                }
            }

            suspend fun failure(
                config: VideoModelConfig,
                error: Exception,
                terminal: Boolean,
                preserveResumeState: Boolean = false
            ): Result<StoryboardShot> {
                val msg = sanitizeErrorMessage(error.message ?: "视频生成异常")
                val action = if (error is BudgetExceededException) "BUDGET_GUARD" else "ERROR"
                val publicError = (error as? RemoteTaskTerminalException)?.failure ?: error
                val adapterError = publicError as? AdapterException
                logEvent(config.providerType.displayName, shotId, action, adapterError?.httpCode ?: 0, false, msg, adapterError?.rawBody.orEmpty())
                if (terminal) {
                    val latest = dao.getShot(shotId)?.toDomain() ?: return Result.failure(publicError)
                    if (!stillOwned(latest) || latest.status == ShotStatus.COMPLETED ||
                        (latest.status == ShotStatus.DRAFT && error !is BudgetExceededException)) {
                        return Result.failure(publicError)
                    }
                    if (forceNewSubmit && !preserveResumeState && shot.hasPendingRemoteTask() &&
                        latest == shot.copy(shotIndex = latest.shotIndex, updatedAt = latest.updatedAt)) {
                        return Result.failure(publicError)
                    }
                    val now = System.currentTimeMillis()
                    if (preserveResumeState && latest.remoteTaskId.isNotBlank()) {
                        // 任务已被云端接受且尚未确定失败：保留任务引用与续接状态，
                        // 下次重试应继续轮询/下载，而不是重新付费提交。
                        dao.updateShotGeneration(latest.copy(
                            status = if (latest.status == ShotStatus.DOWNLOADING) {
                                ShotStatus.DOWNLOADING
                            } else {
                                ShotStatus.POLLING
                            },
                            errorMessage = msg,
                            updatedAt = now
                        ).toEntity(), expected = latest.toEntity())
                    } else {
                        if (error is RemoteTaskTerminalException) {
                            runCatching { BudgetLedgerCoordinator.clearAcceptedVideoTask(costLedgerFile, shotId, acceptedTaskId) }
                        }
                        dao.updateShotGeneration(latest.copy(
                            status = ShotStatus.FAILED, progressPercent = 0, errorMessage = msg,
                            updatedAt = now
                        ).toEntity(), expected = latest.toEntity())
                    }
                }
                return Result.failure(publicError)
            }

            val primary = acquireRoute(primaryConfig)
            val active = primary ?: if (enableFailover && !resuming) {
                selectFallbackRoute(primaryConfig)
            } else {
                null
            }
            if (active == null) {
                val msg = "${primaryConfig.providerType.displayName} 处于冷却熔断或已有试探任务，请稍后重试"
                logEvent(primaryConfig.providerType.displayName, shotId, "CIRCUIT_BLOCKED", 0, false, msg)
                return@withPermit Result.failure(IllegalStateException(msg))
            }
            val activeName = active.config.providerType.displayName
            try {
                val action = if (primary == null) "CIRCUIT_FAILOVER_SUBMIT" else "SUBMIT"
                Result.success(attempt(active, action) {
                    if (primary == null) {
                        logEvent(activeName, shotId, "CIRCUIT_ROUTING", 0, true,
                            "主引擎 ${primaryConfig.providerType.displayName} 处于冷却熔断，直接路由至健康备用引擎 $activeName")
                    }
                })
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Exception) {
                val code = when (error) {
                    is RemoteTaskTerminalException -> error.failure.httpCode
                    is AdapterException -> error.httpCode
                    else -> null
                }
                val taskAccepted = acceptedTaskId != null
                // 任务已接单后，轮询/下载阶段的网络故障不能触发新的付费提交；
                // 只有云端明确判定任务失败或任务已不存在时才允许重新生成。
                val mayResubmit = !resuming && error !is UnconfirmedVideoSubmission && (!taskAccepted ||
                    error is RemoteTaskTerminalException || error is VideoQualityException)
                val failover = mayResubmit && enableFailover &&
                    active.config.providerType != VideoProviderType.LOCAL_DEMO &&
                    error !is BudgetExceededException && (error is IOException || code == 408 ||
                    circuitBreaker.isFatalCircuitFailure(code, error.message))
                val fallback = if (failover) {
                    selectFallbackRoute(
                        primaryConfig = active.config,
                        excludedProviderIds = setOf(primaryConfig.providerType.id)
                    )
                } else {
                    null
                }
                val retry = if (!mayResubmit) {
                    null
                } else {
                    fallback ?: if (error is VideoQualityException) acquireRoute(active.config) else null
                }
                if (retry == null) {
                    return@withPermit failure(
                        config = active.config,
                        error = error,
                        terminal = true,
                        preserveResumeState = taskAccepted && !mayResubmit && error !is RemoteTaskTerminalException &&
                            error !is VideoQualityException
                    )
                }
                acceptedTaskId = null
                try {
                    val action = if (fallback != null) "FAILOVER_SUBMIT" else "QUALITY_RETRY_SUBMIT"
                    Result.success(attempt(retry, action) {
                        failure(active.config, error, terminal = false)
                        val name = retry.config.providerType.displayName
                        if (fallback != null) {
                            logEvent(name, shotId, "FAILOVER", 0, true, "主引擎 $activeName 失败，自动切换至 $name")
                        } else {
                            logEvent(name, shotId, "QUALITY_RETRY", 0, true, "无可用备用引擎，同引擎重新生成一次：${error.message}")
                        }
                    })
                } catch (ce: CancellationException) {
                    throw ce
                } catch (retryError: Exception) {
                    failure(
                        config = retry.config,
                        error = retryError,
                        terminal = true,
                        preserveResumeState = acceptedTaskId != null && retryError !is RemoteTaskTerminalException &&
                            retryError !is VideoQualityException
                    )
                }
            }
        }
    }

    private suspend fun resolveCharacterVariantsForShot(
        projectId: String,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        preResolved: Map<String, ResolvedCharacterVariant>
    ): Map<String, ResolvedCharacterVariant> {
        if (characters.isEmpty()) return preResolved
        val episodeNumber = try {
            dao.getEpisode(shot.episodeId)?.episodeNumber ?: 1
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            1
        }
        val merged = LinkedHashMap<String, ResolvedCharacterVariant>(preResolved)
        for (character in characters) {
            if (character.id in merged || character.id.trim() in merged) continue
            val resolved = try {
                withContext(Dispatchers.IO) {
                    characterVariantStore.resolveForShot(
                        projectId = projectId,
                        characterId = character.id,
                        episodeNumber = episodeNumber,
                        shotId = shot.id
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
            if (resolved != null) {
                merged[character.id] = resolved
            }
        }
        return merged
    }

    private fun resolveCharacterTurnaroundFile(characterId: String): File? {
        if (characterId.isBlank()) return null
        val safeCharId = characterId.trim()
            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .ifBlank { "character" }
        val file = File(characterTurnaroundsDir, "$safeCharId.png")
        return file.takeIf { it.exists() && it.isFile && it.length() > 0L }
    }

    internal suspend fun collectReferenceImageUrls(
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset?
    ): List<String> = collectReferenceImageUrls(
        shot = shot,
        characters = characters,
        scene = scene,
        hostConfigCache = ImageHostConfigCache(),
        resolvedCharacterVariants = resolveCharacterVariantsForShot(
            projectId = shot.projectId,
            shot = shot,
            characters = characters,
            preResolved = emptyMap()
        )
    )

    private suspend fun collectReferenceImageUrls(
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset?,
        hostConfigCache: ImageHostConfigCache,
        resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap()
    ): List<String> {
        val sceneUrl = if (scene != null) {
            (resolvePublicUrl(scene.referenceImageUrl, hostConfigCache)
                ?: resolvePublicUrl(scene.localImagePath, hostConfigCache))
                ?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val maxCharacterSlots = if (sceneUrl != null) {
            (MAX_REFERENCE_IMAGES - 1).coerceAtLeast(0)
        } else {
            MAX_REFERENCE_IMAGES
        }

        val collected = LinkedHashSet<String>()
        val charById = characters.associateBy { it.id }
        val shotCharacters = shot.characterIds.distinct().mapNotNull { charById[it] }
        for (character in shotCharacters) {
            if (collected.size >= maxCharacterSlots) break
            val variant = resolvedCharacterVariants[character.id]
                ?: resolvedCharacterVariants[character.id.trim()]
            val turnaroundPath = resolveCharacterTurnaroundFile(character.id)?.absolutePath.orEmpty()
            val resolved = (
                variant?.preferredImageUrl?.takeIf { it.isNotBlank() }
                    ?.let { resolvePublicUrl(it, hostConfigCache) }
                    ?: variant?.preferredImagePath?.takeIf { it.isNotBlank() }
                        ?.let { resolvePublicUrl(it, hostConfigCache) }
                    ?: resolvePublicUrl(character.referenceImageUrl, hostConfigCache)
                    ?: turnaroundPath.takeIf { it.isNotBlank() }
                        ?.let { resolvePublicUrl(it, hostConfigCache) }
                )
            if (!resolved.isNullOrBlank()) {
                collected.add(resolved)
            }
        }

        if (sceneUrl != null && collected.size < MAX_REFERENCE_IMAGES) {
            collected.add(sceneUrl)
        }

        return collected.take(MAX_REFERENCE_IMAGES)
    }

    private suspend fun resolvePublicUrl(
        rawCandidate: String,
        hostConfigCache: ImageHostConfigCache
    ): String? {
        val trimmed = rawCandidate.trim()
        if (trimmed.isBlank()) return null
        if (isHttpUrl(trimmed)) return trimmed
        val uploader = imageHostUploader ?: return null
        val localFile = resolveExistingLocalFile(trimmed) ?: return null
        if (!hostConfigCache.loaded) {
            hostConfigCache.config = try {
                configStore.getImageHostConfig()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
            hostConfigCache.loaded = true
        }
        val hostCfg = hostConfigCache.config ?: return null
        if (!isImageHostReady(hostCfg)) return null
        return try {
            val uploaded = uploader.uploadImage(hostCfg, localFile).trim()
            uploaded.takeIf { isHttpUrl(it) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun prepareRemoteFrameUrls(
        shot: StoryboardShot,
        providerName: String,
        hostConfigCache: ImageHostConfigCache
    ): ResolvedFrameUrls {
        val rawFirst = shot.firstFrameUrl.trim()
        val rawKeyframe = shot.keyframeLocalPath.trim()
        val rawLast = shot.lastFrameUrl.trim()

        var uploadedFirstFrameUrl: String? = null
        val resolvedFirstFrame = when {
            rawFirst.isNotBlank() && isHttpUrl(rawFirst) -> rawFirst
            rawFirst.isNotBlank() -> {
                val uploaded = resolvePublicUrl(rawFirst, hostConfigCache)
                    ?: if (rawKeyframe.isNotBlank() && rawKeyframe != rawFirst) {
                        resolvePublicUrl(rawKeyframe, hostConfigCache)
                    } else {
                        null
                    }
                if (!uploaded.isNullOrBlank()) {
                    uploadedFirstFrameUrl = uploaded
                    uploaded
                } else {
                    logEvent(
                        providerName = providerName,
                        shotId = shot.id,
                        action = "FRAME_UPLOAD",
                        httpCode = 0,
                        success = false,
                        message = "本地首帧无法自动上传至公网图床，已置空避免透传本地路径"
                    )
                    ""
                }
            }
            rawKeyframe.isNotBlank() -> {
                val uploaded = resolvePublicUrl(rawKeyframe, hostConfigCache)
                if (!uploaded.isNullOrBlank()) {
                    uploadedFirstFrameUrl = uploaded
                    uploaded
                } else {
                    logEvent(
                        providerName = providerName,
                        shotId = shot.id,
                        action = "FRAME_UPLOAD",
                        httpCode = 0,
                        success = false,
                        message = "本地关键帧无法自动上传至公网图床，已置空避免透传本地路径"
                    )
                    ""
                }
            }
            else -> ""
        }

        var uploadedLastFrameUrl: String? = null
        val resolvedLastFrame = when {
            rawLast.isNotBlank() && isHttpUrl(rawLast) -> rawLast
            rawLast.isNotBlank() -> {
                val uploaded = resolvePublicUrl(rawLast, hostConfigCache)
                if (!uploaded.isNullOrBlank()) {
                    uploadedLastFrameUrl = uploaded
                    uploaded
                } else {
                    logEvent(
                        providerName = providerName,
                        shotId = shot.id,
                        action = "FRAME_UPLOAD",
                        httpCode = 0,
                        success = false,
                        message = "本地尾帧无法自动上传至公网图床，已置空避免透传本地路径"
                    )
                    ""
                }
            }
            else -> ""
        }

        val updatedShot = if (uploadedFirstFrameUrl != null || uploadedLastFrameUrl != null) {
            val persisted = shot.copy(
                firstFrameUrl = uploadedFirstFrameUrl ?: shot.firstFrameUrl,
                lastFrameUrl = uploadedLastFrameUrl ?: shot.lastFrameUrl,
                updatedAt = System.currentTimeMillis()
            )
            check(dao.updateUploadedShotFrames(shot.toEntity(), persisted.firstFrameUrl,
                persisted.lastFrameUrl, persisted.updatedAt)) { "上传首尾帧期间分镜已变更，已停止提交" }
            logEvent(
                providerName = providerName,
                shotId = shot.id,
                action = "FRAME_UPLOAD",
                httpCode = 200,
                success = true,
                message = "已自动上传本地首尾帧至公网图床并回写分镜"
            )
            persisted
        } else {
            shot
        }

        return ResolvedFrameUrls(
            shot = updatedShot,
            firstFrameUrl = resolvedFirstFrame,
            lastFrameUrl = resolvedLastFrame
        )
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun isImageHostReady(hostCfg: ImageHostConfig): Boolean =
        hostCfg.mode == ImageHostMode.LITTERBOX_FREE || hostCfg.uploadUrl.isNotBlank()

    private fun resolveExistingLocalFile(path: String): File? {
        val trimmed = path.trim()
        if (trimmed.isBlank() || isHttpUrl(trimmed)) return null
        val normalized = if (trimmed.startsWith("file://", ignoreCase = true)) {
            trimmed.removePrefix("file://")
        } else {
            trimmed
        }
        val file = File(normalized)
        return file.takeIf { it.exists() && it.isFile && it.length() > 0L }
    }

    private suspend fun selectFallbackRoute(
        primaryConfig: VideoModelConfig,
        excludedProviderIds: Set<String> = emptySet()
    ): ProviderRoute? {
        val candidates = (coroutineContext[MediaGenerationPlan]?.videos ?: configStore.getVideoConfigs()).filter { candidate ->
            candidate.enabled &&
                candidate.isReadyForRemote() &&
                candidate.providerType != VideoProviderType.LOCAL_DEMO &&
                candidate.providerType != primaryConfig.providerType &&
                candidate.providerType.id !in excludedProviderIds &&
                runCatching { adapterRegistry.get(candidate.providerType) }.isSuccess
        }
        for (candidate in candidates) {
            val route = acquireRoute(candidate)
            if (route != null) return route
        }
        return null
    }

    private fun acquireRoute(config: VideoModelConfig): ProviderRoute? {
        val permit = circuitBreaker.tryAcquireRequest(config.providerType.id) ?: return null
        return ProviderRoute(config = config, permit = permit)
    }

    private fun recordFatalCircuitFailureIfNeeded(config: VideoModelConfig, error: Throwable) {
        if (error is BudgetExceededException) return
        if (config.providerType == VideoProviderType.LOCAL_DEMO) return
        val httpCode = (error as? AdapterException)?.httpCode
        val errorMsg = error.message.orEmpty()
        if (circuitBreaker.isFatalCircuitFailure(httpCode, errorMsg)) {
            circuitBreaker.recordFatalFailure(
                providerId = config.providerType.id,
                reason = sanitizeErrorMessage(errorMsg.ifBlank { error.javaClass.simpleName })
            )
        } else {
            circuitBreaker.releaseHalfOpenProbe(config.providerType.id)
        }
    }

    private suspend fun executeWithConfig(
        project: DramaProject,
        shot: StoryboardShot,
        shotForPrompt: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset?,
        firstFrame: String,
        lastFrame: String,
        referenceImageUrls: List<String>,
        config: VideoModelConfig,
        forceNewSubmit: Boolean,
        submissionAction: String = "SUBMIT",
        promptContext: ShotPromptContext? = null,
        onPersisted: (StoryboardShot) -> Unit,
        onTaskAccepted: (taskId: String) -> Unit = {}
    ): StoryboardShot {
        val shotId = shot.id
        val adapter = adapterRegistry.get(config.providerType)
        // 预算预留、硬停校验、账本与 Take 说明都必须使用适配器真正会发送的时长档位。
        val billableSeconds = adapter.resolveRequestedDurationSeconds(shot.durationSeconds)
        val effectiveProject = promptContext?.effectiveProject ?: project
        val compiled = PromptCompiler.compileShotPrompt(
            providerType = config.providerType,
            project = effectiveProject,
            shot = shotForPrompt,
            characters = characters,
            scene = scene,
            customNegativePrompt = promptContext?.customNegativePrompt.orEmpty(),
            turnaroundCharacterIds = promptContext?.turnaroundCharacterIds.orEmpty(),
            continuityDirectives = promptContext?.continuityDirectives.orEmpty(),
            resolvedCharacterVariants = promptContext?.resolvedCharacterVariants.orEmpty()
        )
        val safeFirstFrame = if (config.providerType == VideoProviderType.LOCAL_DEMO) {
            firstFrame
        } else {
            firstFrame.takeIf { isHttpUrl(it) }.orEmpty()
        }
        val safeLastFrame = if (config.providerType == VideoProviderType.LOCAL_DEMO) {
            lastFrame
        } else {
            lastFrame.takeIf { isHttpUrl(it) }.orEmpty()
        }
        val request = VideoGenerationRequest(
            shotId = shot.id,
            prompt = compiled.prompt,
            negativePrompt = compiled.negativePrompt,
            aspectRatio = effectiveProject.aspectRatio,
            durationSeconds = shot.durationSeconds,
            resolution = config.defaultResolution,
            firstFrameUrl = safeFirstFrame,
            lastFrameUrl = safeLastFrame,
            dialogueOverlay = shot.dialogue,
            shotLabel = "镜${shot.shotIndex} · ${shot.scale.label} · ${shot.cameraMovement.label}",
            accentColor = effectiveProject.coverColorStart,
            secondaryColor = effectiveProject.coverColorEnd,
            generateAudio = config.providerType == VideoProviderType.SEEDANCE && shot.localAudioPath.isBlank(),
            referenceImageUrls = referenceImageUrls,
            keyframeLocalPath = shot.keyframeLocalPath,
            cameraMovement = shot.cameraMovement.name,
            seed = promptContext?.globalSeed
        )

        val canResumePolling = !forceNewSubmit &&
            shot.status in setOf(ShotStatus.POLLING, ShotStatus.DOWNLOADING) &&
            shot.remoteTaskId.isNotBlank() &&
            config.providerType != VideoProviderType.LOCAL_DEMO &&
            // 只有任务确实属于当前供应商时才允许续接：否则会把当前配置的凭据发往
            // 旧供应商留下的轮询端点。
            shot.providerId == config.providerType.id

        var current = shot.copy(
            status = if (canResumePolling) ShotStatus.POLLING else ShotStatus.SUBMITTING,
            progressPercent = if (canResumePolling) shot.progressPercent.coerceAtLeast(25) else 10,
            errorMessage = "",
            providerId = config.providerType.id,
            modelName = config.modelName,
            remoteTaskId = if (canResumePolling) shot.remoteTaskId else "",
            remotePollEndpoint = if (canResumePolling) shot.remotePollEndpoint else "",
            remoteVideoUrl = if (canResumePolling) shot.remoteVideoUrl else "",
            updatedAt = System.currentTimeMillis()
        )
        var persisted = shot.toEntity()
        var started = false
        val replacing = !canResumePolling && (shot.status == ShotStatus.COMPLETED || shot.hasPendingRemoteTask())
        suspend fun persistStart() {
            coroutineContext.ensureActive()
            if (replacing) {
                // A process death cannot run rollback. Keep the prior take/task in Room until
                // the conditional write of its replacement's task ID succeeds.
                check(dao.getShot(shotId) == persisted) { "分镜已删除或素材已变更" }
                started = true
                return
            }
            withContext(NonCancellable) {
                persisted = checkNotNull(dao.updateShotGeneration(current.toEntity(), expected = persisted)) {
                    "分镜已删除或素材已变更"
                }
                started = true
                onPersisted(persisted.toDomain())
            }
        }

        suspend fun restoreBeforeAcceptance() {
            if (!started || replacing || current.status != ShotStatus.SUBMITTING) return
            withContext(NonCancellable) {
                dao.updateShotGeneration(shot.toEntity(), expected = persisted)?.let { onPersisted(it.toDomain()) }
            }
        }

        var ownedDownloadedFile: File? = null
        try {
            val submission = if (canResumePolling) {
                persistStart()
                logEvent(
                    providerName = config.providerType.displayName,
                    shotId = shotId,
                    action = "RESUME",
                    httpCode = 200,
                    success = true,
                    message = "断点续接 taskId=${shot.remoteTaskId}"
                )
                onTaskAccepted(shot.remoteTaskId)
                val directVideoUrl = shot.remoteVideoUrl.takeIf {
                    (shot.status == ShotStatus.DOWNLOADING && shot.remotePollEndpoint.isBlank()) ||
                        (config.providerType == VideoProviderType.CUSTOM_REST && SYNC_TASK_ID.matches(shot.remoteTaskId))
                }.orEmpty()
                VideoTaskSubmission(
                    taskId = shot.remoteTaskId,
                    immediateVideoUrl = directVideoUrl,
                    pollEndpointHint = shot.remotePollEndpoint.takeIf { it.isNotBlank() && directVideoUrl.isBlank() }?.let { endpoint ->
                        requireSameHostUrl(
                            endpoint,
                            config.baseUrl.ifBlank { config.providerType.defaultBaseUrl },
                            "已保存的视频任务查询地址"
                        )
                    }.orEmpty()
                )
            } else {
                val estimatedCost = shotCostCny(config.providerType, billableSeconds)
                val guard = shotBudgetGuard
                val budgetReservation: BudgetReservation? = if (guard != null) {
                    BudgetLedgerCoordinator.reserveBudget(
                        ledgerFile = costLedgerFile,
                        projectId = project.id,
                        estimatedCostCny = estimatedCost,
                        label = "视频生成(${config.providerType.shortBadge})",
                        videoShotId = shot.id,
                        videoProviderId = config.providerType.id,
                        videoModel = config.modelName,
                        videoInputDigest = shot.videoInputDigest()
                    ) {
                        guard.invoke(
                            project.id,
                            config.providerType,
                            billableSeconds
                        )
                    }
                } else {
                    null
                }
                // 账本写入失败时不能释放预留：已接单任务的费用既不在账本也不在预留中，
                // 硬预算会继续放行。保留预留作为待结算负债，直到成功落账。
                var keepReservationAsLiability = false
                suspend fun beginSubmission() {
                    val trashed = try {
                        withContext(Dispatchers.IO) { ProjectLifecycleStore.inDirectory(sidecarRootDir).isTrashed(project.id) }
                    } catch (e: CorruptedProjectLifecycleException) {
                        throw BudgetExceededException(e.message ?: "项目生命周期文件已损坏，已阻止视频提交")
                    }
                    if (trashed) {
                        throw BudgetExceededException("项目已移入回收站，请恢复后手动继续生产")
                    }
                    if (!started) {
                        if (submissionAction == "SUBMIT" || submissionAction == "CIRCUIT_FAILOVER_SUBMIT") {
                            archiveBeforeSubmit?.invoke(shot)
                        }
                        check(!isShotLocked(shotId)) { "分镜已锁定，已取消视频提交" }
                        persistStart()
                    }
                    budgetReservation?.let { BudgetLedgerCoordinator.beginDispatch(it) }
                    coroutineContext.ensureActive()
                    keepReservationAsLiability = true
                }
                // Third-party adapters without HTTP tracking may dispatch immediately on entry.
                val tracked = if (adapter is HttpVideoModelAdapter) ModelSubmission { beginSubmission() } else null
                val sub = try {
                    executeWithRateLimitRetry(
                        providerName = config.providerType.displayName,
                        shotId = shotId,
                        action = "SUBMIT",
                        beforeAttempt = {
                            // Local refusals during backoff are not ambiguous network submissions.
                            val latest = dao.getShot(shotId)?.toDomain()
                            check(latest != null && latest == persisted.toDomain().copy(
                                shotIndex = latest.shotIndex, updatedAt = latest.updatedAt
                            ) && !isShotLocked(shotId)) { "分镜已变化或锁定，已取消视频提交" }
                            coroutineContext[MediaGenerationPlan]?.verifyInputs?.invoke()
                            if (tracked == null) beginSubmission()
                        },
                        onAttemptSuccess = { attempt, acceptedSubmission ->
                            onTaskAccepted(acceptedSubmission.taskId)
                            keepReservationAsLiability = true
                            withContext(NonCancellable) {
                                var durableAcceptedSaved = false
                                try {
                                    BudgetLedgerCoordinator.recordAcceptedVideoTask(
                                        costLedgerFile,
                                        AcceptedVideoTaskRecord(
                                            projectId = project.id,
                                            shotId = shot.id,
                                            taskId = acceptedSubmission.taskId,
                                            pollEndpointHint = acceptedSubmission.pollEndpointHint,
                                            immediateVideoUrl = acceptedSubmission.immediateVideoUrl,
                                            providerId = config.providerType.id,
                                            modelName = config.modelName,
                                            inputDigest = shot.videoInputDigest()
                                        )
                                    )
                                    durableAcceptedSaved = true
                                } catch (_: Exception) {
                                    // Preserve reservation below if neither durable accepted record nor Room succeeds.
                                }
                                current = current.copy(
                                    status = ShotStatus.POLLING,
                                    progressPercent = 25,
                                    remoteTaskId = acceptedSubmission.taskId,
                                    remotePollEndpoint = acceptedSubmission.pollEndpointHint,
                                    remoteVideoUrl = acceptedSubmission.immediateVideoUrl,
                                    updatedAt = System.currentTimeMillis()
                                )
                                var roomBound = false
                                val saved = try {
                                    if (budgetReservation != null && budgetReservation.amountCny > 0.0) {
                                        try {
                                            BudgetLedgerCoordinator.rememberAcceptedTask(budgetReservation, acceptedSubmission.taskId)
                                        } catch (_: IOException) {
                                            // Covered by AcceptedVideoTaskRecord + Room write below.
                                        }
                                    }
                                    dao.updateShotGeneration(current.toEntity(), expected = persisted).also {
                                        roomBound = it != null
                                    }
                                } finally {
                                    val recorded = recordActualCost(
                                        shot = shot,
                                        config = config,
                                        billableDurationSeconds = billableSeconds,
                                        action = if (attempt == 1) submissionAction else "${submissionAction}_RETRY",
                                        attempt = attempt,
                                        outcome = "SUCCEEDED",
                                        httpCode = 200,
                                        taskId = acceptedSubmission.taskId,
                                        reservationId = budgetReservation?.id.orEmpty()
                                    )
                                    keepReservationAsLiability = !recorded || (!roomBound && !durableAcceptedSaved)
                                }
                                if (saved != null && durableAcceptedSaved) {
                                    runCatching {
                                        BudgetLedgerCoordinator.clearAcceptedVideoTask(
                                            costLedgerFile, shot.id, acceptedSubmission.taskId
                                        )
                                    }
                                }
                                persisted = checkNotNull(saved) { "分镜已删除或素材已变更" }
                                onPersisted(persisted.toDomain())
                            }
                        },
                        onAttemptFailure = { attempt, error ->
                            val code = (error as? AdapterException)?.httpCode ?: 0
                            val rateLimited = code == 429 || code == 503
                            keepReservationAsLiability = tracked?.unresolved
                                ?: (!rateLimited && (code !in 400..499 || code == 408))
                            if (rateLimited && !keepReservationAsLiability && budgetReservation != null) {
                                BudgetLedgerCoordinator.markRejected(budgetReservation)
                            }
                            recordActualCost(
                                shot = shot,
                                config = config,
                                billableDurationSeconds = billableSeconds,
                                action = if (attempt == 1) submissionAction else "${submissionAction}_RETRY",
                                attempt = attempt,
                                outcome = if (rateLimited) "RATE_LIMITED" else "FAILED",
                                httpCode = (error as? AdapterException)?.httpCode ?: 0,
                                errorMessage = error.message.orEmpty()
                            )
                            // An interrupted POST may already have created a paid job, even if
                            // its response contained no task ID. Do not retry or switch routes.
                            if (keepReservationAsLiability && estimatedCost > 0.0) {
                                throw UnconfirmedVideoSubmission(error)
                            }
                        }
                    ) {
                        if (tracked == null) adapter.submitTask(config, request)
                        else withContext(tracked) { adapter.submitTask(config, request) }
                    }
                } finally {
                    val toRelease = budgetReservation
                    if (toRelease != null && !keepReservationAsLiability) {
                        withContext(NonCancellable) {
                            BudgetLedgerCoordinator.releaseReservation(toRelease)
                        }
                    } else if (toRelease != null && toRelease.amountCny > 0.0) {
                        withContext(NonCancellable) {
                            BudgetLedgerCoordinator.markAwaitingReconciliation(toRelease)
                        }
                        logEvent(
                            providerName = config.providerType.displayName,
                            shotId = shotId,
                            action = if (current.remoteTaskId.isNotBlank()) "LEDGER_WRITE_FAILED" else "BUDGET_RECONCILE",
                            httpCode = 0,
                            success = false,
                            message = "请求费用待核实，已保留 ¥${String.format(java.util.Locale.US, "%.2f", toRelease.amountCny)} 预留（${toRelease.id}）"
                        )
                    }
                }
                logEvent(
                    providerName = config.providerType.displayName,
                    shotId = shotId,
                    action = "SUBMIT",
                    httpCode = 200,
                    success = true,
                    message = "任务已提交 taskId=${sub.taskId}",
                    rawSnippet = sub.rawResponse
                )
                sub
            }

            var finalVideoUrl = submission.immediateVideoUrl
            if (finalVideoUrl.isBlank()) {
                val maxAttempts = config.maxPollAttempts.coerceIn(1, MAX_POLL_ATTEMPTS)
                var attempt = 0
                while (attempt < maxAttempts) {
                    coroutineContext.ensureActive()
                    attempt++
                    val pollResult = try {
                        executeWithRateLimitRetry(
                            providerName = config.providerType.displayName,
                            shotId = shotId,
                            action = "POLL"
                        ) {
                            adapter.pollStatus(config, submission)
                        }
                    } catch (error: AdapterException) {
                        if (!error.resultFileLookup && (error.httpCode == 404 || error.httpCode == 410)) {
                            throw RemoteTaskTerminalException(error)
                        }
                        throw error
                    }
                    when (pollResult.phase) {
                        RemoteTaskPhase.SUCCEEDED -> {
                            if (pollResult.videoUrl.isBlank()) {
                                throw AdapterException(
                                    200,
                                    "云端渲染完成但未返回视频下载地址",
                                    pollResult.rawResponse
                                )
                            }
                            finalVideoUrl = pollResult.videoUrl
                            logEvent(
                                providerName = config.providerType.displayName,
                                shotId = shotId,
                                action = "POLL",
                                httpCode = 200,
                                success = true,
                                message = "云端渲染完成(第${attempt}次轮询)",
                                rawSnippet = pollResult.rawResponse
                            )
                            break
                        }

                        RemoteTaskPhase.FAILED -> {
                            throw RemoteTaskTerminalException(
                                AdapterException(422, pollResult.errorMessage, pollResult.rawResponse)
                            )
                        }

                        RemoteTaskPhase.PENDING, RemoteTaskPhase.PROCESSING -> {
                            current = current.copy(
                                progressPercent = pollResult.progressPercent.coerceIn(25, 90),
                                updatedAt = System.currentTimeMillis()
                            )
                            persisted = checkNotNull(dao.updateShotGeneration(current.toEntity(), expected = persisted)) { "分镜已删除或素材已变更" }
                            onPersisted(persisted.toDomain())
                            if (attempt < maxAttempts) {
                                delay(config.pollIntervalMs.coerceIn(MIN_POLL_INTERVAL_MS, MAX_POLL_INTERVAL_MS))
                            }
                        }
                    }
                }
            }

            if (finalVideoUrl.isBlank()) {
                throw IllegalStateException("轮询超时或未返回视频地址")
            }

            val localDemo = config.providerType == VideoProviderType.LOCAL_DEMO
            val localFile = if (localDemo) {
                File(finalVideoUrl.removePrefix("file://"))
            } else {
                finalVideoUrl = requireRemoteVideoUrl(finalVideoUrl)
                current = current.copy(
                    status = ShotStatus.DOWNLOADING,
                    progressPercent = 92,
                    remoteVideoUrl = finalVideoUrl,
                    updatedAt = System.currentTimeMillis()
                )
                persisted = checkNotNull(dao.updateShotGeneration(current.toEntity(), expected = persisted)) { "分镜已删除或素材已变更" }
                onPersisted(persisted.toDomain())
                downloadMp4ToLocal(finalVideoUrl, shot.id, config.baseUrl) { ownedDownloadedFile = it }
            }

            val qualityReport = withContext(Dispatchers.IO) {
                VideoQualityInspector.inspect(
                    videoFile = localFile,
                    minBytes = if (config.providerType == VideoProviderType.LOCAL_DEMO) 1L else 16L
                )
            }
            logEvent(
                providerName = config.providerType.displayName,
                shotId = shotId,
                action = "QUALITY_CHECK",
                httpCode = 200,
                // 只有真正解码验证过才记为成功；无法解析属于“未验证”，不得冒充通过
                success = qualityReport.verdict == QaVerdict.PASSED,
                message = qualityReport.reason
            )
            if (qualityReport.verdict == QaVerdict.FAILED) {
                // Only this attempt's own download is ours to remove.
                if (!localDemo) runCatching { localFile.delete() }
                throw VideoQualityException(qualityReport.reason)
            }

            val done = current.copy(
                status = ShotStatus.COMPLETED,
                progressPercent = 100,
                remoteVideoUrl = finalVideoUrl,
                localVideoPath = localFile.absolutePath,
                errorMessage = "",
                updatedAt = System.currentTimeMillis()
            )
            // Record into multi-version gacha takes pool
            val takeNoteParts = mutableListOf(
                "${config.providerType.shortBadge} · ${shot.scale.label}",
                "qaScore=${qualityReport.qaScore}",
                "qaVerdict=${qualityReport.verdict}",
                "costCny=${formatShotCostCny(config.providerType, billableSeconds)}",
                "durationSec=$billableSeconds"
            )
            promptContext?.globalSeed?.let { seedValue ->
                takeNoteParts += "seed=$seedValue"
            }
            val take = ShotTake(
                    id = "take_${UUID.randomUUID().toString().take(8)}",
                    shotId = shot.id,
                    projectId = project.id,
                    providerId = config.providerType.id,
                    modelName = config.modelName,
                    remoteVideoUrl = finalVideoUrl,
                    localVideoPath = localFile.absolutePath,
                    isSelected = true,
                    createdAt = System.currentTimeMillis(),
                    note = takeNoteParts.joinToString(" · ")
                ).toEntity()
            withContext(NonCancellable) {
                val saved = checkNotNull(dao.updateShotGeneration(done.toEntity(), take, persisted)) { "分镜已删除或素材已变更" }
                current = saved.toDomain()
                ownedDownloadedFile = null
                runCatching { BudgetLedgerCoordinator.clearAcceptedVideoTask(costLedgerFile, shot.id, current.remoteTaskId) }
            }

            logEvent(
                providerName = config.providerType.displayName,
                shotId = shotId,
                action = "COMPLETE",
                httpCode = 200,
                success = true,
                message = "已缓存成片 ${localFile.name} (${localFile.length() / 1024}KB) · 实际计费估算 ¥${formatShotCostCny(config.providerType, billableSeconds)}"
            )
            return current
        } catch (e: CancellationException) {
            ownedDownloadedFile?.let { runCatching { it.delete() } }
            withContext(NonCancellable) {
                when (current.status) {
                    ShotStatus.SUBMITTING -> restoreBeforeAcceptance()

                    ShotStatus.DOWNLOADING -> {
                        val fallbackStatus = if (current.remoteTaskId.isNotBlank()) {
                            ShotStatus.POLLING
                        } else {
                            ShotStatus.DRAFT
                        }
                        dao.updateShotGeneration(
                            current.copy(
                                status = fallbackStatus,
                                progressPercent = if (fallbackStatus == ShotStatus.POLLING) 90 else 0,
                                updatedAt = System.currentTimeMillis()
                            ).toEntity(), expected = persisted
                        )
                    }

                    else -> Unit
                }
            }
            throw e
        } catch (e: Exception) {
            ownedDownloadedFile?.let { runCatching { it.delete() } }
            throw e
        }
    }

    private suspend fun downloadMp4ToLocal(url: String, shotId: String, providerBase: String, onCreated: (File) -> Unit): File = withContext(Dispatchers.IO) {
        val parsedUrl = url.trim().toHttpUrlOrNull()
            ?: throw AdapterException(200, "视频下载地址无效: $url")
        if (!shotsDir.exists()) shotsDir.mkdirs()
        val safeShotId = shotId.trim().replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "shot" }
        val req = Request.Builder().url(parsedUrl).get().build()
        val call = downloadClient.mediaDownloads(providerBase).newCall(req)
        val dest = File.createTempFile("shot_${safeShotId}_", ".mp4", shotsDir)
        // Give the caller ownership before returning across a cancellable dispatcher boundary.
        onCreated(dest)
        try {
            call.readCancellable { resp ->
                if (!resp.isSuccessful) {
                    throw AdapterException(resp.code, "下载视频失败 HTTP ${resp.code}")
                }
                val body = resp.body ?: throw IllegalStateException("视频响应体为空")
                FileOutputStream(dest).use { out ->
                    body.copyBounded(out, VIDEO_LIMIT)
                }
            }
            if (!dest.exists() || dest.length() == 0L) {
                throw IllegalStateException("下载的视频文件为空")
            }
            dest
        } catch (t: Throwable) {
            runCatching { if (dest.exists()) dest.delete() }
            throw t
        }
    }

    private suspend fun logEvent(
        providerName: String,
        shotId: String,
        action: String,
        httpCode: Int,
        success: Boolean,
        message: String,
        rawSnippet: String = ""
    ) {
        dao.insertTaskLog(
            TaskLogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                providerName = providerName,
                shotId = shotId,
                action = action,
                httpCode = httpCode,
                success = success,
                message = redactSensitiveText(message),
                rawSnippet = redactSensitiveText(rawSnippet).take(500)
            ).toEntity()
        )
    }

    private fun formatShotCostCny(provider: VideoProviderType, billableDurationSeconds: Int): String {
        return String.format(
            java.util.Locale.US,
            "%.2f",
            shotCostCny(provider, billableDurationSeconds)
        )
    }

    /**
     * 费用按适配器真正发送的时长档位计算。
     * 调用方必须传入 [VideoModelAdapter.resolveRequestedDurationSeconds] 的结果，
     * 不能再用分镜原始时长估算。
     */
    private fun shotCostCny(provider: VideoProviderType, billableDurationSeconds: Int): Double {
        val pricePerSecond = when (provider) {
            VideoProviderType.LOCAL_DEMO -> 0.0
            VideoProviderType.WANX -> 0.24
            VideoProviderType.CUSTOM_REST -> 0.30
            VideoProviderType.SEEDANCE -> 0.36
            VideoProviderType.HAILUO -> 0.40
            VideoProviderType.KLING -> 0.48
            VideoProviderType.RUNWAY -> 0.56
        }
        return pricePerSecond * billableDurationSeconds.coerceAtLeast(1)
    }

    /**
     * @return 账本是否成功落账。失败时调用方必须保留预算预留，不得把已接单任务当作未消费。
     */
    private suspend fun recordActualCost(
        shot: StoryboardShot,
        config: VideoModelConfig,
        billableDurationSeconds: Int,
        action: String,
        attempt: Int,
        outcome: String,
        httpCode: Int = 0,
        taskId: String = "",
        errorMessage: String = "",
        reservationId: String = ""
    ): Boolean = withContext(NonCancellable) {
        val succeeded = outcome == "SUCCEEDED"
        val entry = ActualCostLedgerEntry(
            id = UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            shotId = shot.id,
            providerId = config.providerType.id,
            providerName = config.providerType.displayName,
            modelName = config.modelName,
            action = action,
            durationSeconds = billableDurationSeconds.coerceAtLeast(1),
            amountCny = if (succeeded) shotCostCny(config.providerType, billableDurationSeconds) else 0.0,
            attempt = attempt,
            outcome = outcome,
            httpCode = httpCode,
            taskId = taskId,
            errorMessage = sanitizeErrorMessage(errorMessage).take(240),
            costBasis = if (succeeded) "provider_rate_estimate" else "rejected_before_task_acceptance",
            stage = "VIDEO",
            projectId = shot.projectId,
            episodeId = shot.episodeId,
            reservationId = reservationId
        )
        val appended = costLedgerWriter.appendWithStatus(entry)
        if (!appended) {
            runCatching { logEvent(
                providerName = config.providerType.displayName,
                shotId = shot.id,
                action = "LEDGER_WRITE_FAILED",
                httpCode = 0,
                success = false,
                message = "账本写入失败"
            ) }
        }
        appended
    }

    internal fun isRateLimitOrTransientOverload(error: Throwable): Boolean {
        if (error is AdapterException) return error.httpCode == 429 || error.httpCode == 503
        val msg = error.message.orEmpty().lowercase()
        return msg.contains("429") ||
            msg.contains("503") ||
            msg.contains("rate limit") ||
            msg.contains("too many requests")
    }

    internal suspend fun <T> executeWithRateLimitRetry(
        providerName: String,
        shotId: String,
        action: String,
        maxRetries: Int = RATE_LIMIT_MAX_RETRIES,
        initialDelayMs: Long = RATE_LIMIT_INITIAL_DELAY_MS,
        beforeAttempt: suspend () -> Unit = {},
        onAttemptSuccess: suspend (attempt: Int, value: T) -> Unit = { _, _ -> },
        onAttemptFailure: suspend (attempt: Int, error: Exception) -> Unit = { _, _ -> },
        block: suspend () -> T
    ): T {
        var retryCount = 0
        var backoffMs = initialDelayMs
        while (true) {
            val attempt = retryCount + 1
            beforeAttempt()
            val value = try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (be: BudgetExceededException) {
                throw be
            } catch (err: Exception) {
                onAttemptFailure(attempt, err)
                if (retryCount >= maxRetries || !isRateLimitOrTransientOverload(err)) {
                    throw err
                }
                retryCount++
                val retryAfterMs = (err as? AdapterException)?.retryAfterMs
                val baseDelayMs = if (retryAfterMs != null && retryAfterMs > 0L) {
                    retryAfterMs.coerceIn(
                        HttpAdapterSupport.MIN_RETRY_AFTER_MS,
                        HttpAdapterSupport.MAX_RETRY_AFTER_MS
                    )
                } else {
                    backoffMs
                }
                val jitterMs = retryJitterProvider(baseDelayMs).coerceAtLeast(0L)
                val waitMs = baseDelayMs + jitterMs
                logEvent(
                    providerName = providerName,
                    shotId = shotId,
                    action = "RETRY_$action",
                    httpCode = (err as? AdapterException)?.httpCode ?: 429,
                    success = false,
                    message = "触发限流/过载退避重试(第${retryCount}/${maxRetries}次，等待${waitMs}ms): ${err.message?.take(120).orEmpty()}"
                )
                retryDelayAction(waitMs)
                backoffMs = (backoffMs * 2).coerceAtMost(RATE_LIMIT_MAX_DELAY_MS)
                continue
            }
            onAttemptSuccess(attempt, value)
            return value
        }
    }

    companion object {
        private const val MAX_REFERENCE_IMAGES = 4
        private const val MIN_MAX_CONCURRENCY = 1
        private const val MAX_MAX_CONCURRENCY = 3
        private const val DEFAULT_MAX_CONCURRENCY = 2
        private const val RATE_LIMIT_MAX_RETRIES = 2
        private const val RATE_LIMIT_INITIAL_DELAY_MS = 1_000L
        private const val RATE_LIMIT_MAX_DELAY_MS = 4_000L
        private const val RATE_LIMIT_JITTER_RATIO = 0.25
        private const val MIN_RATE_LIMIT_JITTER_MS = 50L
        private const val MAX_RATE_LIMIT_JITTER_MS = 1_000L
        internal const val MAX_POLL_ATTEMPTS = 120
        internal const val MIN_POLL_INTERVAL_MS = 800L
        internal const val MAX_POLL_INTERVAL_MS = 30_000L

        private val SYNC_TASK_ID = Regex("sync_[0-9]+")
        private const val REDACTED = "[REDACTED]"
        private val AUTH_HEADER_REGEX = Regex(
            """(?i)\b(Authorization|X-Api-Key|Api-Key|X-Auth-Token)\s*:\s*([^\r\n,;"]+)"""
        )
        private val BEARER_TOKEN_REGEX = Regex(
            """(?i)\b(Bearer)\s+([A-Za-z0-9._~+/:=-]{4,})"""
        )
        private val KEY_SCHEME_REGEX = Regex(
            """\b(Key)\s+([A-Za-z0-9._~+/:=-]{4,})"""
        )
        private val INLINE_SECRET_KV_REGEX = Regex(
            """(?i)\b((?:api[_-]?key|access[_-]?token|secret[_-]?key|auth[_-]?token|secret|token)\s*=\s*)([^\s&;,"'\]\)]+)"""
        )

        internal fun sanitizeErrorMessage(raw: String): String {
            if (raw.isEmpty()) return raw
            var sanitized = SecretRedactor.redact(raw)
            sanitized = AUTH_HEADER_REGEX.replace(sanitized) { match ->
                "${match.groupValues[1]}: $REDACTED"
            }
            sanitized = BEARER_TOKEN_REGEX.replace(sanitized) { match ->
                "${match.groupValues[1]} $REDACTED"
            }
            sanitized = KEY_SCHEME_REGEX.replace(sanitized) { match ->
                "${match.groupValues[1]} $REDACTED"
            }
            sanitized = INLINE_SECRET_KV_REGEX.replace(sanitized) { match ->
                "${match.groupValues[1]}$REDACTED"
            }
            return sanitized
        }
    }
}
