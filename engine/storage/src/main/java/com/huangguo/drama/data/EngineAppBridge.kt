package com.huangguo.drama.data

import android.content.Context
import androidx.room.RoomDatabase
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.work.BackgroundWorkPolicy

interface EngineStorageHost {
    val applicationContextOrNull: Context?
    val databaseOrNull: RoomDatabase?
    val agentModelSlotStore: AgentModelSlotStore
    val comicBookStore: ComicBookStore
    fun getRepositoryOrNull(): DramaRepository?
}

interface BatchWorkSchedulerPort {
    suspend fun enqueueBatchAdaptChapters(
        context: Context,
        projectId: String,
        episodeIds: List<String> = emptyList(),
        targetShotCount: Int = 8,
        maxConcurrency: Int = 1,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String

    suspend fun pruneCompletedWork(context: Context)

    suspend fun cancelAllGenerationWork(context: Context): Int
}

object EngineRuntimeBridge {
    const val CRASH_LOG_FILE_NAME: String = "last_crash.log"
    const val MAX_ROLLING_CRASH_LOGS: Int = 5

    @Volatile
    var storageHost: EngineStorageHost? = null

    @Volatile
    var batchWorkScheduler: BatchWorkSchedulerPort? = null
}
