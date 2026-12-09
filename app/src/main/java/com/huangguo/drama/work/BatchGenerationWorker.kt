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
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class BatchGenerationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val episodeId = inputData.getString(KEY_EPISODE_ID)
        val repository = runCatching { (applicationContext as? HuangguoApp)?.repository }.getOrNull()
            ?: return Result.failure(
                workDataOf(KEY_ERROR_MESSAGE to "app_not_initialized")
            )

        return executeBatchWork(
            episodeId = episodeId,
            runAttemptCount = runAttemptCount,
            onProgress = { progress -> setProgress(progress) },
            generator = { id -> repository.generateAllShotsInEpisode(id) }
        )
    }

    companion object {
        const val KEY_EPISODE_ID = "episode_id"
        const val KEY_OK_COUNT = "ok_count"
        const val KEY_FAIL_COUNT = "fail_count"
        const val KEY_ERROR_MESSAGE = "error_message"
        const val KEY_STAGE = "stage"
        const val STAGE_RUNNING = "running"
        const val STAGE_COMPLETED = "completed"
        internal const val MAX_RETRY_ATTEMPTS = 2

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

            return try {
                onProgress(
                    workDataOf(
                        KEY_EPISODE_ID to cleanEpisodeId,
                        KEY_STAGE to STAGE_RUNNING
                    )
                )

                val (ok, fail) = generator(cleanEpisodeId)

                if (ok == 0 && fail > 0) {
                    if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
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
                if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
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
    }
}

object BatchGenerationScheduler {

    fun enqueueEpisode(context: Context, episodeId: String): String {
        val cleanEpisodeId = episodeId.trim()
        require(cleanEpisodeId.isNotEmpty()) { "episodeId 不能为空" }

        val workName = "batch_ep_$cleanEpisodeId"
        val req = OneTimeWorkRequestBuilder<BatchGenerationWorker>()
            .setInputData(workDataOf(BatchGenerationWorker.KEY_EPISODE_ID to cleanEpisodeId))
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
