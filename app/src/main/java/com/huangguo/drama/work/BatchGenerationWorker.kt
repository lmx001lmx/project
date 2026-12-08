package com.huangguo.drama.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.huangguo.drama.HuangguoApp
import kotlinx.coroutines.CancellationException

class BatchGenerationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val episodeId = inputData.getString(KEY_EPISODE_ID)
            ?.takeIf { it.isNotBlank() }
            ?: return Result.failure()

        return try {
            val (ok, fail) = HuangguoApp.instance.repository.generateAllShotsInEpisode(episodeId)
            Result.success(
                workDataOf(
                    KEY_OK_COUNT to ok,
                    KEY_FAIL_COUNT to fail
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.failure(
                    workDataOf(
                        KEY_ERROR_MESSAGE to (e.message ?: "batch_generation_failed")
                    )
                )
            }
        }
    }

    companion object {
        const val KEY_EPISODE_ID = "episode_id"
        const val KEY_OK_COUNT = "ok_count"
        const val KEY_FAIL_COUNT = "fail_count"
        const val KEY_ERROR_MESSAGE = "error_message"
        private const val MAX_RETRY_ATTEMPTS = 2
    }
}

object BatchGenerationScheduler {

    fun enqueueEpisode(context: Context, episodeId: String): String {
        val workName = "batch_ep_$episodeId"
        val req = OneTimeWorkRequestBuilder<BatchGenerationWorker>()
            .setInputData(workDataOf(BatchGenerationWorker.KEY_EPISODE_ID to episodeId))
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
