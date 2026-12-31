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
import com.huangguo.drama.data.EngineRuntimeBridge
import com.huangguo.drama.data.EngineStorageHost
import com.huangguo.drama.agent.ImageExecutionOverrideConfig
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

        val repository = (applicationContext as? EngineStorageHost)?.getRepositoryOrNull()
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
                    BatchAdaptChapterRunner.revalidateCompleted(checkpointStore, workName, loadAdapted())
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
            val app = applicationContext as? EngineWorkerHost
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
        const val STAGE_COMPLETED_WITH_WARNINGS = "completed_with_warnings"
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

        // 错误分类与审核拒图正则已统一收口至 RemoteErrorClassifier（core/domain）

        internal const val SUNBURST_MAX_CONCURRENCY = 2

        fun isModerationRefusalMessage(message: String?): Boolean =
            com.huangguo.drama.data.remote.isModerationRefusalMessage(message)

        fun isModerationRefusal(throwable: Throwable): Boolean =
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

        fun classifyWorkerError(throwable: Throwable): Pair<String, Boolean> =
            throwable.classifyForWorker()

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


        internal fun terminalFailure(messages: List<String>): Pair<String, String>? {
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
        ): Result = BatchAdaptChapterRunner.executeBatchAdaptChaptersWork(
            projectId = projectId,
            episodeIds = episodeIds,
            runAttemptCount = runAttemptCount,
            startedAtMs = startedAtMs,
            nowProvider = nowProvider,
            safeTimeoutMs = safeTimeoutMs,
            checkpointStore = checkpointStore,
            workName = workName,
            targetShotCount = targetShotCount,
            maxConcurrency = maxConcurrency,
            validateCompletion = validateCompletion,
            loadAdapted = loadAdapted,
            onProgress = onProgress,
            adapter = adapter
        )
    }

    private suspend fun executeBatchComicWork(
        app: EngineWorkerHost,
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
        val fallbackImageConfig = if (preferFallbackModel) {
            repository.resolveFallbackImageConfig(primaryImageConfig)
                ?.takeIf { !it.sameBillingRoute(primaryImageConfig) }
        } else null
        val imageConfig = fallbackImageConfig ?: primaryImageConfig
        val executionOverride = if (preferFallbackModel && fallbackImageConfig != null) {
            ImageExecutionOverrideConfig(fallbackImageConfig)
        } else null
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
            val batchCtx = if (executionOverride != null) {
                budget + costs + batchContext + executionOverride
            } else {
                budget + costs + batchContext
            }
            withContext(batchCtx) {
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
                                val rerunOnFallback = preferFallbackModel && fallbackImageConfig != null
                                val fallbackRefusedPanels = moderationPanels.filter { panel ->
                                    panel.routeReason == "MODERATION_FALLBACK" ||
                                        panel.routeReason == "SCENE_ADULT_DIRECT" ||
                                        (rerunOnFallback && panel.modelOverride.isBlank())
                                }
                                val primaryOnlyRefusedPanels = moderationPanels.filterNot { it in fallbackRefusedPanels }
                                when {
                                    nonModerationFailedPanels.isNotEmpty() -> throw err
                                    hasConfiguredFallback && primaryOnlyRefusedPanels.isNotEmpty() -> throw err
                                    fallbackRefusedPanels.isNotEmpty() && (hasConfiguredFallback || rerunOnFallback) -> {
                                        val usedDirect = fallbackRefusedPanels.all { it.routeReason == "SCENE_ADULT_DIRECT" }
                                        val detail = when {
                                            rerunOnFallback -> "兜底模型重跑仍被审核拦截"
                                            usedDirect -> "无审核兜底直连模型仍被审核拦截"
                                            else -> "主模型与兜底模型均被审核拦截"
                                        }
                                        val warn = "第${input.chapterNumber}话有 ${fallbackRefusedPanels.size} 格${detail}，已跳过并保留断点清单"
                                        moderationWarnings += warn
                                        comicLogger.warning("漫画批处理审核拦截跳过：project=$projectId, chapter=${input.chapterId}, detail=$detail, panels=${fallbackRefusedPanels.map { "${it.id}(${it.routeReason})" }}")
                                        reportStage(warn)
                                        null
                                    }
                                    moderationPanels.isNotEmpty() -> {
                                        val safetyTier = runCatching {
                                            ComicBibleStore(comicStore.rootFilesDir).loadBible(projectId)?.cloudSafetyTier
                                        }.getOrNull()
                                            ?.takeUnless { it == WebtoonCloudSafetyTier.RAW_UNCENSORED }
                                            ?: WebtoonCloudSafetyTier.SILHOUETTE_MIST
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
                                                    if (retriedPanel != null && isModerationRefusalMessage(reason)) {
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
                        if (moderationWarnings.isEmpty()) {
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
                        } else {
                            val partialPct = ((batchProgress.completedChapters.toFloat() / total.toFloat()) * 100f)
                                .toInt()
                                .coerceIn(0, 99)
                            Result.success(
                                workDataOf(
                                    KEY_PROJECT_ID to projectId,
                                    KEY_WORK_NAME to workName,
                                    KEY_STAGE to STAGE_COMPLETED_WITH_WARNINGS,
                                    KEY_PROGRESS_PERCENT to partialPct,
                                    KEY_OK_COUNT to batchProgress.completedChapters,
                                    KEY_FAIL_COUNT to moderationWarnings.size,
                                    KEY_STATUS_MESSAGE to "部分完成（含 ${moderationWarnings.size} 处审核拦截跳过，已保留断点：${moderationWarnings.take(3).joinToString("；")}）"
                                )
                            )
                        }
                    }
            }
        } catch (ce: CancellationException) {
            if (!isStopped && checkpointStore.load(workName)?.lastStage == STAGE_TIMEOUT_CHECKPOINT) {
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
