package com.huangguo.drama.ui.workbench

import android.content.Context
import com.huangguo.drama.ui.queue.BatchCheckpointUiItem
import com.huangguo.drama.ui.queue.toBatchCheckpointUiItem
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.BatchGenerationWorker
import com.huangguo.drama.work.WorkerCheckpointStore

/**
 * 读取本地 WorkManager 断点记录并映射为队列 UI 展示模型。
 */
fun loadWorkerCheckpointUiItems(context: Context): List<BatchCheckpointUiItem> {
    val store = WorkerCheckpointStore(context)
    return runCatching {
        store.listAll().map { cp ->
            cp.toBatchCheckpointUiItem(cp.lastStage)
        }
    }.getOrElse { emptyList() }
}

/** A paused comic can have accrued additional charges while continuing in the foreground. */
suspend fun loadCurrentWorkerCheckpointUiItems(context: Context): List<BatchCheckpointUiItem> =
    WorkerCheckpointStore(context).listAll().map { cp ->
        val item = cp.toBatchCheckpointUiItem(cp.lastStage)
        if (cp.mode != BatchGenerationWorker.MODE_BATCH_COMIC || !cp.paused) item
        else item.copy(accumulatedCostCny = BatchGenerationScheduler.latestCumulativeSpendCny(context, cp))
    }

/**
 * 删除指定后台任务的本地断点记录。
 */
suspend fun discardWorkerCheckpoint(context: Context, workName: String) =
    BatchGenerationScheduler.discardCheckpoint(context, workName)
