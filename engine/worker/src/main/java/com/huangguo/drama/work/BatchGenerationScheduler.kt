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
import com.huangguo.drama.data.BatchWorkSchedulerPort
import com.huangguo.drama.data.EngineRuntimeBridge
import com.huangguo.drama.data.EngineStorageHost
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
    val legacyComicLedgerId: String = "",
    val preferFallbackModel: Boolean = false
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
        if (preferFallbackModel) add(TAG_PREFER_FALLBACK_MODEL)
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
        const val TAG_PREFER_FALLBACK_MODEL = "hg_prefer_fallback"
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
                comicRouteDigest = value(TAG_PREFIX_COMIC_ROUTES).orEmpty(),
                preferFallbackModel = TAG_PREFER_FALLBACK_MODEL in tags
            )
        }
    }
}

object BatchGenerationScheduler : BatchWorkSchedulerPort {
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

    override suspend fun enqueueBatchAdaptChapters(
        context: Context,
        projectId: String,
        episodeIds: List<String>,
        targetShotCount: Int,
        maxConcurrency: Int,
        policy: BackgroundWorkPolicy,
        ignorePowerLimits: Boolean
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
        val queuedFallback = active.mapNotNull { BackgroundJobSpec.fromTags(it.tags) }
            .firstOrNull { it.preferFallbackModel } ?: fallbackSpec?.takeIf { it.preferFallbackModel }
        val preferFallback = queuedFallback != null
        var previous: WorkerCheckpoint? = null
        val updated = store.update(cleanName) { existing ->
            previous = existing
            // A queued comic resume has not consumed the pause yet. Invalidate its version before cancellation.
            if (existing?.paused == true) return@update existing.takeIf { it.mode == BatchGenerationWorker.MODE_BATCH_COMIC }
                ?.copy(preferFallbackModel = existing.preferFallbackModel || preferFallback,
                    comicRouteDigest = queuedFallback?.comicRouteDigest ?: existing.comicRouteDigest)
            when {
                existing != null -> existing.copy(
                    preferFallbackModel = existing.preferFallbackModel || preferFallback,
                    comicRouteDigest = queuedFallback?.comicRouteDigest ?: existing.comicRouteDigest,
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
                    maxConcurrency = fallbackSpec.maxConcurrency,
                    preferFallbackModel = preferFallback,
                    comicManifestPath = fallbackSpec.comicManifestPath,
                    comicRouteDigest = queuedFallback?.comicRouteDigest ?: fallbackSpec.comicRouteDigest,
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
        val repository = ((context.applicationContext ?: context) as? EngineStorageHost)?.getRepositoryOrNull()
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

    private suspend fun approvedFallbackRoutes(context: Context, meta: ComicBatchJobMetadata): String {
        val app = checkNotNull((context.applicationContext ?: context) as? EngineWorkerHost) { "无法读取漫画模型配置" }
        val repository = checkNotNull(app.getRepositoryOrNull()) { "无法读取项目模型配置" }
        val slots = app.agentModelSlotStore
        return slots.withExecutionConfig(repository.configStore) {
            val primary = repository.resolveImageConfigForProject(meta.projectId)
            val fallback = checkNotNull(repository.resolveFallbackImageConfig(primary)?.takeIf { !it.sameBillingRoute(primary) }) {
                "兜底绘图模型不可用或与主模型相同，请先检查配置"
            }
            fun slot(key: AgentModelSlot) = slots.resolveProfileWithApiKey(key)
                ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
            comicRouteDigest(fallback, slot(AgentModelSlot.SCRIPT),
                if (meta.enableQualityGate) slot(AgentModelSlot.VISION) else null)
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
        var queuedSpec = spec.copy(preferFallbackModel = preferFallbackModel || spec.preferFallbackModel ||
            checkpoint?.preferFallbackModel == true)
        val requestData = Data.Builder().putAll(inputData).apply {
            if (queuedSpec.preferFallbackModel) putBoolean(BatchGenerationWorker.KEY_PREFER_FALLBACK_MODEL, true)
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
                if (queuedSpec.preferFallbackModel) {
                    // Only an explicit switch approves a new route. Ordinary resumes retain the saved approval.
                    val approved = if (preferFallbackModel) {
                        approvedFallbackRoutes(context, meta)
                    } else {
                        val saved = if (spec.preferFallbackModel) spec.comicRouteDigest else checkpoint?.comicRouteDigest.orEmpty()
                        check(saved.isNotBlank()) { "兜底绘图模型未确认，请重新选择兜底模型后续跑" }
                        saved
                    }
                    queuedSpec = queuedSpec.copy(comicRouteDigest = approved)
                    putString(BatchGenerationWorker.KEY_COMIC_ROUTE_DIGEST, approved)
                }
                putString(BatchGenerationWorker.KEY_COMIC_BATCH_ID, meta.batchId)
                if (spec.batchId.isBlank()) queuedSpec = queuedSpec.copy(legacyComicLedgerId = meta.batchId)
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
                    resumeLocked(context, spec.workName, policy, ignorePowerLimits = false, maxBudgetCnyOverride = null,
                        preferFallbackModel = preferFallbackModel || (spec.preferFallbackModel && !checkpoint.preferFallbackModel))
                ) { "任务已暂停，需从断点恢复；断点已变化或无法恢复，请刷新队列后重试" }
            }
            val retrySpec = pending?.toJobSpec()?.let { saved ->
                if (spec.preferFallbackModel) saved.copy(preferFallbackModel = true, comicRouteDigest = spec.comicRouteDigest)
                else saved
            } ?: spec
            enqueueAndAwait(context, retrySpec, policy, ignorePowerLimits = false,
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

    override suspend fun pruneCompletedWork(context: Context) {
        withContext(Dispatchers.IO) {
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
    }

    override suspend fun cancelAllGenerationWork(context: Context): Int = withContext(Dispatchers.IO) {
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
