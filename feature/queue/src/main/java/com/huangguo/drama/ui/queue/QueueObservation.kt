package com.huangguo.drama.ui.queue

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.workbench.loadCurrentWorkerCheckpointUiItems
import com.huangguo.drama.work.BackgroundDeviceState
import com.huangguo.drama.work.BackgroundJobSpec
import com.huangguo.drama.work.BackgroundWorkPolicy
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.BatchGenerationWorker
import com.huangguo.drama.work.QueueWaitingReasonResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun resolveWorkNameFromWorkInfo(info: WorkInfo): String =
    BackgroundJobSpec.fromTags(info.tags)?.workName?.trim()?.takeIf { it.isNotEmpty() }
        ?: info.progress.getString(BatchGenerationWorker.KEY_WORK_NAME)?.trim()?.takeIf { it.isNotEmpty() }
        ?: info.outputData.getString(BatchGenerationWorker.KEY_WORK_NAME)?.trim()?.takeIf { it.isNotEmpty() }
        ?: info.tags.firstOrNull { tag ->
            tag.startsWith("auto_produce_project_") ||
                tag.startsWith("auto_project_") ||
                tag.startsWith("merge_long_film_") ||
                tag.startsWith("batch_adapt_") ||
                tag.startsWith("batch_comic_") ||
                tag.startsWith("assemble_ep_") ||
                tag.startsWith("batch_ep_") ||
                tag.startsWith("auto_produce_")
        }?.trim()
        .orEmpty()

private fun WorkInfo.toQueueTaskItem(
    episodeTitleById: Map<String, String> = emptyMap(),
    projectTitleById: Map<String, String> = emptyMap(),
    policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
    device: BackgroundDeviceState = BackgroundDeviceState.UNKNOWN
): QueueTaskItem {
    val jobSpec = BackgroundJobSpec.fromTags(tags)
    val workName = resolveWorkNameFromWorkInfo(this)
    val rawMode = progress.getString(BatchGenerationWorker.KEY_MODE)
        ?: outputData.getString(BatchGenerationWorker.KEY_MODE)
        ?: jobSpec?.mode
        ?: ""
    val resolvedMode = when {
        rawMode == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS ||
            tags.any { it.startsWith("batch_adapt_") } -> BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS
        rawMode == BatchGenerationWorker.MODE_BATCH_COMIC ||
            tags.any { it.startsWith("batch_comic_") } -> BatchGenerationWorker.MODE_BATCH_COMIC
        else -> rawMode
    }
    val isProjectScoped = resolvedMode == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS ||
        resolvedMode == BatchGenerationWorker.MODE_BATCH_COMIC
    val targetId = if (isProjectScoped) {
        jobSpec?.projectId?.takeIf { it.isNotBlank() }
            ?: progress.getString(BatchGenerationWorker.KEY_PROJECT_ID)?.takeIf { it.isNotBlank() }
            ?: outputData.getString(BatchGenerationWorker.KEY_PROJECT_ID)?.takeIf { it.isNotBlank() }
    } else {
        jobSpec?.episodeId?.takeIf { it.isNotBlank() }
            ?: progress.getString(BatchGenerationWorker.KEY_EPISODE_ID)?.takeIf { it.isNotBlank() }
            ?: outputData.getString(BatchGenerationWorker.KEY_EPISODE_ID)?.takeIf { it.isNotBlank() }
    } ?: tags.firstOrNull {
        it.startsWith("auto_produce_project_") ||
            it.startsWith("auto_project_") ||
            it.startsWith("merge_long_film_") ||
            it.startsWith("batch_adapt_") ||
            it.startsWith("batch_comic_") ||
            it.startsWith("assemble_ep_") ||
            it.startsWith("batch_ep_") ||
            it.startsWith("auto_produce_")
    }
        ?.removePrefix("auto_produce_project_")
        ?.removePrefix("auto_project_")
        ?.removePrefix("merge_long_film_")
        ?.removePrefix("batch_adapt_")
        ?.removePrefix("batch_comic_")
        ?.removePrefix("assemble_ep_")
        ?.removePrefix("batch_ep_")
        ?.removePrefix("auto_produce_")
        ?: id.toString().take(8)
    val stage = outputData.getString(BatchGenerationWorker.KEY_STAGE) ?: progress.getString(BatchGenerationWorker.KEY_STAGE).orEmpty()
    val paused = stage == BatchGenerationWorker.STAGE_PAUSED
    val defaultProgress = outputData.getInt(BatchGenerationWorker.KEY_PROGRESS_PERCENT,
        if (state == WorkInfo.State.SUCCEEDED && !paused) 100 else 0)
    val percent = progress.getInt(BatchGenerationWorker.KEY_PROGRESS_PERCENT, defaultProgress).coerceIn(0, 100)
    val isRunning = state == WorkInfo.State.RUNNING ||
        state == WorkInfo.State.ENQUEUED ||
        state == WorkInfo.State.BLOCKED
    val waitingReason = if (state == WorkInfo.State.ENQUEUED) {
        QueueWaitingReasonResolver.resolvePrimaryReason(
            policy, device, ignorePowerLimits = BatchGenerationScheduler.TAG_IGNORE_POWER_LIMITS in tags
        )
    } else {
        ""
    }
    val stateLabel = when (state) {
        WorkInfo.State.ENQUEUED -> "排队等待中"
        WorkInfo.State.RUNNING -> if (stage.isNotBlank()) "执行中 · $stage" else "执行中"
        WorkInfo.State.SUCCEEDED -> if (paused) "已暂停" else "已完成"
        WorkInfo.State.FAILED -> "执行失败"
        WorkInfo.State.BLOCKED -> "等待依赖"
        WorkInfo.State.CANCELLED -> "已取消"
    }
    val projLabel = projectTitleById[targetId]
        ?: episodeTitleById[targetId]
        ?: "项目 #${targetId.removePrefix("proj_").take(8)}"
    val epLabel = episodeTitleById[targetId]
        ?: "章节 #${targetId.removePrefix("ep_").take(8)}"
    val title = when (resolvedMode) {
        BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS -> "后台批量改编 · $projLabel"
        BatchGenerationWorker.MODE_BATCH_COMIC -> "后台批量漫画 · $projLabel"
        else -> "后台任务 · $epLabel"
    }
    val errorMessage = outputData.getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        ?: progress.getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        ?: ""
    val errorCategory = outputData.getString(BatchGenerationWorker.KEY_ERROR_CATEGORY)
        ?: progress.getString(BatchGenerationWorker.KEY_ERROR_CATEGORY)
        ?: ""
    return QueueTaskItem(
        id = id.toString(),
        title = title,
        stateLabel = stateLabel,
        progressPercent = percent,
        isRunning = isRunning,
        workMode = resolvedMode,
        waitingReason = waitingReason,
        workName = workName,
        errorMessage = errorMessage,
        errorCategory = errorCategory,
        projectId = jobSpec?.projectId?.takeIf { it.isNotBlank() }
            ?: progress.getString(BatchGenerationWorker.KEY_PROJECT_ID)?.takeIf { it.isNotBlank() }
            ?: outputData.getString(BatchGenerationWorker.KEY_PROJECT_ID)?.takeIf { it.isNotBlank() }
            ?: targetId.takeIf { it in projectTitleById }.orEmpty(),
        episodeId = jobSpec?.episodeId?.takeIf { it.isNotBlank() }
            ?: progress.getString(BatchGenerationWorker.KEY_EPISODE_ID)?.takeIf { it.isNotBlank() }
            ?: outputData.getString(BatchGenerationWorker.KEY_EPISODE_ID)?.takeIf { it.isNotBlank() }
            ?: targetId.takeIf { it in episodeTitleById }.orEmpty(),
        isCancelled = state == WorkInfo.State.CANCELLED,
        isPaused = state == WorkInfo.State.SUCCEEDED && paused,
        isSucceeded = state == WorkInfo.State.SUCCEEDED && !paused
    )
}

internal fun readBackgroundDeviceState(context: Context): BackgroundDeviceState {
    var isCharging = false
    var batteryPercent = -1
    var isBatteryLow = false
    runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (intent != null) {
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) {
                batteryPercent = ((level.toLong() * 100L) / scale.toLong()).toInt().coerceIn(0, 100)
            }
            isBatteryLow = intent.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false)
        }
    }
    var hasNetwork = true
    var isMeteredNetwork = false
    var isNetworkKnown = false
    runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (manager != null) {
            val activeNetwork = manager.activeNetwork
            if (activeNetwork == null) {
                isNetworkKnown = true
                hasNetwork = false
            } else {
                val capabilities = manager.getNetworkCapabilities(activeNetwork)
                if (capabilities != null) {
                    isNetworkKnown = true
                    hasNetwork = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    isMeteredNetwork = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }
            }
        }
    }
    return BackgroundDeviceState(
        isCharging = isCharging,
        batteryPercent = batteryPercent,
        isBatteryLow = isBatteryLow,
        hasNetwork = hasNetwork,
        isMeteredNetwork = isMeteredNetwork,
        isNetworkKnown = isNetworkKnown
    )
}


// The strip and full queue share a snapshot and a single set of pending pause requests.
class QueueState internal constructor(
    val tasks: List<QueueTaskItem>,
    internal val work: List<WorkInfo>,
    internal val backgroundPolicy: BackgroundWorkPolicy,
    internal val scope: CoroutineScope,
    internal val notices: MutableState<String?>,
    private val context: Context,
    private val pendingPauses: MutableSet<String>
) {
    private var backgroundNotice by notices

    fun pauseBatch(targetKey: String, onCheckpoints: (List<BatchCheckpointUiItem>) -> Unit = {}) {
        val matchedWork = work.firstOrNull { info ->
            !info.state.isFinished && (info.id.toString() == targetKey ||
                resolveWorkNameFromWorkInfo(info) == targetKey ||
                info.tags.contains(targetKey))
        } ?: run {
            backgroundNotice = "任务状态已变化，请刷新队列"
            return
        }
        val fallbackSpec = BackgroundJobSpec.fromTags(matchedWork.tags)
        val resolvedWorkName = resolveWorkNameFromWorkInfo(matchedWork)
            .takeIf { it.isNotBlank() && it != matchedWork.id.toString() }
            ?: run {
                backgroundNotice = "暂停任务失败：无法识别后台任务名称"
                return
            }
        if (!pendingPauses.add(resolvedWorkName)) return
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    val pauseResult = runCatchingCancellable {
                        BatchGenerationScheduler.pauseWork(
                            context = context,
                            workName = resolvedWorkName,
                            fallbackSpec = fallbackSpec
                        )
                    }
                    pauseResult to runCatchingCancellable { loadCurrentWorkerCheckpointUiItems(context) }.getOrNull()
                }
                updated.second?.let(onCheckpoints)
                backgroundNotice = if (updated.first.getOrNull() != null) {
                    "已暂停后台任务并保存断点：$resolvedWorkName"
                } else {
                    "暂停任务失败：断点未能保存（$resolvedWorkName）"
                }
            } finally {
                pendingPauses.remove(resolvedWorkName)
            }
        }
    }

    fun cancelTask(targetKey: String) {
        val matchedWork = work.firstOrNull { info ->
            !info.state.isFinished && (info.id.toString() == targetKey ||
                resolveWorkNameFromWorkInfo(info) == targetKey ||
                info.tags.contains(targetKey))
        } ?: run {
            backgroundNotice = "任务状态已变化，请刷新队列"
            return
        }
        scope.launch {
            val result = runCatchingCancellable {
                withContext(Dispatchers.IO) {
                    BatchGenerationScheduler.cancel(context, matchedWork)
                }
            }
            backgroundNotice = result.fold(
                { cancelled ->
                    if (cancelled) "后台任务已取消" else "任务状态已变化，请刷新队列"
                },
                { error -> "取消失败：${error.message.orEmpty()}" }
            )
        }
    }
}

@Composable
fun rememberQueueState(
    repository: DramaRepository,
    projects: List<DramaProject>,
    backgroundPolicy: BackgroundWorkPolicy,
    notices: MutableState<String?>,
    scope: CoroutineScope
): QueueState {
    val context = LocalContext.current

    val batchWorkInfos by remember(context) {
        runCatchingCancellable {
            WorkManager.getInstance(context)
                .getWorkInfosByTagFlow(BatchGenerationWorker::class.java.name)
        }.getOrElse { flowOf(emptyList()) }
    }.collectAsState(initial = emptyList())

    val episodeTitleById by repository.queueEpisodeTitles.collectAsState(initial = emptyMap())
    val projectTitleById = remember(projects) {
        projects.associate { it.id to it.title }
    }
    var deviceState by remember(context) { mutableStateOf(readBackgroundDeviceState(context)) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                deviceState = readBackgroundDeviceState(context)
            }
        }
        val registered = runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(ConnectivityManager.CONNECTIVITY_ACTION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        }.isSuccess
        onDispose {
            if (registered) runCatching { context.unregisterReceiver(receiver) }
        }
    }
    val queueTasks = remember(batchWorkInfos, episodeTitleById, projectTitleById, backgroundPolicy, deviceState) {
        batchWorkInfos
            .sortedBy { info ->
                when (info.state) {
                    WorkInfo.State.RUNNING -> 0
                    WorkInfo.State.ENQUEUED -> 1
                    WorkInfo.State.BLOCKED -> 2
                    else -> 3
                }
            }
            .map {
                it.toQueueTaskItem(
                    episodeTitleById = episodeTitleById,
                    projectTitleById = projectTitleById,
                    policy = backgroundPolicy,
                    device = deviceState
                )
            }
    }

    val pendingPauses = remember { mutableSetOf<String>() }
    return remember(queueTasks, batchWorkInfos, backgroundPolicy, scope, notices, context) {
        QueueState(queueTasks, batchWorkInfos, backgroundPolicy, scope, notices, context, pendingPauses)
    }
}
