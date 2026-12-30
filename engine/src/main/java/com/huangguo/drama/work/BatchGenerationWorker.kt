package com.huangguo.drama.work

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
import com.huangguo.drama.HuangguoApp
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
    val comicRouteDigest: String = ""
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
        batchId = if (mode == BatchGenerationWorker.MODE_BATCH_COMIC && workName == "batch_comic_$projectId") ""
            else workName.substringAfterLast("_run_", "").takeIf { it.matches(Regex("[a-f0-9]{32}")) }.orEmpty(),
        legacyComicLedgerId = if (mode == BatchGenerationWorker.MODE_BATCH_COMIC && workName == "batch_comic_$projectId") batchId else "",
        comicManifestPath = comicManifestPath,
        comicRouteDigest = comicRouteDigest
    )

    fun remainingEpisodeIds(): List<String> {
        if (episodeIds.isEmpty()) return emptyList()
        val done = completedEpisodeIds.toSet()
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
            check(routes.isBlank() || routes == liveRoutes || routes == legacyRoutes) {
                "无法确认漫画模型与入队时一致，请从漫画创建页重新核对模型后续跑"
            }
            val balance = current?.carriedCostCny ?: ((current?.accumulatedCostCny ?: 0.0) - recorded).coerceAtLeast(0.0)
            val admission = ComicBatchCoordinator.admitBudget(file, meta, cap, recorded, balance, loadChapter) { spent ->
                current?.requireComicResumeBudget(cap, spent)
            }
            val base = current ?: WorkerCheckpoint(name, scoped.mode, projectId = meta.projectId)
            writeUnlocked(base.copy(requestId = workerId, batchId = meta.batchId, comicManifestPath = file.canonicalPath,
                comicRouteDigest = liveRoutes, comicChapterCount = meta.chapters.size,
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

@Serializable
internal data class EpisodeListManifest(
    val workName: String,
    val episodeIds: List<String>,
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * 大批量任务（如 500+ 章节 ID）的外置清单存储（`files/queue_manifests/<workName>_episodes.json`），
 * 避免 WorkManager `Data` 超过 10 KB 序列化上限抛出 `IllegalStateException`。
 */
class WorkerPayloadManifestStore(
    private val manifestsDir: File,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
) {
    constructor(context: Context) : this(File((context.applicationContext ?: context).filesDir, MANIFEST_DIR_NAME))

    private val lock: ReentrantLock = lockForDir(manifestsDir)

    fun manifestFile(workName: String): File {
        val safeName = WorkerCheckpointStore.sanitizeWorkName(workName)
        return File(manifestsDir, "${safeName}_episodes.json")
    }

    internal fun newManifestFile(workName: String): File {
        val safeName = WorkerCheckpointStore.sanitizeWorkName(workName)
        val nonce = UUID.randomUUID().toString().take(8)
        return File(manifestsDir, "${safeName}_${nonce}_episodes.json")
    }

    private fun deleteUnlocked(workName: String): Boolean {
        val safeName = WorkerCheckpointStore.sanitizeWorkName(workName)
        val legacyFile = manifestFile(workName)
        var allDeleted = !legacyFile.exists() || legacyFile.delete()
        val prefix = "${safeName}_"
        manifestsDir.listFiles { file ->
            file.isFile && file.name.startsWith(prefix) && file.name.endsWith("_episodes.json") &&
                file.name.removePrefix(prefix).removeSuffix("_episodes.json").matches(Regex("[0-9a-f]{8}"))
        }?.forEach { file ->
            if (!file.delete()) {
                allDeleted = false
            }
        }
        return allDeleted
    }

    fun writeEpisodeIds(
        workName: String,
        episodeIds: List<String>,
        replaceExisting: Boolean = false
    ): File = lock.withLock {
        if (!manifestsDir.exists()) {
            manifestsDir.mkdirs()
        }
        if (replaceExisting) {
            deleteUnlocked(workName)
        }
        val cleaned = episodeIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        var target = newManifestFile(workName)
        while (target.exists()) {
            target = newManifestFile(workName)
        }
        val payload = json.encodeToString(
            EpisodeListManifest(
                workName = workName,
                episodeIds = cleaned,
                createdAtMs = System.currentTimeMillis()
            )
        )
        atomicWriteUtf8(target, payload)
        target
    }

    fun readEpisodeIds(manifestRef: String?): List<String> = lock.withLock {
        readEpisodeIdsFromPath(manifestRef, manifestsDir, json)
    }

    fun delete(workName: String): Boolean = lock.withLock {
        deleteUnlocked(workName)
    }

    fun pruneOrphanedManifests(
        maxAgeMs: Long = DEFAULT_ORPHAN_MANIFEST_MAX_AGE_MS,
        nowMs: Long = System.currentTimeMillis(),
        protectedManifestRefs: Set<String> = emptySet()
    ): Int = lock.withLock {
        if (!manifestsDir.exists() || !manifestsDir.isDirectory) return@withLock 0
        val safeMaxAgeMs = maxAgeMs.coerceAtLeast(0L)
        val cutoffMs = nowMs - safeMaxAgeMs
        val protectedPaths = protectedManifestRefs.mapNotNull { raw ->
            raw.trim().takeIf { it.isNotEmpty() }?.let { path ->
                runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath }
            }
        }.toSet()
        var deletedCount = 0
        manifestsDir.listFiles { file ->
            file.isFile && file.name.endsWith("_episodes.json")
        }?.forEach { file ->
            val canonicalPath = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            if (canonicalPath in protectedPaths) return@forEach
            val createdAtMs = runCatching {
                json.decodeFromString<EpisodeListManifest>(file.readText(Charsets.UTF_8)).createdAtMs
            }.getOrNull()
            val lastMod = file.lastModified()
            val fileTimestampMs = when {
                createdAtMs != null && lastMod > 0L -> minOf(createdAtMs, lastMod)
                createdAtMs != null -> createdAtMs
                else -> lastMod
            }
            if (fileTimestampMs <= cutoffMs && file.delete()) {
                deletedCount++
            }
        }
        deletedCount
    }

    companion object {
        const val MANIFEST_DIR_NAME = "queue_manifests"
        internal const val OFFLOAD_ITEM_THRESHOLD = 100
        internal const val OFFLOAD_BYTE_THRESHOLD = 4 * 1024
        internal const val DEFAULT_ORPHAN_MANIFEST_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L
        private val dirLocks = ConcurrentHashMap<String, ReentrantLock>()
        private val defaultJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private fun lockForDir(dir: File): ReentrantLock {
            val key = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
            return dirLocks.computeIfAbsent(key) { ReentrantLock() }
        }

        internal fun shouldOffloadEpisodeIds(episodeIds: List<String>): Boolean {
            if (episodeIds.isEmpty()) return false
            if (episodeIds.size > OFFLOAD_ITEM_THRESHOLD) return true
            var approxBytes = 0
            for (id in episodeIds) {
                approxBytes += id.toByteArray(Charsets.UTF_8).size + 1
                if (approxBytes > OFFLOAD_BYTE_THRESHOLD) return true
            }
            return false
        }

        internal fun readEpisodeIdsFromPath(
            manifestRef: String?,
            fallbackDir: File? = null,
            json: Json = defaultJson,
            expectedWorkName: String? = null
        ): List<String> {
            val raw = manifestRef?.trim().orEmpty()
            if (raw.isEmpty()) return emptyList()
            val candidate = File(raw)
            val file = when {
                candidate.isFile -> candidate
                fallbackDir != null -> File(fallbackDir, candidate.name)
                else -> candidate
            }
            if (!file.exists() || !file.isFile) return emptyList()
            return runCatching {
                json.decodeFromString<EpisodeListManifest>(file.readText(Charsets.UTF_8))
                    .also { require(expectedWorkName.isNullOrBlank() || it.workName == expectedWorkName) }
                    .episodeIds
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
            }.getOrDefault(emptyList())
        }

        fun deleteManifestAtPath(manifestRef: String?): Boolean {
            val raw = manifestRef?.trim().orEmpty()
            if (raw.isEmpty()) return false
            val file = File(raw)
            return !file.exists() || file.delete()
        }
    }
}

class ForegroundUpdateThrottle(
    private val minIntervalMs: Long = BatchGenerationWorker.FOREGROUND_UPDATE_MIN_INTERVAL_MS,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private var lastDispatchedAtMs: Long = Long.MIN_VALUE
    private var lastTitle: String? = null
    private var lastPercent: Int = -1

    fun shouldUpdate(title: String, progressPercent: Int, force: Boolean = false): Boolean {
        return synchronized(lock) {
            val clampedPercent = progressPercent.coerceIn(0, 100)
            val normalizedTitle = title.trim()
            val nowMs = nowProvider()

            if (force || lastDispatchedAtMs == Long.MIN_VALUE) {
                lastDispatchedAtMs = nowMs
                lastTitle = normalizedTitle
                lastPercent = clampedPercent
                return@synchronized true
            }

            val unchanged = normalizedTitle == lastTitle && clampedPercent == lastPercent
            if (unchanged) {
                return@synchronized false
            }

            val elapsed = nowMs - lastDispatchedAtMs
            if (elapsed >= minIntervalMs || clampedPercent == 100) {
                lastDispatchedAtMs = nowMs
                lastTitle = normalizedTitle
                lastPercent = clampedPercent
                return@synchronized true
            }
            false
        }
    }
}

class BatchGenerationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    @Volatile private var comicTarget: ComicLink? = null
    private val foregroundThrottle = ForegroundUpdateThrottle(FOREGROUND_UPDATE_MIN_INTERVAL_MS)

    private fun resolveCurrentNotificationKey(mode: String?): String {
        val explicitWorkName = inputData.getString(KEY_WORK_NAME)?.trim().orEmpty()
        if (explicitWorkName.isNotEmpty()) return explicitWorkName
        val projectId = inputData.getString(KEY_PROJECT_ID)?.trim().orEmpty()
        val episodeId = inputData.getString(KEY_EPISODE_ID)?.trim().orEmpty()
        return when {
            projectId.isNotEmpty() -> "${mode.orEmpty()}_$projectId"
            episodeId.isNotEmpty() -> "${mode.orEmpty()}_$episodeId"
            else -> id.toString()
        }
    }

    private fun buildForegroundInfo(
        title: String,
        progressPercent: Int,
        mode: String? = resolveWorkMode(inputData.getString(KEY_MODE))
    ): ForegroundInfo {
        val clampedProgress = progressPercent.coerceIn(0, 100)
        val safeTitle = title.trim().ifEmpty { defaultNotificationTitleForMode(mode) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager =
                applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (notificationManager != null) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "漫画后台任务",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "显示章节改编和漫画批量生成进度"
                    setShowBadge(false)
                }
                notificationManager.createNotificationChannel(channel)
            }
        }
        val cancelPendingIntent = runCatching {
            WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        }.getOrNull()
        val notificationBuilder = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(safeTitle)
            .setContentText("当前进度：$clampedProgress%")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, clampedProgress, clampedProgress <= 0)
        comicTarget?.let { target ->
            val intent = Intent(Intent.ACTION_VIEW, target.uri())
                .setClassName(applicationContext, "com.huangguo.drama.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            notificationBuilder.setContentIntent(PendingIntent.getActivity(applicationContext, id.hashCode(), intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        if (cancelPendingIntent != null) {
            notificationBuilder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "取消任务",
                cancelPendingIntent
            )
        }
        val notification = notificationBuilder.build()

        val notificationId = resolveNotificationId(resolveCurrentNotificationKey(mode))
        val fgsType = resolveForegroundServiceType(mode, Build.VERSION.SDK_INT)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && fgsType != 0) {
            ForegroundInfo(notificationId, notification, fgsType)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val mode = resolveWorkMode(inputData.getString(KEY_MODE))
        return buildForegroundInfo(
            title = defaultNotificationTitleForMode(mode),
            progressPercent = 0,
            mode = mode
        )
    }

    internal suspend fun tryPromoteForeground(
        title: String,
        progressPercent: Int,
        mode: String? = resolveWorkMode(inputData.getString(KEY_MODE)),
        force: Boolean = false
    ) {
        val clampedProgress = progressPercent.coerceIn(0, 100)
        val safeTitle = title.trim().ifEmpty { defaultNotificationTitleForMode(mode) }
        if (!foregroundThrottle.shouldUpdate(safeTitle, clampedProgress, force = force)) {
            return
        }
        val result = runCatching {
            setForeground(buildForegroundInfo(safeTitle, clampedProgress, mode))
        }
        val err = result.exceptionOrNull()
        if (err is CancellationException) {
            throw err
        }
        if (err != null) {
            android.util.Log.w("BatchGenerationWorker", "tryPromoteForeground failed: ${err.message}", err)
        }
    }

    override suspend fun doWork(): Result = try {
        runWithTimeBudget()
    } catch (cancelled: CancellationException) {
        // Notification cancellations bypass the queue UI. A stop due to constraints keeps the checkpoint.
        BatchGenerationScheduler.cleanupIfCancelled(applicationContext, id, tags)
        throw cancelled
    }

    private suspend fun runWithTimeBudget(): Result {
        val mode = resolveWorkMode(inputData.getString(KEY_MODE)) ?: return runGeneration()
        val type = resolveForegroundServiceType(mode)
        val result = ForegroundTimeBudget.shared.runWithinBudget(applicationContext, type) { runGeneration() }
        run {
            val name = inputData.getString(KEY_WORK_NAME) ?: BackgroundJobSpec.fromTags(tags)?.workName
                ?: return result ?: Result.retry()
            val store = WorkerCheckpointStore(applicationContext, id.toString())
            if (result != null && (isWorkSuccess(result) || isWorkFailure(result) ||
                    store.load(name)?.lastStage != STAGE_TIMEOUT_CHECKPOINT)) {
                if (isWorkSuccess(result)) store.deleteIfNotPaused(name)
                return result
            }
            val spec = BackgroundJobSpec.fromTags(tags)
            if (mode == MODE_BATCH_COMIC) {
                val checkpoint = store.pauseComicOnTimeout(name, spec, inputData.getLong(KEY_RESUME_VERSION, -1L))
                    ?: return Result.failure(workDataOf(KEY_WORK_NAME to name, KEY_ERROR_MESSAGE to "漫画断点已变化，无法记录超时"))
                return Result.success(workDataOf(KEY_WORK_NAME to name, KEY_STAGE to STAGE_PAUSED,
                    KEY_PROGRESS_PERCENT to checkpoint.progressPercent))
            }
            if (spec == null && store.load(name) == null) {
                return Result.failure(workDataOf(KEY_WORK_NAME to name, KEY_ERROR_MESSAGE to "超时后无法还原任务范围"))
            }
            val checkpoint = store.update(name) { current ->
                if (current?.paused == true) return@update current
                val base = current ?: WorkerCheckpoint(workName = name, mode = mode)
                base.copy(
                    projectId = spec?.projectId ?: base.projectId,
                    episodeId = spec?.episodeId ?: base.episodeId,
                    episodeIds = base.episodeIds.ifEmpty { spec?.episodeIds.orEmpty() },
                    burnSubtitles = spec?.burnSubtitles ?: base.burnSubtitles,
                    assembly = spec?.assembly ?: base.assembly,
                    enableAutoLipSync = spec?.enableAutoLipSync ?: base.enableAutoLipSync,
                    maxBudgetCny = spec?.maxBudgetCny ?: base.maxBudgetCny,
                    targetShotCount = spec?.targetShotCount ?: base.targetShotCount,
                    comicManifestPath = base.comicManifestPath.ifEmpty { spec?.comicManifestPath.orEmpty() },
                    comicRouteDigest = spec?.comicRouteDigest ?: base.comicRouteDigest,
                    batchId = base.batchId.ifBlank { spec?.ledgerId.orEmpty() },
                    // 运行时间用完属于让出，不是有效进展：保留既有失败计数，
                    // 否则持续失败的任务会在每次让出后重新获得完整重试额度。
                    paused = true,
                    pauseReason = WorkerCheckpoint.PAUSE_REASON_TIMEOUT,
                    pauseRefillable = false,
                    transientFailureCount = base.transientFailureCount.coerceAtLeast(0),
                    lastStage = "后台运行时间已用完，请打开应用从断点恢复"
                )
            }
            return Result.success(workDataOf(KEY_WORK_NAME to name, KEY_STAGE to STAGE_PAUSED,
                KEY_PROGRESS_PERCENT to (checkpoint?.progressPercent ?: 0)))
        }
    }

    private suspend fun runGeneration(): Result {
        val startedAtMs = System.currentTimeMillis()

        val mode = resolveWorkMode(inputData.getString(KEY_MODE))
            ?: return Result.failure(
                workDataOf(
                    KEY_EPISODE_ID to inputData.getString(KEY_EPISODE_ID)?.trim().orEmpty(),
                    KEY_PROJECT_ID to inputData.getString(KEY_PROJECT_ID)?.trim().orEmpty(),
                    KEY_ERROR_MESSAGE to "invalid_work_mode"
                )
            )

        val repository = (applicationContext as? HuangguoApp)?.getRepositoryOrNull()
            ?: return Result.failure(
                workDataOf(
                    KEY_EPISODE_ID to inputData.getString(KEY_EPISODE_ID)?.trim().orEmpty(),
                    KEY_PROJECT_ID to inputData.getString(KEY_PROJECT_ID)?.trim().orEmpty(),
                    KEY_ERROR_MESSAGE to "app_not_initialized"
                )
            )

        // An episode-only payload has no project tag. Check the actual owner before
        // consuming a resume token or starting work.
        val rawEpisodeId = inputData.getString(KEY_EPISODE_ID)?.trim().orEmpty()
        val rawProjectId = inputData.getString(KEY_PROJECT_ID)?.trim().orEmpty()
        val trashedOwner = try {
            trashedWorkOwner(repository, rawProjectId, rawEpisodeId)
        } catch (e: CorruptedProjectLifecycleException) {
            return Result.failure(
                workDataOf(
                    KEY_PROJECT_ID to rawProjectId,
                    KEY_EPISODE_ID to rawEpisodeId,
                    KEY_ERROR_CATEGORY to ERROR_CATEGORY_INVALID_INPUT,
                    KEY_ERROR_MESSAGE to (e.message ?: "项目生命周期文件已损坏，已阻止继续生产")
                )
            )
        }
        trashedOwner?.let { owner ->
            return Result.failure(workDataOf(KEY_PROJECT_ID to owner, KEY_EPISODE_ID to rawEpisodeId,
                KEY_ERROR_MESSAGE to "项目已移入回收站，请恢复后手动继续生产"))
        }

        val checkpointStore = WorkerCheckpointStore(applicationContext, id.toString())
        val manifestDir = File(
            (applicationContext.applicationContext ?: applicationContext).filesDir,
            WorkerPayloadManifestStore.MANIFEST_DIR_NAME
        )
        val targetEpisodeIds = resolveEpisodeIds(inputData, manifestDir)
        val maxBudgetCny = inputData.getDouble(KEY_MAX_BUDGET_CNY, 0.0)
        if (!maxBudgetCny.isFinite() || maxBudgetCny < 0.0) {
            return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "批次预算无效"))
        }
        val targetShotCount = inputData.getInt(KEY_TARGET_SHOT_COUNT, 8).coerceAtLeast(1)
        val maxConcurrency = inputData.getInt(KEY_MAX_CONCURRENCY, 1).coerceIn(1, MAX_BATCH_ADAPT_CONCURRENCY)
        val workName = inputData.getString(KEY_WORK_NAME)?.trim()?.takeIf { it.isNotEmpty() }
            ?: BackgroundJobSpec(
                mode = mode,
                episodeId = rawEpisodeId,
                projectId = rawProjectId,
                episodeIds = targetEpisodeIds,
                maxBudgetCny = maxBudgetCny,
                targetShotCount = targetShotCount,
                maxConcurrency = maxConcurrency
            ).workName

        val resumeVersion = inputData.getLong(KEY_RESUME_VERSION, -1L)
        val beforeResume = checkpointStore.load(workName)
        if (beforeResume == null && (resumeVersion >= 0L || checkpointStore.checkpointFile(workName).exists())) {
            return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "断点丢失或损坏，无法确认已完成章节和费用"))
        }
        val manifestRef = inputData.getString(KEY_EPISODE_IDS_MANIFEST)?.trim().orEmpty()
        if (!BackgroundJobSpec.matchesScope(tags, targetEpisodeIds) ||
            (manifestRef.isNotEmpty() && targetEpisodeIds.isEmpty())) {
            return Result.failure(workDataOf(KEY_PROJECT_ID to rawProjectId, KEY_WORK_NAME to workName,
                KEY_ERROR_MESSAGE to "章节清单丢失、损坏或与入队范围不符，请检查断点"))
        }
        val pendingComicResume = mode == MODE_BATCH_COMIC && resumeVersion >= 0L && beforeResume?.updatedAtMs == resumeVersion
        val existingCheckpoint = if (resumeVersion >= 0L && mode != MODE_BATCH_COMIC) {
            checkpointStore.confirmResume(workName, resumeVersion, maxBudgetCny)
                ?: checkpointStore.load(workName)?.takeIf { it.paused }
                ?: return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "恢复断点已丢失或已由其他请求接管"))
        } else beforeResume
        if (!pendingComicResume && existingCheckpoint != null && !existingCheckpoint.paused && existingCheckpoint.requestId.isNotEmpty() &&
            existingCheckpoint.requestId != id.toString()) {
            return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "断点已交给其他任务"))
        }
        if (!pendingComicResume && existingCheckpoint?.paused == true) {
            return Result.success(
                workDataOf(
                    KEY_PROJECT_ID to rawProjectId,
                    KEY_EPISODE_ID to rawEpisodeId,
                    KEY_WORK_NAME to workName,
                    KEY_STAGE to STAGE_PAUSED,
                    KEY_PROGRESS_PERCENT to existingCheckpoint.progressPercent
                )
            )
        }

        val loadAdapted: suspend () -> Set<String> = { repository.dao.getAdaptedEpisodeIds(rawProjectId).toHashSet() }
        val resolvedEpisodeIds = if (mode == MODE_BATCH_ADAPT_CHAPTERS) {
            val requested = try {
                val available = repository.dao.getEpisodeSummaries(rawProjectId).sortedBy { it.episodeNumber }.map { it.id }
                if (mode == MODE_BATCH_ADAPT_CHAPTERS && available.isEmpty() && targetEpisodeIds.isEmpty() &&
                    existingCheckpoint == null && repository.dao.getProject(rawProjectId) != null) {
                    return Result.success(workDataOf(KEY_PROJECT_ID to rawProjectId, KEY_STAGE to STAGE_COMPLETED,
                        KEY_PROGRESS_PERCENT to 100, KEY_OK_COUNT to 0))
                }
                val scope = resolveProjectScope(rawProjectId, mode, targetEpisodeIds, existingCheckpoint) { available }
                if (scope == null && existingCheckpoint?.projectId == rawProjectId && existingCheckpoint.mode == mode) {
                    // Deleted or moved chapters also invalidate the saved progress when the scope is rejected.
                    revalidateCompleted(checkpointStore, workName, loadAdapted())
                }
                scope?.let { selected ->
                    // Keep the saved scope intact. Only change execution order for serial batches.
                    if (maxConcurrency > 1) selected else {
                        val selectedIds = selected.toHashSet()
                        available.filter { it in selectedIds }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "无法读取项目章节范围"))
            } ?: return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "章节范围为空、已变化或不属于当前项目"))
            // Persist the resolved selection before the first paid call or a possible timeout.
            val checkpoint = checkpointStore.update(workName) { current ->
                val savedScope = targetEpisodeIds.ifEmpty { current?.episodeIds.orEmpty() }.ifEmpty { requested }
                current?.copy(episodeIds = savedScope) ?: WorkerCheckpoint(workName, mode, projectId = rawProjectId,
                    episodeIds = savedScope,
                    maxBudgetCny = maxBudgetCny, targetShotCount = targetShotCount)
            }
            if (checkpoint == null) return Result.retry()
            if (checkpoint.paused) {
                return Result.success(
                    workDataOf(
                        KEY_PROJECT_ID to rawProjectId,
                        KEY_EPISODE_ID to rawEpisodeId,
                        KEY_WORK_NAME to workName,
                        KEY_STAGE to STAGE_PAUSED,
                        KEY_PROGRESS_PERCENT to checkpoint.progressPercent
                    )
                )
            }
            requested
        } else emptyList()
        if (mode == MODE_BATCH_COMIC) {
            val cleanProjectId = rawProjectId.takeIf { it.isNotEmpty() }
                ?: return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "missing_project_id"))
            val manifestPath = inputData.getString(KEY_COMIC_MANIFEST_PATH)?.trim().orEmpty()
                .ifBlank { existingCheckpoint?.comicManifestPath.orEmpty() }
            if (manifestPath.isBlank()) {
                return Result.failure(workDataOf(KEY_PROJECT_ID to cleanProjectId, KEY_ERROR_MESSAGE to "缺少漫画批次清单"))
            }
            val manifestFile = File(manifestPath)
            val app = applicationContext as? HuangguoApp
                ?: return Result.failure(workDataOf(KEY_PROJECT_ID to cleanProjectId, KEY_ERROR_MESSAGE to "app_not_initialized"))
            tryPromoteForeground("后台批量生成漫画中", 0, mode)
            return try {
                app.agentModelSlotStore.withExecutionConfig(repository.configStore) {
                    executeBatchComicWork(app, repository, cleanProjectId, manifestFile, startedAtMs, checkpointStore, workName) { progress ->
                        setProgress(progress)
                        val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "后台批量生成漫画中"
                        val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                        tryPromoteForeground(stage, percent, mode)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Exception) {
                Result.failure(workDataOf(KEY_PROJECT_ID to cleanProjectId,
                    KEY_ERROR_MESSAGE to (error.message ?: "无法核实漫画批次断点或费用账本").take(300)))
            }
        }

        if (mode == MODE_BATCH_ADAPT_CHAPTERS) {
            val cleanProjectId = rawProjectId.takeIf { it.isNotEmpty() }
            tryPromoteForeground("后台批量拆解章节中", 0, mode)
            val result = executeBatchAdaptChaptersWork(
                projectId = cleanProjectId,
                episodeIds = resolvedEpisodeIds,
                runAttemptCount = runAttemptCount,
                startedAtMs = startedAtMs,
                checkpointStore = checkpointStore,
                workName = workName,
                targetShotCount = targetShotCount,
                maxConcurrency = maxConcurrency,
                validateCompletion = { repository.dao.hasAdaptedEpisode(rawProjectId, it) },
                loadAdapted = loadAdapted,
                onProgress = { progress ->
                    setProgress(progress)
                    val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "后台批量拆解章节中"
                    val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                    tryPromoteForeground(stage, percent, mode)
                },
                adapter = { projId, epIds, reportStep ->
                    repository.requireProductionAllowed(projId)
                    val epId = epIds.single()
                    reportStep(1, 1, "正在忠实拆解章节")
                    repository.adaptImportedChapterFaithfully(epId, targetShotCount,
                        onlyIfEmpty = true, expectedProjectId = projId).map { if (it.isEmpty()) 0 else 1 }
                }
            )
            if (isWorkSuccess(result) && checkpointStore.deleteIfNotPaused(workName)) {
                WorkerPayloadManifestStore.deleteManifestAtPath(inputData.getString(KEY_EPISODE_IDS_MANIFEST))
            }
            return result
        }

        return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "当前版本仅支持漫画批量生成与章节批量改编模式：$mode"))
    }

    class SafeTimeoutYieldException : RuntimeException("safe_timeout_checkpoint_saved")

    companion object {
        @SuppressLint("RestrictedApi")
        private fun isWorkSuccess(result: androidx.work.ListenableWorker.Result): Boolean =
            result is androidx.work.ListenableWorker.Result.Success

        @SuppressLint("RestrictedApi")
        private fun isWorkFailure(result: androidx.work.ListenableWorker.Result): Boolean =
            result is androidx.work.ListenableWorker.Result.Failure

        const val KEY_EPISODE_ID = "episode_id"
        const val KEY_PROJECT_ID = "project_id"
        const val KEY_EPISODE_IDS = "episode_ids"
        const val KEY_EPISODE_IDS_MANIFEST = "episode_ids_manifest"
        internal const val KEY_RESUME_VERSION = "resume_checkpoint_version"
        const val KEY_WORK_NAME = "work_name"
        const val KEY_MODE = "work_mode"
        const val MODE_BATCH_ADAPT_CHAPTERS = "batch_adapt_chapters"
        const val MODE_BATCH_COMIC = "batch_comic"
        const val KEY_COMIC_MANIFEST_PATH = "comic_manifest_path"
        internal const val KEY_COMIC_BATCH_ID = "comic_batch_id"
        internal const val KEY_COMIC_ROUTE_DIGEST = "comic_route_digest"
        const val KEY_BURN_SUBTITLES = "burn_subtitles"
        const val KEY_ASSEMBLY = "episode_assembly"
        const val KEY_ENABLE_LIP_SYNC = "enable_lip_sync"
        const val KEY_IGNORE_POWER_LIMITS = "ignore_power_limits"
        const val KEY_PREFER_FALLBACK_MODEL = "prefer_fallback_model"
        const val KEY_MAX_BUDGET_CNY = "max_budget_cny"
        const val KEY_TARGET_SHOT_COUNT = "target_shot_count"
        const val KEY_MAX_CONCURRENCY = "max_concurrency"
        const val NOTIFICATION_CHANNEL_ID = "novel_ai_production_channel"
        const val KEY_PROGRESS_PERCENT = "progress_percent"
        const val KEY_EXPORTED_PATH = "exported_path"
        const val KEY_OK_COUNT = "ok_count"
        const val KEY_FAIL_COUNT = "fail_count"
        const val KEY_ERROR_MESSAGE = "error_message"
        const val KEY_ERROR_CATEGORY = "error_category"
        const val ERROR_CATEGORY_BUDGET = "budget_exceeded"
        const val ERROR_CATEGORY_AUTH = "auth_error"
        const val ERROR_CATEGORY_QUOTA = "quota_exceeded"
        const val ERROR_CATEGORY_INVALID_INPUT = "invalid_input"
        const val ERROR_CATEGORY_RATE_LIMIT = "rate_limit"
        const val ERROR_CATEGORY_TIMEOUT = "timeout"
        const val ERROR_CATEGORY_NETWORK = "network_error"
        const val ERROR_CATEGORY_SERVER = "server_error"
        const val ERROR_CATEGORY_MODERATION = "moderation_blocked"
        const val ERROR_CATEGORY_UNKNOWN = "unknown_error"
        const val KEY_STAGE = "stage"
        const val KEY_STATUS_MESSAGE = "status_message"
        const val KEY_LIP_SYNC_WARNING = "lip_sync_warning"

        suspend fun trashedWorkOwner(repository: DramaRepository, projectId: String, episodeId: String): String? {
            if (repository.isProjectTrashed(projectId)) return projectId
            if (episodeId.isBlank()) return null
            val owner = repository.dao.getEpisode(episodeId)?.projectId ?: return null
            return owner.takeIf { repository.isProjectTrashed(it) }
        }

        const val STAGE_RUNNING = "running"
        const val STAGE_COMPLETED = "completed"
        const val STAGE_PAUSED = "paused"
        const val STAGE_TIMEOUT_CHECKPOINT = "已接近 Android 15 后台保活 5.5 小时上限，已保存断点等待自动续跑"
        const val MAX_RETRY_ATTEMPTS = 2
        const val NOTIFICATION_ID_BASE = 41000
        const val NOTIFICATION_ID_RANGE = 10000
        const val NOTIFICATION_ID = 41001
        internal const val FOREGROUND_UPDATE_MIN_INTERVAL_MS = 750L
        /** Android 15 同类型前台服务共享 6 小时配额，预留半小时用于收尾。 */
        const val SAFE_TIMEOUT_MS = 5L * 60L * 60L * 1000L + 30L * 60L * 1000L
        private const val DEFAULT_ESTIMATED_SHOT_COST_CNY = 1.50

        internal fun isMediaProcessingMode(mode: String?): Boolean {
            return when (resolveWorkMode(mode)) {
                else -> false
            }
        }

        // sdkInt is injected for the API matrix tests. Production uses SDK_INT.
        @android.annotation.SuppressLint("InlinedApi")
        fun resolveForegroundServiceType(
            mode: String?,
            sdkInt: Int = Build.VERSION.SDK_INT
        ): Int {
            return when {
                sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM && isMediaProcessingMode(mode) ->
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                sdkInt >= Build.VERSION_CODES.Q ->
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                else -> 0
            }
        }

        fun isSafeTimeoutExceeded(
            startedAtMs: Long,
            nowMs: Long = System.currentTimeMillis(),
            timeoutMs: Long = SAFE_TIMEOUT_MS
        ): Boolean = (nowMs - startedAtMs) >= timeoutMs

        internal fun defaultNotificationTitleForMode(mode: String?): String = when (resolveWorkMode(mode)) {
            MODE_BATCH_ADAPT_CHAPTERS -> "后台批量拆解章节中"
            MODE_BATCH_COMIC -> "后台批量生成漫画中"
            else -> "正在后台处理漫画任务"
        }

        /** Reads sticky battery state and applies the configured power policy. Unknown readings never block. */
        fun hasSafeBatteryForGeneration(
            context: Context,
            policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
        ): Boolean = runCatching {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return@runCatching true
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            isBatteryLevelSafe(level, scale, charging, policy)
        }.getOrDefault(true)

        fun isBatteryLevelSafe(
            level: Int,
            scale: Int,
            charging: Boolean,
            policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
        ): Boolean = policy.sanitized().isBatteryLevelSafe(level, scale, charging)

        fun resolveWorkMode(rawMode: String?): String? {
            val normalized = rawMode?.trim().orEmpty()
            return when {
                normalized == MODE_BATCH_ADAPT_CHAPTERS -> MODE_BATCH_ADAPT_CHAPTERS
                normalized == MODE_BATCH_COMIC -> MODE_BATCH_COMIC
                else -> null
            }
        }

        private val HTTP_401_403_REGEX = Regex("(?<!\\d)(401|403)(?!\\d)")
        private val HTTP_402_REGEX = Regex("(?<!\\d)402(?!\\d)")
        private val HTTP_429_REGEX = Regex("(?<!\\d)429(?!\\d)")
        private val HTTP_5XX_REGEX = Regex("(?<!\\d)5\\d{2}(?!\\d)")
        private val MODERATION_BLOCK_REGEX = Regex(
            "(?i)(content[_\\s-]?policy|moderation[_\\s-]?blocked|safety[_\\s-]?filter|policy[_\\s-]?violation|nsfw|unsafe\\s+content|sensitive\\s+content|审核拦截|内容审核|风控|违规内容|敏感内容)"
        )

        internal const val SUNBURST_MAX_CONCURRENCY = 2

        internal fun isModerationRefusalMessage(message: String?): Boolean =
            com.huangguo.drama.data.remote.isModerationRefusalMessage(message)

        internal fun isModerationRefusal(throwable: Throwable): Boolean =
            throwable.isRemoteModerationRefusal()

        internal fun isSunburstOrGptImageModel(modelName: String?): Boolean {
            val normalized = modelName?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return normalized.contains("sunburst") || normalized.contains("gpt-image")
        }

        internal fun isAgnesOrFlashImageModel(modelName: String?): Boolean {
            val normalized = modelName?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return normalized.contains("agnes-image") || normalized.contains("flash")
        }

        internal fun resolveDualModelConcurrencyLimit(
            modelName: String?,
            maxConcurrency: Int,
            sunburstCap: Int = SUNBURST_MAX_CONCURRENCY
        ): Int {
            val safeMax = maxConcurrency.coerceAtLeast(1)
            return if (isSunburstOrGptImageModel(modelName)) {
                minOf(safeMax, sunburstCap.coerceAtLeast(1))
            } else {
                safeMax
            }
        }

        /**
         * 对被云端风控（`moderation_blocked`）拦截的提示词做安全视觉转译，便于批量一键改写重试。
         */
        fun rewritePromptForModerationRetry(
            prompt: String,
            safetyTier: com.huangguo.drama.domain.model.WebtoonCloudSafetyTier =
                com.huangguo.drama.domain.model.WebtoonCloudSafetyTier.SILHOUETTE_MIST
        ): String {
            val sanitized = safetyTier.sanitizeCloudVisualPrompt(prompt).trim()
            val safeFramingCue = "tasteful romantic webtoon silhouette framing, soft backlight mist and flowing drapery, focus on expressive eyes and emotion"
            return if (sanitized.contains("silhouette framing", ignoreCase = true)) {
                sanitized
            } else {
                listOf(sanitized, safeFramingCue).filter { it.isNotBlank() }.joinToString(", ")
            }
        }

        fun classifyWorkerError(throwable: Throwable): Pair<String, Boolean> {
            val chain = generateSequence(throwable) { it.cause }.take(6).toList()
            if (chain.any { it is BudgetExceededException }) {
                return ERROR_CATEGORY_BUDGET to false
            }
            if (chain.any { it is IllegalArgumentException }) {
                return ERROR_CATEGORY_INVALID_INPUT to false
            }

            val combinedMessage = chain
                .mapNotNull { it.message?.trim()?.takeIf(String::isNotEmpty) }
                .joinToString(" | ")
            val lower = combinedMessage.lowercase(Locale.ROOT)
            val httpCode = chain.filterIsInstance<AdapterException>()
                .firstOrNull { it.httpCode in 400..599 }?.httpCode ?: 0
            // 优先识别审核拒图（HTTP 400/422/451 或消息含 content_policy/moderation/风控），避免被泛化为 invalid_input。
            if (httpCode == 451 || MODERATION_BLOCK_REGEX.containsMatchIn(combinedMessage)) {
                return ERROR_CATEGORY_MODERATION to false
            }
            when (httpCode) {
                401, 403 -> return ERROR_CATEGORY_AUTH to false
                402 -> return ERROR_CATEGORY_QUOTA to false
                408 -> return ERROR_CATEGORY_TIMEOUT to true
                429 -> return ERROR_CATEGORY_RATE_LIMIT to true
                in 400..499 -> return ERROR_CATEGORY_INVALID_INPUT to false
                in 500..599 -> return ERROR_CATEGORY_SERVER to true
            }

            if (lower.contains("预算熔断") || lower.contains("超出预算") || lower.contains("预算超限") || lower.contains("预算已超限") ||
                lower.contains("budget exceeded")) return ERROR_CATEGORY_BUDGET to false

            if (HTTP_401_403_REGEX.containsMatchIn(lower) ||
                lower.contains("unauthorized") ||
                lower.contains("forbidden") ||
                lower.contains("invalid api key") ||
                lower.contains("invalid_api_key") ||
                lower.contains("authentication") ||
                lower.contains("鉴权") ||
                lower.contains("未授权")
            ) {
                return ERROR_CATEGORY_AUTH to false
            }

            if (HTTP_402_REGEX.containsMatchIn(lower) ||
                lower.contains("payment required") ||
                lower.contains("insufficient_quota") ||
                lower.contains("insufficient balance") ||
                lower.contains("quota exceeded") ||
                lower.contains("余额不足") ||
                lower.contains("欠费") ||
                lower.contains("额度不足")
            ) {
                return ERROR_CATEGORY_QUOTA to false
            }

            if (HTTP_429_REGEX.containsMatchIn(lower) ||
                lower.contains("too many requests") ||
                lower.contains("rate limit") ||
                lower.contains("rate_limit") ||
                lower.contains("限流")
            ) {
                return ERROR_CATEGORY_RATE_LIMIT to true
            }

            if (chain.any { it is SocketTimeoutException || it is TimeoutException } ||
                lower.contains("timeout") ||
                lower.contains("timed out") ||
                lower.contains("超时")
            ) {
                return ERROR_CATEGORY_TIMEOUT to true
            }

            if (HTTP_5XX_REGEX.containsMatchIn(lower) ||
                lower.contains("internal server error") ||
                lower.contains("bad gateway") ||
                lower.contains("service unavailable") ||
                lower.contains("gateway timeout")
            ) {
                return ERROR_CATEGORY_SERVER to true
            }

            if (chain.any { it is UnknownHostException || it is ConnectException || it is IOException } ||
                lower.contains("network") ||
                lower.contains("connection reset") ||
                lower.contains("unable to resolve host") ||
                lower.contains("网络")
            ) {
                return ERROR_CATEGORY_NETWORK to true
            }

            return ERROR_CATEGORY_UNKNOWN to true
        }

        fun resolveNotificationId(workKey: String?): Int {
            val normalized = workKey?.trim().orEmpty()
            if (normalized.isEmpty()) return NOTIFICATION_ID
            val offset = (normalized.hashCode() and 0x7fffffff) % NOTIFICATION_ID_RANGE
            return NOTIFICATION_ID_BASE + offset
        }

        suspend fun loadWorkPolicySafely(
            loader: suspend () -> BackgroundWorkPolicy
        ): BackgroundWorkPolicy {
            return try {
                loader()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                BackgroundWorkPolicy.SAFE_DEFAULT
            }
        }

        fun parseEpisodeIds(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }

        private fun revalidateCompleted(
            store: WorkerCheckpointStore, name: String, adapted: Set<String>, finalScope: List<String>? = null
        ): Boolean {
            val allPresent = finalScope == null || adapted.containsAll(finalScope)
            val saved = store.load(name) ?: return allPresent
            if (finalScope != null && saved.episodeIds != finalScope) return false
            val scope = saved.episodeIds.toHashSet()
            val done = saved.completedEpisodeIds.distinct().filter { it in scope && it in adapted }
            if (done == saved.completedEpisodeIds && allPresent) return true
            checkNotNull(store.update(name) { current ->
                if (current == null || current.completedEpisodeIds != saved.completedEpisodeIds ||
                    current.episodeIds != saved.episodeIds) return@update null
                val firstPending = current.episodeIds.indexOfFirst { it !in adapted }
                current.copy(completedEpisodeIds = done,
                    currentIndex = if (firstPending < 0) current.episodeIds.size else firstPending,
                    progressPercent = current.episodeIds.count { it in adapted } * 100 / current.episodeIds.size.coerceAtLeast(1),
                    lastStage = if (current.paused) current.lastStage else "部分章节的改编结果已失效，需重新处理")
            }) { "重新核对期间断点已变更，请重新恢复" }
            return false
        }

        suspend fun resolveProjectScope(
            projectId: String, mode: String, selection: List<String>, checkpoint: WorkerCheckpoint?,
            loadAvailable: suspend () -> List<String>
        ): List<String>? {
            if (projectId.isBlank() || (checkpoint != null &&
                (checkpoint.projectId != projectId || checkpoint.mode != mode))) return null
            val available = loadAvailable()
            val saved = checkpoint?.episodeIds.orEmpty()
            val requested = selection.ifEmpty { saved }.ifEmpty { available }
            val ids = requested.toHashSet()
            if (requested.isEmpty() || ids.size != requested.size || requested.any { it.isBlank() } ||
                !available.toHashSet().containsAll(ids) || (saved.isNotEmpty() && saved != requested) ||
                (checkpoint != null && (!ids.containsAll(checkpoint.completedEpisodeIds) ||
                    !ids.containsAll(checkpoint.failedEpisodeMessages.keys)))) return null
            return requested
        }

        fun resolveEpisodeIds(
            inputData: Data,
            fallbackManifestDir: File? = null
        ): List<String> {
            val manifestRef = inputData.getString(KEY_EPISODE_IDS_MANIFEST)?.trim().orEmpty()
            if (manifestRef.isNotEmpty()) {
                return WorkerPayloadManifestStore.readEpisodeIdsFromPath(
                    manifestRef = manifestRef,
                    fallbackDir = fallbackManifestDir,
                    expectedWorkName = inputData.getString(KEY_WORK_NAME)
                )
            }
            return parseEpisodeIds(inputData.getString(KEY_EPISODE_IDS))
        }

        private fun recordTransientFailureAndShouldRetry(
            checkpointStore: WorkerCheckpointStore?,
            workName: String,
            mode: String,
            safeAttemptCount: Int,
            projectId: String = "",
            episodeId: String = "",
            episodeIds: List<String> = emptyList(),
            burnSubtitles: Boolean = true,
            assembly: String? = null
        ): Boolean {
            if (checkpointStore == null || workName.isBlank()) {
                return safeAttemptCount < MAX_RETRY_ATTEMPTS
            }
            val previousCount = java.util.concurrent.atomic.AtomicInteger(0)
            checkpointStore.update(workName) { existing ->
                val prev = existing?.transientFailureCount?.coerceAtLeast(0) ?: 0
                previousCount.set(prev)
                val nextCount = prev + 1
                existing?.copy(transientFailureCount = nextCount) ?: WorkerCheckpoint(
                    workName = workName,
                    mode = mode,
                    projectId = projectId,
                    episodeId = episodeId,
                    episodeIds = episodeIds,
                    burnSubtitles = burnSubtitles,
                    assembly = assembly,
                    transientFailureCount = nextCount
                )
            }
            return previousCount.get() < MAX_RETRY_ATTEMPTS
        }

        private fun terminalFailure(messages: List<String>): Pair<String, String>? {
            for (message in messages) {
                val (category, retryable) = classifyWorkerError(IllegalStateException(message))
                if (!retryable) return category to message.take(1000)
            }
            return null
        }

        suspend fun executeBatchAdaptChaptersWork(
            projectId: String?,
            episodeIds: List<String> = emptyList(),
            runAttemptCount: Int,
            startedAtMs: Long = System.currentTimeMillis(),
            nowProvider: () -> Long = { System.currentTimeMillis() },
            safeTimeoutMs: Long = SAFE_TIMEOUT_MS,
            checkpointStore: WorkerCheckpointStore? = null,
            workName: String = "",
            targetShotCount: Int = 8,
            maxConcurrency: Int = 1,
            validateCompletion: (suspend (String) -> Boolean)? = null,
            loadAdapted: (suspend () -> Set<String>)? = null,
            onProgress: suspend (Data) -> Unit = {},
            adapter: suspend (
                projectId: String,
                episodeIds: List<String>,
                reportStep: (Int, Int, String) -> Unit
            ) -> kotlin.Result<Int>
        ): Result {
            val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
                ?: return Result.failure(
                    workDataOf(
                        KEY_ERROR_CATEGORY to ERROR_CATEGORY_INVALID_INPUT,
                        KEY_ERROR_MESSAGE to "missing_project_id"
                    )
                )
            val safeAttemptCount = runAttemptCount.coerceAtLeast(0)
            val safeTargetShotCount = targetShotCount.coerceAtLeast(1)
            val safeConcurrency = maxConcurrency.coerceIn(1, MAX_BATCH_ADAPT_CONCURRENCY)
            val resolvedWorkName = workName.ifBlank { "batch_adapt_$cleanProjectId" }
            val alreadyPopulated = if (checkpointStore != null && loadAdapted != null) {
                loadAdapted().also { revalidateCompleted(checkpointStore, resolvedWorkName, it) }
            } else emptySet()
            val existingCheckpoint = checkpointStore?.load(resolvedWorkName)
            val allEpisodeIds = existingCheckpoint?.episodeIds?.takeIf { it.isNotEmpty() } ?: episodeIds
            val doneIds = existingCheckpoint?.completedEpisodeIds?.toMutableList() ?: mutableListOf()

            if (existingCheckpoint?.paused == true) {
                return Result.success(
                    workDataOf(
                        KEY_PROJECT_ID to cleanProjectId,
                        KEY_WORK_NAME to resolvedWorkName,
                        KEY_STAGE to STAGE_PAUSED,
                        KEY_PROGRESS_PERCENT to existingCheckpoint.progressPercent,
                        KEY_OK_COUNT to doneIds.size
                    )
                )
            }

            val completed = doneIds.toHashSet()
            val pending = allEpisodeIds.indices.filter { allEpisodeIds[it] !in completed && allEpisodeIds[it] !in alreadyPopulated }
            val pendingIndices = if (safeConcurrency == 1 && episodeIds != allEpisodeIds) {
                val order = episodeIds.withIndex().associate { it.value to it.index }
                pending.sortedBy { order[allEpisodeIds[it]] ?: Int.MAX_VALUE }
            } else pending
            val total = allEpisodeIds.size
            val checkedAtStart = total - pendingIndices.size
            val initialPercent = if (total > 0) checkedAtStart * 100 / total else existingCheckpoint?.progressPercent ?: 0
            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                checkpointStore?.update(resolvedWorkName) { current ->
                    val base = current ?: WorkerCheckpoint(
                        workName = resolvedWorkName,
                        mode = MODE_BATCH_ADAPT_CHAPTERS,
                        projectId = cleanProjectId
                    )
                    base.copy(
                        mode = MODE_BATCH_ADAPT_CHAPTERS,
                        projectId = cleanProjectId,
                        episodeIds = allEpisodeIds,
                        completedEpisodeIds = doneIds.toList(),
                        currentIndex = pendingIndices.firstOrNull() ?: total,
                        progressPercent = initialPercent,
                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                        paused = current?.paused == true,
                        targetShotCount = safeTargetShotCount,
                        maxConcurrency = safeConcurrency,
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
                return Result.retry()
            }

            val progressChannel = Channel<Data>(Channel.UNLIMITED)
            return coroutineScope {
                val progressJob = launch {
                    for (data in progressChannel) {
                        try {
                            onProgress(data)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                        }
                    }
                }
                try {
                    progressChannel.trySend(
                        workDataOf(
                            KEY_PROJECT_ID to cleanProjectId,
                            KEY_STAGE to STAGE_RUNNING,
                            KEY_PROGRESS_PERCENT to initialPercent,
                            KEY_OK_COUNT to doneIds.size
                        )
                    )

                    if (checkpointStore != null && allEpisodeIds.isNotEmpty()) {
                        var adaptedTotal = doneIds.size
                        val skippedModerationIds = java.util.concurrent.CopyOnWriteArrayList<String>()
                        val adaptLogger = java.util.logging.Logger.getLogger("BatchGenerationWorker")

                        if (safeConcurrency > 1 && pendingIndices.size > 1) {
                            val semaphore = Semaphore(safeConcurrency)
                            val stateMutex = Mutex()
                            val completedCheckedRef = AtomicInteger(checkedAtStart)
                            val adaptedTotalRef = AtomicInteger(adaptedTotal)
                            var shouldPause = false
                            var timedOut = false
                            var hardCancelRequested = false
                            var firstStepErr: Throwable? = null
                            val batchJobs = java.util.concurrent.CopyOnWriteArrayList<kotlinx.coroutines.Job>()
                            supervisorScope {
                                for (episodeIndex in pendingIndices) {
                                    val job = launch {
                                        val epId = allEpisodeIds[episodeIndex]
                                        semaphore.withPermit {
                                            try {
                                                currentCoroutineContext().ensureActive()
                                                val (stopEarly, cancelSiblings) = stateMutex.withLock {
                                                    when {
                                                        shouldPause || timedOut || hardCancelRequested -> true to true
                                                        firstStepErr != null -> true to false
                                                        checkpointStore.load(resolvedWorkName)?.paused == true -> {
                                                            shouldPause = true
                                                            hardCancelRequested = true
                                                            true to true
                                                        }
                                                        isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs) -> {
                                                            timedOut = true
                                                            hardCancelRequested = true
                                                            true to true
                                                        }
                                                        else -> false to false
                                                    }
                                                }
                                                if (stopEarly) {
                                                    if (cancelSiblings) {
                                                        val selfJob = currentCoroutineContext()[kotlinx.coroutines.Job]
                                                        batchJobs.forEach { if (it != selfJob) it.cancel() }
                                                    }
                                                    return@withPermit
                                                }
                                                val stepRes = try {
                                                    adapter(cleanProjectId, listOf(epId)) { _, _, msg ->
                                                        val doneNow = completedCheckedRef.get()
                                                        val pct = ((doneNow.toFloat() / total.toFloat()) * 100f)
                                                            .toInt()
                                                            .coerceIn(0, 100)
                                                        progressChannel.trySend(
                                                            workDataOf(
                                                                KEY_PROJECT_ID to cleanProjectId,
                                                                KEY_STAGE to msg.ifBlank { "批量拆解章节中（${safeConcurrency}线程）" },
                                                                KEY_PROGRESS_PERCENT to pct,
                                                                KEY_OK_COUNT to adaptedTotalRef.get()
                                                            )
                                                        )
                                                    }
                                                } catch (ce: CancellationException) {
                                                    throw ce
                                                } catch (err: Throwable) {
                                                    kotlin.Result.failure(err)
                                                }
                                                val stepErr = stepRes.exceptionOrNull()
                                                if (stepErr != null) {
                                                    if (stepErr is CancellationException || stepErr is Error) throw stepErr
                                                    if (isModerationRefusal(stepErr)) {
                                                        adaptLogger.warning("批量拆解章节 $epId 触发审核拦截，已跳过不中断其余章节：${stepErr.message}")
                                                        stateMutex.withLock {
                                                            if (epId !in skippedModerationIds) skippedModerationIds += epId
                                                            val doneNow = completedCheckedRef.incrementAndGet()
                                                            val pct = ((doneNow.toFloat() / total.toFloat()) * 100f)
                                                                .toInt()
                                                                .coerceIn(0, 100)
                                                            progressChannel.trySend(
                                                                workDataOf(
                                                                    KEY_PROJECT_ID to cleanProjectId,
                                                                    KEY_STAGE to "章节 $epId 触发审核拦截，已跳过 ($doneNow/$total)",
                                                                    KEY_PROGRESS_PERCENT to pct,
                                                                    KEY_OK_COUNT to adaptedTotalRef.get()
                                                                )
                                                            )
                                                        }
                                                        return@withPermit
                                                    }
                                                    val (errorCategory, retryable) = classifyWorkerError(stepErr)
                                                    val isBatchFatal = stepErr is BudgetExceededException ||
                                                        errorCategory == ERROR_CATEGORY_BUDGET ||
                                                        errorCategory == ERROR_CATEGORY_AUTH ||
                                                        errorCategory == ERROR_CATEGORY_QUOTA
                                                    stateMutex.withLock {
                                                        // A terminal error must outrank a transient failure from a faster sibling.
                                                        if (firstStepErr == null || (!retryable && !hardCancelRequested)) {
                                                            firstStepErr = stepErr
                                                        }
                                                        if (isBatchFatal) hardCancelRequested = true
                                                    }
                                                    if (isBatchFatal) {
                                                        val selfJob = currentCoroutineContext()[kotlinx.coroutines.Job]
                                                        batchJobs.forEach { if (it != selfJob) it.cancel() }
                                                    }
                                                    return@withPermit
                                                }
                                                if (validateCompletion?.invoke(epId) == false) {
                                                    stateMutex.withLock {
                                                        if (!hardCancelRequested) {
                                                            firstStepErr = IllegalArgumentException("章节已删除、移出项目或分镜已失效")
                                                        }
                                                        hardCancelRequested = true
                                                    }
                                                    val selfJob = currentCoroutineContext()[kotlinx.coroutines.Job]
                                                    batchJobs.forEach { if (it != selfJob) it.cancel() }
                                                    return@withPermit
                                                }
                                                stateMutex.withLock {
                                                    if (stepRes.getOrThrow() > 0 && epId !in doneIds) {
                                                        doneIds += epId
                                                        adaptedTotal = adaptedTotalRef.incrementAndGet()
                                                    }
                                                    val doneNow = completedCheckedRef.incrementAndGet()
                                                    val completedPct = ((doneNow.toFloat() / total.toFloat()) * 100f)
                                                        .toInt()
                                                        .coerceIn(0, 100)
                                                    val stageText = "已检查 $doneNow/$total 章，拆解 $adaptedTotal 章（${safeConcurrency}线程）"
                                                    checkpointStore.update(resolvedWorkName) { current ->
                                                        val base = current ?: WorkerCheckpoint(
                                                            workName = resolvedWorkName,
                                                            mode = MODE_BATCH_ADAPT_CHAPTERS,
                                                            projectId = cleanProjectId
                                                        )
                                                        base.copy(
                                                            mode = MODE_BATCH_ADAPT_CHAPTERS,
                                                            projectId = cleanProjectId,
                                                            episodeIds = allEpisodeIds,
                                                            completedEpisodeIds = doneIds.toList(),
                                                            currentIndex = doneNow.coerceAtMost(total),
                                                            progressPercent = completedPct,
                                                            lastStage = if (current?.paused == true) current.lastStage else stageText,
                                                            paused = current?.paused == true,
                                                            targetShotCount = safeTargetShotCount,
                                                            maxConcurrency = safeConcurrency,
                                                            transientFailureCount = if (stepRes.getOrThrow() > 0) 0 else current?.transientFailureCount ?: 0,
                                                            updatedAtMs = System.currentTimeMillis()
                                                        )
                                                    }
                                                    progressChannel.trySend(
                                                        workDataOf(
                                                            KEY_PROJECT_ID to cleanProjectId,
                                                            KEY_STAGE to stageText,
                                                            KEY_PROGRESS_PERCENT to completedPct,
                                                            KEY_OK_COUNT to adaptedTotal
                                                        )
                                                    )
                                                }
                                            } catch (ce: CancellationException) {
                                                throw ce
                                            } catch (err: Error) {
                                                throw err
                                            } catch (err: Exception) {
                                                val (errorCategory, retryable) = classifyWorkerError(err)
                                                val isBatchFatal = err is BudgetExceededException ||
                                                    errorCategory == ERROR_CATEGORY_BUDGET ||
                                                    errorCategory == ERROR_CATEGORY_AUTH ||
                                                    errorCategory == ERROR_CATEGORY_QUOTA
                                                stateMutex.withLock {
                                                    if (firstStepErr == null || (!retryable && !hardCancelRequested)) {
                                                        firstStepErr = err
                                                    }
                                                    if (isBatchFatal) hardCancelRequested = true
                                                }
                                                if (isBatchFatal) {
                                                    val selfJob = currentCoroutineContext()[kotlinx.coroutines.Job]
                                                    batchJobs.forEach { if (it != selfJob) it.cancel() }
                                                }
                                            }
                                        }
                                    }
                                    batchJobs += job
                                }
                            }
                            if (shouldPause) {
                                val pausedPct = if (total > 0) completedCheckedRef.get() * 100 / total else 0
                                progressChannel.close()
                                progressJob.join()
                                return@coroutineScope Result.success(
                                    workDataOf(
                                        KEY_PROJECT_ID to cleanProjectId,
                                        KEY_WORK_NAME to resolvedWorkName,
                                        KEY_STAGE to STAGE_PAUSED,
                                        KEY_PROGRESS_PERCENT to pausedPct,
                                        KEY_OK_COUNT to adaptedTotal
                                    )
                                )
                            }
                            if (timedOut) {
                                val retryPct = if (total > 0) completedCheckedRef.get() * 100 / total else 0
                                checkpointStore.update(resolvedWorkName) { current ->
                                    val base = current ?: WorkerCheckpoint(
                                        workName = resolvedWorkName,
                                        mode = MODE_BATCH_ADAPT_CHAPTERS,
                                        projectId = cleanProjectId
                                    )
                                    base.copy(
                                        mode = MODE_BATCH_ADAPT_CHAPTERS,
                                        projectId = cleanProjectId,
                                        episodeIds = allEpisodeIds,
                                        completedEpisodeIds = doneIds.toList(),
                                        currentIndex = completedCheckedRef.get().coerceAtMost(total),
                                        progressPercent = retryPct,
                                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                                        paused = current?.paused == true,
                                        targetShotCount = safeTargetShotCount,
                                        maxConcurrency = safeConcurrency,
                                        updatedAtMs = System.currentTimeMillis()
                                    )
                                }
                                progressChannel.close()
                                progressJob.join()
                                return@coroutineScope Result.retry()
                            }
                            firstStepErr?.let { err ->
                                progressChannel.close()
                                progressJob.join()
                                val (errorCategory, isRetryable) = classifyWorkerError(err)
                                val shouldRetry = isRetryable && recordTransientFailureAndShouldRetry(
                                    checkpointStore = checkpointStore,
                                    workName = resolvedWorkName,
                                    mode = MODE_BATCH_ADAPT_CHAPTERS,
                                    safeAttemptCount = safeAttemptCount,
                                    projectId = cleanProjectId,
                                    episodeIds = allEpisodeIds
                                )
                                return@coroutineScope if (shouldRetry) {
                                    Result.retry()
                                } else {
                                    Result.failure(
                                        workDataOf(
                                            KEY_PROJECT_ID to cleanProjectId,
                                            KEY_ERROR_CATEGORY to errorCategory,
                                            KEY_ERROR_MESSAGE to (err.message ?: "batch_adapt_chapters_failed")
                                        )
                                    )
                                }
                            }
                            require(loadAdapted == null || revalidateCompleted(checkpointStore, resolvedWorkName, loadAdapted() + skippedModerationIds, allEpisodeIds)) {
                                "执行期间已有章节失效，请从断点恢复"
                            }
                            progressChannel.close()
                            progressJob.join()
                            return@coroutineScope Result.success(
                                if (skippedModerationIds.isEmpty()) {
                                    workDataOf(
                                        KEY_PROJECT_ID to cleanProjectId,
                                        KEY_STAGE to STAGE_COMPLETED,
                                        KEY_PROGRESS_PERCENT to 100,
                                        KEY_OK_COUNT to adaptedTotal
                                    )
                                } else {
                                    workDataOf(
                                        KEY_PROJECT_ID to cleanProjectId,
                                        KEY_STAGE to STAGE_COMPLETED,
                                        KEY_PROGRESS_PERCENT to 100,
                                        KEY_OK_COUNT to adaptedTotal,
                                        KEY_FAIL_COUNT to skippedModerationIds.size,
                                        KEY_STATUS_MESSAGE to "已完成（${skippedModerationIds.size} 章触发审核拦截已跳过）"
                                    )
                                }
                            )
                        }

                        for ((pendingIndex, episodeIndex) in pendingIndices.withIndex()) {
                            currentCoroutineContext().ensureActive()
                            val epId = allEpisodeIds[episodeIndex]
                            val checked = checkedAtStart + pendingIndex
                            val checkedPercent = checked * 100 / total
                            if (checkpointStore.load(resolvedWorkName)?.paused == true) {
                                progressChannel.close()
                                progressJob.join()
                                return@coroutineScope Result.success(
                                    workDataOf(
                                        KEY_PROJECT_ID to cleanProjectId,
                                        KEY_WORK_NAME to resolvedWorkName,
                                        KEY_STAGE to STAGE_PAUSED,
                                        KEY_PROGRESS_PERCENT to checkedPercent,
                                        KEY_OK_COUNT to adaptedTotal
                                    )
                                )
                            }
                            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                                checkpointStore.update(resolvedWorkName) { current ->
                                    val base = current ?: WorkerCheckpoint(
                                        workName = resolvedWorkName,
                                        mode = MODE_BATCH_ADAPT_CHAPTERS,
                                        projectId = cleanProjectId
                                    )
                                    base.copy(
                                        mode = MODE_BATCH_ADAPT_CHAPTERS,
                                        projectId = cleanProjectId,
                                        episodeIds = allEpisodeIds,
                                        completedEpisodeIds = doneIds.toList(),
                                        currentIndex = episodeIndex,
                                        progressPercent = checkedPercent,
                                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                                        paused = current?.paused == true,
                                        targetShotCount = safeTargetShotCount,
                                        maxConcurrency = safeConcurrency,
                                        updatedAtMs = System.currentTimeMillis()
                                    )
                                }
                                progressChannel.close()
                                progressJob.join()
                                return@coroutineScope Result.retry()
                            }

                            val chapterOrdinal = checked + 1
                            val stepRes = adapter(cleanProjectId, listOf(epId)) { _, _, msg ->
                                val pct = (((chapterOrdinal - 0.5f) / total.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                                progressChannel.trySend(
                                    workDataOf(
                                        KEY_PROJECT_ID to cleanProjectId,
                                        KEY_STAGE to msg.ifBlank { "批量拆解章节中 ($chapterOrdinal/$total)" },
                                        KEY_PROGRESS_PERCENT to pct,
                                        KEY_OK_COUNT to adaptedTotal
                                    )
                                )
                            }
                            val stepErr = stepRes.exceptionOrNull()
                            if (stepErr != null) {
                                if (stepErr is CancellationException || stepErr is Error) throw stepErr
                                if (isModerationRefusal(stepErr)) {
                                    adaptLogger.warning("批量拆解章节 $epId 触发审核拦截，已跳过不中断其余章节：${stepErr.message}")
                                    if (epId !in skippedModerationIds) skippedModerationIds += epId
                                    val skippedPct = ((chapterOrdinal.toFloat() / total.toFloat()) * 100f)
                                        .toInt()
                                        .coerceIn(0, 100)
                                    progressChannel.trySend(
                                        workDataOf(
                                            KEY_PROJECT_ID to cleanProjectId,
                                            KEY_STAGE to "章节 $epId 触发审核拦截，已跳过 ($chapterOrdinal/$total)",
                                            KEY_PROGRESS_PERCENT to skippedPct,
                                            KEY_OK_COUNT to adaptedTotal
                                        )
                                    )
                                    continue
                                }
                                progressChannel.close()
                                progressJob.join()
                                val (errorCategory, isRetryable) = classifyWorkerError(stepErr)
                                val shouldRetry = isRetryable && recordTransientFailureAndShouldRetry(
                                    checkpointStore = checkpointStore,
                                    workName = resolvedWorkName,
                                    mode = MODE_BATCH_ADAPT_CHAPTERS,
                                    safeAttemptCount = safeAttemptCount,
                                    projectId = cleanProjectId,
                                    episodeIds = allEpisodeIds
                                )
                                return@coroutineScope if (shouldRetry) {
                                    Result.retry()
                                } else {
                                    Result.failure(
                                        workDataOf(
                                            KEY_PROJECT_ID to cleanProjectId,
                                            KEY_ERROR_CATEGORY to errorCategory,
                                            KEY_ERROR_MESSAGE to (stepErr.message ?: "batch_adapt_chapters_failed")
                                        )
                                    )
                                }
                            }
                            require(validateCompletion?.invoke(epId) != false) { "章节已删除、移出项目或分镜已失效" }
                            if (stepRes.getOrThrow() > 0 && epId !in doneIds) {
                                doneIds += epId
                                adaptedTotal++
                            }
                            val completedPct = ((chapterOrdinal.toFloat() / total.toFloat()) * 100f)
                                .toInt()
                                .coerceIn(0, 100)
                            val stageText = "已检查 $chapterOrdinal/$total 章，拆解 $adaptedTotal 章"
                            checkpointStore.update(resolvedWorkName) { current ->
                                val base = current ?: WorkerCheckpoint(
                                    workName = resolvedWorkName,
                                    mode = MODE_BATCH_ADAPT_CHAPTERS,
                                    projectId = cleanProjectId
                                )
                                base.copy(
                                    mode = MODE_BATCH_ADAPT_CHAPTERS,
                                    projectId = cleanProjectId,
                                    episodeIds = allEpisodeIds,
                                    completedEpisodeIds = doneIds.toList(),
                                    currentIndex = pendingIndices.getOrNull(pendingIndex + 1) ?: total,
                                    progressPercent = completedPct,
                                    lastStage = if (current?.paused == true) current.lastStage else stageText,
                                    paused = current?.paused == true,
                                    targetShotCount = safeTargetShotCount,
                                    transientFailureCount = if (stepRes.getOrThrow() > 0) 0 else current?.transientFailureCount ?: 0,
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            }
                            progressChannel.trySend(
                                workDataOf(
                                    KEY_PROJECT_ID to cleanProjectId,
                                    KEY_STAGE to stageText,
                                    KEY_PROGRESS_PERCENT to completedPct,
                                    KEY_OK_COUNT to adaptedTotal
                                )
                            )
                        }

                        require(loadAdapted == null || revalidateCompleted(checkpointStore, resolvedWorkName, loadAdapted() + skippedModerationIds, allEpisodeIds)) {
                            "执行期间已有章节失效，请从断点恢复"
                        }
                        progressChannel.close()
                        progressJob.join()
                        return@coroutineScope Result.success(
                            if (skippedModerationIds.isEmpty()) {
                                workDataOf(
                                    KEY_PROJECT_ID to cleanProjectId,
                                    KEY_STAGE to STAGE_COMPLETED,
                                    KEY_PROGRESS_PERCENT to 100,
                                    KEY_OK_COUNT to adaptedTotal
                                )
                            } else {
                                workDataOf(
                                    KEY_PROJECT_ID to cleanProjectId,
                                    KEY_STAGE to STAGE_COMPLETED,
                                    KEY_PROGRESS_PERCENT to 100,
                                    KEY_OK_COUNT to adaptedTotal,
                                    KEY_FAIL_COUNT to skippedModerationIds.size,
                                    KEY_STATUS_MESSAGE to "已完成（${skippedModerationIds.size} 章触发审核拦截已跳过）"
                                )
                            }
                        )
                    }

                    val res = adapter(cleanProjectId, episodeIds) { current, total, msg ->
                        val pct = if (total > 0) {
                            ((current.toFloat() / total.toFloat()) * 100f).toInt().coerceIn(0, 100)
                        } else {
                            0
                        }
                        if (checkpointStore != null && current > 0) {
                            val stageLabel = msg.ifBlank { "批量拆解章节中" }
                            checkpointStore.update(resolvedWorkName) { existing ->
                                val base = existing ?: WorkerCheckpoint(
                                    workName = resolvedWorkName,
                                    mode = MODE_BATCH_ADAPT_CHAPTERS,
                                    projectId = cleanProjectId
                                )
                                base.copy(
                                    mode = MODE_BATCH_ADAPT_CHAPTERS,
                                    projectId = cleanProjectId,
                                    episodeIds = allEpisodeIds,
                                    completedEpisodeIds = doneIds.toList(),
                                    currentIndex = current.coerceAtLeast(0),
                                    progressPercent = pct,
                                    lastStage = if (existing?.paused == true) existing.lastStage else stageLabel,
                                    paused = existing?.paused == true,
                                    targetShotCount = safeTargetShotCount,
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            }
                        }
                        progressChannel.trySend(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_STAGE to msg.ifBlank { "批量拆解章节中" },
                                KEY_PROGRESS_PERCENT to pct,
                                KEY_OK_COUNT to current.coerceAtLeast(0)
                            )
                        )
                    }
                    progressChannel.close()
                    progressJob.join()

                    val err = res.exceptionOrNull()
                    if (err != null) {
                        if (err is CancellationException || err is Error) throw err
                        val (errorCategory, isRetryable) = classifyWorkerError(err)
                        val shouldRetry = isRetryable && recordTransientFailureAndShouldRetry(
                            checkpointStore = checkpointStore,
                            workName = resolvedWorkName,
                            mode = MODE_BATCH_ADAPT_CHAPTERS,
                            safeAttemptCount = safeAttemptCount,
                            projectId = cleanProjectId,
                            episodeIds = allEpisodeIds
                        )
                        return@coroutineScope if (shouldRetry) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_PROJECT_ID to cleanProjectId,
                                    KEY_ERROR_CATEGORY to errorCategory,
                                    KEY_ERROR_MESSAGE to (err.message ?: "batch_adapt_chapters_failed")
                                )
                            )
                        }
                    }
                    val adaptedCount = res.getOrThrow().coerceAtLeast(0)
                    Result.success(
                        workDataOf(
                            KEY_PROJECT_ID to cleanProjectId,
                            KEY_STAGE to STAGE_COMPLETED,
                            KEY_PROGRESS_PERCENT to 100,
                            KEY_OK_COUNT to adaptedCount
                        )
                    )
                } catch (e: CancellationException) {
                    progressChannel.close()
                    progressJob.cancel(e)
                    throw e
                } catch (e: Exception) {
                    progressChannel.close()
                    progressJob.join()
                    val (errorCategory, isRetryable) = classifyWorkerError(e)
                    val shouldRetry = isRetryable && recordTransientFailureAndShouldRetry(
                        checkpointStore = checkpointStore,
                        workName = resolvedWorkName,
                        mode = MODE_BATCH_ADAPT_CHAPTERS,
                        safeAttemptCount = safeAttemptCount,
                        projectId = cleanProjectId,
                        episodeIds = allEpisodeIds
                    )
                    if (shouldRetry) {
                        Result.retry()
                    } else {
                        Result.failure(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_CATEGORY to errorCategory,
                                KEY_ERROR_MESSAGE to (e.message ?: "batch_adapt_chapters_failed")
                            )
                        )
                    }
                } finally {
                    progressChannel.close()
                }
            }
        }
    }

    private suspend fun executeBatchComicWork(
        app: HuangguoApp,
        repository: DramaRepository,
        projectId: String,
        manifestFile: File,
        startedAtMs: Long,
        checkpointStore: WorkerCheckpointStore,
        workName: String,
        onProgress: suspend (Data) -> Unit
    ): Result {
        val allowedDir = File((applicationContext.applicationContext ?: applicationContext).filesDir, "comic_batches").canonicalFile
        val canonicalManifest = manifestFile.canonicalFile
        if (canonicalManifest.parentFile != allowedDir || !canonicalManifest.isFile) {
            return Result.failure(workDataOf(KEY_PROJECT_ID to projectId, KEY_ERROR_MESSAGE to "漫画批次清单不存在或路径非法"))
        }
        val rawMeta = ComicBatchCoordinator.readJobPayload(canonicalManifest)
            ?: return Result.failure(workDataOf(KEY_PROJECT_ID to projectId, KEY_ERROR_MESSAGE to "漫画批次清单已损坏"))
        if (rawMeta.projectId != projectId || rawMeta.chapters.isEmpty()) {
            return Result.failure(workDataOf(KEY_PROJECT_ID to projectId, KEY_ERROR_MESSAGE to "漫画批次任务与当前项目不匹配"))
        }
        val queuedId = inputData.getString(KEY_COMIC_BATCH_ID) ?: workName.takeIf { it != "batch_comic_$projectId" }
            ?.substringAfterLast("_run_", "")?.let(::normalizeComicBatchId)
        val owner = checkpointStore.load(workName)
        if ((queuedId != null && queuedId != normalizeComicBatchId(rawMeta.batchId)) ||
            (owner != null && (owner.projectId != projectId || owner.mode != MODE_BATCH_COMIC ||
                File(owner.comicManifestPath).canonicalFile != canonicalManifest ||
                (owner.batchId.isNotBlank() && owner.batchId != rawMeta.batchId)))) {
            return Result.failure(workDataOf(KEY_PROJECT_ID to projectId, KEY_ERROR_MESSAGE to "漫画批次清单已被替换，请重新核对任务"))
        }
        val effectiveBudget = inputData.comicBudget(rawMeta.maxBudgetCny)
        // The manifest owns one persistent ledger identity across foreground/background/resume.
        val savedMeta = ComicBatchCoordinator.ensureBatchIdentity(canonicalManifest, rawMeta)
            ?: return Result.failure(workDataOf(KEY_PROJECT_ID to projectId, KEY_ERROR_MESSAGE to "漫画批次清单已损坏"))
        val batchId = normalizeComicBatchId(savedMeta.batchId)
            ?: return Result.failure(workDataOf(KEY_PROJECT_ID to projectId, KEY_ERROR_MESSAGE to "漫画批次清单身份无效"))

        val preferFallbackModel = inputData.getBoolean(KEY_PREFER_FALLBACK_MODEL, false)
        val rawQueuedRoutes = inputData.getString(KEY_COMIC_ROUTE_DIGEST).orEmpty()
        val total = savedMeta.chapters.size
        val comicStore = app.comicBookStore
        val pipeline = app.comicGenerationPipeline
        val slotStore = app.agentModelSlotStore
        val primaryImageConfig = repository.resolveImageConfigForProject(projectId)
        val imageConfig = if (preferFallbackModel) {
            repository.resolveFallbackImageConfig(primaryImageConfig) ?: primaryImageConfig
        } else primaryImageConfig
        val imageCost = repository.estimateImageCallCostCny(imageConfig)
        val scriptSlot = slotStore.resolveProfileWithApiKey(AgentModelSlot.SCRIPT)
            ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
        val visionSlot = if (savedMeta.enableQualityGate) {
            slotStore.resolveProfileWithApiKey(AgentModelSlot.VISION)
                ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
        } else null
        val liveRoutes = comicRouteDigest(imageConfig, scriptSlot, visionSlot)
        val queuedRoutes = if (preferFallbackModel) liveRoutes else rawQueuedRoutes
        val legacyRoutes = legacyComicRouteDigest(imageConfig, imageCost, scriptSlot, visionSlot)
        val costs = OperationCosts(id = batchId)
        var lastRecordedCost = 0.0
        val recordedCost = try {
            repository.batchCostCny(batchId).also {
                require(it.isFinite() && it >= 0.0) { "批次费用记录无效" }
                lastRecordedCost = it
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            return Result.failure(workDataOf(KEY_PROJECT_ID to projectId, KEY_ERROR_MESSAGE to "无法读取漫画批次账本，请核实费用后续跑"))
        }
        currentCoroutineContext().ensureActive()
        val (meta, carriedCost) = checkpointStore.admitComicWork(canonicalManifest, savedMeta, workName,
            inputData.getLong(KEY_RESUME_VERSION, -1L), effectiveBudget, recordedCost, queuedRoutes, liveRoutes, legacyRoutes) { cid ->
            comicStore.loadChapter(projectId, cid)
        }
        val maxBudgetCny = meta.maxBudgetCny
        var accumulatedCostCny = carriedCost + recordedCost
        suspend fun readCumulativeCostCny(): Double {
            val recorded = try {
                repository.batchCostCny(batchId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                maxOf(lastRecordedCost, recordedCost + costs.amountCny())
            }
            require(recorded.isFinite() && recorded >= 0.0) { "批次费用记录无效" }
            lastRecordedCost = recorded
            return carriedCost + recorded
        }
        val batchContext = BatchCostContext(batchId)
        var previousContinuity = ""
        val maxImageConcurrency = imageConfig.effectiveMaxConcurrency()
        val sunburstSemaphore = Semaphore(minOf(maxImageConcurrency, SUNBURST_MAX_CONCURRENCY))
        val flashSemaphore = Semaphore(maxImageConcurrency)
        val effectiveBatchImageConcurrency = resolveDualModelConcurrencyLimit(imageConfig.modelName, maxImageConcurrency)
        val moderationWarnings = mutableListOf<String>()
        val comicLogger = java.util.logging.Logger.getLogger("BatchGenerationWorker")

        return try {
            val budget = ComicCallBudget(repository, projectId, { !isStopped })
            withContext(budget + costs + batchContext) {
                    budget.verify()
                    repository.requireProductionAllowed(projectId)
                    val allChars = repository.observeCharacters(projectId).first().filter { it.projectId == projectId }
                    val scenes = repository.observeScenes(projectId).first().filter { it.projectId == projectId }
                    val creationCtx = ComicGenerationPipeline.buildCreationContextMaps(
                        characters = allChars,
                        scenes = scenes,
                        selectedCharacterNames = meta.selectedCharacterNames,
                        bible = ComicBibleStore(comicStore.rootFilesDir).loadBible(projectId)
                    )
                    val gate = if (meta.enableQualityGate) ComicQualityGate(llmBackend = app.novelAgentClient) else null

                    lateinit var coordinator: ComicBatchCoordinator
                    coordinator = ComicBatchCoordinator(
                        manifestFile = canonicalManifest,
                        loadChapter = { cid -> comicStore.loadChapter(projectId, cid) },
                        isChapterComplete = { cid ->
                            ComicGenerationPipeline.isBatchChapterComplete(
                                chapter = comicStore.loadChapter(projectId, cid),
                                meta = meta,
                                gate = gate,
                                visionProfile = visionSlot?.first
                            )
                        }
                    )

                    val batchProgress = try {
                        coordinator.runBatchChapters(
                            chapters = meta.chapters,
                            metadata = meta,
                            onStageUpdate = { chNum, stage ->
                                val doneNow = coordinator.progress.value.completedChapters
                                val pct = ((doneNow.toFloat() / total.toFloat()) * 100f).toInt().coerceIn(0, 99)
                                onProgress(
                                    workDataOf(
                                        KEY_PROJECT_ID to projectId,
                                        KEY_STAGE to "第${chNum}话：$stage",
                                        KEY_PROGRESS_PERCENT to pct,
                                        KEY_OK_COUNT to doneNow
                                    )
                                )
                            }
                        ) { input, reportStage ->
                            currentCoroutineContext().ensureActive()
                            if (isStopped) throw CancellationException("后台漫画任务已停止")
                            val doneNow = coordinator.progress.value.completedChapters
                            if (isSafeTimeoutExceeded(startedAtMs)) {
                                accumulatedCostCny = try {
                                    readCumulativeCostCny()
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                    accumulatedCostCny
                                }
                                checkpointStore.update(workName) { current ->
                                    val base = current ?: WorkerCheckpoint(
                                        workName = workName,
                                        mode = MODE_BATCH_COMIC,
                                        projectId = projectId,
                                        comicManifestPath = canonicalManifest.absolutePath
                                    )
                                    base.copy(
                                        projectId = base.projectId.ifBlank { projectId },
                                        currentIndex = doneNow,
                                        progressPercent = ((doneNow.toFloat() / total.toFloat()) * 100f).toInt().coerceIn(0, 99),
                                        lastStage = if (base.paused) base.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                                        pauseReason = if (base.paused) base.pauseReason else WorkerCheckpoint.PAUSE_REASON_TIMEOUT,
                                        pauseRefillable = if (base.paused) base.pauseRefillable else false,
                                        maxBudgetCny = maxBudgetCny,
                                        accumulatedCostCny = accumulatedCostCny,
                                        carriedCostCny = base.carriedCostCny ?: carriedCost,
                                        comicManifestPath = canonicalManifest.absolutePath,
                                        batchId = batchId
                                    )
                                }
                                throw CancellationException(STAGE_TIMEOUT_CHECKPOINT)
                            }
                            if (checkpointStore.load(workName)?.paused == true) {
                                throw CancellationException("后台漫画任务已暂停")
                            }
                            budget.verify()
                            repository.requireProductionAllowed(projectId)

                            comicTarget = null
                            val chapterSemaphore = if (isSunburstOrGptImageModel(imageConfig.modelName)) {
                                sunburstSemaphore
                            } else {
                                flashSemaphore
                            }
                            suspend fun runChapterLifecycle(): ComicChapter = chapterSemaphore.withPermit {
                                pipeline.executeBatchChapterLifecycle(
                                    projectId = projectId,
                                    input = input,
                                    meta = meta,
                                    characters = allChars,
                                    scenes = scenes,
                                    creationCtx = creationCtx,
                                    scriptSlot = scriptSlot,
                                    visionSlot = visionSlot,
                                    gate = gate,
                                    imageCostCny = imageCost,
                                    modelDisplayLabel = imageConfig.modelName,
                                    previousContinuity = previousContinuity,
                                    imageMaxConcurrency = effectiveBatchImageConcurrency,
                                    reportStage = reportStage,
                                    onChapterUpdated = { chapter ->
                                        if (comicTarget?.chapter != chapter.id) {
                                            comicTarget = ComicLink(projectId, chapter.id)
                                            tryPromoteForeground("第${input.chapterNumber}话 · 查看分镜", doneNow * 100 / total, MODE_BATCH_COMIC, force = true)
                                        }
                                    },
                                    onRenderedPanel = { cid, panel, last ->
                                        comicTarget = ComicLink(projectId, cid, panel.id)
                                        val label = "第${input.chapterNumber}话 · 查看第${panel.panelIndex + 1}格"
                                        val pct = doneNow * 100 / total
                                        if (foregroundThrottle.shouldUpdate(label, pct, force = last)) {
                                            runCatching { setForegroundAsync(buildForegroundInfo(label, pct, MODE_BATCH_COMIC)) }
                                        }
                                    }
                                ) { _, _, estimateCny, _, block ->
                                    currentCoroutineContext().ensureActive()
                                    if (isStopped) throw CancellationException("后台漫画任务已停止")
                                    require(estimateCny.isFinite() && estimateCny >= 0.0) { "漫画单章费用估算无效" }
                                    if (checkpointStore.load(workName)?.paused == true) {
                                        throw CancellationException("后台漫画任务已暂停")
                                    }
                                    budget.verify()
                                    repository.requireProductionAllowed(projectId)
                                    block()
                                }
                            }
                            val resultChapter: ComicChapter? = try {
                                runChapterLifecycle()
                            } catch (err: Exception) {
                                if (err is CancellationException || err is BudgetExceededException ||
                                    err is ComicCheckpointException
                                ) {
                                    throw err
                                }
                                val targetChapterId = comicTarget?.chapter?.takeIf { it.isNotBlank() } ?: input.chapterId
                                val currentChapter = targetChapterId.takeIf { it.isNotBlank() }?.let { cid ->
                                    runCatching { comicStore.loadChapter(projectId, cid) }.getOrNull()
                                }
                                val failedPanels = currentChapter?.panels.orEmpty().filter {
                                    it.status == ComicPanelStatus.FAILED || it.needsRedraw
                                }
                                val moderationPanels = failedPanels.filter {
                                    isModerationRefusalMessage(it.failureReason) || isModerationRefusalMessage(it.errorMessage)
                                }
                                val nonModerationFailedPanels = failedPanels.filterNot { it in moderationPanels }
                                val hasConfiguredFallback = runCatching {
                                    repository.resolveFallbackImageConfig(imageConfig)
                                }.getOrNull()?.let { fb -> !fb.sameBillingRoute(imageConfig) } == true
                                when {
                                    moderationPanels.isNotEmpty() && hasConfiguredFallback -> {
                                        val warn = "第${input.chapterNumber}话有 ${moderationPanels.size} 格主模型与兜底模型均被审核拦截，已跳过避免重复扣费"
                                        moderationWarnings += warn
                                        comicLogger.warning("漫画批处理双模型审核拦截跳过：project=$projectId, chapter=${input.chapterId}, panels=${moderationPanels.map { it.id }}")
                                        reportStage(warn)
                                        if (nonModerationFailedPanels.isNotEmpty()) throw err
                                        null
                                    }
                                    moderationPanels.isNotEmpty() -> {
                                        val safetyTier = runCatching {
                                            ComicBibleStore(comicStore.rootFilesDir).loadBible(projectId)?.cloudSafetyTier
                                        }.getOrNull() ?: WebtoonCloudSafetyTier.SILHOUETTE_MIST
                                        var workingChapter = currentChapter
                                        var anyStillRefused = false
                                        var nonModerationFailure: Exception? = null
                                        for (panel in moderationPanels) {
                                            currentCoroutineContext().ensureActive()
                                            if (isStopped) throw CancellationException("后台漫画任务已停止")
                                            budget.verify()
                                            repository.requireProductionAllowed(projectId)
                                            val rewrittenPrompt = rewritePromptForModerationRetry(panel.visualPrompt, safetyTier)
                                            val effectivePanelModel = panel.modelOverride.ifBlank { imageConfig.modelName }
                                            val retrySemaphore = if (isSunburstOrGptImageModel(effectivePanelModel)) {
                                                sunburstSemaphore
                                            } else {
                                                flashSemaphore
                                            }
                                            reportStage("第${input.chapterNumber}话第${panel.panelIndex + 1}格触发审核拦截，已安全改写并重试 1 次…")
                                            try {
                                                val latestChapter = workingChapter ?: break
                                                val retriedChapter = retrySemaphore.withPermit {
                                                    pipeline.regenerateSinglePanel(
                                                        projectId = projectId,
                                                        chapterId = latestChapter.id,
                                                        panelId = panel.id,
                                                        promptOverride = rewrittenPrompt,
                                                        characterPortraitMap = creationCtx.characterPortraitMap,
                                                        sceneReferenceMap = creationCtx.sceneReferenceMap,
                                                        characterAppearanceAnchors = creationCtx.characterAppearanceAnchors,
                                                        sceneConsistencyAnchors = creationCtx.sceneConsistencyAnchors,
                                                        seed = latestChapter.seed ?: meta.seed,
                                                        maxRetriesPerPanel = 0,
                                                        qualityGate = gate,
                                                        qualityLlmProfile = visionSlot?.first,
                                                        qualityApiKey = visionSlot?.second.orEmpty(),
                                                        autoHealFailedPanels = false,
                                                        expectedChapter = latestChapter,
                                                        referenceContext = ComicRenderReferenceContext.from(creationCtx)
                                                    )
                                                }
                                                workingChapter = retriedChapter
                                                val retriedPanel = retriedChapter.panels.firstOrNull { it.id == panel.id }
                                                if (retriedPanel == null || retriedPanel.status == ComicPanelStatus.FAILED || retriedPanel.needsRedraw) {
                                                    val reason = retriedPanel?.let {
                                                        it.failureReason.ifBlank { it.errorMessage }
                                                    }.orEmpty()
                                                    if (retriedPanel != null && (isModerationRefusalMessage(reason) || reason.isBlank())) {
                                                        anyStillRefused = true
                                                        val warn = "第${input.chapterNumber}话第${panel.panelIndex + 1}格改写重试后仍被审核拦截，已跳过"
                                                        moderationWarnings += warn
                                                        comicLogger.warning("漫画批处理审核拦截跳过：project=$projectId, chapter=${latestChapter.id}, panel=${panel.id}, reason=$reason")
                                                        reportStage(warn)
                                                    } else {
                                                        nonModerationFailure = IllegalStateException(
                                                            reason.ifBlank { "第${panel.panelIndex + 1}格审核改写重试失败" }
                                                        )
                                                    }
                                                }
                                            } catch (retryErr: Exception) {
                                                if (retryErr is CancellationException || retryErr is BudgetExceededException ||
                                                    retryErr is ComicCheckpointException
                                                ) {
                                                    throw retryErr
                                                }
                                                if (isModerationRefusal(retryErr)) {
                                                    anyStillRefused = true
                                                    val warn = "第${input.chapterNumber}话第${panel.panelIndex + 1}格改写重试后仍被审核拦截，已跳过"
                                                    moderationWarnings += warn
                                                    comicLogger.warning("漫画批处理审核拦截跳过：project=$projectId, panel=${panel.id}, reason=${retryErr.message}")
                                                    reportStage(warn)
                                                } else {
                                                    nonModerationFailure = retryErr
                                                }
                                            }
                                        }
                                        if (nonModerationFailure != null) throw nonModerationFailure
                                        if (nonModerationFailedPanels.isNotEmpty()) throw err
                                        if (anyStillRefused) null else runChapterLifecycle()
                                    }
                                    failedPanels.isEmpty() && isModerationRefusal(err) -> {
                                        val warn = "第${input.chapterNumber}话触发审核拦截，已跳过"
                                        moderationWarnings += warn
                                        comicLogger.warning("漫画批处理整话审核拦截跳过：project=$projectId, chapter=${input.chapterId}, reason=${err.message}")
                                        reportStage(warn)
                                        null
                                    }
                                    else -> throw err
                                }
                            }

                            accumulatedCostCny = readCumulativeCostCny()
                            if (resultChapter != null) {
                                previousContinuity = ComicScriptAdapter.summarizePreviousChapterContinuity(resultChapter)
                            }
                            val currentDone = coordinator.progress.value.completedChapters
                            val updatedDone = if (resultChapter != null) {
                                (currentDone + 1).coerceAtMost(total)
                            } else {
                                currentDone
                            }
                            val pct = ((updatedDone.toFloat() / total.toFloat()) * 100f).toInt().coerceIn(0, 100)
                            val stageLabel = if (resultChapter != null) {
                                "已完成第${input.chapterNumber}话 ($updatedDone/$total)"
                            } else {
                                "第${input.chapterNumber}话含审核拦截已跳过（已完成 $updatedDone/$total）"
                            }
                            checkpointStore.update(workName) { current ->
                                val base = current ?: WorkerCheckpoint(
                                    workName = workName,
                                    mode = MODE_BATCH_COMIC,
                                    projectId = projectId,
                                    comicManifestPath = canonicalManifest.absolutePath
                                )
                                base.copy(
                                    projectId = base.projectId.ifBlank { projectId },
                                    currentIndex = updatedDone,
                                    progressPercent = pct,
                                    lastStage = if (base.paused) base.lastStage else stageLabel,
                                    pauseReason = if (base.paused) base.pauseReason else "",
                                    pauseRefillable = if (base.paused) base.pauseRefillable else false,
                                    maxBudgetCny = maxBudgetCny,
                                    accumulatedCostCny = accumulatedCostCny,
                                    carriedCostCny = base.carriedCostCny ?: carriedCost,
                                    comicManifestPath = canonicalManifest.absolutePath,
                                    batchId = batchId
                                )
                            }
                            resultChapter?.id ?: input.chapterId
                        }
                    } catch (stop: IllegalStateException) {
                        if (stop !is BudgetExceededException && stop !is ComicCheckpointException) throw stop
                        accumulatedCostCny = try {
                            readCumulativeCostCny()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            accumulatedCostCny
                        }
                        val doneNow = coordinator.progress.value.completedChapters
                        val pausedPct = ((doneNow.toFloat() / total.toFloat()) * 100f).toInt().coerceIn(0, 99)
                        val msg = stop.message?.takeIf { it.isNotBlank() } ?: "漫画批次已暂停，已保存断点"
                        val reason = when {
                            stop is ComicCheckpointException -> WorkerCheckpoint.PAUSE_REASON_COMIC_CHECKPOINT
                            else -> WorkerCheckpoint.PAUSE_REASON_PRODUCTION_GUARD
                        }
                        checkpointStore.update(workName) { current ->
                            val base = current ?: WorkerCheckpoint(
                                workName = workName,
                                mode = MODE_BATCH_COMIC,
                                projectId = projectId,
                                comicManifestPath = canonicalManifest.absolutePath
                            )
                            base.copy(
                                projectId = base.projectId.ifBlank { projectId },
                                currentIndex = doneNow,
                                progressPercent = pausedPct,
                                lastStage = if (base.paused) base.lastStage else msg,
                                paused = true,
                                pauseReason = if (base.paused) base.pauseReason else reason,
                                pauseRefillable = false,
                                maxBudgetCny = maxBudgetCny,
                                accumulatedCostCny = accumulatedCostCny,
                                carriedCostCny = base.carriedCostCny ?: carriedCost,
                                comicManifestPath = canonicalManifest.absolutePath,
                                batchId = batchId
                            )
                        }
                        return@withContext Result.success(
                            workDataOf(
                                KEY_PROJECT_ID to projectId,
                                KEY_WORK_NAME to workName,
                                KEY_STAGE to STAGE_PAUSED,
                                KEY_PROGRESS_PERCENT to pausedPct,
                                KEY_OK_COUNT to doneNow,
                                KEY_ERROR_MESSAGE to msg
                            )
                        )
                    }

                    val pausedCheckpoint = checkpointStore.load(workName)
                    if (pausedCheckpoint?.paused == true) {
                        Result.success(
                            workDataOf(
                                KEY_PROJECT_ID to projectId,
                                KEY_WORK_NAME to workName,
                                KEY_STAGE to STAGE_PAUSED,
                                KEY_PROGRESS_PERCENT to ((batchProgress.completedChapters.toFloat() / total.toFloat()) * 100f).toInt().coerceIn(0, 100),
                                KEY_OK_COUNT to batchProgress.completedChapters,
                                KEY_STATUS_MESSAGE to pausedCheckpoint.lastStage
                            )
                        )
                    } else if (batchProgress.failedChapterNumbers.isNotEmpty()) {
                        Result.failure(
                            workDataOf(
                                KEY_PROJECT_ID to projectId,
                                KEY_OK_COUNT to batchProgress.completedChapters,
                                KEY_FAIL_COUNT to batchProgress.failedChapterNumbers.size,
                                KEY_ERROR_MESSAGE to "部分漫画话次生成失败：第${batchProgress.failedChapterNumbers.joinToString("、")}话（已保存断点）"
                            )
                        )
                    } else {
                        if (checkpointStore.deleteIfNotPaused(workName)) {
                            ComicBatchCoordinator.removeFinishedManifest(canonicalManifest, batchId)
                        }
                        Result.success(
                            if (moderationWarnings.isEmpty()) {
                                workDataOf(
                                    KEY_PROJECT_ID to projectId,
                                    KEY_STAGE to STAGE_COMPLETED,
                                    KEY_PROGRESS_PERCENT to 100,
                                    KEY_OK_COUNT to batchProgress.completedChapters
                                )
                            } else {
                                workDataOf(
                                    KEY_PROJECT_ID to projectId,
                                    KEY_STAGE to STAGE_COMPLETED,
                                    KEY_PROGRESS_PERCENT to 100,
                                    KEY_OK_COUNT to batchProgress.completedChapters,
                                    KEY_FAIL_COUNT to moderationWarnings.size,
                                    KEY_STATUS_MESSAGE to "已完成（含 ${moderationWarnings.size} 处审核拦截跳过：${moderationWarnings.take(3).joinToString("；")}）"
                                )
                            }
                        )
                    }
            }
        } catch (ce: CancellationException) {
            if (checkpointStore.load(workName)?.lastStage == STAGE_TIMEOUT_CHECKPOINT) {
                return Result.retry()
            }
            throw ce
        } catch (err: Exception) {
            val (errorCategory, isRetryable) = classifyWorkerError(err)
            val currentCp = checkpointStore.load(workName)
            val attempt = (currentCp?.transientFailureCount ?: 0) + 1
            if (isRetryable && attempt <= MAX_RETRY_ATTEMPTS) {
                checkpointStore.update(workName) { current ->
                    val base = current ?: WorkerCheckpoint(
                        workName,
                        MODE_BATCH_COMIC,
                        projectId = projectId,
                        maxBudgetCny = maxBudgetCny,
                        carriedCostCny = carriedCost,
                        accumulatedCostCny = accumulatedCostCny,
                        comicManifestPath = canonicalManifest.absolutePath,
                        batchId = batchId
                    )
                    base.copy(
                        transientFailureCount = attempt,
                        lastStage = if (base.paused) base.lastStage else "网络波动，准备自动重试 ($attempt/$MAX_RETRY_ATTEMPTS)",
                        pauseReason = if (base.paused) base.pauseReason else "",
                        pauseRefillable = if (base.paused) base.pauseRefillable else false
                    )
                }
                Result.retry()
            } else {
                val errorMessage = if (errorCategory == ERROR_CATEGORY_MODERATION) {
                    "触发云端内容审核拦截，请调整提示词后重试：${err.message ?: ERROR_CATEGORY_MODERATION}"
                } else {
                    err.message ?: "batch_comic_failed"
                }
                Result.failure(
                    workDataOf(
                        KEY_PROJECT_ID to projectId,
                        KEY_ERROR_CATEGORY to errorCategory,
                        KEY_ERROR_MESSAGE to errorMessage
                    )
                )
            }
        }
    }
}

/**
 * 章节改编和漫画批量生成任务的完整入队参数。
 *
 * 参数同时以 tag 形式写入 WorkRequest，使进程重启后仍能无损重建任务
 * （WorkInfo 不暴露 inputData）。旧版本的充电旁路标签不参与恢复或调度。
 */
data class BackgroundJobSpec(
    val mode: String,
    val episodeId: String = "",
    val projectId: String = "",
    val episodeIds: List<String> = emptyList(),
    val burnSubtitles: Boolean = true,
    val enableAutoLipSync: Boolean = false,
    val maxBudgetCny: Double = 0.0,
    val targetShotCount: Int = 8,
    val maxConcurrency: Int = 1,
    val batchId: String = "",
    val assembly: String? = null,
    val comicManifestPath: String = "",
    val comicRouteDigest: String = "",
    // A legacy project-scoped work name must not change when its ledger receives a persistent ID.
    val legacyComicLedgerId: String = ""
) {

    val ledgerId: String get() = batchId.ifBlank { legacyComicLedgerId }

    // Keep WorkManager's admission key stable while isolating each batch's files and progress.
    val workName: String
        get() = if (batchId.isEmpty()) uniqueWorkName else "${uniqueWorkName}_run_$batchId"

    val uniqueWorkName: String
        get() = when (mode) {
            BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS -> "batch_adapt_$projectId"
            BatchGenerationWorker.MODE_BATCH_COMIC -> "batch_comic_$projectId"
            else -> "batch_ep_$episodeId"
        }

    fun toTags(): Set<String> = toTags(manifestRef = null)

    fun toTags(manifestRef: String?): Set<String> = buildSet {
        add(workName)
        if (batchId.isNotEmpty()) add("$TAG_PREFIX_BATCH$batchId")
        if (legacyComicLedgerId.isNotBlank()) add("$TAG_PREFIX_COMIC_LEDGER$legacyComicLedgerId")
        add(BatchGenerationWorker::class.java.name)
        add("$TAG_PREFIX_MODE$mode")
        if (episodeId.isNotEmpty()) add("$TAG_PREFIX_EPISODE$episodeId")
        if (projectId.isNotEmpty()) add("$TAG_PREFIX_PROJECT$projectId")
        val cleanManifestRef = manifestRef?.trim().orEmpty()
        if (cleanManifestRef.isNotEmpty()) {
            add("$TAG_PREFIX_EPISODES_MANIFEST$cleanManifestRef")
        } else if (episodeIds.isNotEmpty() && !WorkerPayloadManifestStore.shouldOffloadEpisodeIds(episodeIds)) {
            add("$TAG_PREFIX_EPISODES${episodeIds.joinToString(",")}")
        }
        if (episodeIds.isNotEmpty()) {
            add(TAG_EXPLICIT_SCOPE)
            add(TAG_PREFIX_SCOPE_HASH + scopeHash(episodeIds))
        }
        if (maxBudgetCny > 0.0) add("$TAG_PREFIX_BUDGET$maxBudgetCny")
        add("$TAG_PREFIX_TARGET_SHOT_COUNT${targetShotCount.coerceAtLeast(1)}")
        add("$TAG_PREFIX_MAX_CONCURRENCY${maxConcurrency.coerceIn(1, MAX_BATCH_ADAPT_CONCURRENCY)}")
        if (comicManifestPath.isNotEmpty()) add("$TAG_PREFIX_COMIC_MANIFEST$comicManifestPath")
        if (comicRouteDigest.isNotBlank()) add("$TAG_PREFIX_COMIC_ROUTES$comicRouteDigest")
    }

    companion object {
        const val TAG_PREFIX_MODE = "hg_mode="
        const val TAG_PREFIX_BATCH = "hg_batch="
        const val TAG_PREFIX_EPISODE = "hg_episode="
        const val TAG_PREFIX_PROJECT = "hg_project="
        const val TAG_PREFIX_EPISODES = "hg_episodes="
        const val TAG_PREFIX_EPISODES_MANIFEST = "hg_episodes_manifest="
        const val TAG_PREFIX_COMIC_MANIFEST = "hg_comic_manifest="
        private const val TAG_PREFIX_COMIC_ROUTES = "hg_comic_routes="
        private const val TAG_PREFIX_COMIC_LEDGER = "hg_comic_ledger="
        const val TAG_EXPLICIT_SCOPE = "hg_explicit_scope"
        private const val TAG_PREFIX_SCOPE_HASH = "hg_scope_sha256="

        private fun scopeHash(ids: List<String>): String {
            val encoded = Json.encodeToString(ids).toByteArray(Charsets.UTF_8)
            return java.security.MessageDigest.getInstance("SHA-256").digest(encoded)
                .joinToString("") { "%02x".format(it) }
        }

        fun matchesScope(tags: Collection<String>, ids: List<String>): Boolean {
            val hashes = tags.filter { it.startsWith(TAG_PREFIX_SCOPE_HASH) }
            if (ids.isEmpty() && (TAG_EXPLICIT_SCOPE in tags || tags.any {
                    it.startsWith(TAG_PREFIX_EPISODES_MANIFEST) || it.startsWith(TAG_PREFIX_EPISODES)
                })) return false
            return hashes.isEmpty() || hashes.singleOrNull() == TAG_PREFIX_SCOPE_HASH + scopeHash(ids)
        }
        const val TAG_PREFIX_BURN = "hg_burn="
        const val TAG_PREFIX_ASSEMBLY = "hg_render="
        const val TAG_PREFIX_LIP_SYNC = "hg_lipsync="
        const val TAG_PREFIX_BUDGET = "hg_budget="
        const val TAG_PREFIX_TARGET_SHOT_COUNT = "hg_target_shots="
        const val TAG_PREFIX_MAX_CONCURRENCY = "hg_concurrency="

        /** 从 WorkInfo.tags 还原入队参数；无法识别时返回 null。 */
        fun fromTags(tags: Collection<String>): BackgroundJobSpec? {
            fun value(prefix: String): String? =
                tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()?.takeIf { it.isNotEmpty() }

            val explicitMode = value(TAG_PREFIX_MODE)
            val episodeId = value(TAG_PREFIX_EPISODE).orEmpty()
            val projectId = value(TAG_PREFIX_PROJECT).orEmpty()
            val resolvedMode = when {
                explicitMode == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS -> BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS
                explicitMode == BatchGenerationWorker.MODE_BATCH_COMIC -> BatchGenerationWorker.MODE_BATCH_COMIC
                tags.any { it.startsWith("batch_adapt_") } -> BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS
                tags.any { it.startsWith("batch_comic_") } -> BatchGenerationWorker.MODE_BATCH_COMIC
                else -> return null
            }

            val isProjectScoped = resolvedMode == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS ||
                resolvedMode == BatchGenerationWorker.MODE_BATCH_COMIC

            val fallbackTargetId = when (resolvedMode) {
                BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS ->
                    tags.firstOrNull { it.startsWith("batch_adapt_") }?.removePrefix("batch_adapt_").orEmpty()
                BatchGenerationWorker.MODE_BATCH_COMIC ->
                    tags.firstOrNull { it.startsWith("batch_comic_") }?.removePrefix("batch_comic_").orEmpty()
                else -> ""
            }

            val resolvedEpisodeId = episodeId.ifEmpty {
                if (isProjectScoped) "" else fallbackTargetId
            }
            val resolvedProjectId = projectId.ifEmpty {
                if (isProjectScoped) fallbackTargetId else ""
            }
            if (resolvedEpisodeId.isEmpty() && resolvedProjectId.isEmpty()) return null

            val manifestRef = value(TAG_PREFIX_EPISODES_MANIFEST)
            val resolvedEpisodeIds = if (!manifestRef.isNullOrEmpty()) {
                WorkerPayloadManifestStore.readEpisodeIdsFromPath(manifestRef, expectedWorkName = tags.firstOrNull {
                    it.startsWith("batch_comic_") || it.startsWith("batch_adapt_")
                })
            } else {
                value(TAG_PREFIX_EPISODES)
                    ?.split(',')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.distinct()
                    .orEmpty()
            }
            if (!matchesScope(tags, resolvedEpisodeIds)) return null

            val rawBudget = value(TAG_PREFIX_BUDGET)
            val assembly = value(TAG_PREFIX_ASSEMBLY)?.let { raw ->
                runCatching { Json.decodeFromString<String>(raw) }.getOrDefault(raw)
            }
            val budget = if (rawBudget == null) 0.0 else rawBudget.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0 } ?: return null
            val legacyLedger = value(TAG_PREFIX_COMIC_LEDGER).orEmpty()
            if (legacyLedger.isNotEmpty() && (resolvedMode != BatchGenerationWorker.MODE_BATCH_COMIC ||
                value(TAG_PREFIX_BATCH) != null || normalizeComicBatchId(legacyLedger) != legacyLedger)) return null
            return BackgroundJobSpec(
                mode = resolvedMode,
                batchId = value(TAG_PREFIX_BATCH).orEmpty(),
                legacyComicLedgerId = legacyLedger,
                episodeId = resolvedEpisodeId,
                projectId = resolvedProjectId,
                episodeIds = resolvedEpisodeIds,
                burnSubtitles = value(TAG_PREFIX_BURN) != "0",
                assembly = assembly,
                enableAutoLipSync = value(TAG_PREFIX_LIP_SYNC) == "1",
                maxBudgetCny = budget,
                targetShotCount = value(TAG_PREFIX_TARGET_SHOT_COUNT)?.toIntOrNull()?.coerceAtLeast(1) ?: 8,
                maxConcurrency = value(TAG_PREFIX_MAX_CONCURRENCY)?.toIntOrNull()?.coerceIn(1, MAX_BATCH_ADAPT_CONCURRENCY) ?: 1,
                comicManifestPath = value(TAG_PREFIX_COMIC_MANIFEST).orEmpty(),
                comicRouteDigest = value(TAG_PREFIX_COMIC_ROUTES).orEmpty()
            )
        }
    }
}

object BatchGenerationScheduler {
    private const val TAG_COMIC_RESUME_VERSION = "hg_comic_resume_version="
    const val TAG_IGNORE_POWER_LIMITS = "hg_ignore_power_limits"
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scheduling = Mutex()

    internal fun cleanupIfCancelled(context: Context, id: UUID, tags: Set<String>) {
        val app = context.applicationContext ?: context
        cleanupScope.launch {
            runCatching {
                val name = BackgroundJobSpec.fromTags(tags)?.workName ?: return@launch
                scheduling.withLock {
                    val jobs = WorkManager.getInstance(app).getWorkInfosByTag(name).get()
                    if (jobs.none { it.id == id && it.state == WorkInfo.State.CANCELLED } ||
                        jobs.any { !it.state.isFinished }) return@launch
                    val store = WorkerCheckpointStore(app)
                    val owner = store.load(name)?.requestId.orEmpty()
                    if (owner.isEmpty() && jobs.any { it.state == WorkInfo.State.FAILED }) return@launch
                    if (store.deleteIfNotPaused(name, if (owner.isEmpty()) "" else id.toString())) {
                        WorkerPayloadManifestStore(app).delete(name)
                    }
                }
            }
        }
    }

    private suspend fun cancelLocked(context: Context, manager: WorkManager, info: WorkInfo): Boolean {
        manager.cancelWorkById(info.id).result.awaitOperation()
        if (manager.getWorkInfoById(info.id).get()?.state != WorkInfo.State.CANCELLED) return false
        cleanupIfCancelled(context, info.id, info.tags)
        return true
    }

    suspend fun cancel(context: Context, info: WorkInfo): Boolean = withContext(Dispatchers.IO) {
        scheduling.withLock {
            cancelLocked(context, WorkManager.getInstance(context), info)
        }
    }

    suspend fun enqueueBatchAdaptChapters(
        context: Context,
        projectId: String,
        episodeIds: List<String> = emptyList(),
        targetShotCount: Int = 8,
        maxConcurrency: Int = 1,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "projectId 不能为空" }

        val cleanedEpisodeIds = normalizedSelection(episodeIds)
        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
                batchId = UUID.randomUUID().toString().replace("-", ""),
                projectId = cleanProjectId,
                episodeIds = cleanedEpisodeIds,
                targetShotCount = targetShotCount.coerceAtLeast(1),
                maxConcurrency = maxConcurrency.coerceIn(1, MAX_BATCH_ADAPT_CONCURRENCY)
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    suspend fun activeComicManifestPaths(
        context: Context,
        projectId: String? = null
    ): Set<String> = withContext(Dispatchers.IO) {
        val manager = WorkManager.getInstance(context)
        val infos = manager.getWorkInfosByTag(BatchGenerationWorker::class.java.name).get()
        infos.asSequence()
            .filterNot { it.state.isFinished }
            .mapNotNull { BackgroundJobSpec.fromTags(it.tags) }
            .filter { spec ->
                spec.mode == BatchGenerationWorker.MODE_BATCH_COMIC &&
                    (projectId == null || spec.projectId == projectId) &&
                    spec.comicManifestPath.isNotBlank()
            }
            .mapNotNull { runCatching { File(it.comicManifestPath).canonicalPath }.getOrNull() }
            .toSet()
    }

    suspend fun enqueueBatchComicGeneration(
        context: Context,
        projectId: String,
        manifestFile: File,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false,
        maxBudgetCny: Double? = null,
        expectedBatchId: String? = null,
        routeDigest: String = ""
    ): String {
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "projectId 不能为空" }
        val appFilesDir = (context.applicationContext ?: context).filesDir
        val allowedDir = File(appFilesDir, "comic_batches").canonicalFile
        val canonicalManifest = manifestFile.canonicalFile
        require(canonicalManifest.parentFile == allowedDir && canonicalManifest.isFile) {
            "漫画批次断点路径无效或不存在"
        }
        val initialPayload = ComicBatchCoordinator.ensureBatchIdentity(canonicalManifest)
        require(initialPayload != null && initialPayload.projectId == cleanProjectId && initialPayload.chapters.isNotEmpty()) {
            "漫画批次任务清单缺失或已损坏"
        }
        val effectiveMaxBudget = (maxBudgetCny ?: initialPayload.maxBudgetCny).also {
            require(it.isFinite() && it >= 0.0) { "批次预算无效" }
        }
        val batchId = normalizeComicBatchId(initialPayload.batchId)
            ?: error("漫画批次任务清单身份无效")
        check(expectedBatchId == null || expectedBatchId == batchId) {
            "漫画批次清单已变化，请重新核对任务"
        }
        val checkpoint = WorkerCheckpointStore(context).comicCheckpoint(canonicalManifest, initialPayload)
        val workBatchId = checkpoint?.toJobSpec()?.batchId ?: batchId
        val spec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_BATCH_COMIC,
            batchId = workBatchId,
            legacyComicLedgerId = if (workBatchId.isBlank()) batchId else "",
            projectId = cleanProjectId,
            maxBudgetCny = effectiveMaxBudget,
            comicRouteDigest = routeDigest.ifBlank { checkpoint?.comicRouteDigest.orEmpty() },
            comicManifestPath = canonicalManifest.absolutePath
        )
        // A comic manifest may have been paused in the background and then resumed in the
        // foreground. Its paused checkpoint belongs to the
        // same persistent batch ID, so continuing this manifest is an explicit resume.
        return enqueue(
            context = context,
            spec = spec,
            policy = policy,
            ignorePowerLimits = ignorePowerLimits,
            existingWorkPolicy = ExistingWorkPolicy.REPLACE,
            resumeFrom = checkpoint
        )
    }

    /**
     * Applies the configured network requirement and power gates; [ignorePowerLimits] drops the
     * charging and battery gates while keeping the network requirement.
     */
    fun resolveConstraintsForSpec(
        spec: BackgroundJobSpec,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): Constraints {
        val safePolicy = policy.sanitized()
        return safePolicy.toConstraints(ignorePowerLimits)
    }

    private fun normalizedSelection(ids: List<String>): List<String> {
        require(ids.none { it.isBlank() || ',' in it }) { "指定的章节 ID 无效" }
        return ids.map { it.trim() }.distinct()
    }

    fun buildInputDataAndManifestRef(
        spec: BackgroundJobSpec,
        ignorePowerLimits: Boolean = false,
        manifestStore: WorkerPayloadManifestStore,
        existingWorkPolicy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
    ): Pair<Data, String?> {
        val workName = spec.workName
        val cleanedEpisodeIds = normalizedSelection(spec.episodeIds)
        val isReplace = existingWorkPolicy == ExistingWorkPolicy.REPLACE
        val manifestPath = if (WorkerPayloadManifestStore.shouldOffloadEpisodeIds(cleanedEpisodeIds)) {
            manifestStore.writeEpisodeIds(
                workName = workName,
                episodeIds = cleanedEpisodeIds,
                replaceExisting = isReplace
            ).absolutePath
        } else {
            if (isReplace) {
                manifestStore.delete(workName)
            }
            null
        }
        val data = workDataOf(
            BatchGenerationWorker.KEY_WORK_NAME to workName,
            BatchGenerationWorker.KEY_MODE to spec.mode,
            BatchGenerationWorker.KEY_IGNORE_POWER_LIMITS to ignorePowerLimits,
            BatchGenerationWorker.KEY_EPISODE_ID to spec.episodeId,
            BatchGenerationWorker.KEY_PROJECT_ID to spec.projectId,
            BatchGenerationWorker.KEY_EPISODE_IDS to if (manifestPath != null) "" else cleanedEpisodeIds.joinToString(","),
            BatchGenerationWorker.KEY_EPISODE_IDS_MANIFEST to manifestPath.orEmpty(),
            BatchGenerationWorker.KEY_MAX_BUDGET_CNY to spec.maxBudgetCny.coerceAtLeast(0.0),
            BatchGenerationWorker.KEY_TARGET_SHOT_COUNT to spec.targetShotCount.coerceAtLeast(1),
            BatchGenerationWorker.KEY_MAX_CONCURRENCY to spec.maxConcurrency.coerceIn(1, MAX_BATCH_ADAPT_CONCURRENCY),
            BatchGenerationWorker.KEY_COMIC_MANIFEST_PATH to spec.comicManifestPath,
            BatchGenerationWorker.KEY_COMIC_ROUTE_DIGEST to spec.comicRouteDigest
        )
        return data to manifestPath
    }

    suspend fun enqueue(
        context: Context,
        spec: BackgroundJobSpec,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false,
        existingWorkPolicy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP,
        resumeFrom: WorkerCheckpoint? = null
    ): String = withContext(Dispatchers.IO) {
        scheduling.withLock {
            enqueueAndAwait(context, spec, policy, ignorePowerLimits, existingWorkPolicy, resumeFrom)
        }
    }

    suspend fun pauseTrashedProject(context: Context, repository: DramaRepository, projectId: String) =
        withContext(Dispatchers.IO) {
            val jobs = WorkManager.getInstance(context).getWorkInfosByTag(BatchGenerationWorker::class.java.name).get()
            for (job in jobs.filterNot { it.state.isFinished }) {
                val spec = BackgroundJobSpec.fromTags(job.tags) ?: continue
                if (spec.projectId == projectId || (spec.episodeId.isNotBlank() &&
                        repository.dao.getEpisode(spec.episodeId)?.projectId == projectId)) {
                    pauseWork(context, spec.workName, spec)
                }
            }
        }

    /**
     * 暂停指定后台任务并持久化侧车断点；随后取消当前 WorkManager 调度。
     */
    suspend fun pauseWork(
        context: Context,
        workName: String,
        fallbackSpec: BackgroundJobSpec? = null
    ): WorkerCheckpoint? = scheduling.withLock {
        val cleanName = workName.trim()
        if (cleanName.isEmpty()) return null
        val store = WorkerCheckpointStore(context)
        if (fallbackSpec != null && fallbackSpec.workName != cleanName) return null
        val manager = WorkManager.getInstance(context)
        val active = withContext(Dispatchers.IO) { manager.getWorkInfosByTag(cleanName).get().filterNot { it.state.isFinished } }
        if (active.isEmpty()) return null
        var previous: WorkerCheckpoint? = null
        val updated = store.update(cleanName) { existing ->
            previous = existing
            // A queued comic resume has not consumed the pause yet. Invalidate its version before cancellation.
            if (existing?.paused == true) return@update existing.takeIf { it.mode == BatchGenerationWorker.MODE_BATCH_COMIC }
            when {
                existing != null -> existing.copy(
                    paused = true,
                    lastStage = "已手动暂停并保存断点",
                    updatedAtMs = System.currentTimeMillis(),
                    pauseReason = WorkerCheckpoint.PAUSE_REASON_MANUAL,
                    pauseRefillable = false
                )
                fallbackSpec != null -> WorkerCheckpoint(
                    workName = cleanName,
                    mode = fallbackSpec.mode,
                    projectId = fallbackSpec.projectId,
                    episodeId = fallbackSpec.episodeId,
                    episodeIds = fallbackSpec.episodeIds,
                    paused = true,
                    lastStage = "已手动暂停并保存断点",
                    burnSubtitles = fallbackSpec.burnSubtitles,
                    assembly = fallbackSpec.assembly,
                    enableAutoLipSync = fallbackSpec.enableAutoLipSync,
                    maxBudgetCny = fallbackSpec.maxBudgetCny,
                    targetShotCount = fallbackSpec.targetShotCount.coerceAtLeast(1),
                    comicManifestPath = fallbackSpec.comicManifestPath,
                    comicRouteDigest = fallbackSpec.comicRouteDigest,
                    batchId = fallbackSpec.ledgerId,
                    pauseReason = WorkerCheckpoint.PAUSE_REASON_MANUAL,
                    pauseRefillable = false
                )
                else -> null
            }
        }
        if (updated == null) return null
        try {
            withContext(NonCancellable) {
                active.forEach { manager.cancelWorkById(it.id).result.awaitOperation() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (error: Exception) {
            store.update(cleanName) {
                if (it == updated) previous ?: updated.copy(
                    paused = false,
                    lastStage = "暂停失败",
                    pauseReason = "",
                    pauseRefillable = false
                ) else null
            }
            throw error
        }
        updated
    }

    /**
     * Latest known cumulative batch spend for resume validation. Falls back to the checkpoint
     * when the app repository or ledger is unavailable.
     */
    suspend fun latestCumulativeSpendCny(context: Context, checkpoint: WorkerCheckpoint, strict: Boolean = false): Double {
        fun fallback(): Double {
            check(!strict) { "无法读取漫画批次账本，请核实费用后续跑" }
            return checkpoint.accumulatedCostCny
        }
        val repository = ((context.applicationContext ?: context) as? HuangguoApp)?.getRepositoryOrNull()
            ?: return fallback()
        val ledgerId = when (checkpoint.mode) {
            BatchGenerationWorker.MODE_BATCH_COMIC -> {
                val manifestId = checkpoint.comicManifestPath.trim().takeIf { it.isNotEmpty() }?.let { path ->
                    runCatching {
                        ComicBatchCoordinator.readJobPayload(File(path))?.batchId
                    }.getOrNull()?.let(::normalizeComicBatchId)
                }
                normalizeComicBatchId(checkpoint.batchId)
                    ?: normalizeComicBatchId(checkpoint.toJobSpec().batchId)
                    ?: manifestId
            }
            else -> null
        } ?: return fallback()
        val recorded = try {
            repository.batchCostCny(ledgerId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            return fallback()
        }
        if (!recorded.isFinite() || recorded < 0.0) return fallback()
        val frozen = if (checkpoint.mode == BatchGenerationWorker.MODE_BATCH_COMIC) runCatching {
            ComicBatchCoordinator.carriedCost(File(checkpoint.comicManifestPath), ledgerId)
        }.getOrNull() else null
        val carried = frozen ?: checkpoint.carriedCostCny ?: (checkpoint.accumulatedCostCny - recorded).coerceAtLeast(0.0)
        return carried + recorded
    }

    /**
     * 从侧车断点恢复执行已暂停或超时的后台任务。
     */
    suspend fun resumeWork(
        context: Context,
        workName: String,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false,
        maxBudgetCnyOverride: Double? = null,
        preferFallbackModel: Boolean = false
    ): String? = scheduling.withLock {
        resumeLocked(context, workName, policy, ignorePowerLimits, maxBudgetCnyOverride, preferFallbackModel)
    }

    /** Caller must hold [scheduling]; [resumeWork] is the public entry point. */
    private suspend fun resumeLocked(
        context: Context,
        workName: String,
        policy: BackgroundWorkPolicy,
        ignorePowerLimits: Boolean,
        maxBudgetCnyOverride: Double?,
        preferFallbackModel: Boolean = false
    ): String? {
        val cleanName = workName.trim()
        if (cleanName.isEmpty()) return null
        val store = WorkerCheckpointStore(context)
        val checkpoint = store.load(cleanName) ?: return null
        if (checkpoint.toJobSpec().workName != cleanName) return null
        val manager = WorkManager.getInstance(context)
        val active = withContext(Dispatchers.IO) { manager.getWorkInfosForUniqueWork(checkpoint.toJobSpec().uniqueWorkName).get() }
        check(active.none { !it.state.isFinished }) { "已有任务正在执行，无法重复恢复" }
        val resolvedBudget = maxBudgetCnyOverride?.takeIf { it.isFinite() && it >= 0.0 }
        if (maxBudgetCnyOverride != null && resolvedBudget == null) return null
        if (checkpoint.mode == BatchGenerationWorker.MODE_BATCH_COMIC) {
            val file = File(checkpoint.comicManifestPath).canonicalFile
            if (file.parentFile != File(context.filesDir, "comic_batches").canonicalFile || ComicBatchCoordinator.isRunning(file)) return null
            val meta = ComicBatchCoordinator.readJobPayload(file) ?: return null
            val id = checkpoint.batchId.ifBlank { checkpoint.toJobSpec().batchId }
            if (meta.projectId != checkpoint.projectId || (id.isNotBlank() && id != meta.batchId)) return null
        }
        val spec = checkpoint.toJobSpec().copy(maxBudgetCny = resolvedBudget ?: checkpoint.maxBudgetCny)
        return withContext(NonCancellable + Dispatchers.IO) {
            enqueueAndAwait(context, spec, policy, ignorePowerLimits, ExistingWorkPolicy.KEEP, checkpoint, preferFallbackModel = preferFallbackModel)
        }
    }

    private suspend fun enqueueAndAwait(
        context: Context,
        spec: BackgroundJobSpec,
        policy: BackgroundWorkPolicy,
        ignorePowerLimits: Boolean,
        existingWorkPolicy: ExistingWorkPolicy,
        resumeFrom: WorkerCheckpoint? = null,
        preferFallbackModel: Boolean = false
    ): String {
        val workName = spec.workName
        require(workName.isNotBlank()) { "后台任务名称不能为空" }
        require(spec.maxBudgetCny.isFinite() && spec.maxBudgetCny >= 0.0) { "批次预算无效" }
        val manager = WorkManager.getInstance(context)
        val active = manager.getWorkInfosForUniqueWork(spec.uniqueWorkName).get().filterNot { it.state.isFinished }
        check(active.all { existingWorkPolicy == ExistingWorkPolicy.REPLACE && workName in it.tags &&
            it.state == WorkInfo.State.ENQUEUED }) { "已有任务正在排队或执行，请在队列中查看" }
        val store = WorkerCheckpointStore(context)
        val checkpoint = store.load(workName)
        check(checkpoint != null || !store.checkpointFile(workName).exists()) { "断点损坏，无法确认已完成章节和费用" }
        if (resumeFrom != null) check(checkpoint == resumeFrom) { "断点已变化，请刷新后重试" }
        else {
            check(checkpoint?.paused != true) { "任务已暂停，请从断点恢复" }
        }
        if (checkpoint != null) {
            check(checkpoint.toJobSpec().workName == workName && checkpoint.mode == spec.mode &&
                (spec.episodeIds.isEmpty() || checkpoint.episodeIds.isEmpty() || spec.episodeIds == checkpoint.episodeIds)) {
                "任务范围与断点不符，请检查原任务"
            }
        }
        val manifestStore = WorkerPayloadManifestStore(context)
        // Keep the previous manifest usable if WorkManager rejects the replacement.
        val (inputData, manifestPath) = buildInputDataAndManifestRef(spec, ignorePowerLimits, manifestStore)
        var queuedSpec = spec
        val requestData = Data.Builder().putAll(inputData).apply {
            if (preferFallbackModel) putBoolean(BatchGenerationWorker.KEY_PREFER_FALLBACK_MODEL, true)
            if (checkpoint != null) putLong(BatchGenerationWorker.KEY_RESUME_VERSION, checkpoint.updatedAtMs)
            if (spec.mode == BatchGenerationWorker.MODE_BATCH_COMIC) {
                val file = File(spec.comicManifestPath).canonicalFile
                check(file.parentFile == File(context.filesDir, "comic_batches").canonicalFile) { "漫画批次路径无效" }
                val meta = checkNotNull(ComicBatchCoordinator.ensureBatchIdentity(file)) { "漫画批次断点已变化或正在执行" }
                check(meta.projectId == spec.projectId &&
                    (spec.ledgerId.isBlank() || spec.ledgerId == meta.batchId) &&
                    (checkpoint == null || (File(checkpoint.comicManifestPath).canonicalFile == file &&
                        (checkpoint.batchId.isBlank() || checkpoint.batchId == meta.batchId)))) { "漫画批次已被替换" }
                if (checkpoint != null) {
                    checkpoint.requireComicResumeBudget(spec.maxBudgetCny,
                        latestCumulativeSpendCny(context, checkpoint, strict = true))
                }
                putString(BatchGenerationWorker.KEY_COMIC_BATCH_ID, meta.batchId)
                if (spec.batchId.isBlank()) queuedSpec = spec.copy(legacyComicLedgerId = meta.batchId)
            }
        }.build()
        val builder = OneTimeWorkRequestBuilder<BatchGenerationWorker>()
            .setInputData(requestData)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRequest.MIN_BACKOFF_MILLIS, TimeUnit.MILLISECONDS)
            .setConstraints(resolveConstraintsForSpec(spec, policy, ignorePowerLimits))
        builder.addTag(TAG_GENERATION_WORK)
        if (ignorePowerLimits) builder.addTag(TAG_IGNORE_POWER_LIMITS)
        if (checkpoint != null && spec.mode == BatchGenerationWorker.MODE_BATCH_COMIC) {
            builder.addTag("$TAG_COMIC_RESUME_VERSION${checkpoint.updatedAtMs}")
        }
        queuedSpec.copy(episodeIds = normalizedSelection(spec.episodeIds)).toTags(manifestPath).forEach(builder::addTag)
        val request = builder.build()
        if (spec.mode == BatchGenerationWorker.MODE_BATCH_COMIC) {
            // The caller could have left the session while waiting for scheduling or ledger I/O.
            currentCoroutineContext().ensureActive()
            currentCoroutineContext()[ComicCallBudget]?.ensureCurrent()
        }
        withContext(NonCancellable) {
            try {
                manager.enqueueUniqueWork(spec.uniqueWorkName, existingWorkPolicy, request).result.awaitOperation()
            } catch (error: Exception) {
                WorkerPayloadManifestStore.deleteManifestAtPath(manifestPath)
                throw error
            }
            if (manager.getWorkInfoById(request.id).get() == null) {
                WorkerPayloadManifestStore.deleteManifestAtPath(manifestPath)
                error("任务未入队，请检查是否已有同类任务")
            }
            if (checkpoint != null && spec.mode != BatchGenerationWorker.MODE_BATCH_COMIC) {
                store.confirmResume(workName, checkpoint.updatedAtMs, spec.maxBudgetCny, request.id.toString())
            }
        }
        return workName
    }

    private suspend fun ListenableFuture<*>.awaitOperation() {
        suspendCancellableCoroutine<Unit> { continuation ->
            addListener({
                try {
                    get()
                    continuation.resumeWith(Result.success(Unit))
                } catch (error: Exception) {
                    continuation.resumeWith(Result.failure(error.cause ?: error))
                }
            }, Executor { command -> command.run() })
        }
    }

    suspend fun relaxQueuedWorkConstraints(
        context: Context,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
    ): Int = withContext(Dispatchers.IO) {
        scheduling.withLock {
            val manager = WorkManager.getInstance(context)
            manager.getWorkInfosByTag(TAG_GENERATION_WORK).get()
                .filter { it.state == WorkInfo.State.ENQUEUED }
                .count { info ->
                    val spec = BackgroundJobSpec.fromTags(info.tags) ?: return@count false
                    val ignorePowerLimits = TAG_IGNORE_POWER_LIMITS in info.tags
                    if (info.constraints == resolveConstraintsForSpec(spec, policy, ignorePowerLimits)) return@count false
                    val checkpoint = WorkerCheckpointStore(context).load(spec.workName)
                    val version = info.tags.singleOrNull { it.startsWith(TAG_COMIC_RESUME_VERSION) }
                        ?.removePrefix(TAG_COMIC_RESUME_VERSION)?.toLongOrNull()
                    val pending = checkpoint?.takeIf {
                        spec.mode == BatchGenerationWorker.MODE_BATCH_COMIC && it.updatedAtMs == version
                    }
                    val validOwnership = pending != null ||
                        (version == null && (checkpoint == null || checkpoint.requestId.isEmpty())) ||
                        checkpoint?.requestId == info.id.toString()
                    if (!validOwnership) return@count false
                    runCatchingCancellable {
                        enqueueAndAwait(
                            context = context,
                            spec = spec,
                            policy = policy,
                            ignorePowerLimits = ignorePowerLimits,
                            existingWorkPolicy = ExistingWorkPolicy.REPLACE,
                            resumeFrom = pending
                        )
                    }.isSuccess
                }
        }
    }

    /** Requeues work with the configured network, charging and battery constraints. */
    suspend fun requeue(
        context: Context,
        task: WorkInfo,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        preferFallbackModel: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        scheduling.withLock {
            val manager = WorkManager.getInstance(context)
            val latest = manager.getWorkInfoById(task.id).get()
            check(latest != null && latest.state == task.state &&
                (latest.state == WorkInfo.State.FAILED || latest.state == WorkInfo.State.CANCELLED ||
                    latest.state == WorkInfo.State.ENQUEUED)) {
                "任务状态已变化，请刷新队列"
            }
            val spec = checkNotNull(BackgroundJobSpec.fromTags(latest.tags)) { "无法还原任务参数或章节清单，请检查断点" }
            val runNow = latest.state == WorkInfo.State.ENQUEUED
            val checkpoint = WorkerCheckpointStore(context).load(spec.workName)
            val version = latest.tags.singleOrNull { it.startsWith(TAG_COMIC_RESUME_VERSION) }
                ?.removePrefix(TAG_COMIC_RESUME_VERSION)?.toLongOrNull()
            val pending = checkpoint?.takeIf {
                (spec.mode == BatchGenerationWorker.MODE_BATCH_COMIC && it.updatedAtMs == version) ||
                    (latest.state == WorkInfo.State.CANCELLED && it.requestId == latest.id.toString())
            }
            check(pending != null || (version == null && (checkpoint == null || checkpoint.requestId.isEmpty())) ||
                checkpoint?.requestId == latest.id.toString()) {
                "该任务已有更新的执行记录，请从最新断点恢复"
            }
            // A finished job whose checkpoint is paused can only continue through the breakpoint;
            // enqueueing it as a fresh run would fail the paused guard and lose the saved progress.
            if (!runNow && checkpoint?.paused == true) {
                return@withLock checkNotNull(
                    resumeLocked(context, spec.workName, policy, ignorePowerLimits = false, maxBudgetCnyOverride = null, preferFallbackModel = preferFallbackModel)
                ) { "任务已暂停，需从断点恢复；断点已变化或无法恢复，请刷新队列后重试" }
            }
            enqueueAndAwait(context, pending?.toJobSpec() ?: spec, policy, ignorePowerLimits = false,
                if (runNow) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, resumeFrom = pending, preferFallbackModel = preferFallbackModel)
        }
    }

    suspend fun discardCheckpoint(context: Context, workName: String) = withContext(Dispatchers.IO) {
        scheduling.withLock {
            require(workName.isNotBlank())
            val jobs = WorkManager.getInstance(context).getWorkInfosByTag(workName).get()
            check(jobs.all { it.state.isFinished }) { "任务仍在运行，无法丢弃断点" }
            val checkpoint = WorkerCheckpointStore(context).load(workName)
            if (checkpoint?.mode == BatchGenerationWorker.MODE_BATCH_COMIC && checkpoint.comicManifestPath.isNotBlank()) {
                val file = File(checkpoint.comicManifestPath).canonicalFile
                if (file.parentFile == File(context.filesDir, "comic_batches").canonicalFile) {
                    val meta = ComicBatchCoordinator.readJobPayload(file)
                    val id = checkpoint.batchId.ifBlank { checkpoint.toJobSpec().batchId }
                    if (meta != null && meta.projectId == checkpoint.projectId && meta.batchId == id) {
                        check(ComicBatchCoordinator.discardBatchManifest(context.filesDir, file,
                            activeComicManifestPaths(context, checkpoint.projectId), meta)) { "漫画断点已变化或正在执行" }
                    }
                }
            }
            check(WorkerPayloadManifestStore(context).delete(workName)) { "章节清单删除失败" }
            check(WorkerCheckpointStore(context).delete(workName)) { "断点删除失败" }
        }
    }

    suspend fun pruneCompletedWork(context: Context) = withContext(Dispatchers.IO) {
        scheduling.withLock {
            val manager = WorkManager.getInstance(context)
            manager.pruneWork().result.awaitOperation()
            val activeManifestRefs = manager
                .getWorkInfosByTag(TAG_GENERATION_WORK)
                .get()
                .asSequence()
                .filterNot { it.state.isFinished }
                .flatMap { it.tags.asSequence() }
                .filter { it.startsWith(BackgroundJobSpec.TAG_PREFIX_EPISODES_MANIFEST) }
                .map { it.removePrefix(BackgroundJobSpec.TAG_PREFIX_EPISODES_MANIFEST) }
                .toSet()
            WorkerPayloadManifestStore(context).pruneOrphanedManifests(
                protectedManifestRefs = activeManifestRefs
            )
        }
    }

    suspend fun cancelAllGenerationWork(context: Context): Int = withContext(Dispatchers.IO) {
        scheduling.withLock {
            val manager = WorkManager.getInstance(context)
            val active = manager.getWorkInfosByTag(TAG_GENERATION_WORK).get().filterNot { it.state.isFinished }
            var cancelled = 0
            var failures = 0
            for (info in active) {
                try {
                    if (cancelLocked(context, manager, info)) cancelled++
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    failures++
                }
            }
            check(failures == 0) { "已取消 $cancelled 个后台任务，另有 $failures 个未能确认取消" }
            cancelled
        }
    }

    const val TAG_GENERATION_WORK = "hg_generation_work"
}
