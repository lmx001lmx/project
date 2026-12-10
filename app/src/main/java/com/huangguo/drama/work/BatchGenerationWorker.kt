package com.huangguo.drama.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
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
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.huangguo.drama.HuangguoApp
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.EpisodeBatchItemResult
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.TimeUnit

class BatchGenerationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    internal suspend fun tryPromoteForeground(title: String, progressPercent: Int) {
        val clampedProgress = progressPercent.coerceIn(0, 100)
        val safeTitle = title.trim().ifEmpty { "AI短剧后台制片中" }
        val result = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val notificationManager =
                    applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                if (notificationManager != null) {
                    val channel = NotificationChannel(
                        NOTIFICATION_CHANNEL_ID,
                        "AI短剧后台制片",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "后台多章自动成片进度保活通知"
                        setShowBadge(false)
                    }
                    notificationManager.createNotificationChannel(channel)
                }
            }
            val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
                .setContentTitle(safeTitle)
                .setContentText("当前进度：$clampedProgress%")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(100, clampedProgress, clampedProgress <= 0)
                .build()
            val foregroundInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                ForegroundInfo(NOTIFICATION_ID, notification)
            }
            setForeground(foregroundInfo)
        }
        val err = result.exceptionOrNull()
        if (err is CancellationException) {
            throw err
        }
    }

    override suspend fun doWork(): Result {
        if (!hasSafeBatteryForGeneration(applicationContext)) {
            return Result.retry()
        }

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

        if (mode == MODE_AUTO_PRODUCE_PROJECT) {
            val cleanProjectId = inputData.getString(KEY_PROJECT_ID)?.trim()?.takeIf { it.isNotEmpty() }
            val targetEpisodeIds = parseEpisodeIds(inputData.getString(KEY_EPISODE_IDS))
            val burnSubtitles = inputData.getBoolean(KEY_BURN_SUBTITLES, true)
            val enableLipSync = inputData.getBoolean(KEY_ENABLE_LIP_SYNC, false)
            val maxBudgetCny = inputData.getDouble(KEY_MAX_BUDGET_CNY, 0.0).coerceAtLeast(0.0)

            tryPromoteForeground("多章自动制片中", 0)

            return executeAutoProduceProjectWork(
                projectId = cleanProjectId,
                episodeIds = targetEpisodeIds,
                burnSubtitles = burnSubtitles,
                enableLipSync = enableLipSync,
                runAttemptCount = runAttemptCount,
                onProgress = { progress ->
                    setProgress(progress)
                    val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "多章自动制片中"
                    val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                    tryPromoteForeground(stage, percent)
                },
                producer = { projId, epIds, burn, lipSync, reportStepProgress ->
                    if (epIds.isEmpty()) {
                        repository.autoProduceAllEpisodes(
                            projectId = projId,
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
                                reportStepProgress(p.stage, percent, 0, 0)
                            }
                        )
                    } else {
                        val itemResults = mutableListOf<EpisodeBatchItemResult>()
                        val notes = mutableListOf<String>()
                        var totalShotsSucceeded = 0
                        var totalVideosFailed = 0
                        var succeededEpisodes = 0
                        var failedEpisodes = 0
                        var accumulatedEstimatedCostCny = 0.0

                        for ((index, epId) in epIds.withIndex()) {
                            currentCoroutineContext().ensureActive()
                            if (maxBudgetCny > 0.0 && accumulatedEstimatedCostCny >= maxBudgetCny) {
                                val budgetNote = "已触达预算熔断上限（¥${String.format(Locale.US, "%.2f", maxBudgetCny)}），已安全暂停并保留已完成章节"
                                notes.add(budgetNote)
                                val pausedPercent = ((index.toFloat() / epIds.size.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                                reportStepProgress(
                                    budgetNote,
                                    pausedPercent,
                                    succeededEpisodes,
                                    failedEpisodes
                                )
                                break
                            }
                            val res = repository.produceEpisodeAuto(
                                episodeId = epId,
                                burnSubtitles = burn,
                                enableAutoLipSync = lipSync,
                                onProgress = { p ->
                                    val epFraction = if (p.totalSteps > 0) {
                                        (p.currentStep.toFloat() / p.totalSteps.toFloat()).coerceIn(0f, 1f)
                                    } else {
                                        0f
                                    }
                                    val overallPercent = (((index + epFraction) / epIds.size.toFloat()) * 100f)
                                        .toInt()
                                        .coerceIn(0, 100)
                                    reportStepProgress(
                                        "第${index + 1}/${epIds.size}章 · ${p.stage}",
                                        overallPercent,
                                        succeededEpisodes,
                                        failedEpisodes
                                    )
                                }
                            )
                            val err = res.exceptionOrNull()
                            if (err is CancellationException || err is Error) {
                                throw err
                            }
                            if (res.isSuccess) {
                                val summary = res.getOrThrow()
                                totalShotsSucceeded += summary.videosSucceeded
                                totalVideosFailed += summary.videosFailed
                                accumulatedEstimatedCostCny +=
                                    summary.totalShots.coerceAtLeast(1) * DEFAULT_ESTIMATED_SHOT_COST_CNY
                                val epSuccess = !summary.exportedVideoPath.isNullOrBlank()
                                if (epSuccess) succeededEpisodes++ else failedEpisodes++
                                itemResults.add(
                                    EpisodeBatchItemResult(
                                        episodeId = epId,
                                        success = epSuccess,
                                        summary = summary,
                                        errorMessage = if (epSuccess) "" else "未产出导出成片"
                                    )
                                )
                            } else {
                                failedEpisodes++
                                itemResults.add(
                                    EpisodeBatchItemResult(
                                        episodeId = epId,
                                        success = false,
                                        summary = null,
                                        errorMessage = err?.message ?: "章节自动成片失败"
                                    )
                                )
                            }
                            val completedPercent = (((index + 1).toFloat() / epIds.size.toFloat()) * 100f)
                                .toInt()
                                .coerceIn(0, 100)
                            reportStepProgress(
                                "已完成 ${index + 1}/${epIds.size} 章",
                                completedPercent,
                                succeededEpisodes,
                                failedEpisodes
                            )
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
        }

        val cleanEpisodeId = inputData.getString(KEY_EPISODE_ID)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return Result.failure(
                workDataOf(KEY_ERROR_MESSAGE to "missing_episode_id")
            )

        if (mode == MODE_AUTO_PRODUCE_EPISODE) {
            val burnSubtitles = inputData.getBoolean(KEY_BURN_SUBTITLES, true)
            val enableLipSync = inputData.getBoolean(KEY_ENABLE_LIP_SYNC, false)
            return executeAutoProduceWork(
                episodeId = cleanEpisodeId,
                burnSubtitles = burnSubtitles,
                enableLipSync = enableLipSync,
                runAttemptCount = runAttemptCount,
                onProgress = { progress -> setProgress(progress) },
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

        return executeBatchWork(
            episodeId = cleanEpisodeId,
            runAttemptCount = runAttemptCount,
            onProgress = { progress -> setProgress(progress) },
            generator = { id -> repository.generateAllShotsInEpisode(id) }
        )
    }

    companion object {
        const val KEY_EPISODE_ID = "episode_id"
        const val KEY_PROJECT_ID = "project_id"
        const val KEY_EPISODE_IDS = "episode_ids"
        const val KEY_MODE = "work_mode"
        const val MODE_SHOTS_ONLY = "shots_only"
        const val MODE_AUTO_PRODUCE_EPISODE = "auto_produce_episode"
        const val MODE_AUTO_PRODUCE_PROJECT = "auto_produce_project"
        const val KEY_BURN_SUBTITLES = "burn_subtitles"
        const val KEY_ENABLE_LIP_SYNC = "enable_lip_sync"
        const val KEY_MAX_BUDGET_CNY = "max_budget_cny"
        const val NOTIFICATION_CHANNEL_ID = "novel_ai_production_channel"
        const val KEY_PROGRESS_PERCENT = "progress_percent"
        const val KEY_EXPORTED_PATH = "exported_path"
        const val KEY_OK_COUNT = "ok_count"
        const val KEY_FAIL_COUNT = "fail_count"
        const val KEY_ERROR_MESSAGE = "error_message"
        const val KEY_STAGE = "stage"
        const val STAGE_RUNNING = "running"
        const val STAGE_COMPLETED = "completed"
        internal const val MAX_RETRY_ATTEMPTS = 2
        internal const val NOTIFICATION_ID = 41001
        private const val DEFAULT_ESTIMATED_SHOT_COST_CNY = 1.50

        internal fun hasSafeBatteryForGeneration(context: Context): Boolean {
            val intent = runCatching {
                context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            }.getOrNull() ?: return true
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level < 0 || scale <= 0) return true
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL ||
                intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            return isBatteryLevelSafe(level, scale, charging)
        }

        internal fun isBatteryLevelSafe(level: Int, scale: Int, charging: Boolean): Boolean {
            if (level < 0 || scale <= 0) return true
            return charging || level.toFloat() / scale.toFloat() >= 0.20f
        }

        internal fun resolveWorkMode(rawMode: String?): String? {
            val normalized = rawMode?.trim().orEmpty()
            return when {
                normalized.isEmpty() || normalized == MODE_SHOTS_ONLY -> MODE_SHOTS_ONLY
                normalized == MODE_AUTO_PRODUCE_EPISODE -> MODE_AUTO_PRODUCE_EPISODE
                normalized == MODE_AUTO_PRODUCE_PROJECT -> MODE_AUTO_PRODUCE_PROJECT
                else -> null
            }
        }

        internal fun parseEpisodeIds(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }

        internal suspend fun executeBatchWork(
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

                if (ok == 0 && fail > 0) {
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
                    Result.success(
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
                if (safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                    Result.retry()
                } else {
                    Result.failure(
                        workDataOf(
                            KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_ERROR_MESSAGE to (e.message ?: "batch_generation_failed")
                        )
                    )
                }
            }
        }

        internal suspend fun executeAutoProduceWork(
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
                        return@coroutineScope if (safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_EPISODE_ID to cleanEpisodeId,
                                    KEY_ERROR_MESSAGE to (err.message ?: "auto_produce_failed")
                                )
                            )
                        }
                    }

                    val summary = result.getOrThrow()
                    val exportedPath = summary.exportedVideoPath?.trim().orEmpty()
                    val okCount = summary.videosSucceeded.coerceAtLeast(0)
                    val failCount = summary.videosFailed.coerceAtLeast(0)
                    if (exportedPath.isBlank() || (okCount == 0 && failCount > 0)) {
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
                    if (safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.failure(
                            workDataOf(
                                KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_ERROR_MESSAGE to (e.message ?: "auto_produce_failed")
                            )
                        )
                    }
                } finally {
                    progressChannel.close()
                }
            }
        }

        internal suspend fun executeAutoProduceProjectWork(
            projectId: String?,
            episodeIds: List<String> = emptyList(),
            burnSubtitles: Boolean = true,
            enableLipSync: Boolean = false,
            runAttemptCount: Int,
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
                        return@coroutineScope if (safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_PROJECT_ID to cleanProjectId,
                                    KEY_ERROR_MESSAGE to (err.message ?: "auto_produce_project_failed")
                                )
                            )
                        }
                    }

                    val report = result.getOrThrow()
                    val okCount = report.succeededEpisodes.coerceAtLeast(0)
                    val failCount = report.failedEpisodes.coerceAtLeast(0)
                    if (okCount == 0 && failCount > 0) {
                        return@coroutineScope if (safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_PROJECT_ID to cleanProjectId,
                                    KEY_OK_COUNT to okCount,
                                    KEY_FAIL_COUNT to failCount,
                                    KEY_ERROR_MESSAGE to "auto_produce_project_all_failed"
                                )
                            )
                        }
                    }

                    Result.success(
                        workDataOf(
                            KEY_PROJECT_ID to cleanProjectId,
                            KEY_STAGE to STAGE_COMPLETED,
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
                    if (safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.failure(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_MESSAGE to (e.message ?: "auto_produce_project_failed")
                            )
                        )
                    }
                } finally {
                    progressChannel.close()
                }
            }
        }
    }
}

object BatchGenerationScheduler {

    private val generationConstraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.UNMETERED)
        .setRequiresCharging(true)
        .setRequiresBatteryNotLow(true)
        .build()

    fun enqueueEpisode(context: Context, episodeId: String): String {
        val cleanEpisodeId = episodeId.trim()
        require(cleanEpisodeId.isNotEmpty()) { "episodeId 不能为空" }

        val workName = "batch_ep_$cleanEpisodeId"
        val req = OneTimeWorkRequestBuilder<BatchGenerationWorker>()
            .setInputData(
                workDataOf(
                    BatchGenerationWorker.KEY_EPISODE_ID to cleanEpisodeId,
                    BatchGenerationWorker.KEY_MODE to BatchGenerationWorker.MODE_SHOTS_ONLY
                )
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                WorkRequest.MIN_BACKOFF_MILLIS,
                TimeUnit.MILLISECONDS
            )
            .setConstraints(generationConstraints)
            .addTag(workName)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName,
            ExistingWorkPolicy.KEEP,
            req
        )
        return workName
    }

    fun enqueueAutoProduceEpisode(
        context: Context,
        episodeId: String,
        burnSubtitles: Boolean = true,
        enableAutoLipSync: Boolean = false
    ): String {
        val cleanEpisodeId = episodeId.trim()
        require(cleanEpisodeId.isNotEmpty()) { "episodeId 不能为空" }

        val workName = "auto_produce_$cleanEpisodeId"
        val req = OneTimeWorkRequestBuilder<BatchGenerationWorker>()
            .setInputData(
                workDataOf(
                    BatchGenerationWorker.KEY_EPISODE_ID to cleanEpisodeId,
                    BatchGenerationWorker.KEY_MODE to BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE,
                    BatchGenerationWorker.KEY_BURN_SUBTITLES to burnSubtitles,
                    BatchGenerationWorker.KEY_ENABLE_LIP_SYNC to enableAutoLipSync
                )
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                WorkRequest.MIN_BACKOFF_MILLIS,
                TimeUnit.MILLISECONDS
            )
            .setConstraints(generationConstraints)
            .addTag(workName)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName,
            ExistingWorkPolicy.KEEP,
            req
        )
        return workName
    }

    fun enqueueAutoProduceProject(
        context: Context,
        projectId: String,
        episodeIds: List<String> = emptyList(),
        burnSubtitles: Boolean = true,
        enableAutoLipSync: Boolean = false,
        maxBudgetCny: Double = 0.0
    ): String {
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "projectId 不能为空" }

        val cleanedEpisodeIds = episodeIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val workName = "auto_produce_project_$cleanProjectId"
        val req = OneTimeWorkRequestBuilder<BatchGenerationWorker>()
            .setInputData(
                workDataOf(
                    BatchGenerationWorker.KEY_PROJECT_ID to cleanProjectId,
                    BatchGenerationWorker.KEY_EPISODE_IDS to cleanedEpisodeIds.joinToString(","),
                    BatchGenerationWorker.KEY_MODE to BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                    BatchGenerationWorker.KEY_BURN_SUBTITLES to burnSubtitles,
                    BatchGenerationWorker.KEY_ENABLE_LIP_SYNC to enableAutoLipSync,
                    BatchGenerationWorker.KEY_MAX_BUDGET_CNY to maxBudgetCny.coerceAtLeast(0.0)
                )
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                WorkRequest.MIN_BACKOFF_MILLIS,
                TimeUnit.MILLISECONDS
            )
            .setConstraints(generationConstraints)
            .addTag(workName)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName,
            ExistingWorkPolicy.KEEP,
            req
        )
        return workName
    }

    fun pruneCompletedWork(context: Context) {
        runCatching {
            WorkManager.getInstance(context).pruneWork()
        }
    }

    fun cancelAllGenerationWork(context: Context) {
        runCatching {
            WorkManager.getInstance(context).cancelAllWork()
        }
    }
}
