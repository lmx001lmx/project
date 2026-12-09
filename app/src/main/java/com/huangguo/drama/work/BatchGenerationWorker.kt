package com.huangguo.drama.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.huangguo.drama.HuangguoApp
import com.huangguo.drama.data.remote.AutoProductionSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class BatchGenerationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val cleanEpisodeId = inputData.getString(KEY_EPISODE_ID)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return Result.failure(
                workDataOf(KEY_ERROR_MESSAGE to "missing_episode_id")
            )

        val mode = resolveWorkMode(inputData.getString(KEY_MODE))
            ?: return Result.failure(
                workDataOf(
                    KEY_EPISODE_ID to cleanEpisodeId,
                    KEY_ERROR_MESSAGE to "invalid_work_mode"
                )
            )

        val repository = (applicationContext as? HuangguoApp)?.getRepositoryOrNull()
            ?: return Result.failure(
                workDataOf(
                    KEY_EPISODE_ID to cleanEpisodeId,
                    KEY_ERROR_MESSAGE to "app_not_initialized"
                )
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
        const val KEY_MODE = "work_mode"
        const val MODE_SHOTS_ONLY = "shots_only"
        const val MODE_AUTO_PRODUCE_EPISODE = "auto_produce_episode"
        const val KEY_BURN_SUBTITLES = "burn_subtitles"
        const val KEY_ENABLE_LIP_SYNC = "enable_lip_sync"
        const val KEY_PROGRESS_PERCENT = "progress_percent"
        const val KEY_EXPORTED_PATH = "exported_path"
        const val KEY_OK_COUNT = "ok_count"
        const val KEY_FAIL_COUNT = "fail_count"
        const val KEY_ERROR_MESSAGE = "error_message"
        const val KEY_STAGE = "stage"
        const val STAGE_RUNNING = "running"
        const val STAGE_COMPLETED = "completed"
        internal const val MAX_RETRY_ATTEMPTS = 2

        internal fun resolveWorkMode(rawMode: String?): String? {
            val normalized = rawMode?.trim().orEmpty()
            return when {
                normalized.isEmpty() || normalized == MODE_SHOTS_ONLY -> MODE_SHOTS_ONLY
                normalized == MODE_AUTO_PRODUCE_EPISODE -> MODE_AUTO_PRODUCE_EPISODE
                else -> null
            }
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
    }
}

object BatchGenerationScheduler {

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
            .addTag(workName)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName,
            ExistingWorkPolicy.KEEP,
            req
        )
        return workName
    }
}
