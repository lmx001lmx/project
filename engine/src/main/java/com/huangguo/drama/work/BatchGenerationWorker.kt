package com.huangguo.drama.work

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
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
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.normalizeComicBatchId
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.comic.comicBatchFile
import com.huangguo.drama.comic.isUsable
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.EpisodeAssemblyOptions
import com.huangguo.drama.data.renderEpisode
import com.huangguo.drama.data.adaptImportedChapterFaithfullyImpl
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.remote.AutoEpisodeDirector
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.needsVoiceover
import com.huangguo.drama.media.VideoQualityInspector
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.data.generateAllShotsInEpisodeImpl
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.UnconfirmedVideoSubmission
import com.huangguo.drama.data.BatchCostLimit
import com.huangguo.drama.data.CorruptedProjectLifecycleException
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.batchCostCny
import com.huangguo.drama.data.isProjectTrashed
import com.huangguo.drama.data.requireProductionAllowed
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.remote.EpisodeBatchItemResult
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
    val updatedAtMs: Long = System.currentTimeMillis(),
    val transientFailureCount: Int = 0,
    val failedEpisodeMessages: Map<String, String> = emptyMap(),
    // Frozen before the first request billed by operation ID. A crash must never absorb
    // newly recorded charges into the pre-migration checkpoint balance.
    val carriedCostCny: Double? = null,
    val requestId: String = "",
    val assembly: EpisodeAssemblyOptions? = null,
    val comicManifestPath: String = "",
    // Persistent batch ledger identity (comic manifests and comic worker checkpoints share it).
    val batchId: String = "",
    val comicChapterCount: Int = 0,
    val pauseReason: String = "",
    val pauseRefillable: Boolean = false,
    val comicRouteDigest: String = "",
    val comicAuthOpCapCny: Double? = null,
    val comicAuthProjectCapCny: Double? = null
) {
    companion object {
        const val PAUSE_REASON_MANUAL = "manual"
        const val PAUSE_REASON_TIMEOUT = "timeout"
        const val PAUSE_REASON_BATCH_BUDGET = "batch_budget"
        const val PAUSE_REASON_HARD_BUDGET = "hard_budget"
        const val PAUSE_REASON_COMIC_CHECKPOINT = "comic_checkpoint"
    }

    fun requiresBudgetRefill(): Boolean {
        if (pauseReason.isNotBlank()) return pauseReason == PAUSE_REASON_BATCH_BUDGET
        if (pauseRefillable) return true
        return lastStage.contains("预算熔断") ||
            (mode == BatchGenerationWorker.MODE_BATCH_COMIC && lastStage.contains("批次预算上限"))
    }

    fun requireComicResumeBudget(cap: Double, spent: Double) {
        require(cap.isFinite() && cap >= maxBudgetCny && spent.isFinite() && spent >= 0.0 &&
            (!requiresBudgetRefill() || cap > maxOf(maxBudgetCny, spent))) {
            "批次预算不足，请提高累计上限再继续"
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
        comicRouteDigest = comicRouteDigest,
        comicAuthOpCapCny = comicAuthOpCapCny,
        comicAuthProjectCapCny = comicAuthProjectCapCny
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
        } catch (_: Exception) {
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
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
    require(manifestCap.isFinite() && manifestCap >= 0.0 && requested.isFinite() && requested >= manifestCap) {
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

    // Non-comic jobs can acknowledge enqueue immediately. Comics must first verify the priced routes and ledger.
    fun confirmResume(workName: String, version: Long, budget: Double, requestId: String = workerId): WorkerCheckpoint? = lock.withLock {
        require(budget.isFinite() && budget >= 0.0)
        val current = loadUnlocked(workName) ?: return@withLock null
        if (current.mode == BatchGenerationWorker.MODE_BATCH_COMIC) return@withLock null
        if (current.updatedAtMs != version) return@withLock current.takeIf {
            requestId.isNotEmpty() && it.requestId == requestId && !it.paused && it.maxBudgetCny == budget
        }
        writeUnlocked(current.copy(maxBudgetCny = budget, paused = false,
            pauseReason = "", pauseRefillable = false,
            requestId = requestId, lastStage = "准备从断点恢复执行"), current).second
    }

    /** Always take the manifest lock before the queue lock, including during foreground admission. */
    fun admitComicWork(
        file: File, meta: ComicBatchJobMetadata, name: String, version: Long, cap: Double,
        recorded: Double, approvedRoutes: String, liveRoutes: String,
        authOpCap: Double? = null, authProjCap: Double? = null,
        approvedByUser: Boolean = false,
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
            val retry = current != null && current.requestId == workerId && !current.paused && current.maxBudgetCny == cap
            check(when {
                version >= 0 -> current?.updatedAtMs == version || retry
                else -> current == null || retry || (!current.paused && current.requestId.isBlank())
            }) { "漫画队列断点已变化，请重新核对任务" }
            val routes = approvedRoutes.ifBlank { current?.comicRouteDigest.orEmpty() }
            val effectiveOpCap = authOpCap ?: current?.comicAuthOpCapCny
            // A fresh, bounded approval may replace the old Agent threshold. Ordinary queue
            // resumes still inherit it. Independent project/monthly hard stops remain in the ledger.
            if (approvedByUser) require(authOpCap != null && authOpCap.isFinite() && authOpCap >= 0.0 &&
                authProjCap == null && approvedRoutes.isNotBlank()) { "漫画单次审批缺少金额或计价信息" }
            val effectiveProjCap = if (approvedByUser) null else authProjCap ?: current?.comicAuthProjectCapCny
            check((effectiveOpCap == null && effectiveProjCap == null) || routes.isNotBlank()) {
                "漫画模型计价摘要缺失，请从漫画创建页重新确认费用"
            }
            check(routes.isBlank() || routes == liveRoutes) { "漫画模型或计价已变化，请从漫画创建页重新确认费用后续跑" }
            val balance = current?.carriedCostCny ?: ((current?.accumulatedCostCny ?: 0.0) - recorded).coerceAtLeast(0.0)
            val admission = ComicBatchCoordinator.admitBudget(file, meta, cap, recorded, balance, loadChapter) { spent ->
                current?.requireComicResumeBudget(cap, spent)
            }
            val base = current ?: WorkerCheckpoint(name, scoped.mode, projectId = meta.projectId)
            writeUnlocked(base.copy(requestId = workerId, batchId = meta.batchId, comicManifestPath = file.canonicalPath,
                comicRouteDigest = liveRoutes, comicAuthOpCapCny = effectiveOpCap,
                comicAuthProjectCapCny = effectiveProjCap, comicChapterCount = meta.chapters.size,
                carriedCostCny = admission.second, accumulatedCostCny = admission.second + recorded, maxBudgetCny = cap,
                paused = false, pauseReason = "", pauseRefillable = false,
                lastStage = if (retry) base.lastStage else "准备执行漫画批次"), current)
            admission
        }
    }

    /** Android 15 can exhaust its quota before runGeneration even starts. A queued refill is still unapproved. */
    fun pauseComicOnTimeout(name: String, spec: BackgroundJobSpec?, version: Long): WorkerCheckpoint? = lock.withLock {
        val current = loadUnlocked(name)
        if (current == null && (version >= 0 || checkpointFile(name).exists() || spec == null)) return@withLock null
        if (current != null) {
            if (current.mode != BatchGenerationWorker.MODE_BATCH_COMIC) return@withLock null
            if (current.paused) return@withLock current
            if (current.requestId != workerId && current.updatedAtMs != version) return@withLock null
        } else if (spec?.mode != BatchGenerationWorker.MODE_BATCH_COMIC || spec.workName != name) return@withLock null
        val base = current ?: checkNotNull(spec).let {
            WorkerCheckpoint(name, it.mode, projectId = it.projectId, maxBudgetCny = it.maxBudgetCny,
                batchId = it.ledgerId, comicManifestPath = it.comicManifestPath, comicRouteDigest = it.comicRouteDigest,
                comicAuthOpCapCny = it.comicAuthOpCapCny, comicAuthProjectCapCny = it.comicAuthProjectCapCny)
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
 * 大批量任务（如 500+ 章节/剧集 ID）的外置清单存储（`files/queue_manifests/<workName>_episodes.json`），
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
                    "AI短剧后台制片",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "后台多章自动成片与媒体处理进度保活通知"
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
        if (Build.VERSION.SDK_INT < 35) {
            val result = runGeneration()
            if (isWorkSuccess(result)) inputData.getString(KEY_WORK_NAME)?.let { name ->
                WorkerCheckpointStore(applicationContext, id.toString()).deleteIfNotPaused(name)
            }
            return result
        }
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
        val burnSubtitles = inputData.getBoolean(KEY_BURN_SUBTITLES, true)
        val enableLipSync = inputData.getBoolean(KEY_ENABLE_LIP_SYNC, false)
        val maxBudgetCny = inputData.getDouble(KEY_MAX_BUDGET_CNY, 0.0)
        if (!maxBudgetCny.isFinite() || maxBudgetCny < 0.0) {
            return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "批次预算无效"))
        }
        val targetShotCount = inputData.getInt(KEY_TARGET_SHOT_COUNT, 8).coerceAtLeast(1)
        val workName = inputData.getString(KEY_WORK_NAME)?.trim()?.takeIf { it.isNotEmpty() }
            ?: BackgroundJobSpec(
                mode = mode,
                episodeId = rawEpisodeId,
                projectId = rawProjectId,
                episodeIds = targetEpisodeIds,
                burnSubtitles = burnSubtitles,
                enableAutoLipSync = enableLipSync,
                maxBudgetCny = maxBudgetCny,
                targetShotCount = targetShotCount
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

        val validateCompletion: suspend (String) -> Boolean = { epId ->
            isCurrentEpisodeDelivery(repository, rawProjectId, epId, mode, burnSubtitles)
        }
        val resolvedEpisodeIds = if (mode == MODE_AUTO_PRODUCE_PROJECT || mode == MODE_BATCH_ADAPT_CHAPTERS ||
            mode == MODE_MERGE_LONG_FILM) {
            val requested = try {
                val available = repository.dao.getEpisodeSummaries(rawProjectId).sortedBy { it.episodeNumber }.map { it.id }
                if (mode == MODE_BATCH_ADAPT_CHAPTERS && available.isEmpty() && targetEpisodeIds.isEmpty() &&
                    existingCheckpoint == null && repository.dao.getProject(rawProjectId) != null) {
                    return Result.success(workDataOf(KEY_PROJECT_ID to rawProjectId, KEY_STAGE to STAGE_COMPLETED,
                        KEY_PROGRESS_PERCENT to 100, KEY_OK_COUNT to 0))
                }
                val scope = resolveProjectScope(rawProjectId, mode, targetEpisodeIds, existingCheckpoint) { available }
                if (scope == null && existingCheckpoint?.projectId == rawProjectId && existingCheckpoint.mode == mode &&
                    mode != MODE_MERGE_LONG_FILM) {
                    // Deleted or moved chapters also invalidate the saved progress when the scope is rejected.
                    revalidateCompleted(checkpointStore, workName, validateCompletion)
                }
                scope
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "无法读取项目章节范围"))
            } ?: return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "章节范围为空、已变化或不属于当前项目"))
            // Persist the resolved selection before the first paid call or a possible timeout.
            val checkpoint = checkpointStore.update(workName) { current ->
                current?.copy(episodeIds = requested) ?: WorkerCheckpoint(workName, mode, projectId = rawProjectId,
                    episodeIds = requested, burnSubtitles = burnSubtitles, enableAutoLipSync = enableLipSync,
                    maxBudgetCny = maxBudgetCny, targetShotCount = targetShotCount)
            }
            if (checkpoint?.paused != false) return Result.retry()
            requested
        } else emptyList()

        if (mode == MODE_AUTO_PRODUCE_PROJECT) {
            val cleanProjectId = rawProjectId.takeIf { it.isNotEmpty() }
            tryPromoteForeground("多章自动制片中", 0, mode)
            return runAutoProduceProjectWithCheckpoint(
                projectId = cleanProjectId,
                episodeIds = resolvedEpisodeIds,
                burnSubtitles = burnSubtitles,
                enableLipSync = enableLipSync,
                maxBudgetCny = maxBudgetCny,
                runAttemptCount = runAttemptCount,
                startedAtMs = startedAtMs,
                checkpointStore = checkpointStore,
                workName = workName,
                manifestPath = inputData.getString(KEY_EPISODE_IDS_MANIFEST),
                onProgress = { progress ->
                    setProgress(progress)
                    val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "多章自动制片中"
                    val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                    tryPromoteForeground(stage, percent, mode)
                },
                produceEpisode = { epId, burn, lipSync, reportEpProgress ->
                    repository.requireProductionAllowed(rawProjectId)
                    require(repository.dao.getEpisode(epId)?.projectId == rawProjectId) { "章节已删除或归属已变化" }
                    repository.produceEpisodeAuto(
                        episodeId = epId,
                        burnSubtitles = burn,
                        enableAutoLipSync = lipSync,
                        onProgress = { p ->
                            reportEpProgress(p.stage, p.currentStep, p.totalSteps)
                        }
                    )
                },
                perRequestBudgetGuard = true,
                validateCompletion = validateCompletion,
                readBatchCostCny = { operationId -> repository.batchCostCny(operationId) }
            )
        }

        if (mode == MODE_MERGE_LONG_FILM) {
            val cleanProjectId = rawProjectId.takeIf { it.isNotEmpty() }
            tryPromoteForeground("后台拼接长片成片中", 0, mode)
            val result = executeMergeLongFilmWork(
                projectId = cleanProjectId,
                episodeIds = resolvedEpisodeIds,
                runAttemptCount = runAttemptCount,
                startedAtMs = startedAtMs,
                checkpointStore = checkpointStore,
                workName = workName,
                onProgress = { progress ->
                    setProgress(progress)
                    val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "后台拼接长片成片中"
                    val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                    tryPromoteForeground(stage, percent, mode)
                },
                merger = { projId, epIds, reportPercent ->
                    repository.mergeChaptersToLongFilm(
                        projectId = projId,
                        episodeIds = epIds,
                        onProgress = reportPercent
                    ).map { it.first.absolutePath }
                }
            )
            if (isWorkSuccess(result) && checkpointStore.deleteIfNotPaused(workName)) {
                WorkerPayloadManifestStore.deleteManifestAtPath(inputData.getString(KEY_EPISODE_IDS_MANIFEST))
            }
            return result
        }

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
                    KEY_ERROR_MESSAGE to (error.message ?: "无法核实漫画批次断点或预算").take(300)))
            }
        }

        if (mode == MODE_BATCH_ADAPT_CHAPTERS) {
            val cleanProjectId = rawProjectId.takeIf { it.isNotEmpty() }
            tryPromoteForeground("后台批量拆解章节中", 0, mode)
            // Keep the persisted scope intact, but avoid reloading the entire book for each skipped chapter.
            val populated = repository.dao.getProjectEpisodeProgress(rawProjectId)
                .filter { it.totalShots > 0 }.mapTo(hashSetOf()) { it.episodeId }
            populated.removeAll(existingCheckpoint?.completedEpisodeIds.orEmpty().toSet())
            val result = executeBatchAdaptChaptersWork(
                projectId = cleanProjectId,
                episodeIds = resolvedEpisodeIds,
                runAttemptCount = runAttemptCount,
                startedAtMs = startedAtMs,
                checkpointStore = checkpointStore,
                workName = workName,
                targetShotCount = targetShotCount,
                validateCompletion = validateCompletion,
                alreadyPopulated = populated,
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
                    repository.adaptImportedChapterFaithfullyImpl(epId, targetShotCount,
                        onlyIfEmpty = true, expectedProjectId = projId).map { if (it.isEmpty()) 0 else 1 }
                }
            )
            if (isWorkSuccess(result) && checkpointStore.deleteIfNotPaused(workName)) {
                WorkerPayloadManifestStore.deleteManifestAtPath(inputData.getString(KEY_EPISODE_IDS_MANIFEST))
            }
            return result
        }

        val cleanEpisodeId = rawEpisodeId.takeIf { it.isNotEmpty() }
            ?: return Result.failure(
                workDataOf(KEY_ERROR_MESSAGE to "missing_episode_id")
            )

        if (mode == MODE_ASSEMBLE_EPISODE) {
            val assembly = try {
                inputData.getString(KEY_ASSEMBLY)?.takeIf { it.isNotEmpty() }?.let {
                    Json.decodeFromString<EpisodeAssemblyOptions>(it)
                }
            } catch (_: IllegalArgumentException) {
                return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "后台成片参数损坏，请重新入队"))
            }
            tryPromoteForeground("后台合成单集成片中", 0, mode)
            val result = executeAssembleEpisodeWork(
                episodeId = cleanEpisodeId,
                burnSubtitles = burnSubtitles,
                assembly = assembly,
                runAttemptCount = runAttemptCount,
                startedAtMs = startedAtMs,
                checkpointStore = checkpointStore,
                workName = workName,
                onProgress = { progress ->
                    setProgress(progress)
                    val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "后台合成单集成片中"
                    val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                    tryPromoteForeground(stage, percent, mode)
                },
                assembler = { epId, burn, reportPercent ->
                    repository.renderEpisode(epId, burn, assembly ?: EpisodeAssemblyOptions(), onProgress = reportPercent)
                }
            )
            if (isWorkSuccess(result)) {
                checkpointStore.deleteIfNotPaused(workName)
            }
            return result
        }

        if (mode == MODE_AUTO_PRODUCE_EPISODE) {
            tryPromoteForeground("单集自动制片中", 0, mode)
            return executeAutoProduceWork(
                episodeId = cleanEpisodeId,
                burnSubtitles = burnSubtitles,
                enableLipSync = enableLipSync,
                runAttemptCount = runAttemptCount,
                onProgress = { progress ->
                    setProgress(progress)
                    val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "单集自动制片中"
                    val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                    tryPromoteForeground(stage, percent, mode)
                },
                producer = { id, burn, lipSync, reportStepProgress ->
                    repository.produceEpisodeAuto(
                        episodeId = id,
                        burnSubtitles = burn,
                        enableAutoLipSync = lipSync,
                        onProgress = { p ->
                            val percent = if (p.totalSteps > 0) {
                                ((p.currentStep.toFloat() / p.totalSteps.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                            } else {
                                0
                            }
                            reportStepProgress(p.stage, percent)
                        }
                    )
                }
            )
        }

        tryPromoteForeground("批量分镜生成中", 0, mode)
        return executeBatchWork(
            episodeId = cleanEpisodeId,
            runAttemptCount = runAttemptCount,
            onProgress = { progress ->
                setProgress(progress)
                val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "批量分镜生成中"
                val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                tryPromoteForeground(stage, percent, mode)
            },
            generator = { id ->
                repository.generateAllShotsInEpisodeImpl(id, enableTailFrameChaining = true) { error ->
                    if (!classifyWorkerError(error).second) throw error
                }
            }
        )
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
        const val MODE_SHOTS_ONLY = "shots_only"
        const val MODE_AUTO_PRODUCE_EPISODE = "auto_produce_episode"
        const val MODE_AUTO_PRODUCE_PROJECT = "auto_produce_project"
        const val MODE_ASSEMBLE_EPISODE = "assemble_episode"
        const val MODE_MERGE_LONG_FILM = "merge_long_film"
        const val MODE_BATCH_ADAPT_CHAPTERS = "batch_adapt_chapters"
        const val MODE_BATCH_COMIC = "batch_comic"
        const val KEY_COMIC_MANIFEST_PATH = "comic_manifest_path"
        internal const val KEY_COMIC_BATCH_ID = "comic_batch_id"
        internal const val KEY_COMIC_ROUTE_DIGEST = "comic_route_digest"
        internal const val KEY_COMIC_AUTH_OP_CAP = "comic_auth_op_cap"
        internal const val KEY_COMIC_AUTH_PROJ_CAP = "comic_auth_proj_cap"
        internal const val KEY_COMIC_USER_APPROVED = "comic_user_approved"
        const val KEY_BURN_SUBTITLES = "burn_subtitles"
        const val KEY_ASSEMBLY = "episode_assembly"
        const val KEY_ENABLE_LIP_SYNC = "enable_lip_sync"
        const val KEY_MAX_BUDGET_CNY = "max_budget_cny"
        const val KEY_TARGET_SHOT_COUNT = "target_shot_count"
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
                MODE_ASSEMBLE_EPISODE,
                MODE_MERGE_LONG_FILM,
                MODE_AUTO_PRODUCE_EPISODE,
                MODE_AUTO_PRODUCE_PROJECT -> true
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
            MODE_AUTO_PRODUCE_PROJECT -> "多章自动制片中"
            MODE_AUTO_PRODUCE_EPISODE -> "单集自动制片中"
            MODE_ASSEMBLE_EPISODE -> "后台合成单集成片中"
            MODE_MERGE_LONG_FILM -> "后台拼接长片成片中"
            MODE_BATCH_ADAPT_CHAPTERS -> "后台批量拆解章节中"
            MODE_BATCH_COMIC -> "后台批量生成漫画中"
            else -> "AI短剧后台制片中"
        }

        /** Legacy battery helpers remain callable but never delay or retry production work. */
        internal fun hasSafeBatteryForGeneration(
            context: Context,
            policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
        ): Boolean = true

        fun isBatteryLevelSafe(
            level: Int,
            scale: Int,
            charging: Boolean,
            policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
        ): Boolean = true

        fun resolveWorkMode(rawMode: String?): String? {
            val normalized = rawMode?.trim().orEmpty()
            return when {
                normalized.isEmpty() || normalized == MODE_SHOTS_ONLY -> MODE_SHOTS_ONLY
                normalized == MODE_AUTO_PRODUCE_EPISODE -> MODE_AUTO_PRODUCE_EPISODE
                normalized == MODE_AUTO_PRODUCE_PROJECT -> MODE_AUTO_PRODUCE_PROJECT
                normalized == MODE_ASSEMBLE_EPISODE -> MODE_ASSEMBLE_EPISODE
                normalized == MODE_MERGE_LONG_FILM -> MODE_MERGE_LONG_FILM
                normalized == MODE_BATCH_ADAPT_CHAPTERS -> MODE_BATCH_ADAPT_CHAPTERS
                normalized == MODE_BATCH_COMIC -> MODE_BATCH_COMIC
                else -> null
            }
        }

        private val HTTP_401_403_REGEX = Regex("(?<!\\d)(401|403)(?!\\d)")
        private val HTTP_402_REGEX = Regex("(?<!\\d)402(?!\\d)")
        private val HTTP_429_REGEX = Regex("(?<!\\d)429(?!\\d)")
        private val HTTP_5XX_REGEX = Regex("(?<!\\d)5\\d{2}(?!\\d)")

        fun classifyWorkerError(throwable: Throwable): Pair<String, Boolean> {
            val chain = generateSequence(throwable) { it.cause }.take(6).toList()
            if (chain.any { it is UnconfirmedVideoSubmission || it.message.orEmpty().contains("视频提交结果待核实") }) {
                return ERROR_CATEGORY_UNKNOWN to false
            }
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

        suspend fun isCurrentEpisodeDelivery(
            repository: DramaRepository, projectId: String, episodeId: String, mode: String, burnSubtitles: Boolean
        ): Boolean = withContext(Dispatchers.IO) {
            fun usableVideo(path: String): Boolean {
                val file = File(path)
                return path.isNotBlank() && file.isFile && file.canRead() &&
                    file.length() >= AutoEpisodeDirector.MIN_VALID_VIDEO_BYTES &&
                    VideoQualityInspector.hasKnownVideoContainerSignature(file)
            }
            val episode = repository.dao.getEpisode(episodeId) ?: return@withContext false
            if (episode.projectId != projectId || repository.dao.getProject(projectId) == null) return@withContext false
            val shots = repository.dao.getEpisodeShots(episodeId)
            if (shots.isEmpty() || shots.any { it.projectId != projectId }) return@withContext false
            if (mode == MODE_BATCH_ADAPT_CHAPTERS) return@withContext true
            if (mode != MODE_AUTO_PRODUCE_PROJECT || episode.burnSubtitles != burnSubtitles ||
                episode.exportedAt <= 0L || !usableVideo(episode.exportedVideoPath)) {
                return@withContext false
            }
            shots.all { shot ->
                shot.statusName == ShotStatus.COMPLETED.name && !repository.isVideoGenerating(shot.id) &&
                    usableVideo(shot.lipSyncedVideoPath.ifBlank { shot.localVideoPath }) && !shot.toDomain().needsVoiceover()
            } && repository.dao.getEpisode(episodeId) == episode && repository.dao.getEpisodeShots(episodeId) == shots
        }

        /** Reconcile before skipping any work, and again before deleting a successful checkpoint. */
        internal suspend fun revalidateCompleted(
            store: WorkerCheckpointStore, name: String, valid: suspend (String) -> Boolean
        ): Boolean {
            val saved = store.load(name) ?: return true
            val scope = saved.episodeIds.toHashSet()
            val done = saved.completedEpisodeIds.distinct().filter { it in scope && valid(it) }
            if (done == saved.completedEpisodeIds) return true
            val verified = done.toHashSet()
            checkNotNull(store.update(name) { current ->
                if (current == null || current.completedEpisodeIds != saved.completedEpisodeIds ||
                    current.episodeIds != saved.episodeIds) return@update null
                val firstPending = current.episodeIds.indexOfFirst { it !in verified }
                current.copy(completedEpisodeIds = done,
                    currentIndex = if (firstPending < 0) current.episodeIds.size else firstPending,
                    progressPercent = done.size * 100 / current.episodeIds.size.coerceAtLeast(1),
                    lastStage = if (current.paused) current.lastStage else "部分章节或成片已失效，需重新处理")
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

        suspend fun executeBatchWork(
            episodeId: String?,
            runAttemptCount: Int,
            onProgress: suspend (Data) -> Unit = {},
            generator: suspend (String) -> Pair<Int, Int>
        ): Result {
            val cleanEpisodeId = episodeId?.trim()?.takeIf { it.isNotEmpty() }
                ?: return Result.failure(
                    workDataOf(KEY_ERROR_MESSAGE to "missing_episode_id")
                )
            val safeAttemptCount = runAttemptCount.coerceAtLeast(0)

            return try {
                onProgress(
                    workDataOf(
                        KEY_EPISODE_ID to cleanEpisodeId,
                        KEY_STAGE to STAGE_RUNNING
                    )
                )

                val (rawOk, rawFail) = generator(cleanEpisodeId)
                val ok = rawOk.coerceAtLeast(0)
                val fail = rawFail.coerceAtLeast(0)

                if (ok == 0 && fail == 0) {
                    Result.failure(workDataOf(KEY_EPISODE_ID to cleanEpisodeId, KEY_ERROR_MESSAGE to "该集暂无可生成的分镜"))
                } else if (ok == 0) {
                    if (safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.failure(
                            workDataOf(
                                KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_OK_COUNT to ok,
                                KEY_FAIL_COUNT to fail,
                                KEY_ERROR_MESSAGE to "all_shots_failed"
                            )
                        )
                    }
                } else {
                    if (fail > 0) Result.failure(
                        workDataOf(
                            KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_OK_COUNT to ok,
                            KEY_FAIL_COUNT to fail,
                            KEY_ERROR_MESSAGE to "partial_shot_failure"
                        )
                    ) else Result.success(
                        workDataOf(
                            KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_STAGE to STAGE_COMPLETED,
                            KEY_OK_COUNT to ok,
                            KEY_FAIL_COUNT to fail
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val (errorCategory, isRetryable) = classifyWorkerError(e)
                if (isRetryable && safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                    Result.retry()
                } else {
                    Result.failure(
                        workDataOf(
                            KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_ERROR_CATEGORY to errorCategory,
                            KEY_ERROR_MESSAGE to (e.message ?: "batch_generation_failed")
                        )
                    )
                }
            }
        }

        suspend fun executeAutoProduceWork(
            episodeId: String?,
            burnSubtitles: Boolean = true,
            enableLipSync: Boolean = false,
            runAttemptCount: Int,
            onProgress: suspend (Data) -> Unit = {},
            producer: suspend (
                episodeId: String,
                burnSubtitles: Boolean,
                enableLipSync: Boolean,
                reportStepProgress: (stage: String, percent: Int) -> Unit
            ) -> kotlin.Result<AutoProductionSummary>
        ): Result {
            val cleanEpisodeId = episodeId?.trim()?.takeIf { it.isNotEmpty() }
                ?: return Result.failure(
                    workDataOf(KEY_ERROR_MESSAGE to "missing_episode_id")
                )
            val safeAttemptCount = runAttemptCount.coerceAtLeast(0)

            val progressChannel = Channel<Data>(Channel.UNLIMITED)
            return coroutineScope {
                val progressJob = launch {
                    for (data in progressChannel) {
                        try {
                            onProgress(data)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // 进度上报异常不阻断主生产链路
                        }
                    }
                }
                try {
                    progressChannel.trySend(
                        workDataOf(
                            KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_STAGE to STAGE_RUNNING,
                            KEY_PROGRESS_PERCENT to 0
                        )
                    )

                    val result = producer(
                        cleanEpisodeId,
                        burnSubtitles,
                        enableLipSync
                    ) { stage, percent ->
                        progressChannel.trySend(
                            workDataOf(
                                KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_STAGE to stage.ifBlank { STAGE_RUNNING },
                                KEY_PROGRESS_PERCENT to percent.coerceIn(0, 100)
                            )
                        )
                    }

                    progressChannel.close()
                    progressJob.join()

                    val err = result.exceptionOrNull()
                    if (err != null) {
                        if (err is CancellationException || err is Error) {
                            throw err
                        }
                        if (err is SafeTimeoutYieldException) {
                            return@coroutineScope Result.retry()
                        }
                        val (errorCategory, isRetryable) = classifyWorkerError(err)
                        return@coroutineScope if (isRetryable && safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_EPISODE_ID to cleanEpisodeId,
                                    KEY_ERROR_CATEGORY to errorCategory,
                                    KEY_ERROR_MESSAGE to (err.message ?: "auto_produce_failed")
                                )
                            )
                        }
                    }

                    val summary = result.getOrThrow()
                    val exportedPath = summary.exportedVideoPath?.trim().orEmpty()
                    val okCount = summary.videosSucceeded.coerceAtLeast(0)
                    val failCount = summary.videosFailed.coerceAtLeast(0)
                    summary.budgetPauseReason?.let { reason ->
                        return@coroutineScope Result.failure(workDataOf(KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_ERROR_CATEGORY to ERROR_CATEGORY_BUDGET, KEY_ERROR_MESSAGE to reason.take(1000),
                            KEY_FAIL_COUNT to failCount))
                    }
                    if (!summary.isCompleteDelivery()) {
                        terminalFailure(summary.notes)?.let { (category, message) ->
                            return@coroutineScope Result.failure(workDataOf(KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_ERROR_CATEGORY to category, KEY_ERROR_MESSAGE to message, KEY_FAIL_COUNT to failCount))
                        }
                        return@coroutineScope if (safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_EPISODE_ID to cleanEpisodeId,
                                    KEY_OK_COUNT to okCount,
                                    KEY_FAIL_COUNT to failCount,
                                    KEY_ERROR_MESSAGE to "auto_produce_no_exported_video"
                                )
                            )
                        }
                    }

                    Result.success(
                        workDataOf(
                            KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_STAGE to STAGE_COMPLETED,
                            KEY_PROGRESS_PERCENT to 100,
                            KEY_OK_COUNT to okCount,
                            KEY_FAIL_COUNT to failCount,
                            KEY_LIP_SYNC_WARNING to lipSyncWarning(summary.lipSyncFailures.size,
                                summary.lipSyncFailures.keys.take(5).map { "第${it}镜" }),
                            KEY_EXPORTED_PATH to exportedPath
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
                    if (isRetryable && safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.failure(
                            workDataOf(
                                KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_ERROR_CATEGORY to errorCategory,
                                KEY_ERROR_MESSAGE to (e.message ?: "auto_produce_failed")
                            )
                        )
                    }
                } finally {
                    progressChannel.close()
                }
            }
        }

        private fun AutoProductionSummary.isCompleteDelivery(): Boolean =
            budgetPauseReason == null && totalShots > 0 && videosSucceeded == totalShots &&
                videosFailed == 0 && !exportedVideoPath.isNullOrBlank()

        // Never send raw provider errors or per-shot maps through WorkManager Data.
        private fun lipSyncWarning(failedShots: Int, locations: List<String>): String {
            if (failedShots == 0) return ""
            val examples = locations.joinToString("、") + if (failedShots > locations.size) "等" else ""
            return "$failedShots 个分镜对口型失败（$examples），已用原视频完成交付"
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
            assembly: EpisodeAssemblyOptions? = null
        ): Boolean {
            if (checkpointStore == null || workName.isBlank()) {
                return safeAttemptCount < MAX_RETRY_ATTEMPTS
            }
            var previousCount = 0
            checkpointStore.update(workName) { existing ->
                previousCount = existing?.transientFailureCount?.coerceAtLeast(0) ?: 0
                val nextCount = previousCount + 1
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
            return previousCount < MAX_RETRY_ATTEMPTS
        }

        suspend fun runAutoProduceProjectWithCheckpoint(
            projectId: String?,
            episodeIds: List<String>,
            burnSubtitles: Boolean = true,
            enableLipSync: Boolean = false,
            maxBudgetCny: Double = 0.0,
            runAttemptCount: Int = 0,
            startedAtMs: Long = System.currentTimeMillis(),
            nowProvider: () -> Long = { System.currentTimeMillis() },
            safeTimeoutMs: Long = SAFE_TIMEOUT_MS,
            checkpointStore: WorkerCheckpointStore,
            workName: String,
            manifestPath: String? = null,
            onProgress: suspend (Data) -> Unit = {},
            produceEpisode: suspend (
                episodeId: String,
                burnSubtitles: Boolean,
                enableLipSync: Boolean,
                reportEpisodeProgress: (stage: String, currentStep: Int, totalSteps: Int) -> Unit
            ) -> kotlin.Result<AutoProductionSummary>,
            estimateEpisodeCostCny: (suspend (
                episodeId: String,
                summary: AutoProductionSummary?
            ) -> Double)? = null,
            readBatchCostCny: (suspend (operationId: String) -> Double)? = null,
            perRequestBudgetGuard: Boolean = false,
            validateCompletion: (suspend (String) -> Boolean)? = null
        ): Result {
            val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
            val rawProjectId = cleanProjectId.orEmpty()
            if (validateCompletion != null) revalidateCompleted(checkpointStore, workName, validateCompletion)
            val existingCheckpoint = checkpointStore.load(workName)
            val doneIds = existingCheckpoint?.completedEpisodeIds.orEmpty().distinct().filter { it in episodeIds }.toMutableList()
            val costs = OperationCosts("batch:$workName")
            var accumulatedEstimatedCostCny = existingCheckpoint?.accumulatedCostCny ?: 0.0
            var timedOutForContinuation = false
            var pausedMidBatch = false
            var pausedByBudget = false
            var pausedPercent = existingCheckpoint?.progressPercent ?: 0
            var pausedOkCount = doneIds.size
            var pausedFailCount = 0
            var pausedStatusMessage = ""

            val result = executeAutoProduceProjectWork(
                projectId = cleanProjectId,
                episodeIds = episodeIds,
                burnSubtitles = burnSubtitles,
                enableLipSync = enableLipSync,
                runAttemptCount = runAttemptCount,
                checkpointStore = checkpointStore,
                workName = workName,
                onProgress = onProgress,
                producer = { projId, epIds, burn, lipSync, reportStepProgress ->
                    if (epIds.isEmpty()) {
                        kotlin.Result.failure(IllegalArgumentException("未指定可执行的章节范围"))
                    } else {
                        val itemResults = mutableListOf<EpisodeBatchItemResult>()
                        val notes = mutableListOf<String>()
                        var totalShotsSucceeded = 0
                        var totalVideosFailed = 0
                        var succeededEpisodes = doneIds.size
                        var failedEpisodes = 0

                        val recorded = readBatchCostCny?.invoke(costs.id) ?: 0.0
                        require(recorded.isFinite() && recorded >= 0.0 && accumulatedEstimatedCostCny.isFinite() &&
                            accumulatedEstimatedCostCny >= 0.0) { "批次费用记录无效" }
                        val carried = existingCheckpoint?.carriedCostCny
                            ?: (accumulatedEstimatedCostCny - recorded).coerceAtLeast(0.0)
                        accumulatedEstimatedCostCny = carried + recorded
                        val batchLimit = BatchCostLimit(costs.id, maxBudgetCny, carried)
                        if (readBatchCostCny != null && existingCheckpoint?.carriedCostCny == null) {
                            checkpointStore.update(workName) { current ->
                                (current ?: WorkerCheckpoint(workName, MODE_AUTO_PRODUCE_PROJECT, projectId = projId,
                                    episodeIds = epIds, burnSubtitles = burn, enableAutoLipSync = lipSync,
                                    maxBudgetCny = maxBudgetCny)).copy(carriedCostCny = carried,
                                    accumulatedCostCny = accumulatedEstimatedCostCny)
                            }
                        }
                        for ((index, epId) in epIds.withIndex()) {
                            currentCoroutineContext().ensureActive()
                            if (epId in doneIds) {
                                continue
                            }
                            if (checkpointStore.load(workName)?.paused == true) {
                                pausedMidBatch = true
                                pausedPercent = ((doneIds.size.toFloat() / epIds.size.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                                pausedOkCount = succeededEpisodes
                                pausedFailCount = failedEpisodes
                                pausedStatusMessage = "任务已暂停并保存断点，已完成 ${doneIds.size}/${epIds.size} 章"
                                notes.add(pausedStatusMessage)
                                break
                            }
                            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                                timedOutForContinuation = true
                                val pct = ((doneIds.size.toFloat() / epIds.size.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                                checkpointStore.update(workName) { current ->
                                    WorkerCheckpoint(
                                        workName = workName,
                                        mode = MODE_AUTO_PRODUCE_PROJECT,
                                        projectId = projId,
                                        episodeIds = epIds,
                                        completedEpisodeIds = doneIds.toList(),
                                        currentIndex = index,
                                        progressPercent = pct,
                                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                                        paused = current?.paused == true,
                                        burnSubtitles = burn,
                                        enableAutoLipSync = lipSync,
                                        maxBudgetCny = maxBudgetCny,
                                        accumulatedCostCny = accumulatedEstimatedCostCny,
                                        carriedCostCny = current?.carriedCostCny,
                                        failedEpisodeMessages = current?.failedEpisodeMessages.orEmpty(),
                                        pauseReason = if (current?.paused == true) current.pauseReason
                                            else WorkerCheckpoint.PAUSE_REASON_TIMEOUT,
                                        pauseRefillable = if (current?.paused == true) current.pauseRefillable else false,
                                        // 安全超时只是让出执行权，不是有效进展：保留失败计数
                                        transientFailureCount = current?.transientFailureCount?.coerceAtLeast(0) ?: 0
                                    )
                                }
                                return@executeAutoProduceProjectWork kotlin.Result.failure(SafeTimeoutYieldException())
                            }
                            // Production checks each paid request via BatchCostLimit. A whole-episode
                            // estimate must not block polling, cached assets, or local assembly.
                            val preEstimateCny = if (perRequestBudgetGuard) 0.0 else estimateEpisodeCostCny?.invoke(epId, null) ?: 0.0
                            require(preEstimateCny.isFinite() && preEstimateCny >= 0.0) { "章节费用估算无效" }
                            // At the cap, an explicit zero still permits polling and local assembly.
                            // Legacy callers without an estimator cannot guarantee that the next step is free.
                            val exceedsBudget = !perRequestBudgetGuard && maxBudgetCny > 0.0 && if (estimateEpisodeCostCny == null) {
                                accumulatedEstimatedCostCny >= maxBudgetCny
                            } else {
                                accumulatedEstimatedCostCny + preEstimateCny > maxBudgetCny + 1e-9
                            }
                            if (exceedsBudget) {
                                val budgetNote = "已触达预算熔断上限（¥${String.format(Locale.US, "%.2f", maxBudgetCny)}），已安全暂停并保留已完成章节"
                                notes.add(budgetNote)
                                val budgetPausedPercent = ((doneIds.size.toFloat() / epIds.size.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                                checkpointStore.update(workName) { current ->
                                    WorkerCheckpoint(
                                        workName = workName,
                                        mode = MODE_AUTO_PRODUCE_PROJECT,
                                        projectId = projId,
                                        episodeIds = epIds,
                                        completedEpisodeIds = doneIds.toList(),
                                        currentIndex = index,
                                        progressPercent = budgetPausedPercent,
                                        lastStage = budgetNote,
                                        paused = true,
                                        burnSubtitles = burn,
                                        enableAutoLipSync = lipSync,
                                        maxBudgetCny = maxBudgetCny,
                                        accumulatedCostCny = accumulatedEstimatedCostCny,
                                        carriedCostCny = current?.carriedCostCny,
                                        failedEpisodeMessages = current?.failedEpisodeMessages.orEmpty(),
                                        pauseReason = WorkerCheckpoint.PAUSE_REASON_BATCH_BUDGET,
                                        pauseRefillable = true,
                                        // 预算熔断不是有效进展：保留失败计数
                                        transientFailureCount = current?.transientFailureCount?.coerceAtLeast(0) ?: 0
                                    )
                                }
                                pausedMidBatch = true
                                pausedByBudget = true
                                pausedPercent = budgetPausedPercent
                                pausedOkCount = succeededEpisodes
                                pausedFailCount = failedEpisodes
                                pausedStatusMessage = budgetNote
                                reportStepProgress(
                                    budgetNote,
                                    budgetPausedPercent,
                                    succeededEpisodes,
                                    failedEpisodes
                                )
                                break
                            }
                            var episodeMadeProgress = false
                            val res = withContext(costs + batchLimit) {
                                produceEpisode(epId, burn, lipSync) { epStage, currentStep, totalSteps ->
                                val epFraction = if (totalSteps > 0) {
                                    (currentStep.toFloat() / totalSteps.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                val overallPercent = (((doneIds.size + epFraction) / epIds.size.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 99)
                                reportStepProgress(
                                    "第${index + 1}/${epIds.size}章 · $epStage",
                                    overallPercent,
                                    succeededEpisodes,
                                    failedEpisodes
                                )
                                }
                            }
                            val err = res.exceptionOrNull()
                            if (err is CancellationException || err is Error) {
                                throw err
                            }
                            val ledgerDeltaCny = readBatchCostCny?.invoke(costs.id)?.let { total ->
                                require(total.isFinite() && total >= 0.0) { "批次费用记录无效" }
                                (carried + total - accumulatedEstimatedCostCny).coerceAtLeast(0.0)
                            }
                            val budgetReason = res.getOrNull()?.budgetPauseReason ?: err?.let {
                                if (classifyWorkerError(it).first == ERROR_CATEGORY_BUDGET) it.message ?: "已触达预算上限" else null
                            }
                            if (batchLimit.paused || budgetReason != null) {
                                accumulatedEstimatedCostCny = ledgerDeltaCny?.let { accumulatedEstimatedCostCny + it }
                                    ?: maxOf(accumulatedEstimatedCostCny, carried + costs.amountCny())
                                pausedMidBatch = true
                                pausedByBudget = true
                                pausedPercent = doneIds.size * 100 / epIds.size
                                pausedOkCount = succeededEpisodes
                                pausedFailCount = failedEpisodes
                                pausedStatusMessage = if (batchLimit.paused) {
                                    "已触达批次预算熔断上限，已保存第${index + 1}章进度"
                                } else {
                                    "第${index + 1}章已暂停，请检查项目或月度预算及费用记录后恢复"
                                }
                                checkpointStore.update(workName) { current ->
                                    WorkerCheckpoint(workName, MODE_AUTO_PRODUCE_PROJECT, projectId = projId,
                                        episodeIds = epIds, completedEpisodeIds = doneIds.toList(), currentIndex = index,
                                        progressPercent = pausedPercent, lastStage = pausedStatusMessage, paused = true,
                                        burnSubtitles = burn, enableAutoLipSync = lipSync, maxBudgetCny = maxBudgetCny,
                                        accumulatedCostCny = accumulatedEstimatedCostCny,
                                        carriedCostCny = current?.carriedCostCny,
                                        failedEpisodeMessages = current?.failedEpisodeMessages.orEmpty() +
                                            (epId to (budgetReason ?: pausedStatusMessage).take(1000)),
                                        pauseReason = if (batchLimit.paused) WorkerCheckpoint.PAUSE_REASON_BATCH_BUDGET
                                            else WorkerCheckpoint.PAUSE_REASON_HARD_BUDGET,
                                        pauseRefillable = batchLimit.paused,
                                        transientFailureCount = current?.transientFailureCount ?: 0)
                                }
                                break
                            }
                            if (res.isSuccess) {
                                val summary = res.getOrThrow()
                                totalShotsSucceeded += summary.videosSucceeded
                                totalVideosFailed += summary.videosFailed
                                val episodeCostCny = ledgerDeltaCny ?: preEstimateCny.takeIf { it > 0.0 }
                                    ?: estimateEpisodeCostCny?.invoke(epId, summary)
                                    ?: (summary.totalShots.coerceAtLeast(1) * DEFAULT_ESTIMATED_SHOT_COST_CNY)
                                require(episodeCostCny.isFinite() && episodeCostCny >= 0.0) { "章节费用无效" }
                                accumulatedEstimatedCostCny += episodeCostCny
                                val epSuccess = summary.isCompleteDelivery() && validateCompletion?.invoke(epId) != false
                                // Reusing old clips is not progress. Only a fully assembled
                                // episode can reset the retry counter or enter doneIds.
                                episodeMadeProgress = epSuccess
                                if (epSuccess) {
                                    succeededEpisodes++
                                    doneIds += epId
                                } else {
                                    failedEpisodes++
                                }
                                itemResults.add(
                                    EpisodeBatchItemResult(
                                        episodeId = epId,
                                        success = epSuccess,
                                        summary = summary,
                                        errorMessage = if (epSuccess) "" else summary.notes.joinToString("，").ifBlank { "未产出导出成片" }
                                    )
                                )
                            } else {
                                failedEpisodes++
                                val failedEpisodeCostCny = ledgerDeltaCny ?: preEstimateCny
                                if (failedEpisodeCostCny > 0.0) {
                                    accumulatedEstimatedCostCny += failedEpisodeCostCny
                                }
                                itemResults.add(
                                    EpisodeBatchItemResult(
                                        episodeId = epId,
                                        success = false,
                                        summary = null,
                                        errorMessage = err?.message ?: "章节自动成片失败"
                                    )
                                )
                            }
                            val completedPercent = ((doneIds.size.toFloat() / epIds.size.toFloat()) * 100f)
                                .toInt()
                                .coerceIn(0, 100)
                            checkpointStore.update(workName) { current ->
                                WorkerCheckpoint(
                                    workName = workName,
                                    mode = MODE_AUTO_PRODUCE_PROJECT,
                                    projectId = projId,
                                    episodeIds = epIds,
                                    completedEpisodeIds = doneIds.toList(),
                                    currentIndex = if (epId in doneIds) index + 1 else index,
                                    progressPercent = completedPercent,
                                    lastStage = if (current?.paused == true) current.lastStage else
                                        "已完成 ${doneIds.size}/${epIds.size} 章，失败 ${failedEpisodes} 章",
                                    paused = current?.paused == true,
                                    burnSubtitles = burn,
                                    enableAutoLipSync = lipSync,
                                    maxBudgetCny = maxBudgetCny,
                                    accumulatedCostCny = accumulatedEstimatedCostCny,
                                    carriedCostCny = current?.carriedCostCny,
                                    pauseReason = if (current?.paused == true) current.pauseReason else "",
                                    pauseRefillable = if (current?.paused == true) current.pauseRefillable else false,
                                    // 失败章节保留既有失败计数，让“全失败”批次最终停止重试
                                    transientFailureCount = if (episodeMadeProgress) {
                                        0
                                    } else {
                                        current?.transientFailureCount?.coerceAtLeast(0) ?: 0
                                    },
                                    failedEpisodeMessages = current?.failedEpisodeMessages.orEmpty().toMutableMap().apply {
                                        val failedResult = itemResults.lastOrNull { it.episodeId == epId && !it.success }
                                        if (failedResult == null) remove(epId) else put(epId, failedResult.errorMessage.take(1000))
                                    }
                                )
                            }
                            if (err != null && !classifyWorkerError(err).second) {
                                return@executeAutoProduceProjectWork kotlin.Result.failure(err)
                            }
                            reportStepProgress(
                                "已完成 ${doneIds.size}/${epIds.size} 章，失败 ${failedEpisodes} 章",
                                completedPercent,
                                succeededEpisodes,
                                failedEpisodes
                            )
                        }

                        if (!pausedMidBatch && validateCompletion != null &&
                            !revalidateCompleted(checkpointStore, workName, validateCompletion)) {
                            return@executeAutoProduceProjectWork kotlin.Result.failure(
                                IllegalArgumentException("执行期间已有成片失效，请从断点恢复"))
                        }
                        kotlin.Result.success(
                            MultiEpisodeProductionReport(
                                totalEpisodes = epIds.size,
                                succeededEpisodes = succeededEpisodes,
                                failedEpisodes = failedEpisodes,
                                totalShotsSucceeded = totalShotsSucceeded,
                                totalVideosFailed = totalVideosFailed,
                                episodeResults = itemResults,
                                notes = notes
                            )
                        )
                    }
                }
            )
            if (timedOutForContinuation) {
                return Result.retry()
            }
            if (pausedMidBatch) {
                val pauseData = Data.Builder()
                    .putString(KEY_PROJECT_ID, rawProjectId)
                    .putString(KEY_WORK_NAME, workName)
                    .putString(KEY_STAGE, STAGE_PAUSED)
                    .putInt(KEY_PROGRESS_PERCENT, pausedPercent)
                    .putInt(KEY_OK_COUNT, pausedOkCount)
                    .putInt(KEY_FAIL_COUNT, pausedFailCount)
                if (pausedStatusMessage.isNotBlank()) {
                    pauseData.putString(KEY_STATUS_MESSAGE, pausedStatusMessage)
                }
                if (pausedByBudget) {
                    pauseData.putString(KEY_ERROR_CATEGORY, ERROR_CATEGORY_BUDGET)
                }
                return Result.success(pauseData.build())
            }
            if (isWorkSuccess(result) && checkpointStore.deleteIfNotPaused(workName)) {
                WorkerPayloadManifestStore.deleteManifestAtPath(manifestPath)
            }
            return result
        }

        suspend fun executeAutoProduceProjectWork(
            projectId: String?,
            episodeIds: List<String> = emptyList(),
            burnSubtitles: Boolean = true,
            enableLipSync: Boolean = false,
            runAttemptCount: Int,
            checkpointStore: WorkerCheckpointStore? = null,
            workName: String = "",
            onProgress: suspend (Data) -> Unit = {},
            producer: suspend (
                projectId: String,
                episodeIds: List<String>,
                burnSubtitles: Boolean,
                enableLipSync: Boolean,
                reportStepProgress: (stage: String, percent: Int, okCount: Int, failCount: Int) -> Unit
            ) -> kotlin.Result<MultiEpisodeProductionReport>
        ): Result {
            val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
                ?: return Result.failure(
                    workDataOf(KEY_ERROR_MESSAGE to "missing_project_id")
                )
            val safeAttemptCount = runAttemptCount.coerceAtLeast(0)
            val resolvedWorkName = workName.ifBlank { "auto_produce_project_$cleanProjectId" }

            val progressChannel = Channel<Data>(Channel.UNLIMITED)
            return coroutineScope {
                val progressJob = launch {
                    for (data in progressChannel) {
                        try {
                            onProgress(data)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // 进度上报异常不阻断主生产链路
                        }
                    }
                }
                try {
                    progressChannel.trySend(
                        workDataOf(
                            KEY_PROJECT_ID to cleanProjectId,
                            KEY_STAGE to STAGE_RUNNING,
                            KEY_PROGRESS_PERCENT to 0,
                            KEY_OK_COUNT to 0,
                            KEY_FAIL_COUNT to 0
                        )
                    )

                    val result = producer(
                        cleanProjectId,
                        episodeIds,
                        burnSubtitles,
                        enableLipSync
                    ) { stage, percent, okCount, failCount ->
                        progressChannel.trySend(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_STAGE to stage.ifBlank { STAGE_RUNNING },
                                KEY_PROGRESS_PERCENT to percent.coerceIn(0, 100),
                                KEY_OK_COUNT to okCount.coerceAtLeast(0),
                                KEY_FAIL_COUNT to failCount.coerceAtLeast(0)
                            )
                        )
                    }

                    progressChannel.close()
                    progressJob.join()

                    val err = result.exceptionOrNull()
                    if (err != null) {
                        if (err is CancellationException || err is Error) {
                            throw err
                        }
                        if (err is SafeTimeoutYieldException) {
                            // 安全超时只是让出执行权，不是有效进展：不得清零失败计数，
                            // 否则“全失败 + 每次都超时”的批次会无限重试并重复调用供应商。
                            return@coroutineScope Result.retry()
                        }
                        val (errorCategory, isRetryable) = classifyWorkerError(err)
                        val shouldRetry = isRetryable && recordTransientFailureAndShouldRetry(
                            checkpointStore = checkpointStore,
                            workName = resolvedWorkName,
                            mode = MODE_AUTO_PRODUCE_PROJECT,
                            safeAttemptCount = safeAttemptCount,
                            projectId = cleanProjectId,
                            episodeIds = episodeIds
                        )
                        return@coroutineScope if (shouldRetry) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_PROJECT_ID to cleanProjectId,
                                    KEY_ERROR_CATEGORY to errorCategory,
                                    KEY_ERROR_MESSAGE to (err.message ?: "auto_produce_project_failed")
                                )
                            )
                        }
                    }

                    val report = result.getOrThrow()
                    val okCount = report.succeededEpisodes.coerceAtLeast(0)
                    val failCount = report.failedEpisodes.coerceAtLeast(0)
                    if (okCount == 0 && failCount > 0) {
                        val errors = report.episodeResults.filterNot { it.success }.flatMap {
                            it.summary?.notes.orEmpty() + it.errorMessage
                        } + report.notes
                        terminalFailure(errors)?.let { (category, message) ->
                            return@coroutineScope Result.failure(workDataOf(KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_CATEGORY to category, KEY_ERROR_MESSAGE to message,
                                KEY_OK_COUNT to okCount, KEY_FAIL_COUNT to failCount))
                        }
                        val shouldRetry = checkpointStore?.load(resolvedWorkName)?.paused != true &&
                            recordTransientFailureAndShouldRetry(
                                checkpointStore = checkpointStore,
                                workName = resolvedWorkName,
                                mode = MODE_AUTO_PRODUCE_PROJECT,
                                safeAttemptCount = safeAttemptCount,
                                projectId = cleanProjectId,
                                episodeIds = episodeIds
                            )
                        return@coroutineScope if (shouldRetry) Result.retry() else Result.failure(
                            workDataOf(KEY_PROJECT_ID to cleanProjectId, KEY_OK_COUNT to okCount,
                                KEY_FAIL_COUNT to failCount, KEY_ERROR_MESSAGE to "auto_produce_project_all_failed")
                        )
                    }
                    if (failCount > 0) {
                        val errors = report.episodeResults.filterNot { it.success }.flatMap {
                            it.summary?.notes.orEmpty() + it.errorMessage
                        } + report.notes
                        terminalFailure(errors)?.let { (category, message) ->
                            return@coroutineScope Result.failure(workDataOf(KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_CATEGORY to category, KEY_ERROR_MESSAGE to message,
                                KEY_OK_COUNT to okCount, KEY_FAIL_COUNT to failCount))
                        }
                        return@coroutineScope Result.failure(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_MESSAGE to "auto_produce_project_partial_failure",
                                KEY_OK_COUNT to okCount,
                                KEY_FAIL_COUNT to failCount
                            )
                        )
                    }
                    Result.success(
                        workDataOf(
                            KEY_PROJECT_ID to cleanProjectId,
                            KEY_STAGE to STAGE_COMPLETED,
                            KEY_LIP_SYNC_WARNING to lipSyncWarning(
                                report.episodeResults.sumOf { it.summary?.lipSyncFailures?.size ?: 0 },
                                report.episodeResults.asSequence().flatMap { item ->
                                    item.summary?.lipSyncFailures.orEmpty().keys.asSequence().map { shot ->
                                        val position = episodeIds.indexOf(item.episodeId)
                                        if (position < 0) "第${shot}镜" else "批次第${position + 1}集第${shot}镜"
                                    }
                                }.take(5).toList()
                            ),
                            KEY_PROGRESS_PERCENT to 100,
                            KEY_OK_COUNT to okCount,
                            KEY_FAIL_COUNT to failCount
                        )
                    )
                } catch (e: CancellationException) {
                    progressChannel.close()
                    progressJob.cancel(e)
                    throw e
                } catch (e: Exception) {
                    progressChannel.close()
                    progressJob.join()
                    if (e is SafeTimeoutYieldException) {
                        // 同上：让出执行权不清零失败计数
                        Result.retry()
                    } else {
                        val (errorCategory, isRetryable) = classifyWorkerError(e)
                        val shouldRetry = isRetryable && recordTransientFailureAndShouldRetry(
                            checkpointStore = checkpointStore,
                            workName = resolvedWorkName,
                            mode = MODE_AUTO_PRODUCE_PROJECT,
                            safeAttemptCount = safeAttemptCount,
                            projectId = cleanProjectId,
                            episodeIds = episodeIds
                        )
                        if (shouldRetry) {
                            Result.retry()
                        } else {
                        Result.failure(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_CATEGORY to errorCategory,
                                KEY_ERROR_MESSAGE to (e.message ?: "auto_produce_project_failed")
                            )
                        )
                        }
                    }
                } finally {
                    progressChannel.close()
                }
            }
        }

        private fun terminalFailure(messages: List<String>): Pair<String, String>? {
            for (message in messages) {
                val (category, retryable) = classifyWorkerError(IllegalStateException(message))
                if (!retryable) return category to message.take(1000)
            }
            return null
        }

        suspend fun executeAssembleEpisodeWork(
            episodeId: String?,
            burnSubtitles: Boolean = true,
            runAttemptCount: Int,
            startedAtMs: Long = System.currentTimeMillis(),
            nowProvider: () -> Long = { System.currentTimeMillis() },
            safeTimeoutMs: Long = SAFE_TIMEOUT_MS,
            checkpointStore: WorkerCheckpointStore? = null,
            workName: String = "",
            assembly: EpisodeAssemblyOptions? = null,
            onProgress: suspend (Data) -> Unit = {},
            assembler: suspend (
                episodeId: String,
                burnSubtitles: Boolean,
                reportPercent: (Int) -> Unit
            ) -> kotlin.Result<String>
        ): Result {
            val cleanEpisodeId = episodeId?.trim()?.takeIf { it.isNotEmpty() }
                ?: return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "missing_episode_id"))
            val safeAttemptCount = runAttemptCount.coerceAtLeast(0)
            val resolvedWorkName = workName.ifBlank { "assemble_ep_$cleanEpisodeId" }

            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                checkpointStore?.update(resolvedWorkName) { current ->
                    WorkerCheckpoint(
                        workName = resolvedWorkName,
                        mode = MODE_ASSEMBLE_EPISODE,
                        episodeId = cleanEpisodeId,
                        burnSubtitles = burnSubtitles,
                        assembly = assembly,
                        transientFailureCount = current?.transientFailureCount ?: 0,
                        progressPercent = 0,
                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                        paused = current?.paused == true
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
                            KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_STAGE to STAGE_RUNNING,
                            KEY_PROGRESS_PERCENT to 0
                        )
                    )
                    val res = assembler(cleanEpisodeId, burnSubtitles) { pct ->
                        progressChannel.trySend(
                            workDataOf(
                                KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_STAGE to "合成单集成片中",
                                KEY_PROGRESS_PERCENT to pct.coerceIn(0, 100)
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
                            mode = MODE_ASSEMBLE_EPISODE,
                            safeAttemptCount = safeAttemptCount,
                            assembly = assembly,
                            burnSubtitles = burnSubtitles,
                            episodeId = cleanEpisodeId
                        )
                        return@coroutineScope if (shouldRetry) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_EPISODE_ID to cleanEpisodeId,
                                    KEY_ERROR_CATEGORY to errorCategory,
                                    KEY_ERROR_MESSAGE to (err.message ?: "assemble_episode_failed")
                                )
                            )
                        }
                    }
                    val exportedPath = res.getOrThrow().trim()
                    if (exportedPath.isBlank()) {
                        return@coroutineScope Result.failure(
                            workDataOf(
                                KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_ERROR_MESSAGE to "assemble_episode_empty_path"
                            )
                        )
                    }
                    Result.success(
                        workDataOf(
                            KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_STAGE to STAGE_COMPLETED,
                            KEY_PROGRESS_PERCENT to 100,
                            KEY_EXPORTED_PATH to exportedPath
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
                        mode = MODE_ASSEMBLE_EPISODE,
                        safeAttemptCount = safeAttemptCount,
                        assembly = assembly,
                        burnSubtitles = burnSubtitles,
                        episodeId = cleanEpisodeId
                    )
                    if (shouldRetry) {
                        Result.retry()
                    } else {
                        Result.failure(
                            workDataOf(
                                KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_ERROR_CATEGORY to errorCategory,
                                KEY_ERROR_MESSAGE to (e.message ?: "assemble_episode_failed")
                            )
                        )
                    }
                } finally {
                    progressChannel.close()
                }
            }
        }

        suspend fun executeMergeLongFilmWork(
            projectId: String?,
            episodeIds: List<String> = emptyList(),
            runAttemptCount: Int,
            startedAtMs: Long = System.currentTimeMillis(),
            nowProvider: () -> Long = { System.currentTimeMillis() },
            safeTimeoutMs: Long = SAFE_TIMEOUT_MS,
            checkpointStore: WorkerCheckpointStore? = null,
            workName: String = "",
            onProgress: suspend (Data) -> Unit = {},
            merger: suspend (
                projectId: String,
                episodeIds: List<String>,
                reportPercent: (Int) -> Unit
            ) -> kotlin.Result<String>
        ): Result {
            val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
                ?: return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "missing_project_id"))
            val safeAttemptCount = runAttemptCount.coerceAtLeast(0)
            val resolvedWorkName = workName.ifBlank { "merge_long_film_$cleanProjectId" }

            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                checkpointStore?.update(resolvedWorkName) { current ->
                    WorkerCheckpoint(
                        workName = resolvedWorkName,
                        mode = MODE_MERGE_LONG_FILM,
                        projectId = cleanProjectId,
                        episodeIds = episodeIds,
                        progressPercent = 0,
                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                        paused = current?.paused == true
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
                            KEY_PROGRESS_PERCENT to 0
                        )
                    )
                    val res = merger(cleanProjectId, episodeIds) { pct ->
                        progressChannel.trySend(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_STAGE to "拼接长片成片中",
                                KEY_PROGRESS_PERCENT to pct.coerceIn(0, 100)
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
                            mode = MODE_MERGE_LONG_FILM,
                            safeAttemptCount = safeAttemptCount,
                            projectId = cleanProjectId,
                            episodeIds = episodeIds
                        )
                        return@coroutineScope if (shouldRetry) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_PROJECT_ID to cleanProjectId,
                                    KEY_ERROR_CATEGORY to errorCategory,
                                    KEY_ERROR_MESSAGE to (err.message ?: "merge_long_film_failed")
                                )
                            )
                        }
                    }
                    val exportedPath = res.getOrThrow().trim()
                    if (exportedPath.isBlank()) {
                        return@coroutineScope Result.failure(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_MESSAGE to "merge_long_film_empty_path"
                            )
                        )
                    }
                    Result.success(
                        workDataOf(
                            KEY_PROJECT_ID to cleanProjectId,
                            KEY_STAGE to STAGE_COMPLETED,
                            KEY_PROGRESS_PERCENT to 100,
                            KEY_EXPORTED_PATH to exportedPath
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
                        mode = MODE_MERGE_LONG_FILM,
                        safeAttemptCount = safeAttemptCount,
                        projectId = cleanProjectId,
                        episodeIds = episodeIds
                    )
                    if (shouldRetry) {
                        Result.retry()
                    } else {
                        Result.failure(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_CATEGORY to errorCategory,
                                KEY_ERROR_MESSAGE to (e.message ?: "merge_long_film_failed")
                            )
                        )
                    }
                } finally {
                    progressChannel.close()
                }
            }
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
            validateCompletion: (suspend (String) -> Boolean)? = null,
            alreadyPopulated: Set<String> = emptySet(),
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
            val resolvedWorkName = workName.ifBlank { "batch_adapt_$cleanProjectId" }
            if (checkpointStore != null && validateCompletion != null) {
                revalidateCompleted(checkpointStore, resolvedWorkName, validateCompletion)
            }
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

            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                val pct = if (allEpisodeIds.isNotEmpty()) {
                    ((doneIds.size.toFloat() / allEpisodeIds.size.toFloat()) * 100f).toInt().coerceIn(0, 100)
                } else {
                    existingCheckpoint?.progressPercent ?: 0
                }
                checkpointStore?.update(resolvedWorkName) { current ->
                    WorkerCheckpoint(
                        workName = resolvedWorkName,
                        mode = MODE_BATCH_ADAPT_CHAPTERS,
                        projectId = cleanProjectId,
                        episodeIds = allEpisodeIds,
                        completedEpisodeIds = doneIds.toList(),
                        currentIndex = doneIds.size,
                        progressPercent = pct,
                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                        paused = current?.paused == true,
                        targetShotCount = safeTargetShotCount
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
                    val initialPercent = if (allEpisodeIds.isNotEmpty()) {
                        ((doneIds.size.toFloat() / allEpisodeIds.size.toFloat()) * 100f).toInt().coerceIn(0, 100)
                    } else {
                        existingCheckpoint?.progressPercent ?: 0
                    }
                    progressChannel.trySend(
                        workDataOf(
                            KEY_PROJECT_ID to cleanProjectId,
                            KEY_STAGE to STAGE_RUNNING,
                            KEY_PROGRESS_PERCENT to initialPercent,
                            KEY_OK_COUNT to doneIds.size
                        )
                    )

                    if (checkpointStore != null && allEpisodeIds.isNotEmpty()) {
                        val completed = doneIds.toHashSet()
                        val pendingIds = allEpisodeIds.filterNot { it in completed || it in alreadyPopulated }
                        val total = allEpisodeIds.size
                        var adaptedTotal = doneIds.size

                        for ((pendingIndex, epId) in pendingIds.withIndex()) {
                            currentCoroutineContext().ensureActive()
                            if (checkpointStore.load(resolvedWorkName)?.paused == true) {
                                val pausedPct = ((doneIds.size.toFloat() / total.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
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
                            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                                val timeoutPct = ((doneIds.size.toFloat() / total.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                                checkpointStore.update(resolvedWorkName) { current ->
                                    WorkerCheckpoint(
                                        workName = resolvedWorkName,
                                        mode = MODE_BATCH_ADAPT_CHAPTERS,
                                        projectId = cleanProjectId,
                                        episodeIds = allEpisodeIds,
                                        completedEpisodeIds = doneIds.toList(),
                                        currentIndex = doneIds.size,
                                        progressPercent = timeoutPct,
                                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                                        paused = current?.paused == true,
                                        targetShotCount = safeTargetShotCount
                                    )
                                }
                                progressChannel.close()
                                progressJob.join()
                                return@coroutineScope Result.retry()
                            }

                            val chapterOrdinal = total - pendingIds.size + pendingIndex + 1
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
                                WorkerCheckpoint(
                                    workName = resolvedWorkName,
                                    mode = MODE_BATCH_ADAPT_CHAPTERS,
                                    projectId = cleanProjectId,
                                    episodeIds = allEpisodeIds,
                                    completedEpisodeIds = doneIds.toList(),
                                    currentIndex = doneIds.size,
                                    progressPercent = completedPct,
                                    lastStage = if (current?.paused == true) current.lastStage else stageText,
                                    paused = current?.paused == true,
                                    targetShotCount = safeTargetShotCount,
                                    transientFailureCount = if (stepRes.getOrThrow() > 0) 0 else current?.transientFailureCount ?: 0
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

                        require(validateCompletion == null || revalidateCompleted(checkpointStore, resolvedWorkName, validateCompletion)) {
                            "执行期间已有章节失效，请从断点恢复"
                        }
                        progressChannel.close()
                        progressJob.join()
                        return@coroutineScope Result.success(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_STAGE to STAGE_COMPLETED,
                                KEY_PROGRESS_PERCENT to 100,
                                KEY_OK_COUNT to adaptedTotal
                            )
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
                                WorkerCheckpoint(
                                    workName = resolvedWorkName,
                                    mode = MODE_BATCH_ADAPT_CHAPTERS,
                                    projectId = cleanProjectId,
                                    episodeIds = allEpisodeIds,
                                    completedEpisodeIds = doneIds.toList(),
                                    currentIndex = current.coerceAtLeast(0),
                                    progressPercent = pct,
                                    lastStage = if (existing?.paused == true) existing.lastStage else stageLabel,
                                    paused = existing?.paused == true,
                                    targetShotCount = safeTargetShotCount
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
        // Distinguish an explicit unlimited cap (0.0) from a legacy payload without the key.
        val effectiveBudget = inputData.comicBudget(rawMeta.maxBudgetCny)
        // The manifest owns one persistent ledger identity across foreground/background/resume.
        val savedMeta = ComicBatchCoordinator.ensureBatchIdentity(canonicalManifest, rawMeta)
            ?: return Result.failure(workDataOf(KEY_PROJECT_ID to projectId, KEY_ERROR_MESSAGE to "漫画批次清单已损坏"))
        val batchId = normalizeComicBatchId(savedMeta.batchId)
            ?: return Result.failure(workDataOf(KEY_PROJECT_ID to projectId, KEY_ERROR_MESSAGE to "漫画批次清单身份无效"))

        val approvedRoutes = inputData.getString(KEY_COMIC_ROUTE_DIGEST).orEmpty()
        val approvedByUser = inputData.getBoolean(KEY_COMIC_USER_APPROVED, false)
        if (approvedByUser) require(KEY_COMIC_AUTH_OP_CAP in inputData.keyValueMap) { "漫画单次审批缺少金额" }
        val authOpCap = if (KEY_COMIC_AUTH_OP_CAP in inputData.keyValueMap) {
            inputData.getDouble(KEY_COMIC_AUTH_OP_CAP, Double.NaN).also {
                require(it.isFinite() && it >= 0.0) { "漫画批次授权操作上限无效" }
            }
        } else owner?.comicAuthOpCapCny
        val authProjCap = if (KEY_COMIC_AUTH_PROJ_CAP in inputData.keyValueMap) {
            inputData.getDouble(KEY_COMIC_AUTH_PROJ_CAP, Double.NaN).also {
                require(it.isFinite() && it >= 0.0) { "漫画批次授权项目上限无效" }
            }
        } else if (approvedByUser) null else owner?.comicAuthProjectCapCny
        val total = savedMeta.chapters.size
        val comicStore = app.comicBookStore
        val pipeline = app.comicGenerationPipeline
        val slotStore = app.agentModelSlotStore
        val imageConfig = repository.resolveImageConfigForProject(projectId)
        val imageCost = repository.estimateImageCallCostCny(imageConfig)
        val scriptSlot = slotStore.resolveProfileWithApiKey(AgentModelSlot.SCRIPT)
            ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
            ?: slotStore.resolveProfileWithApiKey(AgentModelSlot.DIRECTOR)
                ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
        val visionSlot = if (savedMeta.enableQualityGate) slotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
        val liveRoutes = comicRouteDigest(imageConfig, imageCost, scriptSlot, visionSlot)
        // A legacy request without a recorded approval must not gain spending authority on
        // restart. Allow local work and cache hits, but give the ledger no paid headroom.
        val needsRequote = authOpCap == null && slotStore.approvalPolicyState.value.pauseOnBudgetLimit
        val costs = OperationCosts(id = batchId, maxCostCny = if (needsRequote) 0.0 else authOpCap, projectCapCny = authProjCap)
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
            inputData.getLong(KEY_RESUME_VERSION, -1L), effectiveBudget, recordedCost, approvedRoutes, liveRoutes,
            authOpCap = authOpCap, authProjCap = authProjCap, approvedByUser = approvedByUser) { cid ->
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
        val batchLimit = BatchCostLimit(batchId, maxBudgetCny, carriedCost)
        var previousContinuity = ""

        return try {
            val budget = ComicCallBudget(repository, projectId, { !isStopped })
            withContext(budget + costs + batchLimit) {
                    budget.verify()
                    repository.requireProductionAllowed(projectId)
                    val allChars = repository.observeCharacters(projectId).first().filter { it.projectId == projectId }
                    val scenes = repository.observeScenes(projectId).first().filter { it.projectId == projectId }
                    val creationCtx = ComicGenerationPipeline.buildCreationContextMaps(
                        characters = allChars,
                        scenes = scenes,
                        selectedCharacterNames = meta.selectedCharacterNames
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
                            if (maxBudgetCny > 0.0) {
                                val existingChapter = comicStore.loadChapter(projectId, input.chapterId)
                                val chapterEst = ComicGenerationPipeline.estimateBatchComicCostCny(
                                    chapters = listOf(input),
                                    meta = meta,
                                    characters = allChars,
                                    scenes = scenes,
                                    scriptProfile = scriptSlot?.first,
                                    scriptApiKey = scriptSlot?.second.orEmpty(),
                                    imageCostCny = imageCost,
                                    visionProfile = visionSlot?.first,
                                    visionApiKey = visionSlot?.second.orEmpty(),
                                    existingChapters = existingChapter?.let { mapOf(it.id to it) }.orEmpty()
                                )
                                accumulatedCostCny = readCumulativeCostCny()
                                if (accumulatedCostCny + chapterEst > maxBudgetCny + 1e-9) {
                                    batchLimit.paused = true
                                    throw BudgetExceededException("已触达漫画批次预算上限（¥${String.format(java.util.Locale.US, "%.2f", maxBudgetCny)}），已保存断点")
                                }
                            }

                            val resultChapter = pipeline.executeBatchChapterLifecycle(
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
                                reportStage = reportStage
                            ) { _, _, _, _, block -> block() }

                            accumulatedCostCny = readCumulativeCostCny()
                            previousContinuity = ComicScriptAdapter.summarizePreviousChapterContinuity(resultChapter)
                            val updatedDone = (coordinator.progress.value.completedChapters + 1).coerceAtMost(total)
                            val pct = ((updatedDone.toFloat() / total.toFloat()) * 100f).toInt().coerceIn(0, 100)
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
                                    lastStage = if (base.paused) base.lastStage else "已完成第${input.chapterNumber}话 ($updatedDone/$total)",
                                    pauseReason = if (base.paused) base.pauseReason else "",
                                    pauseRefillable = if (base.paused) base.pauseRefillable else false,
                                    maxBudgetCny = maxBudgetCny,
                                    accumulatedCostCny = accumulatedCostCny,
                                    carriedCostCny = base.carriedCostCny ?: carriedCost,
                                    comicManifestPath = canonicalManifest.absolutePath,
                                    batchId = batchId
                                )
                            }
                            resultChapter.id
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
                        val refillable = stop is BudgetExceededException && batchLimit.paused
                        val reason = when {
                            stop is ComicCheckpointException -> WorkerCheckpoint.PAUSE_REASON_COMIC_CHECKPOINT
                            refillable -> WorkerCheckpoint.PAUSE_REASON_BATCH_BUDGET
                            else -> WorkerCheckpoint.PAUSE_REASON_HARD_BUDGET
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
                                pauseRefillable = if (base.paused) base.pauseRefillable else refillable,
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
                            workDataOf(
                                KEY_PROJECT_ID to projectId,
                                KEY_STAGE to STAGE_COMPLETED,
                                KEY_PROGRESS_PERCENT to 100,
                                KEY_OK_COUNT to batchProgress.completedChapters
                            )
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
                Result.failure(
                    workDataOf(
                        KEY_PROJECT_ID to projectId,
                        KEY_ERROR_CATEGORY to errorCategory,
                        KEY_ERROR_MESSAGE to (err.message ?: "batch_comic_failed")
                    )
                )
            }
        }
    }
}

/**
 * 后台制片任务的完整入队参数。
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
    val batchId: String = "",
    val assembly: EpisodeAssemblyOptions? = null,
    val comicManifestPath: String = "",
    val comicRouteDigest: String = "",
    val comicAuthOpCapCny: Double? = null,
    val comicAuthProjectCapCny: Double? = null,
    // A legacy project-scoped work name must not change when its ledger receives a persistent ID.
    val legacyComicLedgerId: String = "",
    val comicUserApproved: Boolean = false
) {

    val ledgerId: String get() = batchId.ifBlank { legacyComicLedgerId }

    // Keep WorkManager's admission key stable while isolating each batch's files and progress.
    val workName: String
        get() = if (batchId.isEmpty()) uniqueWorkName else "${uniqueWorkName}_run_$batchId"

    val uniqueWorkName: String
        get() = when (mode) {
            BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT -> "auto_produce_project_$projectId"
            BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE -> "auto_produce_$episodeId"
            BatchGenerationWorker.MODE_ASSEMBLE_EPISODE -> "assemble_ep_$episodeId"
            BatchGenerationWorker.MODE_MERGE_LONG_FILM -> "merge_long_film_$projectId"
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
        add("$TAG_PREFIX_BURN${if (burnSubtitles) 1 else 0}")
        assembly?.let { add(TAG_PREFIX_ASSEMBLY + Json.encodeToString(it)) }
        add("$TAG_PREFIX_LIP_SYNC${if (enableAutoLipSync) 1 else 0}")
        if (maxBudgetCny > 0.0) add("$TAG_PREFIX_BUDGET$maxBudgetCny")
        add("$TAG_PREFIX_TARGET_SHOT_COUNT${targetShotCount.coerceAtLeast(1)}")
        if (comicManifestPath.isNotEmpty()) add("$TAG_PREFIX_COMIC_MANIFEST$comicManifestPath")
        if (comicRouteDigest.isNotBlank()) add("$TAG_PREFIX_COMIC_ROUTES$comicRouteDigest")
        if (comicUserApproved) add(TAG_COMIC_USER_APPROVED)
        comicAuthOpCapCny?.takeIf { it.isFinite() && it >= 0.0 }?.let { add("$TAG_PREFIX_COMIC_AUTH_OP$it") }
        comicAuthProjectCapCny?.takeIf { it.isFinite() && it >= 0.0 }?.let { add("$TAG_PREFIX_COMIC_AUTH_PROJ$it") }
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
        private const val TAG_COMIC_USER_APPROVED = "hg_comic_user_approved"
        private const val TAG_PREFIX_COMIC_AUTH_OP = "hg_comic_auth_op="
        private const val TAG_PREFIX_COMIC_AUTH_PROJ = "hg_comic_auth_proj="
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

        /** 从 WorkInfo.tags 还原入队参数；无法识别时返回 null。 */
        fun fromTags(tags: Collection<String>): BackgroundJobSpec? {
            fun value(prefix: String): String? =
                tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()?.takeIf { it.isNotEmpty() }

            val explicitMode = value(TAG_PREFIX_MODE)
            val episodeId = value(TAG_PREFIX_EPISODE).orEmpty()
            val projectId = value(TAG_PREFIX_PROJECT).orEmpty()
            val resolvedMode = when {
                explicitMode == BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT -> BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT
                explicitMode == BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE -> BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE
                explicitMode == BatchGenerationWorker.MODE_ASSEMBLE_EPISODE -> BatchGenerationWorker.MODE_ASSEMBLE_EPISODE
                explicitMode == BatchGenerationWorker.MODE_MERGE_LONG_FILM -> BatchGenerationWorker.MODE_MERGE_LONG_FILM
                explicitMode == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS -> BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS
                explicitMode == BatchGenerationWorker.MODE_BATCH_COMIC -> BatchGenerationWorker.MODE_BATCH_COMIC
                explicitMode == BatchGenerationWorker.MODE_SHOTS_ONLY -> BatchGenerationWorker.MODE_SHOTS_ONLY
                tags.any { it.startsWith("auto_produce_project_") || it.startsWith("auto_project_") } ->
                    BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT
                tags.any { it.startsWith("auto_produce_") } -> BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE
                tags.any { it.startsWith("assemble_ep_") } -> BatchGenerationWorker.MODE_ASSEMBLE_EPISODE
                tags.any { it.startsWith("merge_long_film_") } -> BatchGenerationWorker.MODE_MERGE_LONG_FILM
                tags.any { it.startsWith("batch_adapt_") } -> BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS
                tags.any { it.startsWith("batch_comic_") } -> BatchGenerationWorker.MODE_BATCH_COMIC
                tags.any { it.startsWith("batch_ep_") } -> BatchGenerationWorker.MODE_SHOTS_ONLY
                else -> return null
            }

            val isProjectScoped = resolvedMode == BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT ||
                resolvedMode == BatchGenerationWorker.MODE_MERGE_LONG_FILM ||
                resolvedMode == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS ||
                resolvedMode == BatchGenerationWorker.MODE_BATCH_COMIC

            val fallbackTargetId = when (resolvedMode) {
                BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT -> tags.firstOrNull {
                    it.startsWith("auto_produce_project_") || it.startsWith("auto_project_")
                }?.removePrefix("auto_produce_project_")?.removePrefix("auto_project_").orEmpty()
                BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE ->
                    tags.firstOrNull { it.startsWith("auto_produce_") }?.removePrefix("auto_produce_").orEmpty()
                BatchGenerationWorker.MODE_ASSEMBLE_EPISODE ->
                    tags.firstOrNull { it.startsWith("assemble_ep_") }?.removePrefix("assemble_ep_").orEmpty()
                BatchGenerationWorker.MODE_MERGE_LONG_FILM ->
                    tags.firstOrNull { it.startsWith("merge_long_film_") }?.removePrefix("merge_long_film_").orEmpty()
                BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS ->
                    tags.firstOrNull { it.startsWith("batch_adapt_") }?.removePrefix("batch_adapt_").orEmpty()
                BatchGenerationWorker.MODE_BATCH_COMIC ->
                    tags.firstOrNull { it.startsWith("batch_comic_") }?.removePrefix("batch_comic_").orEmpty()
                else -> tags.firstOrNull { it.startsWith("batch_ep_") }?.removePrefix("batch_ep_").orEmpty()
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
                    it.startsWith("auto_produce_project_") || it.startsWith("batch_adapt_") || it.startsWith("merge_long_film_")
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
                try { Json.decodeFromString<EpisodeAssemblyOptions>(raw) }
                catch (_: IllegalArgumentException) { return null }
            }
            val budget = if (rawBudget == null) 0.0 else rawBudget.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0 } ?: return null
            val legacyLedger = value(TAG_PREFIX_COMIC_LEDGER).orEmpty()
            if (legacyLedger.isNotEmpty() && (resolvedMode != BatchGenerationWorker.MODE_BATCH_COMIC ||
                value(TAG_PREFIX_BATCH) != null || normalizeComicBatchId(legacyLedger) != legacyLedger)) return null
            val rawAuthOpCap = value(TAG_PREFIX_COMIC_AUTH_OP)
            val comicAuthOpCap = if (rawAuthOpCap == null) null else rawAuthOpCap.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
            val rawAuthProjCap = value(TAG_PREFIX_COMIC_AUTH_PROJ)
            val comicAuthProjCap = if (rawAuthProjCap == null) null else rawAuthProjCap.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
            val userApproved = TAG_COMIC_USER_APPROVED in tags
            if (userApproved && (resolvedMode != BatchGenerationWorker.MODE_BATCH_COMIC ||
                    comicAuthOpCap == null || comicAuthProjCap != null || value(TAG_PREFIX_COMIC_ROUTES) == null)) return null
            return BackgroundJobSpec(
                comicUserApproved = userApproved,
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
                comicManifestPath = value(TAG_PREFIX_COMIC_MANIFEST).orEmpty(),
                comicRouteDigest = value(TAG_PREFIX_COMIC_ROUTES).orEmpty(),
                comicAuthOpCapCny = comicAuthOpCap,
                comicAuthProjectCapCny = comicAuthProjCap
            )
        }
    }
}

object BatchGenerationScheduler {
    private const val TAG_COMIC_RESUME_VERSION = "hg_comic_resume_version="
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

    suspend fun enqueueEpisode(
        context: Context,
        episodeId: String,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanEpisodeId = episodeId.trim()
        require(cleanEpisodeId.isNotEmpty()) { "episodeId 不能为空" }

        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_SHOTS_ONLY,
                episodeId = cleanEpisodeId
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    suspend fun enqueueAutoProduceEpisode(
        context: Context,
        episodeId: String,
        burnSubtitles: Boolean = true,
        enableAutoLipSync: Boolean = false,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanEpisodeId = episodeId.trim()
        require(cleanEpisodeId.isNotEmpty()) { "episodeId 不能为空" }

        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE,
                episodeId = cleanEpisodeId,
                burnSubtitles = burnSubtitles,
                enableAutoLipSync = enableAutoLipSync
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    suspend fun enqueueAutoProduceProject(
        context: Context,
        projectId: String,
        episodeIds: List<String> = emptyList(),
        burnSubtitles: Boolean = true,
        enableAutoLipSync: Boolean = false,
        maxBudgetCny: Double = 0.0,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "projectId 不能为空" }

        val cleanedEpisodeIds = normalizedSelection(episodeIds)

        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                batchId = UUID.randomUUID().toString().replace("-", ""),
                projectId = cleanProjectId,
                episodeIds = cleanedEpisodeIds,
                burnSubtitles = burnSubtitles,
                enableAutoLipSync = enableAutoLipSync,
                maxBudgetCny = maxBudgetCny
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    suspend fun enqueueAssembleEpisode(
        context: Context,
        episodeId: String,
        burnSubtitles: Boolean = true,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false,
        assembly: EpisodeAssemblyOptions? = null
    ): String {
        val cleanEpisodeId = episodeId.trim()
        require(cleanEpisodeId.isNotEmpty()) { "episodeId 不能为空" }

        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_ASSEMBLE_EPISODE,
                episodeId = cleanEpisodeId,
                assembly = assembly,
                burnSubtitles = burnSubtitles
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    suspend fun enqueueMergeLongFilm(
        context: Context,
        projectId: String,
        episodeIds: List<String> = emptyList(),
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "projectId 不能为空" }

        val cleanedEpisodeIds = normalizedSelection(episodeIds)
        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_MERGE_LONG_FILM,
                batchId = UUID.randomUUID().toString().replace("-", ""),
                projectId = cleanProjectId,
                episodeIds = cleanedEpisodeIds
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    suspend fun enqueueBatchAdaptChapters(
        context: Context,
        projectId: String,
        episodeIds: List<String> = emptyList(),
        targetShotCount: Int = 8,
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
                targetShotCount = targetShotCount.coerceAtLeast(1)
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
        routeDigest: String = "",
        authorizedOperationCapCny: Double? = null,
        authorizedProjectCapCny: Double? = null,
        approvedByUser: Boolean = false
    ): String {
        if (approvedByUser) require(authorizedOperationCapCny != null && authorizedProjectCapCny == null && routeDigest.isNotBlank()) {
            "漫画单次审批缺少金额或计价信息"
        }
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "projectId 不能为空" }
        authorizedOperationCapCny?.let { require(it.isFinite() && it >= 0.0) { "漫画授权操作预算无效" } }
        authorizedProjectCapCny?.let { require(it.isFinite() && it >= 0.0) { "漫画授权项目预算无效" } }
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
        check((expectedBatchId == null || expectedBatchId == batchId) && effectiveMaxBudget >= initialPayload.maxBudgetCny) {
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
            comicAuthOpCapCny = authorizedOperationCapCny,
            comicAuthProjectCapCny = authorizedProjectCapCny,
            comicUserApproved = approvedByUser,
            comicManifestPath = canonicalManifest.absolutePath
        )
        // A comic manifest may have been paused in the background and then resumed in the
        // foreground (or re-enqueued with a raised cap). Its paused checkpoint belongs to the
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
     * Builds unconstrained production work; [ignorePowerLimits] is a legacy no-op.
     */
    fun resolveConstraintsForSpec(
        spec: BackgroundJobSpec,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): Constraints {
        val safePolicy = policy.sanitized()
        return if (spec.mode == BatchGenerationWorker.MODE_MERGE_LONG_FILM) {
            safePolicy.toLocalOnlyConstraints(ignorePowerLimits)
        } else {
            safePolicy.toConstraints(ignorePowerLimits)
        }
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
            BatchGenerationWorker.KEY_EPISODE_ID to spec.episodeId,
            BatchGenerationWorker.KEY_PROJECT_ID to spec.projectId,
            BatchGenerationWorker.KEY_EPISODE_IDS to if (manifestPath != null) "" else cleanedEpisodeIds.joinToString(","),
            BatchGenerationWorker.KEY_EPISODE_IDS_MANIFEST to manifestPath.orEmpty(),
            BatchGenerationWorker.KEY_BURN_SUBTITLES to spec.burnSubtitles,
            BatchGenerationWorker.KEY_ASSEMBLY to spec.assembly?.let { Json.encodeToString(it) }.orEmpty(),
            BatchGenerationWorker.KEY_ENABLE_LIP_SYNC to spec.enableAutoLipSync,
            BatchGenerationWorker.KEY_MAX_BUDGET_CNY to spec.maxBudgetCny.coerceAtLeast(0.0),
            BatchGenerationWorker.KEY_TARGET_SHOT_COUNT to spec.targetShotCount.coerceAtLeast(1),
            BatchGenerationWorker.KEY_COMIC_MANIFEST_PATH to spec.comicManifestPath,
            BatchGenerationWorker.KEY_COMIC_ROUTE_DIGEST to spec.comicRouteDigest
        ).let { baseData ->
            Data.Builder().putAll(baseData).apply {
                spec.comicAuthOpCapCny?.let { putDouble(BatchGenerationWorker.KEY_COMIC_AUTH_OP_CAP, it) }
                spec.comicAuthProjectCapCny?.let { putDouble(BatchGenerationWorker.KEY_COMIC_AUTH_PROJ_CAP, it) }
                if (spec.comicUserApproved) putBoolean(BatchGenerationWorker.KEY_COMIC_USER_APPROVED, true)
            }.build()
        }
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
            // A queued comic refill has not consumed the pause yet. Invalidate its version before cancellation.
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
                    comicAuthOpCapCny = fallbackSpec.comicAuthOpCapCny,
                    comicAuthProjectCapCny = fallbackSpec.comicAuthProjectCapCny,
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
            BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT -> "batch:${checkpoint.workName}"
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
        maxBudgetCnyOverride: Double? = null
    ): String? = scheduling.withLock {
        val cleanName = workName.trim()
        if (cleanName.isEmpty()) return null
        val store = WorkerCheckpointStore(context)
        val checkpoint = store.load(cleanName) ?: return null
        if (checkpoint.toJobSpec().workName != cleanName) return null
        val manager = WorkManager.getInstance(context)
        val active = withContext(Dispatchers.IO) { manager.getWorkInfosForUniqueWork(checkpoint.toJobSpec().uniqueWorkName).get() }
        check(active.none { !it.state.isFinished }) { "已有任务正在执行，无法重复恢复" }
        val budgetPaused = checkpoint.requiresBudgetRefill()
        val resolvedBudget = maxBudgetCnyOverride?.takeIf { it.isFinite() && it >= 0.0 }
        if (budgetPaused && resolvedBudget == null) return null
        if (maxBudgetCnyOverride != null && resolvedBudget == null) return null
        if (resolvedBudget != null && resolvedBudget <= latestCumulativeSpendCny(context, checkpoint)) return null
        if (checkpoint.mode == BatchGenerationWorker.MODE_BATCH_COMIC) {
            val file = File(checkpoint.comicManifestPath).canonicalFile
            if (file.parentFile != File(context.filesDir, "comic_batches").canonicalFile || ComicBatchCoordinator.isRunning(file)) return null
            val meta = ComicBatchCoordinator.readJobPayload(file) ?: return null
            val id = checkpoint.batchId.ifBlank { checkpoint.toJobSpec().batchId }
            if (meta.projectId != checkpoint.projectId || (id.isNotBlank() && id != meta.batchId)) return null
            if (budgetPaused && (resolvedBudget ?: 0.0) <= checkpoint.maxBudgetCny) return null
            if ((resolvedBudget ?: checkpoint.maxBudgetCny) < meta.maxBudgetCny) return null
        }
        val spec = checkpoint.toJobSpec().copy(maxBudgetCny = resolvedBudget ?: checkpoint.maxBudgetCny)
        withContext(NonCancellable + Dispatchers.IO) {
            enqueueAndAwait(context, spec, policy, ignorePowerLimits, ExistingWorkPolicy.KEEP, checkpoint)
        }
    }

    private suspend fun enqueueAndAwait(
        context: Context,
        spec: BackgroundJobSpec,
        policy: BackgroundWorkPolicy,
        ignorePowerLimits: Boolean,
        existingWorkPolicy: ExistingWorkPolicy,
        resumeFrom: WorkerCheckpoint? = null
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
            check(checkpoint == null || checkpoint.maxBudgetCny == spec.maxBudgetCny) { "批次预算已变化，请从当前断点恢复" }
        }
        if (checkpoint != null) {
            if (spec.mode == BatchGenerationWorker.MODE_ASSEMBLE_EPISODE) {
                check(checkpoint.assembly == spec.assembly && checkpoint.burnSubtitles == spec.burnSubtitles) {
                    "成片设置与断点不符，请恢复原任务或清除旧断点后再入队"
                }
            }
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
            if (checkpoint != null) putLong(BatchGenerationWorker.KEY_RESUME_VERSION, checkpoint.updatedAtMs)
            if (spec.mode == BatchGenerationWorker.MODE_BATCH_COMIC) {
                val file = File(spec.comicManifestPath).canonicalFile
                check(file.parentFile == File(context.filesDir, "comic_batches").canonicalFile) { "漫画批次路径无效" }
                val meta = checkNotNull(ComicBatchCoordinator.ensureBatchIdentity(file)) { "漫画批次断点已变化或正在执行" }
                check(meta.projectId == spec.projectId && spec.maxBudgetCny >= meta.maxBudgetCny &&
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

    /** Rebuilds only queued legacy requests; running and finished work is never restarted. */
    suspend fun relaxQueuedWorkConstraints(context: Context): Int = withContext(Dispatchers.IO) {
        scheduling.withLock {
            val manager = WorkManager.getInstance(context)
            manager.getWorkInfosByTag(TAG_GENERATION_WORK).get()
                .filter { info ->
                    val constraints = info.constraints
                    info.state == WorkInfo.State.ENQUEUED && (
                        constraints.requiredNetworkType != NetworkType.NOT_REQUIRED ||
                            constraints.requiresCharging() ||
                            constraints.requiresBatteryNotLow() ||
                            constraints.requiresDeviceIdle()
                        )
                }
                .count { info ->
                    val spec = BackgroundJobSpec.fromTags(info.tags) ?: return@count false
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
                            policy = BackgroundWorkPolicy.SAFE_DEFAULT,
                            ignorePowerLimits = false,
                            existingWorkPolicy = ExistingWorkPolicy.REPLACE,
                            resumeFrom = pending
                        )
                    }.isSuccess
                }
        }
    }

    /** Requeues work without network, charging or battery constraints. */
    suspend fun requeue(
        context: Context,
        task: WorkInfo,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
    ): String = withContext(Dispatchers.IO) {
        scheduling.withLock {
            val manager = WorkManager.getInstance(context)
            val latest = manager.getWorkInfoById(task.id).get()
            check(latest != null && latest.state == task.state &&
                (latest.state == WorkInfo.State.FAILED || latest.state == WorkInfo.State.ENQUEUED)) {
                "任务状态已变化，请刷新队列"
            }
            val spec = checkNotNull(BackgroundJobSpec.fromTags(latest.tags)) { "无法还原任务参数或章节清单，请检查断点" }
            val runNow = latest.state == WorkInfo.State.ENQUEUED
            val checkpoint = WorkerCheckpointStore(context).load(spec.workName)
            val version = latest.tags.singleOrNull { it.startsWith(TAG_COMIC_RESUME_VERSION) }
                ?.removePrefix(TAG_COMIC_RESUME_VERSION)?.toLongOrNull()
            val pending = checkpoint?.takeIf { spec.mode == BatchGenerationWorker.MODE_BATCH_COMIC && it.updatedAtMs == version }
            check(pending != null || (version == null && (checkpoint == null || checkpoint.requestId.isEmpty())) ||
                checkpoint?.requestId == latest.id.toString()) {
                "该任务已有更新的执行记录，请从最新断点恢复"
            }
            enqueueAndAwait(context, spec, policy, ignorePowerLimits = false,
                if (runNow) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, resumeFrom = pending)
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
