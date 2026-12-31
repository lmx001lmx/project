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

import androidx.work.ListenableWorker.Result
import com.huangguo.drama.work.BatchGenerationWorker.Companion.ERROR_CATEGORY_AUTH
import com.huangguo.drama.work.BatchGenerationWorker.Companion.ERROR_CATEGORY_BUDGET
import com.huangguo.drama.work.BatchGenerationWorker.Companion.ERROR_CATEGORY_INVALID_INPUT
import com.huangguo.drama.work.BatchGenerationWorker.Companion.ERROR_CATEGORY_MODERATION
import com.huangguo.drama.work.BatchGenerationWorker.Companion.ERROR_CATEGORY_NETWORK
import com.huangguo.drama.work.BatchGenerationWorker.Companion.ERROR_CATEGORY_QUOTA
import com.huangguo.drama.work.BatchGenerationWorker.Companion.ERROR_CATEGORY_RATE_LIMIT
import com.huangguo.drama.work.BatchGenerationWorker.Companion.ERROR_CATEGORY_SERVER
import com.huangguo.drama.work.BatchGenerationWorker.Companion.ERROR_CATEGORY_TIMEOUT
import com.huangguo.drama.work.BatchGenerationWorker.Companion.ERROR_CATEGORY_UNKNOWN
import com.huangguo.drama.work.BatchGenerationWorker.Companion.FOREGROUND_UPDATE_MIN_INTERVAL_MS
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_ASSEMBLY
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_BURN_SUBTITLES
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_COMIC_BATCH_ID
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_COMIC_MANIFEST_PATH
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_COMIC_ROUTE_DIGEST
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_ENABLE_LIP_SYNC
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_EPISODE_ID
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_EPISODE_IDS
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_EPISODE_IDS_MANIFEST
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_ERROR_CATEGORY
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_ERROR_MESSAGE
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_EXPORTED_PATH
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_FAIL_COUNT
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_IGNORE_POWER_LIMITS
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_LIP_SYNC_WARNING
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_MAX_BUDGET_CNY
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_MAX_CONCURRENCY
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_MODE
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_OK_COUNT
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_PREFER_FALLBACK_MODEL
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_PROGRESS_PERCENT
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_PROJECT_ID
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_RESUME_VERSION
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_STAGE
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_STATUS_MESSAGE
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_TARGET_SHOT_COUNT
import com.huangguo.drama.work.BatchGenerationWorker.Companion.KEY_WORK_NAME
import com.huangguo.drama.work.BatchGenerationWorker.Companion.MAX_RETRY_ATTEMPTS
import com.huangguo.drama.work.BatchGenerationWorker.Companion.MODE_BATCH_ADAPT_CHAPTERS
import com.huangguo.drama.work.BatchGenerationWorker.Companion.MODE_BATCH_COMIC
import com.huangguo.drama.work.BatchGenerationWorker.Companion.NOTIFICATION_CHANNEL_ID
import com.huangguo.drama.work.BatchGenerationWorker.Companion.NOTIFICATION_ID
import com.huangguo.drama.work.BatchGenerationWorker.Companion.NOTIFICATION_ID_BASE
import com.huangguo.drama.work.BatchGenerationWorker.Companion.NOTIFICATION_ID_RANGE
import com.huangguo.drama.work.BatchGenerationWorker.Companion.SAFE_TIMEOUT_MS
import com.huangguo.drama.work.BatchGenerationWorker.Companion.STAGE_COMPLETED
import com.huangguo.drama.work.BatchGenerationWorker.Companion.STAGE_PAUSED
import com.huangguo.drama.work.BatchGenerationWorker.Companion.STAGE_RUNNING
import com.huangguo.drama.work.BatchGenerationWorker.Companion.STAGE_TIMEOUT_CHECKPOINT
import com.huangguo.drama.work.BatchGenerationWorker.Companion.SUNBURST_MAX_CONCURRENCY
import com.huangguo.drama.work.BatchGenerationWorker.Companion.classifyWorkerError
import com.huangguo.drama.work.BatchGenerationWorker.Companion.defaultNotificationTitleForMode
import com.huangguo.drama.work.BatchGenerationWorker.Companion.executeBatchAdaptChaptersWork
import com.huangguo.drama.work.BatchGenerationWorker.Companion.hasSafeBatteryForGeneration
import com.huangguo.drama.work.BatchGenerationWorker.Companion.isBatteryLevelSafe
import com.huangguo.drama.work.BatchGenerationWorker.Companion.isMediaProcessingMode
import com.huangguo.drama.work.BatchGenerationWorker.Companion.isModerationRefusal
import com.huangguo.drama.work.BatchGenerationWorker.Companion.isModerationRefusalMessage
import com.huangguo.drama.work.BatchGenerationWorker.Companion.isSafeTimeoutExceeded
import com.huangguo.drama.work.BatchGenerationWorker.Companion.isSunburstOrGptImageModel
import com.huangguo.drama.work.BatchGenerationWorker.Companion.loadWorkPolicySafely
import com.huangguo.drama.work.BatchGenerationWorker.Companion.parseEpisodeIds
import com.huangguo.drama.work.BatchGenerationWorker.Companion.resolveDualModelConcurrencyLimit
import com.huangguo.drama.work.BatchGenerationWorker.Companion.resolveEpisodeIds
import com.huangguo.drama.work.BatchGenerationWorker.Companion.resolveForegroundServiceType
import com.huangguo.drama.work.BatchGenerationWorker.Companion.resolveNotificationId
import com.huangguo.drama.work.BatchGenerationWorker.Companion.resolveProjectScope
import com.huangguo.drama.work.BatchGenerationWorker.Companion.resolveWorkMode
import com.huangguo.drama.work.BatchGenerationWorker.Companion.rewritePromptForModerationRetry
import com.huangguo.drama.work.BatchGenerationWorker.Companion.terminalFailure
import com.huangguo.drama.work.BatchGenerationWorker.Companion.trashedWorkOwner

internal object BatchAdaptChapterRunner {
    internal fun revalidateCompleted(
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
        val previouslySkipped = existingCheckpoint?.skippedModerationEpisodeIds.orEmpty().toHashSet()
        val pending = allEpisodeIds.indices.filter {
            allEpisodeIds[it] !in completed && allEpisodeIds[it] !in alreadyPopulated && allEpisodeIds[it] !in previouslySkipped
        }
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
                    val skippedModerationIds = java.util.concurrent.CopyOnWriteArrayList<String>(
                        existingCheckpoint?.skippedModerationEpisodeIds.orEmpty()
                    )
                    fun persistModerationSkip(id: String) {
                        skippedModerationIds.addIfAbsent(id)
                        checkpointStore.update(resolvedWorkName) { current ->
                            val base = current ?: WorkerCheckpoint(resolvedWorkName, MODE_BATCH_ADAPT_CHAPTERS, projectId = cleanProjectId)
                            val checked = base.completedEpisodeIds.toSet() + alreadyPopulated + skippedModerationIds
                            base.copy(
                                episodeIds = allEpisodeIds, targetShotCount = safeTargetShotCount, maxConcurrency = safeConcurrency,
                                skippedModerationEpisodeIds = skippedModerationIds.toList(),
                                currentIndex = allEpisodeIds.indexOfFirst { it !in checked }.takeIf { it >= 0 } ?: total,
                                progressPercent = allEpisodeIds.count { it in checked } * 100 / total,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        }
                    }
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
                                                        persistModerationSkip(epId)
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
                                persistModerationSkip(epId)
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
