package com.huangguo.drama.work

import com.huangguo.drama.data.remote.classifyForWorker
import com.huangguo.drama.data.remote.isModerationRefusal as isRemoteModerationRefusal
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import com.huangguo.drama.comic.ComicLink
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import com.huangguo.drama.comic.ComicBibleStore
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.comic.ComicBatchCoordinator
import com.huangguo.drama.comic.ComicBatchJobMetadata
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicCheckpointException
import com.huangguo.drama.comic.comicRouteDigest
import com.huangguo.drama.comic.legacyComicRouteDigest
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.normalizeComicBatchId
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicRenderReferenceContext
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.comic.comicBatchFile
import com.huangguo.drama.comic.isUsable
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.MAX_BATCH_ADAPT_CONCURRENCY
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.data.remote.AdapterException
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.BatchCostContext
import com.huangguo.drama.data.CorruptedProjectLifecycleException
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.batchCostCny
import com.huangguo.drama.data.isProjectTrashed
import com.huangguo.drama.data.requireProductionAllowed
import com.huangguo.drama.data.estimateImageCallCostCny
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.Executor
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock


@Serializable
data class WorkerCheckpoint(
    val workName: String,
    val mode: String,
    val projectId: String = "",
    val episodeId: String = "",
    val episodeIds: List<String> = emptyList(),
    val completedEpisodeIds: List<String> = emptyList(),
    val currentIndex: Int = 0,
    val progressPercent: Int = 0,
    val lastStage: String = "",
    val paused: Boolean = false,
    val burnSubtitles: Boolean = true,
    val enableAutoLipSync: Boolean = false,
    val maxBudgetCny: Double = 0.0,
    val accumulatedCostCny: Double = 0.0,
    val targetShotCount: Int = 8,
    val maxConcurrency: Int = 1,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val transientFailureCount: Int = 0,
    val failedEpisodeMessages: Map<String, String> = emptyMap(),
    // Frozen before the first request billed by operation ID. A crash must never absorb
    // newly recorded charges into the pre-migration checkpoint balance.
    val carriedCostCny: Double? = null,
    val requestId: String = "",
    val assembly: String? = null,
    val comicManifestPath: String = "",
    // Persistent batch ledger identity (comic manifests and comic worker checkpoints share it).
    val batchId: String = "",
    val comicChapterCount: Int = 0,
    val pauseReason: String = "",
    val pauseRefillable: Boolean = false,
    val comicRouteDigest: String = "",
    val skippedModerationEpisodeIds: List<String> = emptyList(),
    val preferFallbackModel: Boolean = false
) {
    companion object {
        const val PAUSE_REASON_MANUAL = "manual"
        const val PAUSE_REASON_TIMEOUT = "timeout"
        const val PAUSE_REASON_BATCH_BUDGET = "batch_budget"
        const val PAUSE_REASON_HARD_BUDGET = "hard_budget"
        const val PAUSE_REASON_PRODUCTION_GUARD = "production_guard"
        const val PAUSE_REASON_COMIC_CHECKPOINT = "comic_checkpoint"
    }

    fun requiresBudgetRefill(): Boolean = false

    fun requireComicResumeBudget(cap: Double, spent: Double) {
        require(cap.isFinite() && cap >= 0.0 && spent.isFinite() && spent >= 0.0) {
            "漫画批次账本数据无效"
        }
    }

    fun toJobSpec(): BackgroundJobSpec = BackgroundJobSpec(
        mode = mode,
        episodeId = episodeId,
        projectId = projectId,
        episodeIds = episodeIds,
        burnSubtitles = burnSubtitles,
        assembly = assembly,
        enableAutoLipSync = enableAutoLipSync,
        maxBudgetCny = maxBudgetCny,
        targetShotCount = targetShotCount.coerceAtLeast(1),
        maxConcurrency = maxConcurrency,
        batchId = if (mode == BatchGenerationWorker.MODE_BATCH_COMIC && workName == "batch_comic_$projectId") ""
            else workName.substringAfterLast("_run_", "").takeIf { it.matches(Regex("[a-f0-9]{32}")) }.orEmpty(),
        legacyComicLedgerId = if (mode == BatchGenerationWorker.MODE_BATCH_COMIC && workName == "batch_comic_$projectId") batchId else "",
        comicManifestPath = comicManifestPath,
        comicRouteDigest = comicRouteDigest,
        preferFallbackModel = preferFallbackModel
    )

    fun remainingEpisodeIds(): List<String> {
        if (episodeIds.isEmpty()) return emptyList()
        val done = completedEpisodeIds.toSet() + skippedModerationEpisodeIds
        return episodeIds.filterNot { it in done }
    }
}

/**
 * 侧车断点检查点存储（`files/queue_checkpoints/<workName>.json`），
 * 支持长任务暂停、Android 15 5.5 小时安全超时续跑与进程重启后的断点恢复。
 */
internal fun atomicWriteUtf8(target: File, content: String) {
    val parent = target.parentFile
    if (parent != null && !parent.exists()) {
        parent.mkdirs()
    }
    val tmp = File(parent, "${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
    val bytes = content.toByteArray(Charsets.UTF_8)
    try {
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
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
        } catch (moveErr: Exception) {
            if (!tmp.renameTo(target)) {
                throw IOException("原子写入检查点失败，已中止以避免文件损坏：${target.name}", moveErr)
            }
        }
    } catch (e: Exception) {
        tmp.delete()
        throw e
    }
}

fun Data.comicBudget(manifestCap: Double): Double {
    val key = BatchGenerationWorker.KEY_MAX_BUDGET_CNY
    val requested = if (key in keyValueMap) getDouble(key, Double.NaN) else manifestCap
    require(manifestCap.isFinite() && manifestCap >= 0.0 && requested.isFinite() && requested >= 0.0) {
        "漫画批次预算无效"
    }
    return requested
}

class WorkerCheckpointStore(
    private val checkpointsDir: File,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    },
    private val workerId: String = ""
) {
    constructor(context: Context, workerId: String = "") : this(
        File((context.applicationContext ?: context).filesDir, CHECKPOINT_DIR_NAME), workerId = workerId
    )

    private val lock: ReentrantLock = lockForDir(checkpointsDir)

    fun checkpointFile(workName: String): File {
        val safeName = sanitizeWorkName(workName)
        return File(checkpointsDir, "$safeName.json")
    }

    private fun loadUnlocked(workName: String): WorkerCheckpoint? {
        val file = checkpointFile(workName)
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            json.decodeFromString<WorkerCheckpoint>(file.readText(Charsets.UTF_8)).takeIf { checkpoint ->
                checkpoint.workName == workName && checkpoint.maxBudgetCny.isFinite() && checkpoint.maxBudgetCny >= 0 &&
                    checkpoint.accumulatedCostCny.isFinite() && checkpoint.accumulatedCostCny >= 0 &&
                    checkpoint.carriedCostCny?.let { it.isFinite() && it >= 0 } != false
            }
        }.getOrNull()
    }

    private fun writeUnlocked(checkpoint: WorkerCheckpoint, previous: WorkerCheckpoint? = null): Pair<File, WorkerCheckpoint> {
        if (!checkpointsDir.exists()) {
            checkpointsDir.mkdirs()
        }
        val target = checkpointFile(checkpoint.workName)
        val stamped = checkpoint.copy(updatedAtMs = maxOf(System.currentTimeMillis(), (previous?.updatedAtMs ?: 0L) + 1))
        val payload = json.encodeToString(stamped)
        atomicWriteUtf8(target, payload)
        return target to stamped
    }

    fun save(checkpoint: WorkerCheckpoint): File = lock.withLock {
        val previous = loadUnlocked(checkpoint.workName)
        check(previous != null || !checkpointFile(checkpoint.workName).exists()) { "断点损坏，无法安全覆盖" }
        writeUnlocked(checkpoint, previous).first
    }

    fun load(workName: String): WorkerCheckpoint? = lock.withLock {
        loadUnlocked(workName)
    }

    /** Resolve both new run-scoped checkpoints and the older project-scoped checkpoint. */
    fun comicCheckpoint(file: File, meta: ComicBatchJobMetadata): WorkerCheckpoint? = lock.withLock {
        val id = requireNotNull(normalizeComicBatchId(meta.batchId))
        val spec = BackgroundJobSpec(BatchGenerationWorker.MODE_BATCH_COMIC, projectId = meta.projectId, batchId = id)
        for (name in listOf(spec.workName, spec.uniqueWorkName)) {
            val cp = loadUnlocked(name)
            check(cp != null || !checkpointFile(name).exists()) { "漫画队列断点损坏，无法核实累计费用" }
            if (cp == null) continue
            if (cp.mode != spec.mode || cp.projectId != meta.projectId ||
                File(cp.comicManifestPath).canonicalFile != file.canonicalFile ||
                (cp.batchId.isNotBlank() && normalizeComicBatchId(cp.batchId) != id)) {
                check(name != spec.workName) { "漫画断点与批次身份不符" }
                continue
            }
            return@withLock cp
        }
        null
    }

    fun removeCompletedComicCheckpoint(expected: WorkerCheckpoint) = lock.withLock {
        if (expected.mode == BatchGenerationWorker.MODE_BATCH_COMIC && loadUnlocked(expected.workName) == expected) {
            checkpointFile(expected.workName).delete()
        } else false
    }

    /**
     * 原子读-改-写断点检查点；在目录级互斥锁下执行，防止后台进度回写覆盖外部并发写入的 `paused = true` 标志。
     */
    fun update(
        workName: String,
        transform: (current: WorkerCheckpoint?) -> WorkerCheckpoint?
    ): WorkerCheckpoint? = lock.withLock {
        val existing = loadUnlocked(workName)
        check(existing != null || !checkpointFile(workName).exists()) { "断点损坏，无法安全覆盖" }
        val updated = transform(existing) ?: return@withLock null
        val owner = existing?.requestId.orEmpty()
        check(workerId.isEmpty() || owner.isEmpty() || owner == workerId) { "断点已交给其他任务" }
        val normalized = updated.copy(workName = workName, requestId = workerId.ifEmpty { owner })
        writeUnlocked(normalized, existing).second
    }

    // Non-comic jobs can acknowledge enqueue immediately. Comics must first verify the model routes and ledger.
    fun confirmResume(workName: String, version: Long, budget: Double, requestId: String = workerId): WorkerCheckpoint? = lock.withLock {
        require(budget.isFinite() && budget >= 0.0)
        val current = loadUnlocked(workName) ?: return@withLock null
        if (current.mode == BatchGenerationWorker.MODE_BATCH_COMIC) return@withLock null
        if (current.updatedAtMs != version) return@withLock current.takeIf {
            requestId.isNotEmpty() && it.requestId == requestId && !it.paused
        }
        writeUnlocked(current.copy(maxBudgetCny = budget, paused = false,
            pauseReason = "", pauseRefillable = false,
            requestId = requestId, lastStage = "准备从断点恢复执行"), current).second
    }

    /** Always take the manifest lock before the queue lock, including during foreground admission. */
    fun admitComicWork(
        file: File, meta: ComicBatchJobMetadata, name: String, version: Long, cap: Double,
        recorded: Double, queuedRoutes: String, liveRoutes: String,
        legacyRoutes: String,
        preferFallbackModel: Boolean = false,
        loadChapter: ((String) -> ComicChapter?)? = null
    ): Pair<ComicBatchJobMetadata, Double> = synchronized(ComicBatchCoordinator) {
        lock.withLock {
            check(workerId.isNotBlank())
            val current = comicCheckpoint(file, meta)
            check(current == loadUnlocked(name) && (current != null || !checkpointFile(name).exists())) {
                "漫画队列断点与任务不匹配"
            }
            val scoped = BackgroundJobSpec(BatchGenerationWorker.MODE_BATCH_COMIC, projectId = meta.projectId, batchId = meta.batchId)
            check(name == scoped.workName || name == scoped.uniqueWorkName) { "漫画任务名称与批次不匹配" }
            val retry = current != null && current.requestId == workerId && !current.paused
            check(when {
                version >= 0 -> current?.updatedAtMs == version || retry
                else -> current == null || retry || (!current.paused && current.requestId.isBlank())
            }) { "漫画队列断点已变化，请重新核对任务" }
            val savedRoutes = current?.comicRouteDigest.orEmpty()
            // WorkManager keeps the original input even after this request migrates its checkpoint.
            val routes = if (retry && savedRoutes.isNotBlank()) savedRoutes else queuedRoutes.ifBlank { savedRoutes }
            check((routes.isBlank() && !preferFallbackModel) || routes == liveRoutes || routes == legacyRoutes) {
                "无法确认漫画模型与入队时一致，请从漫画创建页重新核对模型后续跑"
            }
            val balance = current?.carriedCostCny ?: ((current?.accumulatedCostCny ?: 0.0) - recorded).coerceAtLeast(0.0)
            val admission = ComicBatchCoordinator.admitBudget(file, meta, cap, recorded, balance, loadChapter) { spent ->
                current?.requireComicResumeBudget(cap, spent)
            }
            val base = current ?: WorkerCheckpoint(name, scoped.mode, projectId = meta.projectId)
            writeUnlocked(base.copy(requestId = workerId, batchId = meta.batchId, comicManifestPath = file.canonicalPath,
                comicRouteDigest = liveRoutes, comicChapterCount = meta.chapters.size,
                preferFallbackModel = preferFallbackModel,
                carriedCostCny = admission.second, accumulatedCostCny = admission.second + recorded, maxBudgetCny = cap,
                paused = false, pauseReason = "", pauseRefillable = false,
                lastStage = if (retry) base.lastStage else "准备执行漫画批次"), current)
            admission
        }
    }

    /** Android 15 can exhaust its quota before runGeneration even starts. */
    fun pauseComicOnTimeout(name: String, spec: BackgroundJobSpec?, version: Long): WorkerCheckpoint? = lock.withLock {
        val current = loadUnlocked(name)
        if (current == null && (version >= 0 || checkpointFile(name).exists() || spec == null)) return@withLock null
        if (current != null) {
            if (current.mode != BatchGenerationWorker.MODE_BATCH_COMIC) return@withLock null
            if (current.paused) return@withLock current
            if (current.requestId != workerId && current.updatedAtMs != version) return@withLock null
        } else if (spec?.mode != BatchGenerationWorker.MODE_BATCH_COMIC || spec.workName != name) return@withLock null
        val base = current ?: checkNotNull(spec).let {
            val chapterCount = it.comicManifestPath.trim().takeIf { path -> path.isNotEmpty() }?.let { path ->
                runCatching { ComicBatchCoordinator.readJobPayload(File(path))?.chapters?.size }.getOrNull()
            } ?: 0
            WorkerCheckpoint(name, it.mode, projectId = it.projectId, maxBudgetCny = it.maxBudgetCny,
                batchId = it.ledgerId, comicManifestPath = it.comicManifestPath, comicRouteDigest = it.comicRouteDigest,
                comicChapterCount = chapterCount)
        }
        writeUnlocked(base.copy(paused = true, pauseReason = WorkerCheckpoint.PAUSE_REASON_TIMEOUT,
            preferFallbackModel = base.preferFallbackModel || spec?.preferFallbackModel == true,
            comicRouteDigest = spec?.takeIf { it.preferFallbackModel }?.comicRouteDigest ?: base.comicRouteDigest,
            pauseRefillable = false, lastStage = "后台运行时间已用完，请打开应用从断点恢复"), current).second
    }

    fun markPaused(workName: String, paused: Boolean = true): WorkerCheckpoint? = update(workName) { existing ->
        existing?.copy(
            paused = paused,
            lastStage = if (paused) "已手动暂停并保存断点" else "准备从断点恢复执行",
            updatedAtMs = System.currentTimeMillis(),
            transientFailureCount = if (paused) existing.transientFailureCount else 0,
            pauseReason = if (paused) WorkerCheckpoint.PAUSE_REASON_MANUAL else "",
            pauseRefillable = false
        )
    }

    fun delete(workName: String): Boolean = lock.withLock {
        val file = checkpointFile(workName)
        !file.exists() || file.delete()
    }

    fun deleteIfNotPaused(workName: String, requireOwner: String = workerId): Boolean = lock.withLock {
        val existing = loadUnlocked(workName)
        val file = checkpointFile(workName)
        if (requireOwner.isNotEmpty() && existing != null && existing.requestId != requireOwner) return@withLock false
        if (existing?.paused == true || (existing == null && file.exists())) return@withLock false
        !file.exists() || file.delete()
    }

    fun listAll(): List<WorkerCheckpoint> = lock.withLock {
        if (!checkpointsDir.exists() || !checkpointsDir.isDirectory) return@withLock emptyList()
        checkpointsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            .orEmpty()
            .mapNotNull { file ->
                runCatching {
                    val name = json.decodeFromString<WorkerCheckpoint>(file.readText(Charsets.UTF_8)).workName
                    if (checkpointFile(name) == file) loadUnlocked(name) else null
                }.getOrNull()
            }
            .sortedByDescending { it.updatedAtMs }
    }

    companion object {

        const val CHECKPOINT_DIR_NAME = "queue_checkpoints"
        private val dirLocks = ConcurrentHashMap<String, ReentrantLock>()

        private fun lockForDir(dir: File): ReentrantLock {
            val key = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
            return dirLocks.computeIfAbsent(key) { ReentrantLock() }
        }

        internal fun sanitizeWorkName(workName: String): String {
            val cleaned = workName.trim()
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('_')
            return cleaned.ifEmpty { "unnamed_work" }
        }
    }
}
