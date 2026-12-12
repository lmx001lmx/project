package com.huangguo.drama.work

import android.annotation.SuppressLint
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
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.huangguo.drama.HuangguoApp
import com.huangguo.drama.data.generateAllShotsInEpisodeImpl
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.EpisodeBatchItemResult
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@Serializable
data class WorkerCheckpoint(
    val workName: String,
    val mode: String,
    val projectId: String = "",
    val episodeId: String = "",
    val episodeIds: List<String> = emptyList(),
    val completedEpisodeIds: List<String> = emptyList(),
    val currentIndex: Int = 0,
    val progressPercent: Int = 0,
    val lastStage: String = "",
    val paused: Boolean = false,
    val burnSubtitles: Boolean = true,
    val enableAutoLipSync: Boolean = false,
    val maxBudgetCny: Double = 0.0,
    val accumulatedCostCny: Double = 0.0,
    val targetShotCount: Int = 8,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val transientFailureCount: Int = 0
) {
    fun toJobSpec(): BackgroundJobSpec = BackgroundJobSpec(
        mode = mode,
        episodeId = episodeId,
        projectId = projectId,
        episodeIds = episodeIds,
        burnSubtitles = burnSubtitles,
        enableAutoLipSync = enableAutoLipSync,
        maxBudgetCny = maxBudgetCny.coerceAtLeast(0.0),
        targetShotCount = targetShotCount.coerceAtLeast(1)
    )

    fun remainingEpisodeIds(): List<String> {
        if (episodeIds.isEmpty()) return emptyList()
        val done = completedEpisodeIds.toSet()
        return episodeIds.filterNot { it in done }
    }
}

/**
 * 侧车断点检查点存储（`files/queue_checkpoints/<workName>.json`），
 * 支持长任务暂停、Android 15 5.5 小时安全超时续跑与进程重启后的断点恢复。
 */
internal fun atomicWriteUtf8(target: File, content: String) {
    val parent = target.parentFile
    if (parent != null && !parent.exists()) {
        parent.mkdirs()
    }
    val tmp = File(parent, "${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
    val bytes = content.toByteArray(Charsets.UTF_8)
    try {
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: Exception) {
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        }
    } catch (e: Exception) {
        tmp.delete()
        throw e
    }
}

class WorkerCheckpointStore(
    private val checkpointsDir: File,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
) {
    constructor(context: Context) : this(File((context.applicationContext ?: context).filesDir, CHECKPOINT_DIR_NAME))

    private val lock: ReentrantLock = lockForDir(checkpointsDir)

    fun checkpointFile(workName: String): File {
        val safeName = sanitizeWorkName(workName)
        return File(checkpointsDir, "$safeName.json")
    }

    private fun loadUnlocked(workName: String): WorkerCheckpoint? {
        val file = checkpointFile(workName)
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            json.decodeFromString<WorkerCheckpoint>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun writeUnlocked(checkpoint: WorkerCheckpoint): Pair<File, WorkerCheckpoint> {
        if (!checkpointsDir.exists()) {
            checkpointsDir.mkdirs()
        }
        val target = checkpointFile(checkpoint.workName)
        val stamped = checkpoint.copy(updatedAtMs = System.currentTimeMillis())
        val payload = json.encodeToString(stamped)
        atomicWriteUtf8(target, payload)
        return target to stamped
    }

    fun save(checkpoint: WorkerCheckpoint): File = lock.withLock {
        writeUnlocked(checkpoint).first
    }

    fun load(workName: String): WorkerCheckpoint? = lock.withLock {
        loadUnlocked(workName)
    }

    /**
     * 原子读-改-写断点检查点；在目录级互斥锁下执行，防止后台进度回写覆盖外部并发写入的 `paused = true` 标志。
     */
    fun update(
        workName: String,
        transform: (current: WorkerCheckpoint?) -> WorkerCheckpoint?
    ): WorkerCheckpoint? = lock.withLock {
        val existing = loadUnlocked(workName)
        val updated = transform(existing) ?: return@withLock null
        val normalized = if (updated.workName == workName) updated else updated.copy(workName = workName)
        writeUnlocked(normalized).second
    }

    fun markPaused(workName: String, paused: Boolean = true): WorkerCheckpoint? = update(workName) { existing ->
        existing?.copy(
            paused = paused,
            lastStage = if (paused) "已手动暂停并保存断点" else "准备从断点恢复执行",
            updatedAtMs = System.currentTimeMillis(),
            transientFailureCount = if (paused) existing.transientFailureCount else 0
        )
    }

    fun delete(workName: String): Boolean = lock.withLock {
        val file = checkpointFile(workName)
        !file.exists() || file.delete()
    }

    fun deleteIfNotPaused(workName: String): Boolean = lock.withLock {
        val existing = loadUnlocked(workName)
        if (existing?.paused == true) return@withLock false
        val file = checkpointFile(workName)
        !file.exists() || file.delete()
    }

    fun listAll(): List<WorkerCheckpoint> = lock.withLock {
        if (!checkpointsDir.exists() || !checkpointsDir.isDirectory) return@withLock emptyList()
        checkpointsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            .orEmpty()
            .mapNotNull { file ->
                runCatching {
                    json.decodeFromString<WorkerCheckpoint>(file.readText(Charsets.UTF_8))
                }.getOrNull()
            }
            .sortedByDescending { it.updatedAtMs }
    }

    companion object {

        const val CHECKPOINT_DIR_NAME = "queue_checkpoints"
        private val dirLocks = ConcurrentHashMap<String, ReentrantLock>()

        private fun lockForDir(dir: File): ReentrantLock {
            val key = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
            return dirLocks.computeIfAbsent(key) { ReentrantLock() }
        }

        internal fun sanitizeWorkName(workName: String): String {
            val cleaned = workName.trim()
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('_')
            return cleaned.ifEmpty { "unnamed_work" }
        }
    }
}

@Serializable
internal data class EpisodeListManifest(
    val workName: String,
    val episodeIds: List<String>,
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * 大批量任务（如 500+ 章节/剧集 ID）的外置清单存储（`files/queue_manifests/<workName>_episodes.json`），
 * 避免 WorkManager `Data` 超过 10 KB 序列化上限抛出 `IllegalStateException`。
 */
class WorkerPayloadManifestStore(
    private val manifestsDir: File,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
) {
    constructor(context: Context) : this(File((context.applicationContext ?: context).filesDir, MANIFEST_DIR_NAME))

    private val lock: ReentrantLock = lockForDir(manifestsDir)

    fun manifestFile(workName: String): File {
        val safeName = WorkerCheckpointStore.sanitizeWorkName(workName)
        return File(manifestsDir, "${safeName}_episodes.json")
    }

    internal fun newManifestFile(workName: String): File {
        val safeName = WorkerCheckpointStore.sanitizeWorkName(workName)
        val nonce = UUID.randomUUID().toString().take(8)
        return File(manifestsDir, "${safeName}_${nonce}_episodes.json")
    }

    private fun deleteUnlocked(workName: String): Boolean {
        val safeName = WorkerCheckpointStore.sanitizeWorkName(workName)
        val legacyFile = manifestFile(workName)
        var allDeleted = !legacyFile.exists() || legacyFile.delete()
        val prefix = "${safeName}_"
        manifestsDir.listFiles { file ->
            file.isFile && file.name.startsWith(prefix) && file.name.endsWith("_episodes.json") &&
                file.name.removePrefix(prefix).removeSuffix("_episodes.json").matches(Regex("[0-9a-f]{8}"))
        }?.forEach { file ->
            if (!file.delete()) {
                allDeleted = false
            }
        }
        return allDeleted
    }

    fun writeEpisodeIds(
        workName: String,
        episodeIds: List<String>,
        replaceExisting: Boolean = false
    ): File = lock.withLock {
        if (!manifestsDir.exists()) {
            manifestsDir.mkdirs()
        }
        if (replaceExisting) {
            deleteUnlocked(workName)
        }
        val cleaned = episodeIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        var target = newManifestFile(workName)
        while (target.exists()) {
            target = newManifestFile(workName)
        }
        val payload = json.encodeToString(
            EpisodeListManifest(
                workName = workName,
                episodeIds = cleaned,
                createdAtMs = System.currentTimeMillis()
            )
        )
        atomicWriteUtf8(target, payload)
        target
    }

    fun readEpisodeIds(manifestRef: String?): List<String> = lock.withLock {
        readEpisodeIdsFromPath(manifestRef, manifestsDir, json)
    }

    fun delete(workName: String): Boolean = lock.withLock {
        deleteUnlocked(workName)
    }

    fun pruneOrphanedManifests(
        maxAgeMs: Long = DEFAULT_ORPHAN_MANIFEST_MAX_AGE_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Int = lock.withLock {
        if (!manifestsDir.exists() || !manifestsDir.isDirectory) return@withLock 0
        val safeMaxAgeMs = maxAgeMs.coerceAtLeast(0L)
        val cutoffMs = nowMs - safeMaxAgeMs
        var deletedCount = 0
        manifestsDir.listFiles { file ->
            file.isFile && file.name.endsWith("_episodes.json")
        }?.forEach { file ->
            val createdAtMs = runCatching {
                json.decodeFromString<EpisodeListManifest>(file.readText(Charsets.UTF_8)).createdAtMs
            }.getOrNull()
            val lastMod = file.lastModified()
            val fileTimestampMs = when {
                createdAtMs != null && lastMod > 0L -> minOf(createdAtMs, lastMod)
                createdAtMs != null -> createdAtMs
                else -> lastMod
            }
            if (fileTimestampMs <= cutoffMs && file.delete()) {
                deletedCount++
            }
        }
        deletedCount
    }

    companion object {
        const val MANIFEST_DIR_NAME = "queue_manifests"
        internal const val OFFLOAD_ITEM_THRESHOLD = 100
        internal const val OFFLOAD_BYTE_THRESHOLD = 4 * 1024
        internal const val DEFAULT_ORPHAN_MANIFEST_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L
        private val dirLocks = ConcurrentHashMap<String, ReentrantLock>()
        private val defaultJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private fun lockForDir(dir: File): ReentrantLock {
            val key = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
            return dirLocks.computeIfAbsent(key) { ReentrantLock() }
        }

        internal fun shouldOffloadEpisodeIds(episodeIds: List<String>): Boolean {
            if (episodeIds.isEmpty()) return false
            if (episodeIds.size > OFFLOAD_ITEM_THRESHOLD) return true
            var approxBytes = 0
            for (id in episodeIds) {
                approxBytes += id.toByteArray(Charsets.UTF_8).size + 1
                if (approxBytes > OFFLOAD_BYTE_THRESHOLD) return true
            }
            return false
        }

        internal fun readEpisodeIdsFromPath(
            manifestRef: String?,
            fallbackDir: File? = null,
            json: Json = defaultJson
        ): List<String> {
            val raw = manifestRef?.trim().orEmpty()
            if (raw.isEmpty()) return emptyList()
            val candidate = File(raw)
            val file = when {
                candidate.isFile -> candidate
                fallbackDir != null -> File(fallbackDir, candidate.name)
                else -> candidate
            }
            if (!file.exists() || !file.isFile) return emptyList()
            return runCatching {
                json.decodeFromString<EpisodeListManifest>(file.readText(Charsets.UTF_8))
                    .episodeIds
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
            }.getOrDefault(emptyList())
        }

        internal fun deleteManifestAtPath(manifestRef: String?): Boolean {
            val raw = manifestRef?.trim().orEmpty()
            if (raw.isEmpty()) return false
            val file = File(raw)
            return !file.exists() || file.delete()
        }
    }
}

internal class ForegroundUpdateThrottle(
    private val minIntervalMs: Long = BatchGenerationWorker.FOREGROUND_UPDATE_MIN_INTERVAL_MS,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private var lastDispatchedAtMs: Long = Long.MIN_VALUE
    private var lastTitle: String? = null
    private var lastPercent: Int = -1

    fun shouldUpdate(title: String, progressPercent: Int, force: Boolean = false): Boolean {
        return synchronized(lock) {
            val clampedPercent = progressPercent.coerceIn(0, 100)
            val normalizedTitle = title.trim()
            val nowMs = nowProvider()

            if (force || lastDispatchedAtMs == Long.MIN_VALUE) {
                lastDispatchedAtMs = nowMs
                lastTitle = normalizedTitle
                lastPercent = clampedPercent
                return@synchronized true
            }

            val unchanged = normalizedTitle == lastTitle && clampedPercent == lastPercent
            if (unchanged) {
                return@synchronized false
            }

            val elapsed = nowMs - lastDispatchedAtMs
            if (elapsed >= minIntervalMs || clampedPercent == 100) {
                lastDispatchedAtMs = nowMs
                lastTitle = normalizedTitle
                lastPercent = clampedPercent
                return@synchronized true
            }
            false
        }
    }
}

class BatchGenerationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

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
                    "AI短剧后台制片",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "后台多章自动成片与媒体处理进度保活通知"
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
        if (Build.VERSION.SDK_INT < 35) return runGeneration()
        val remaining = ForegroundTimeBudget.begin(applicationContext, type)
        try {
            val result = withTimeoutOrNull(remaining) { runGeneration() }
            val name = inputData.getString(KEY_WORK_NAME) ?: BackgroundJobSpec.fromTags(tags)?.workName
                ?: return result ?: Result.retry()
            val store = WorkerCheckpointStore(applicationContext)
            if (result != null && (isWorkSuccess(result) || isWorkFailure(result) ||
                    store.load(name)?.lastStage != STAGE_TIMEOUT_CHECKPOINT)) {
                if (isWorkSuccess(result)) store.deleteIfNotPaused(name)
                return result
            }
            val checkpoint = store.update(name) { current ->
                val spec = BackgroundJobSpec.fromTags(tags)
                val base = current ?: WorkerCheckpoint(workName = name, mode = mode)
                base.copy(
                    projectId = spec?.projectId ?: base.projectId,
                    episodeId = spec?.episodeId ?: base.episodeId,
                    episodeIds = base.episodeIds.ifEmpty { spec?.episodeIds.orEmpty() },
                    burnSubtitles = spec?.burnSubtitles ?: base.burnSubtitles,
                    enableAutoLipSync = spec?.enableAutoLipSync ?: base.enableAutoLipSync,
                    maxBudgetCny = spec?.maxBudgetCny ?: base.maxBudgetCny,
                    targetShotCount = spec?.targetShotCount ?: base.targetShotCount,
                    paused = true, transientFailureCount = 0,
                    lastStage = "后台运行时间已用完，请打开应用从断点恢复"
                )
            }
            return Result.success(workDataOf(KEY_WORK_NAME to name, KEY_STAGE to STAGE_PAUSED,
                KEY_PROGRESS_PERCENT to (checkpoint?.progressPercent ?: 0)))
        } finally {
            ForegroundTimeBudget.end(applicationContext, type)
        }
    }

    private suspend fun runGeneration(): Result {
        val startedAtMs = System.currentTimeMillis()
        val ignorePowerLimits = inputData.getBoolean(KEY_IGNORE_POWER_LIMITS, false)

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

        val policy = loadWorkPolicySafely { repository.getBackgroundWorkPolicy() }
        if (!ignorePowerLimits && !hasSafeBatteryForGeneration(applicationContext, policy)) {
            return Result.retry()
        }

        val checkpointStore = WorkerCheckpointStore(applicationContext)
        val manifestDir = File(
            (applicationContext.applicationContext ?: applicationContext).filesDir,
            WorkerPayloadManifestStore.MANIFEST_DIR_NAME
        )
        val rawEpisodeId = inputData.getString(KEY_EPISODE_ID)?.trim().orEmpty()
        val rawProjectId = inputData.getString(KEY_PROJECT_ID)?.trim().orEmpty()
        val targetEpisodeIds = resolveEpisodeIds(inputData, manifestDir)
        val burnSubtitles = inputData.getBoolean(KEY_BURN_SUBTITLES, true)
        val enableLipSync = inputData.getBoolean(KEY_ENABLE_LIP_SYNC, false)
        val maxBudgetCny = inputData.getDouble(KEY_MAX_BUDGET_CNY, 0.0).coerceAtLeast(0.0)
        val targetShotCount = inputData.getInt(KEY_TARGET_SHOT_COUNT, 8).coerceAtLeast(1)
        val workName = inputData.getString(KEY_WORK_NAME)?.trim()?.takeIf { it.isNotEmpty() }
            ?: BackgroundJobSpec(
                mode = mode,
                episodeId = rawEpisodeId,
                projectId = rawProjectId,
                episodeIds = targetEpisodeIds,
                burnSubtitles = burnSubtitles,
                enableAutoLipSync = enableLipSync,
                maxBudgetCny = maxBudgetCny,
                targetShotCount = targetShotCount
            ).workName

        val existingCheckpoint = checkpointStore.load(workName)
        if (existingCheckpoint?.paused == true) {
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

        if (mode == MODE_AUTO_PRODUCE_PROJECT) {
            val cleanProjectId = rawProjectId.takeIf { it.isNotEmpty() }
            val resolvedEpisodeIds = when {
                targetEpisodeIds.isNotEmpty() -> targetEpisodeIds
                !existingCheckpoint?.episodeIds.isNullOrEmpty() -> existingCheckpoint?.episodeIds.orEmpty()
                cleanProjectId != null -> runCatching {
                    repository.observeEpisodes(cleanProjectId)
                        .first()
                        .sortedBy { it.episodeNumber }
                        .map { it.id }
                        .filter { it.isNotBlank() }
                        .distinct()
                }.getOrDefault(emptyList())
                else -> emptyList()
            }
            tryPromoteForeground("多章自动制片中", existingCheckpoint?.progressPercent ?: 0, mode)
            return runAutoProduceProjectWithCheckpoint(
                projectId = cleanProjectId,
                episodeIds = resolvedEpisodeIds,
                burnSubtitles = burnSubtitles,
                enableLipSync = enableLipSync,
                maxBudgetCny = maxBudgetCny,
                runAttemptCount = runAttemptCount,
                startedAtMs = startedAtMs,
                checkpointStore = checkpointStore,
                workName = workName,
                manifestPath = inputData.getString(KEY_EPISODE_IDS_MANIFEST),
                onProgress = { progress ->
                    setProgress(progress)
                    val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "多章自动制片中"
                    val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                    tryPromoteForeground(stage, percent, mode)
                },
                produceAllEpisodes = { projId, burn, lipSync, budgetCap, reportStepProgress ->
                    repository.autoProduceAllEpisodes(
                        projectId = projId,
                        burnSubtitles = burn,
                        enableAutoLipSync = lipSync,
                        maxBudgetCny = budgetCap,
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
                },
                produceEpisode = { epId, burn, lipSync, reportEpProgress ->
                    repository.produceEpisodeAuto(
                        episodeId = epId,
                        burnSubtitles = burn,
                        enableAutoLipSync = lipSync,
                        onProgress = { p ->
                            reportEpProgress(p.stage, p.currentStep, p.totalSteps)
                        }
                    )
                },
                estimateEpisodeCostCny = { epId, summary ->
                    runCatching {
                        repository.estimateEpisodeProductionCost(
                            episodeId = epId,
                            enableAutoLipSync = enableLipSync
                        ).estimatedCostCny
                    }.getOrElse {
                        summary?.let { it.totalShots.coerceAtLeast(1) * DEFAULT_ESTIMATED_SHOT_COST_CNY } ?: 0.0
                    }
                },
                readProjectActualCostCny = { projId ->
                    runCatching {
                        repository.getProjectActualCostCny(projId)
                    }.getOrNull()
                }
            )
        }

        if (mode == MODE_MERGE_LONG_FILM) {
            val cleanProjectId = rawProjectId.takeIf { it.isNotEmpty() }
            tryPromoteForeground("后台拼接长片成片中", 0, mode)
            val result = executeMergeLongFilmWork(
                projectId = cleanProjectId,
                episodeIds = targetEpisodeIds,
                runAttemptCount = runAttemptCount,
                startedAtMs = startedAtMs,
                checkpointStore = checkpointStore,
                workName = workName,
                onProgress = { progress ->
                    setProgress(progress)
                    val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "后台拼接长片成片中"
                    val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                    tryPromoteForeground(stage, percent, mode)
                },
                merger = { projId, epIds, reportPercent ->
                    repository.mergeChaptersToLongFilm(
                        projectId = projId,
                        episodeIds = epIds,
                        onProgress = reportPercent
                    ).map { it.first.absolutePath }
                }
            )
            if (isWorkSuccess(result)) {
                checkpointStore.delete(workName)
                WorkerPayloadManifestStore.deleteManifestAtPath(inputData.getString(KEY_EPISODE_IDS_MANIFEST))
            } else if (isWorkFailure(result) && checkpointStore.load(workName)?.paused != true) {
                WorkerPayloadManifestStore.deleteManifestAtPath(inputData.getString(KEY_EPISODE_IDS_MANIFEST))
            }
            return result
        }

        if (mode == MODE_BATCH_ADAPT_CHAPTERS) {
            val cleanProjectId = rawProjectId.takeIf { it.isNotEmpty() }
            val effectiveEpisodeIds = when {
                targetEpisodeIds.isNotEmpty() -> targetEpisodeIds
                !existingCheckpoint?.episodeIds.isNullOrEmpty() -> existingCheckpoint?.episodeIds.orEmpty()
                cleanProjectId != null -> runCatching {
                    repository.observeEpisodes(cleanProjectId)
                        .first()
                        .sortedBy { it.episodeNumber }
                        .map { it.id }
                        .filter { it.isNotBlank() }
                        .distinct()
                }.getOrDefault(emptyList())
                else -> emptyList()
            }
            tryPromoteForeground("后台批量拆解章节中", existingCheckpoint?.progressPercent ?: 0, mode)
            val result = executeBatchAdaptChaptersWork(
                projectId = cleanProjectId,
                episodeIds = effectiveEpisodeIds,
                runAttemptCount = runAttemptCount,
                startedAtMs = startedAtMs,
                checkpointStore = checkpointStore,
                workName = workName,
                targetShotCount = targetShotCount,
                onProgress = { progress ->
                    setProgress(progress)
                    val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "后台批量拆解章节中"
                    val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                    tryPromoteForeground(stage, percent, mode)
                },
                adapter = { projId, epIds, reportStep ->
                    repository.batchAdaptChaptersFaithfully(
                        projectId = projId,
                        episodeIds = epIds,
                        targetShotCount = targetShotCount,
                        onProgress = reportStep
                    )
                }
            )
            if (isWorkSuccess(result) && checkpointStore.deleteIfNotPaused(workName)) {
                WorkerPayloadManifestStore.deleteManifestAtPath(inputData.getString(KEY_EPISODE_IDS_MANIFEST))
            } else if (isWorkFailure(result) && checkpointStore.load(workName)?.paused != true) {
                WorkerPayloadManifestStore.deleteManifestAtPath(inputData.getString(KEY_EPISODE_IDS_MANIFEST))
            }
            return result
        }

        val cleanEpisodeId = rawEpisodeId.takeIf { it.isNotEmpty() }
            ?: return Result.failure(
                workDataOf(KEY_ERROR_MESSAGE to "missing_episode_id")
            )

        if (mode == MODE_ASSEMBLE_EPISODE) {
            tryPromoteForeground("后台合成单集成片中", 0, mode)
            val result = executeAssembleEpisodeWork(
                episodeId = cleanEpisodeId,
                burnSubtitles = burnSubtitles,
                runAttemptCount = runAttemptCount,
                startedAtMs = startedAtMs,
                checkpointStore = checkpointStore,
                workName = workName,
                onProgress = { progress ->
                    setProgress(progress)
                    val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "后台合成单集成片中"
                    val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                    tryPromoteForeground(stage, percent, mode)
                },
                assembler = { epId, burn, reportPercent ->
                    repository.assembleEpisodeVideo(
                        episodeId = epId,
                        burnSubtitles = burn,
                        onProgress = reportPercent
                    )
                }
            )
            if (isWorkSuccess(result)) {
                checkpointStore.delete(workName)
            }
            return result
        }

        if (mode == MODE_AUTO_PRODUCE_EPISODE) {
            tryPromoteForeground("单集自动制片中", 0, mode)
            return executeAutoProduceWork(
                episodeId = cleanEpisodeId,
                burnSubtitles = burnSubtitles,
                enableLipSync = enableLipSync,
                runAttemptCount = runAttemptCount,
                onProgress = { progress ->
                    setProgress(progress)
                    val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "单集自动制片中"
                    val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                    tryPromoteForeground(stage, percent, mode)
                },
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

        tryPromoteForeground("批量分镜生成中", 0, mode)
        return executeBatchWork(
            episodeId = cleanEpisodeId,
            runAttemptCount = runAttemptCount,
            onProgress = { progress ->
                setProgress(progress)
                val stage = progress.getString(KEY_STAGE)?.takeIf { it.isNotBlank() } ?: "批量分镜生成中"
                val percent = progress.getInt(KEY_PROGRESS_PERCENT, 0)
                tryPromoteForeground(stage, percent, mode)
            },
            generator = { id ->
                repository.generateAllShotsInEpisodeImpl(id, enableTailFrameChaining = true) { error ->
                    if (!classifyWorkerError(error).second) throw error
                }
            }
        )
    }

    internal class SafeTimeoutYieldException : RuntimeException("safe_timeout_checkpoint_saved")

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
        const val KEY_WORK_NAME = "work_name"
        const val KEY_MODE = "work_mode"
        const val MODE_SHOTS_ONLY = "shots_only"
        const val MODE_AUTO_PRODUCE_EPISODE = "auto_produce_episode"
        const val MODE_AUTO_PRODUCE_PROJECT = "auto_produce_project"
        const val MODE_ASSEMBLE_EPISODE = "assemble_episode"
        const val MODE_MERGE_LONG_FILM = "merge_long_film"
        const val MODE_BATCH_ADAPT_CHAPTERS = "batch_adapt_chapters"
        const val KEY_BURN_SUBTITLES = "burn_subtitles"
        const val KEY_ENABLE_LIP_SYNC = "enable_lip_sync"
        const val KEY_MAX_BUDGET_CNY = "max_budget_cny"
        const val KEY_TARGET_SHOT_COUNT = "target_shot_count"
        const val KEY_IGNORE_POWER_LIMITS = "ignore_power_limits"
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
        const val ERROR_CATEGORY_UNKNOWN = "unknown_error"
        const val KEY_STAGE = "stage"
        const val KEY_STATUS_MESSAGE = "status_message"
        const val STAGE_RUNNING = "running"
        const val STAGE_COMPLETED = "completed"
        const val STAGE_PAUSED = "paused"
        const val STAGE_TIMEOUT_CHECKPOINT = "已接近 Android 15 后台保活 5.5 小时上限，已保存断点等待自动续跑"
        internal const val MAX_RETRY_ATTEMPTS = 2
        internal const val NOTIFICATION_ID_BASE = 41000
        internal const val NOTIFICATION_ID_RANGE = 10000
        internal const val NOTIFICATION_ID = 41001
        internal const val FOREGROUND_UPDATE_MIN_INTERVAL_MS = 750L
        /** Android 15 同类型前台服务共享 6 小时配额，预留半小时用于收尾。 */
        const val SAFE_TIMEOUT_MS = 5L * 60L * 60L * 1000L + 30L * 60L * 1000L
        private const val DEFAULT_ESTIMATED_SHOT_COST_CNY = 1.50

        internal fun isMediaProcessingMode(mode: String?): Boolean {
            return when (resolveWorkMode(mode)) {
                MODE_ASSEMBLE_EPISODE,
                MODE_MERGE_LONG_FILM,
                MODE_AUTO_PRODUCE_EPISODE,
                MODE_AUTO_PRODUCE_PROJECT -> true
                else -> false
            }
        }

        internal fun resolveForegroundServiceType(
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

        internal fun isSafeTimeoutExceeded(
            startedAtMs: Long,
            nowMs: Long = System.currentTimeMillis(),
            timeoutMs: Long = SAFE_TIMEOUT_MS
        ): Boolean = (nowMs - startedAtMs) >= timeoutMs

        internal fun defaultNotificationTitleForMode(mode: String?): String = when (resolveWorkMode(mode)) {
            MODE_AUTO_PRODUCE_PROJECT -> "多章自动制片中"
            MODE_AUTO_PRODUCE_EPISODE -> "单集自动制片中"
            MODE_ASSEMBLE_EPISODE -> "后台合成单集成片中"
            MODE_MERGE_LONG_FILM -> "后台拼接长片成片中"
            MODE_BATCH_ADAPT_CHAPTERS -> "后台批量拆解章节中"
            else -> "AI短剧后台制片中"
        }

        internal fun hasSafeBatteryForGeneration(
            context: Context,
            policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
        ): Boolean {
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
            return isBatteryLevelSafe(level, scale, charging, policy)
        }

        internal fun isBatteryLevelSafe(
            level: Int,
            scale: Int,
            charging: Boolean,
            policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
        ): Boolean {
            if (level < 0 || scale <= 0) return true
            return policy.sanitized().isBatteryLevelSafe(level, scale, charging)
        }

        internal fun resolveWorkMode(rawMode: String?): String? {
            val normalized = rawMode?.trim().orEmpty()
            return when {
                normalized.isEmpty() || normalized == MODE_SHOTS_ONLY -> MODE_SHOTS_ONLY
                normalized == MODE_AUTO_PRODUCE_EPISODE -> MODE_AUTO_PRODUCE_EPISODE
                normalized == MODE_AUTO_PRODUCE_PROJECT -> MODE_AUTO_PRODUCE_PROJECT
                normalized == MODE_ASSEMBLE_EPISODE -> MODE_ASSEMBLE_EPISODE
                normalized == MODE_MERGE_LONG_FILM -> MODE_MERGE_LONG_FILM
                normalized == MODE_BATCH_ADAPT_CHAPTERS -> MODE_BATCH_ADAPT_CHAPTERS
                else -> null
            }
        }

        private val HTTP_401_403_REGEX = Regex("(?<!\\d)(401|403)(?!\\d)")
        private val HTTP_402_REGEX = Regex("(?<!\\d)402(?!\\d)")
        private val HTTP_429_REGEX = Regex("(?<!\\d)429(?!\\d)")
        private val HTTP_5XX_REGEX = Regex("(?<!\\d)5\\d{2}(?!\\d)")

        fun classifyWorkerError(throwable: Throwable): Pair<String, Boolean> {
            val chain = generateSequence(throwable) { it.cause }.take(6).toList()
            if (chain.any { it is BudgetExceededException }) {
                return ERROR_CATEGORY_BUDGET to false
            }
            if (chain.any { it is IllegalArgumentException }) {
                return ERROR_CATEGORY_INVALID_INPUT to false
            }

            val combinedMessage = chain
                .mapNotNull { it.message?.trim()?.takeIf(String::isNotEmpty) }
                .joinToString(" | ")
            val lower = combinedMessage.lowercase(Locale.ROOT)
            if (lower.contains("预算熔断") || lower.contains("超出预算") || lower.contains("预算超限") || lower.contains("预算已超限") ||
                lower.contains("budget exceeded")) return ERROR_CATEGORY_BUDGET to false

            if (HTTP_401_403_REGEX.containsMatchIn(lower) ||
                lower.contains("unauthorized") ||
                lower.contains("forbidden") ||
                lower.contains("invalid api key") ||
                lower.contains("invalid_api_key") ||
                lower.contains("authentication") ||
                lower.contains("鉴权") ||
                lower.contains("未授权")
            ) {
                return ERROR_CATEGORY_AUTH to false
            }

            if (HTTP_402_REGEX.containsMatchIn(lower) ||
                lower.contains("payment required") ||
                lower.contains("insufficient_quota") ||
                lower.contains("insufficient balance") ||
                lower.contains("quota exceeded") ||
                lower.contains("余额不足") ||
                lower.contains("欠费") ||
                lower.contains("额度不足")
            ) {
                return ERROR_CATEGORY_QUOTA to false
            }

            if (HTTP_429_REGEX.containsMatchIn(lower) ||
                lower.contains("too many requests") ||
                lower.contains("rate limit") ||
                lower.contains("rate_limit") ||
                lower.contains("限流")
            ) {
                return ERROR_CATEGORY_RATE_LIMIT to true
            }

            if (chain.any { it is SocketTimeoutException || it is TimeoutException } ||
                lower.contains("timeout") ||
                lower.contains("timed out") ||
                lower.contains("超时")
            ) {
                return ERROR_CATEGORY_TIMEOUT to true
            }

            if (HTTP_5XX_REGEX.containsMatchIn(lower) ||
                lower.contains("internal server error") ||
                lower.contains("bad gateway") ||
                lower.contains("service unavailable") ||
                lower.contains("gateway timeout")
            ) {
                return ERROR_CATEGORY_SERVER to true
            }

            if (chain.any { it is UnknownHostException || it is ConnectException || it is IOException } ||
                lower.contains("network") ||
                lower.contains("connection reset") ||
                lower.contains("unable to resolve host") ||
                lower.contains("网络")
            ) {
                return ERROR_CATEGORY_NETWORK to true
            }

            return ERROR_CATEGORY_UNKNOWN to true
        }

        internal fun resolveNotificationId(workKey: String?): Int {
            val normalized = workKey?.trim().orEmpty()
            if (normalized.isEmpty()) return NOTIFICATION_ID
            val offset = (normalized.hashCode() and 0x7fffffff) % NOTIFICATION_ID_RANGE
            return NOTIFICATION_ID_BASE + offset
        }

        internal suspend fun loadWorkPolicySafely(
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

        internal fun parseEpisodeIds(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }

        internal fun resolveEpisodeIds(
            inputData: Data,
            fallbackManifestDir: File? = null
        ): List<String> {
            val manifestRef = inputData.getString(KEY_EPISODE_IDS_MANIFEST)?.trim().orEmpty()
            if (manifestRef.isNotEmpty()) {
                val fromManifest = WorkerPayloadManifestStore.readEpisodeIdsFromPath(
                    manifestRef = manifestRef,
                    fallbackDir = fallbackManifestDir
                )
                if (fromManifest.isNotEmpty()) {
                    return fromManifest
                }
            }
            return parseEpisodeIds(inputData.getString(KEY_EPISODE_IDS))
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
                val (errorCategory, isRetryable) = classifyWorkerError(e)
                if (isRetryable && safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                    Result.retry()
                } else {
                    Result.failure(
                        workDataOf(
                            KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_ERROR_CATEGORY to errorCategory,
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
                        if (err is SafeTimeoutYieldException) {
                            return@coroutineScope Result.retry()
                        }
                        val (errorCategory, isRetryable) = classifyWorkerError(err)
                        return@coroutineScope if (isRetryable && safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_EPISODE_ID to cleanEpisodeId,
                                    KEY_ERROR_CATEGORY to errorCategory,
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
                        terminalFailure(summary.notes)?.let { (category, message) ->
                            return@coroutineScope Result.failure(workDataOf(KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_ERROR_CATEGORY to category, KEY_ERROR_MESSAGE to message, KEY_FAIL_COUNT to failCount))
                        }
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
                    val (errorCategory, isRetryable) = classifyWorkerError(e)
                    if (isRetryable && safeAttemptCount < MAX_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.failure(
                            workDataOf(
                                KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_ERROR_CATEGORY to errorCategory,
                                KEY_ERROR_MESSAGE to (e.message ?: "auto_produce_failed")
                            )
                        )
                    }
                } finally {
                    progressChannel.close()
                }
            }
        }

        private fun resetTransientFailureCount(
            checkpointStore: WorkerCheckpointStore?,
            workName: String,
            mode: String,
            projectId: String = "",
            episodeId: String = "",
            episodeIds: List<String> = emptyList()
        ) {
            if (checkpointStore == null || workName.isBlank()) return
            checkpointStore.update(workName) { existing ->
                if (existing != null) {
                    if (existing.transientFailureCount == 0) existing
                    else existing.copy(transientFailureCount = 0)
                } else {
                    WorkerCheckpoint(
                        workName = workName,
                        mode = mode,
                        projectId = projectId,
                        episodeId = episodeId,
                        episodeIds = episodeIds,
                        transientFailureCount = 0
                    )
                }
            }
        }

        private fun recordTransientFailureAndShouldRetry(
            checkpointStore: WorkerCheckpointStore?,
            workName: String,
            mode: String,
            safeAttemptCount: Int,
            projectId: String = "",
            episodeId: String = "",
            episodeIds: List<String> = emptyList()
        ): Boolean {
            if (checkpointStore == null || workName.isBlank()) {
                return safeAttemptCount < MAX_RETRY_ATTEMPTS
            }
            var previousCount = 0
            checkpointStore.update(workName) { existing ->
                previousCount = existing?.transientFailureCount?.coerceAtLeast(0) ?: 0
                val nextCount = previousCount + 1
                existing?.copy(transientFailureCount = nextCount) ?: WorkerCheckpoint(
                    workName = workName,
                    mode = mode,
                    projectId = projectId,
                    episodeId = episodeId,
                    episodeIds = episodeIds,
                    transientFailureCount = nextCount
                )
            }
            return previousCount < MAX_RETRY_ATTEMPTS
        }

        internal suspend fun runAutoProduceProjectWithCheckpoint(
            projectId: String?,
            episodeIds: List<String>,
            burnSubtitles: Boolean = true,
            enableLipSync: Boolean = false,
            maxBudgetCny: Double = 0.0,
            runAttemptCount: Int = 0,
            startedAtMs: Long = System.currentTimeMillis(),
            nowProvider: () -> Long = { System.currentTimeMillis() },
            safeTimeoutMs: Long = SAFE_TIMEOUT_MS,
            checkpointStore: WorkerCheckpointStore,
            workName: String,
            manifestPath: String? = null,
            onProgress: suspend (Data) -> Unit = {},
            produceAllEpisodes: suspend (
                projectId: String,
                burnSubtitles: Boolean,
                enableLipSync: Boolean,
                maxBudgetCny: Double,
                reportStepProgress: (stage: String, percent: Int, okCount: Int, failCount: Int) -> Unit
            ) -> kotlin.Result<MultiEpisodeProductionReport> = { _, _, _, _, _ ->
                kotlin.Result.failure(IllegalStateException("produceAllEpisodes_not_provided"))
            },
            produceEpisode: suspend (
                episodeId: String,
                burnSubtitles: Boolean,
                enableLipSync: Boolean,
                reportEpisodeProgress: (stage: String, currentStep: Int, totalSteps: Int) -> Unit
            ) -> kotlin.Result<AutoProductionSummary>,
            estimateEpisodeCostCny: (suspend (
                episodeId: String,
                summary: AutoProductionSummary?
            ) -> Double)? = null,
            readProjectActualCostCny: (suspend (projectId: String) -> Double?)? = null
        ): Result {
            val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
            val rawProjectId = cleanProjectId.orEmpty()
            val existingCheckpoint = checkpointStore.load(workName)
            val doneIds = existingCheckpoint?.completedEpisodeIds?.toMutableList() ?: mutableListOf()
            var accumulatedEstimatedCostCny = existingCheckpoint?.accumulatedCostCny ?: 0.0
            var timedOutForContinuation = false
            var pausedMidBatch = false
            var pausedByBudget = false
            var pausedPercent = existingCheckpoint?.progressPercent ?: 0
            var pausedOkCount = doneIds.size
            var pausedFailCount = 0
            var pausedStatusMessage = ""

            val result = executeAutoProduceProjectWork(
                projectId = cleanProjectId,
                episodeIds = episodeIds,
                burnSubtitles = burnSubtitles,
                enableLipSync = enableLipSync,
                runAttemptCount = runAttemptCount,
                checkpointStore = checkpointStore,
                workName = workName,
                onProgress = onProgress,
                producer = { projId, epIds, burn, lipSync, reportStepProgress ->
                    if (epIds.isEmpty()) {
                        if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                            timedOutForContinuation = true
                            checkpointStore.update(workName) { current ->
                                WorkerCheckpoint(
                                    workName = workName,
                                    mode = MODE_AUTO_PRODUCE_PROJECT,
                                    projectId = projId,
                                    episodeIds = epIds,
                                    completedEpisodeIds = doneIds.toList(),
                                    progressPercent = 0,
                                    lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                                    paused = current?.paused == true,
                                    burnSubtitles = burn,
                                    enableAutoLipSync = lipSync,
                                    maxBudgetCny = maxBudgetCny,
                                    accumulatedCostCny = accumulatedEstimatedCostCny,
                                    transientFailureCount = 0
                                )
                            }
                            return@executeAutoProduceProjectWork kotlin.Result.failure(SafeTimeoutYieldException())
                        }
                        produceAllEpisodes(projId, burn, lipSync, maxBudgetCny, reportStepProgress)
                    } else {
                        val itemResults = mutableListOf<EpisodeBatchItemResult>()
                        val notes = mutableListOf<String>()
                        var totalShotsSucceeded = 0
                        var totalVideosFailed = 0
                        var succeededEpisodes = doneIds.size
                        var failedEpisodes = 0

                        for ((index, epId) in epIds.withIndex()) {
                            currentCoroutineContext().ensureActive()
                            if (epId in doneIds) {
                                continue
                            }
                            if (checkpointStore.load(workName)?.paused == true) {
                                pausedMidBatch = true
                                pausedPercent = ((doneIds.size.toFloat() / epIds.size.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                                pausedOkCount = succeededEpisodes
                                pausedFailCount = failedEpisodes
                                pausedStatusMessage = "任务已暂停并保存断点，已完成 ${doneIds.size}/${epIds.size} 章"
                                notes.add(pausedStatusMessage)
                                break
                            }
                            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                                timedOutForContinuation = true
                                val pct = ((doneIds.size.toFloat() / epIds.size.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                                checkpointStore.update(workName) { current ->
                                    WorkerCheckpoint(
                                        workName = workName,
                                        mode = MODE_AUTO_PRODUCE_PROJECT,
                                        projectId = projId,
                                        episodeIds = epIds,
                                        completedEpisodeIds = doneIds.toList(),
                                        currentIndex = index,
                                        progressPercent = pct,
                                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                                        paused = current?.paused == true,
                                        burnSubtitles = burn,
                                        enableAutoLipSync = lipSync,
                                        maxBudgetCny = maxBudgetCny,
                                        accumulatedCostCny = accumulatedEstimatedCostCny,
                                        transientFailureCount = 0
                                    )
                                }
                                return@executeAutoProduceProjectWork kotlin.Result.failure(SafeTimeoutYieldException())
                            }
                            val preEstimateCny = estimateEpisodeCostCny?.invoke(epId, null)
                                ?.takeIf { it.isFinite() && it >= 0.0 }
                                ?: 0.0
                            val exceedsBudgetAlready = maxBudgetCny > 0.0 && accumulatedEstimatedCostCny >= maxBudgetCny
                            val exceedsBudgetWithNext = maxBudgetCny > 0.0 &&
                                preEstimateCny > 0.0 &&
                                accumulatedEstimatedCostCny + preEstimateCny > maxBudgetCny &&
                                (accumulatedEstimatedCostCny > 0.0 || preEstimateCny > maxBudgetCny)
                            if (exceedsBudgetAlready || exceedsBudgetWithNext) {
                                val budgetNote = "已触达预算熔断上限（¥${String.format(Locale.US, "%.2f", maxBudgetCny)}），已安全暂停并保留已完成章节"
                                notes.add(budgetNote)
                                val budgetPausedPercent = ((doneIds.size.toFloat() / epIds.size.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                                checkpointStore.update(workName) { _ ->
                                    WorkerCheckpoint(
                                        workName = workName,
                                        mode = MODE_AUTO_PRODUCE_PROJECT,
                                        projectId = projId,
                                        episodeIds = epIds,
                                        completedEpisodeIds = doneIds.toList(),
                                        currentIndex = index,
                                        progressPercent = budgetPausedPercent,
                                        lastStage = budgetNote,
                                        paused = true,
                                        burnSubtitles = burn,
                                        enableAutoLipSync = lipSync,
                                        maxBudgetCny = maxBudgetCny,
                                        accumulatedCostCny = accumulatedEstimatedCostCny,
                                        transientFailureCount = 0
                                    )
                                }
                                pausedMidBatch = true
                                pausedByBudget = true
                                pausedPercent = budgetPausedPercent
                                pausedOkCount = succeededEpisodes
                                pausedFailCount = failedEpisodes
                                pausedStatusMessage = budgetNote
                                reportStepProgress(
                                    budgetNote,
                                    budgetPausedPercent,
                                    succeededEpisodes,
                                    failedEpisodes
                                )
                                break
                            }
                            val ledgerBeforeCny = if (projId.isNotBlank()) {
                                readProjectActualCostCny?.invoke(projId)?.takeIf { it.isFinite() && it >= 0.0 }
                            } else {
                                null
                            }
                            val res = produceEpisode(epId, burn, lipSync) { epStage, currentStep, totalSteps ->
                                val epFraction = if (totalSteps > 0) {
                                    (currentStep.toFloat() / totalSteps.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                val overallPercent = (((index + epFraction) / epIds.size.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                                reportStepProgress(
                                    "第${index + 1}/${epIds.size}章 · $epStage",
                                    overallPercent,
                                    succeededEpisodes,
                                    failedEpisodes
                                )
                            }
                            val err = res.exceptionOrNull()
                            if (err is CancellationException || err is Error) {
                                throw err
                            }
                            val ledgerAfterCny = if (ledgerBeforeCny != null && projId.isNotBlank()) {
                                readProjectActualCostCny?.invoke(projId)?.takeIf { it.isFinite() && it >= 0.0 }
                            } else {
                                null
                            }
                            val ledgerDeltaCny = if (ledgerBeforeCny != null && ledgerAfterCny != null) {
                                (ledgerAfterCny - ledgerBeforeCny).takeIf { it.isFinite() && it > 0.0 }
                            } else {
                                null
                            }
                            if (res.isSuccess) {
                                val summary = res.getOrThrow()
                                totalShotsSucceeded += summary.videosSucceeded
                                totalVideosFailed += summary.videosFailed
                                val fallbackShotEstimateCny = summary.totalShots.coerceAtLeast(1) * DEFAULT_ESTIMATED_SHOT_COST_CNY
                                val postEstimateCny = if (preEstimateCny > 0.0) {
                                    preEstimateCny
                                } else {
                                    estimateEpisodeCostCny?.invoke(epId, summary)
                                        ?.takeIf { it.isFinite() && it > 0.0 }
                                        ?: fallbackShotEstimateCny
                                }
                                val episodeCostCny = ledgerDeltaCny ?: postEstimateCny
                                accumulatedEstimatedCostCny += episodeCostCny
                                val epSuccess = !summary.exportedVideoPath.isNullOrBlank()
                                if (epSuccess) {
                                    succeededEpisodes++
                                    doneIds += epId
                                } else {
                                    failedEpisodes++
                                }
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
                                val failedEpisodeCostCny = ledgerDeltaCny ?: preEstimateCny
                                if (failedEpisodeCostCny > 0.0) {
                                    accumulatedEstimatedCostCny += failedEpisodeCostCny
                                }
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
                            checkpointStore.update(workName) { current ->
                                WorkerCheckpoint(
                                    workName = workName,
                                    mode = MODE_AUTO_PRODUCE_PROJECT,
                                    projectId = projId,
                                    episodeIds = epIds,
                                    completedEpisodeIds = doneIds.toList(),
                                    currentIndex = index + 1,
                                    progressPercent = completedPercent,
                                    lastStage = if (current?.paused == true) current.lastStage else "已完成 ${index + 1}/${epIds.size} 章",
                                    paused = current?.paused == true,
                                    burnSubtitles = burn,
                                    enableAutoLipSync = lipSync,
                                    maxBudgetCny = maxBudgetCny,
                                    accumulatedCostCny = accumulatedEstimatedCostCny,
                                    transientFailureCount = 0
                                )
                            }
                            if (err != null && !classifyWorkerError(err).second) {
                                return@executeAutoProduceProjectWork kotlin.Result.failure(err)
                            }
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
            if (timedOutForContinuation) {
                return Result.retry()
            }
            if (pausedMidBatch) {
                val pauseData = Data.Builder()
                    .putString(KEY_PROJECT_ID, rawProjectId)
                    .putString(KEY_WORK_NAME, workName)
                    .putString(KEY_STAGE, STAGE_PAUSED)
                    .putInt(KEY_PROGRESS_PERCENT, pausedPercent)
                    .putInt(KEY_OK_COUNT, pausedOkCount)
                    .putInt(KEY_FAIL_COUNT, pausedFailCount)
                if (pausedStatusMessage.isNotBlank()) {
                    pauseData.putString(KEY_STATUS_MESSAGE, pausedStatusMessage)
                }
                if (pausedByBudget) {
                    pauseData.putString(KEY_ERROR_CATEGORY, ERROR_CATEGORY_BUDGET)
                }
                return Result.success(pauseData.build())
            }
            if (isWorkSuccess(result) && checkpointStore.deleteIfNotPaused(workName)) {
                WorkerPayloadManifestStore.deleteManifestAtPath(manifestPath)
            } else if (isWorkFailure(result) && checkpointStore.load(workName)?.paused != true) {
                WorkerPayloadManifestStore.deleteManifestAtPath(manifestPath)
            }
            return result
        }

        internal suspend fun executeAutoProduceProjectWork(
            projectId: String?,
            episodeIds: List<String> = emptyList(),
            burnSubtitles: Boolean = true,
            enableLipSync: Boolean = false,
            runAttemptCount: Int,
            checkpointStore: WorkerCheckpointStore? = null,
            workName: String = "",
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
            val resolvedWorkName = workName.ifBlank { "auto_produce_project_$cleanProjectId" }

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
                        if (err is SafeTimeoutYieldException) {
                            resetTransientFailureCount(
                                checkpointStore = checkpointStore,
                                workName = resolvedWorkName,
                                mode = MODE_AUTO_PRODUCE_PROJECT,
                                projectId = cleanProjectId,
                                episodeIds = episodeIds
                            )
                            return@coroutineScope Result.retry()
                        }
                        val (errorCategory, isRetryable) = classifyWorkerError(err)
                        val shouldRetry = isRetryable && recordTransientFailureAndShouldRetry(
                            checkpointStore = checkpointStore,
                            workName = resolvedWorkName,
                            mode = MODE_AUTO_PRODUCE_PROJECT,
                            safeAttemptCount = safeAttemptCount,
                            projectId = cleanProjectId,
                            episodeIds = episodeIds
                        )
                        return@coroutineScope if (shouldRetry) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_PROJECT_ID to cleanProjectId,
                                    KEY_ERROR_CATEGORY to errorCategory,
                                    KEY_ERROR_MESSAGE to (err.message ?: "auto_produce_project_failed")
                                )
                            )
                        }
                    }

                    val report = result.getOrThrow()
                    val okCount = report.succeededEpisodes.coerceAtLeast(0)
                    val failCount = report.failedEpisodes.coerceAtLeast(0)
                    if (failCount > 0) {
                        val errors = report.episodeResults.filterNot { it.success }.flatMap {
                            it.summary?.notes.orEmpty() + it.errorMessage
                        } + report.notes
                        terminalFailure(errors)?.let { (category, message) ->
                            return@coroutineScope Result.failure(workDataOf(KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_CATEGORY to category, KEY_ERROR_MESSAGE to message,
                                KEY_OK_COUNT to okCount, KEY_FAIL_COUNT to failCount))
                        }
                    }
                    if (okCount == 0 && failCount > 0) {
                        val shouldRetry = checkpointStore?.load(resolvedWorkName)?.paused != true &&
                            recordTransientFailureAndShouldRetry(
                                checkpointStore = checkpointStore,
                                workName = resolvedWorkName,
                                mode = MODE_AUTO_PRODUCE_PROJECT,
                                safeAttemptCount = safeAttemptCount,
                                projectId = cleanProjectId,
                                episodeIds = episodeIds
                            )
                        return@coroutineScope if (shouldRetry) {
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
                    if (e is SafeTimeoutYieldException) {
                        resetTransientFailureCount(
                            checkpointStore = checkpointStore,
                            workName = resolvedWorkName,
                            mode = MODE_AUTO_PRODUCE_PROJECT,
                            projectId = cleanProjectId,
                            episodeIds = episodeIds
                        )
                        Result.retry()
                    } else {
                        val (errorCategory, isRetryable) = classifyWorkerError(e)
                        val shouldRetry = isRetryable && recordTransientFailureAndShouldRetry(
                            checkpointStore = checkpointStore,
                            workName = resolvedWorkName,
                            mode = MODE_AUTO_PRODUCE_PROJECT,
                            safeAttemptCount = safeAttemptCount,
                            projectId = cleanProjectId,
                            episodeIds = episodeIds
                        )
                        if (shouldRetry) {
                            Result.retry()
                        } else {
                        Result.failure(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_CATEGORY to errorCategory,
                                KEY_ERROR_MESSAGE to (e.message ?: "auto_produce_project_failed")
                            )
                        )
                        }
                    }
                } finally {
                    progressChannel.close()
                }
            }
        }

        private fun terminalFailure(messages: List<String>): Pair<String, String>? {
            for (message in messages) {
                val (category, retryable) = classifyWorkerError(IllegalStateException(message))
                if (!retryable) return category to message.take(1000)
            }
            return null
        }

        internal suspend fun executeAssembleEpisodeWork(
            episodeId: String?,
            burnSubtitles: Boolean = true,
            runAttemptCount: Int,
            startedAtMs: Long = System.currentTimeMillis(),
            nowProvider: () -> Long = { System.currentTimeMillis() },
            safeTimeoutMs: Long = SAFE_TIMEOUT_MS,
            checkpointStore: WorkerCheckpointStore? = null,
            workName: String = "",
            onProgress: suspend (Data) -> Unit = {},
            assembler: suspend (
                episodeId: String,
                burnSubtitles: Boolean,
                reportPercent: (Int) -> Unit
            ) -> kotlin.Result<String>
        ): Result {
            val cleanEpisodeId = episodeId?.trim()?.takeIf { it.isNotEmpty() }
                ?: return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "missing_episode_id"))
            val safeAttemptCount = runAttemptCount.coerceAtLeast(0)
            val resolvedWorkName = workName.ifBlank { "assemble_ep_$cleanEpisodeId" }

            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                checkpointStore?.update(resolvedWorkName) { current ->
                    WorkerCheckpoint(
                        workName = resolvedWorkName,
                        mode = MODE_ASSEMBLE_EPISODE,
                        episodeId = cleanEpisodeId,
                        burnSubtitles = burnSubtitles,
                        progressPercent = 0,
                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                        paused = current?.paused == true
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
                            KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_STAGE to STAGE_RUNNING,
                            KEY_PROGRESS_PERCENT to 0
                        )
                    )
                    val res = assembler(cleanEpisodeId, burnSubtitles) { pct ->
                        progressChannel.trySend(
                            workDataOf(
                                KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_STAGE to "合成单集成片中",
                                KEY_PROGRESS_PERCENT to pct.coerceIn(0, 100)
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
                            mode = MODE_ASSEMBLE_EPISODE,
                            safeAttemptCount = safeAttemptCount,
                            episodeId = cleanEpisodeId
                        )
                        return@coroutineScope if (shouldRetry) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_EPISODE_ID to cleanEpisodeId,
                                    KEY_ERROR_CATEGORY to errorCategory,
                                    KEY_ERROR_MESSAGE to (err.message ?: "assemble_episode_failed")
                                )
                            )
                        }
                    }
                    val exportedPath = res.getOrThrow().trim()
                    if (exportedPath.isBlank()) {
                        return@coroutineScope Result.failure(
                            workDataOf(
                                KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_ERROR_MESSAGE to "assemble_episode_empty_path"
                            )
                        )
                    }
                    Result.success(
                        workDataOf(
                            KEY_EPISODE_ID to cleanEpisodeId,
                            KEY_STAGE to STAGE_COMPLETED,
                            KEY_PROGRESS_PERCENT to 100,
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
                    val (errorCategory, isRetryable) = classifyWorkerError(e)
                    val shouldRetry = isRetryable && recordTransientFailureAndShouldRetry(
                        checkpointStore = checkpointStore,
                        workName = resolvedWorkName,
                        mode = MODE_ASSEMBLE_EPISODE,
                        safeAttemptCount = safeAttemptCount,
                        episodeId = cleanEpisodeId
                    )
                    if (shouldRetry) {
                        Result.retry()
                    } else {
                        Result.failure(
                            workDataOf(
                                KEY_EPISODE_ID to cleanEpisodeId,
                                KEY_ERROR_CATEGORY to errorCategory,
                                KEY_ERROR_MESSAGE to (e.message ?: "assemble_episode_failed")
                            )
                        )
                    }
                } finally {
                    progressChannel.close()
                }
            }
        }

        internal suspend fun executeMergeLongFilmWork(
            projectId: String?,
            episodeIds: List<String> = emptyList(),
            runAttemptCount: Int,
            startedAtMs: Long = System.currentTimeMillis(),
            nowProvider: () -> Long = { System.currentTimeMillis() },
            safeTimeoutMs: Long = SAFE_TIMEOUT_MS,
            checkpointStore: WorkerCheckpointStore? = null,
            workName: String = "",
            onProgress: suspend (Data) -> Unit = {},
            merger: suspend (
                projectId: String,
                episodeIds: List<String>,
                reportPercent: (Int) -> Unit
            ) -> kotlin.Result<String>
        ): Result {
            val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
                ?: return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "missing_project_id"))
            val safeAttemptCount = runAttemptCount.coerceAtLeast(0)
            val resolvedWorkName = workName.ifBlank { "merge_long_film_$cleanProjectId" }

            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                checkpointStore?.update(resolvedWorkName) { current ->
                    WorkerCheckpoint(
                        workName = resolvedWorkName,
                        mode = MODE_MERGE_LONG_FILM,
                        projectId = cleanProjectId,
                        episodeIds = episodeIds,
                        progressPercent = 0,
                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                        paused = current?.paused == true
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
                            KEY_PROGRESS_PERCENT to 0
                        )
                    )
                    val res = merger(cleanProjectId, episodeIds) { pct ->
                        progressChannel.trySend(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_STAGE to "拼接长片成片中",
                                KEY_PROGRESS_PERCENT to pct.coerceIn(0, 100)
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
                            mode = MODE_MERGE_LONG_FILM,
                            safeAttemptCount = safeAttemptCount,
                            projectId = cleanProjectId,
                            episodeIds = episodeIds
                        )
                        return@coroutineScope if (shouldRetry) {
                            Result.retry()
                        } else {
                            Result.failure(
                                workDataOf(
                                    KEY_PROJECT_ID to cleanProjectId,
                                    KEY_ERROR_CATEGORY to errorCategory,
                                    KEY_ERROR_MESSAGE to (err.message ?: "merge_long_film_failed")
                                )
                            )
                        }
                    }
                    val exportedPath = res.getOrThrow().trim()
                    if (exportedPath.isBlank()) {
                        return@coroutineScope Result.failure(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_MESSAGE to "merge_long_film_empty_path"
                            )
                        )
                    }
                    Result.success(
                        workDataOf(
                            KEY_PROJECT_ID to cleanProjectId,
                            KEY_STAGE to STAGE_COMPLETED,
                            KEY_PROGRESS_PERCENT to 100,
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
                    val (errorCategory, isRetryable) = classifyWorkerError(e)
                    val shouldRetry = isRetryable && recordTransientFailureAndShouldRetry(
                        checkpointStore = checkpointStore,
                        workName = resolvedWorkName,
                        mode = MODE_MERGE_LONG_FILM,
                        safeAttemptCount = safeAttemptCount,
                        projectId = cleanProjectId,
                        episodeIds = episodeIds
                    )
                    if (shouldRetry) {
                        Result.retry()
                    } else {
                        Result.failure(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_ERROR_CATEGORY to errorCategory,
                                KEY_ERROR_MESSAGE to (e.message ?: "merge_long_film_failed")
                            )
                        )
                    }
                } finally {
                    progressChannel.close()
                }
            }
        }

        internal suspend fun executeBatchAdaptChaptersWork(
            projectId: String?,
            episodeIds: List<String> = emptyList(),
            runAttemptCount: Int,
            startedAtMs: Long = System.currentTimeMillis(),
            nowProvider: () -> Long = { System.currentTimeMillis() },
            safeTimeoutMs: Long = SAFE_TIMEOUT_MS,
            checkpointStore: WorkerCheckpointStore? = null,
            workName: String = "",
            targetShotCount: Int = 8,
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
            val resolvedWorkName = workName.ifBlank { "batch_adapt_$cleanProjectId" }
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

            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                val pct = if (allEpisodeIds.isNotEmpty()) {
                    ((doneIds.size.toFloat() / allEpisodeIds.size.toFloat()) * 100f).toInt().coerceIn(0, 100)
                } else {
                    existingCheckpoint?.progressPercent ?: 0
                }
                checkpointStore?.update(resolvedWorkName) { current ->
                    WorkerCheckpoint(
                        workName = resolvedWorkName,
                        mode = MODE_BATCH_ADAPT_CHAPTERS,
                        projectId = cleanProjectId,
                        episodeIds = allEpisodeIds,
                        completedEpisodeIds = doneIds.toList(),
                        currentIndex = doneIds.size,
                        progressPercent = pct,
                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                        paused = current?.paused == true,
                        targetShotCount = safeTargetShotCount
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
                    val initialPercent = if (allEpisodeIds.isNotEmpty()) {
                        ((doneIds.size.toFloat() / allEpisodeIds.size.toFloat()) * 100f).toInt().coerceIn(0, 100)
                    } else {
                        existingCheckpoint?.progressPercent ?: 0
                    }
                    progressChannel.trySend(
                        workDataOf(
                            KEY_PROJECT_ID to cleanProjectId,
                            KEY_STAGE to STAGE_RUNNING,
                            KEY_PROGRESS_PERCENT to initialPercent,
                            KEY_OK_COUNT to doneIds.size
                        )
                    )

                    if (checkpointStore != null && episodeIds.isNotEmpty()) {
                        val pendingIds = episodeIds.filterNot { it in doneIds }
                        val total = allEpisodeIds.size.coerceAtLeast(episodeIds.size)
                        var adaptedTotal = doneIds.size

                        for (epId in pendingIds) {
                            currentCoroutineContext().ensureActive()
                            if (checkpointStore.load(resolvedWorkName)?.paused == true) {
                                val pausedPct = ((doneIds.size.toFloat() / total.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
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
                            if (isSafeTimeoutExceeded(startedAtMs, nowProvider(), safeTimeoutMs)) {
                                val timeoutPct = ((doneIds.size.toFloat() / total.toFloat()) * 100f)
                                    .toInt()
                                    .coerceIn(0, 100)
                                checkpointStore.update(resolvedWorkName) { current ->
                                    WorkerCheckpoint(
                                        workName = resolvedWorkName,
                                        mode = MODE_BATCH_ADAPT_CHAPTERS,
                                        projectId = cleanProjectId,
                                        episodeIds = allEpisodeIds,
                                        completedEpisodeIds = doneIds.toList(),
                                        currentIndex = doneIds.size,
                                        progressPercent = timeoutPct,
                                        lastStage = if (current?.paused == true) current.lastStage else STAGE_TIMEOUT_CHECKPOINT,
                                        paused = current?.paused == true,
                                        targetShotCount = safeTargetShotCount
                                    )
                                }
                                progressChannel.close()
                                progressJob.join()
                                return@coroutineScope Result.retry()
                            }

                            val chapterOrdinal = doneIds.size + 1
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
                            val stepCount = stepRes.getOrThrow().coerceAtLeast(1)
                            adaptedTotal += stepCount
                            if (epId !in doneIds) {
                                doneIds += epId
                            }
                            val completedPct = ((doneIds.size.toFloat() / total.toFloat()) * 100f)
                                .toInt()
                                .coerceIn(0, 100)
                            val stageText = "已完成拆解 ${doneIds.size}/$total 章"
                            checkpointStore.update(resolvedWorkName) { current ->
                                WorkerCheckpoint(
                                    workName = resolvedWorkName,
                                    mode = MODE_BATCH_ADAPT_CHAPTERS,
                                    projectId = cleanProjectId,
                                    episodeIds = allEpisodeIds,
                                    completedEpisodeIds = doneIds.toList(),
                                    currentIndex = doneIds.size,
                                    progressPercent = completedPct,
                                    lastStage = if (current?.paused == true) current.lastStage else stageText,
                                    paused = current?.paused == true,
                                    targetShotCount = safeTargetShotCount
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

                        progressChannel.close()
                        progressJob.join()
                        return@coroutineScope Result.success(
                            workDataOf(
                                KEY_PROJECT_ID to cleanProjectId,
                                KEY_STAGE to STAGE_COMPLETED,
                                KEY_PROGRESS_PERCENT to 100,
                                KEY_OK_COUNT to adaptedTotal
                            )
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
                                WorkerCheckpoint(
                                    workName = resolvedWorkName,
                                    mode = MODE_BATCH_ADAPT_CHAPTERS,
                                    projectId = cleanProjectId,
                                    episodeIds = allEpisodeIds,
                                    completedEpisodeIds = doneIds.toList(),
                                    currentIndex = current.coerceAtLeast(0),
                                    progressPercent = pct,
                                    lastStage = if (existing?.paused == true) existing.lastStage else stageLabel,
                                    paused = existing?.paused == true,
                                    targetShotCount = safeTargetShotCount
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
}

/**
 * 后台制片任务的完整入队参数。
 *
 * 参数同时以 tag 形式写入 WorkRequest，使得「忽略充电限制立即运行」可以在进程重启后
 * 仍然无损地重建同一个任务（WorkInfo 不暴露 inputData）。
 */
data class BackgroundJobSpec(
    val mode: String,
    val episodeId: String = "",
    val projectId: String = "",
    val episodeIds: List<String> = emptyList(),
    val burnSubtitles: Boolean = true,
    val enableAutoLipSync: Boolean = false,
    val maxBudgetCny: Double = 0.0,
    val targetShotCount: Int = 8
) {

    val workName: String
        get() = when (mode) {
            BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT -> "auto_produce_project_$projectId"
            BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE -> "auto_produce_$episodeId"
            BatchGenerationWorker.MODE_ASSEMBLE_EPISODE -> "assemble_ep_$episodeId"
            BatchGenerationWorker.MODE_MERGE_LONG_FILM -> "merge_long_film_$projectId"
            BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS -> "batch_adapt_$projectId"
            else -> "batch_ep_$episodeId"
        }

    fun toTags(): Set<String> = toTags(manifestRef = null)

    fun toTags(manifestRef: String?): Set<String> = buildSet {
        add(workName)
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
        add("$TAG_PREFIX_BURN${if (burnSubtitles) 1 else 0}")
        add("$TAG_PREFIX_LIP_SYNC${if (enableAutoLipSync) 1 else 0}")
        if (maxBudgetCny > 0.0) add("$TAG_PREFIX_BUDGET$maxBudgetCny")
        add("$TAG_PREFIX_TARGET_SHOT_COUNT${targetShotCount.coerceAtLeast(1)}")
    }

    companion object {
        const val TAG_PREFIX_MODE = "hg_mode="
        const val TAG_PREFIX_EPISODE = "hg_episode="
        const val TAG_PREFIX_PROJECT = "hg_project="
        const val TAG_PREFIX_EPISODES = "hg_episodes="
        const val TAG_PREFIX_EPISODES_MANIFEST = "hg_episodes_manifest="
        const val TAG_PREFIX_BURN = "hg_burn="
        const val TAG_PREFIX_LIP_SYNC = "hg_lipsync="
        const val TAG_PREFIX_BUDGET = "hg_budget="
        const val TAG_PREFIX_TARGET_SHOT_COUNT = "hg_target_shots="

        /** 从 WorkInfo.tags 还原入队参数；无法识别时返回 null。 */
        fun fromTags(tags: Collection<String>): BackgroundJobSpec? {
            fun value(prefix: String): String? =
                tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()?.takeIf { it.isNotEmpty() }

            val explicitMode = value(TAG_PREFIX_MODE)
            val episodeId = value(TAG_PREFIX_EPISODE).orEmpty()
            val projectId = value(TAG_PREFIX_PROJECT).orEmpty()
            val resolvedMode = when {
                explicitMode == BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT -> BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT
                explicitMode == BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE -> BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE
                explicitMode == BatchGenerationWorker.MODE_ASSEMBLE_EPISODE -> BatchGenerationWorker.MODE_ASSEMBLE_EPISODE
                explicitMode == BatchGenerationWorker.MODE_MERGE_LONG_FILM -> BatchGenerationWorker.MODE_MERGE_LONG_FILM
                explicitMode == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS -> BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS
                explicitMode == BatchGenerationWorker.MODE_SHOTS_ONLY -> BatchGenerationWorker.MODE_SHOTS_ONLY
                tags.any { it.startsWith("auto_produce_project_") || it.startsWith("auto_project_") } ->
                    BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT
                tags.any { it.startsWith("auto_produce_") } -> BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE
                tags.any { it.startsWith("assemble_ep_") } -> BatchGenerationWorker.MODE_ASSEMBLE_EPISODE
                tags.any { it.startsWith("merge_long_film_") } -> BatchGenerationWorker.MODE_MERGE_LONG_FILM
                tags.any { it.startsWith("batch_adapt_") } -> BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS
                tags.any { it.startsWith("batch_ep_") } -> BatchGenerationWorker.MODE_SHOTS_ONLY
                else -> return null
            }

            val isProjectScoped = resolvedMode == BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT ||
                resolvedMode == BatchGenerationWorker.MODE_MERGE_LONG_FILM ||
                resolvedMode == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS

            val fallbackTargetId = when (resolvedMode) {
                BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT -> tags.firstOrNull {
                    it.startsWith("auto_produce_project_") || it.startsWith("auto_project_")
                }?.removePrefix("auto_produce_project_")?.removePrefix("auto_project_").orEmpty()
                BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE ->
                    tags.firstOrNull { it.startsWith("auto_produce_") }?.removePrefix("auto_produce_").orEmpty()
                BatchGenerationWorker.MODE_ASSEMBLE_EPISODE ->
                    tags.firstOrNull { it.startsWith("assemble_ep_") }?.removePrefix("assemble_ep_").orEmpty()
                BatchGenerationWorker.MODE_MERGE_LONG_FILM ->
                    tags.firstOrNull { it.startsWith("merge_long_film_") }?.removePrefix("merge_long_film_").orEmpty()
                BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS ->
                    tags.firstOrNull { it.startsWith("batch_adapt_") }?.removePrefix("batch_adapt_").orEmpty()
                else -> tags.firstOrNull { it.startsWith("batch_ep_") }?.removePrefix("batch_ep_").orEmpty()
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
                WorkerPayloadManifestStore.readEpisodeIdsFromPath(manifestRef)
            } else {
                value(TAG_PREFIX_EPISODES)
                    ?.split(',')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.distinct()
                    .orEmpty()
            }

            return BackgroundJobSpec(
                mode = resolvedMode,
                episodeId = resolvedEpisodeId,
                projectId = resolvedProjectId,
                episodeIds = resolvedEpisodeIds,
                burnSubtitles = value(TAG_PREFIX_BURN) != "0",
                enableAutoLipSync = value(TAG_PREFIX_LIP_SYNC) == "1",
                maxBudgetCny = value(TAG_PREFIX_BUDGET)?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0,
                targetShotCount = value(TAG_PREFIX_TARGET_SHOT_COUNT)?.toIntOrNull()?.coerceAtLeast(1) ?: 8
            )
        }
    }
}

object BatchGenerationScheduler {
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal fun cleanupIfCancelled(context: Context, id: UUID, tags: Set<String>) {
        val app = context.applicationContext ?: context
        cleanupScope.launch {
            runCatching {
                val name = BackgroundJobSpec.fromTags(tags)?.workName ?: return@launch
                val jobs = WorkManager.getInstance(app).getWorkInfosForUniqueWork(name).get()
                if (jobs.none { it.id == id && it.state == WorkInfo.State.CANCELLED } ||
                    jobs.any { !it.state.isFinished }) return@launch
                if (WorkerCheckpointStore(app).deleteIfNotPaused(name)) {
                    WorkerPayloadManifestStore(app).delete(name)
                }
            }
        }
    }

    fun cancel(context: Context, info: WorkInfo) {
        val app = context.applicationContext ?: context
        val operation = WorkManager.getInstance(app).cancelWorkById(info.id)
        cleanupScope.launch {
            runCatching { operation.result.get() }.onSuccess {
                cleanupIfCancelled(app, info.id, info.tags)
            }
        }
    }

    fun enqueueEpisode(
        context: Context,
        episodeId: String,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanEpisodeId = episodeId.trim()
        require(cleanEpisodeId.isNotEmpty()) { "episodeId 不能为空" }

        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_SHOTS_ONLY,
                episodeId = cleanEpisodeId
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    fun enqueueAutoProduceEpisode(
        context: Context,
        episodeId: String,
        burnSubtitles: Boolean = true,
        enableAutoLipSync: Boolean = false,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanEpisodeId = episodeId.trim()
        require(cleanEpisodeId.isNotEmpty()) { "episodeId 不能为空" }

        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE,
                episodeId = cleanEpisodeId,
                burnSubtitles = burnSubtitles,
                enableAutoLipSync = enableAutoLipSync
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    fun enqueueAutoProduceProject(
        context: Context,
        projectId: String,
        episodeIds: List<String> = emptyList(),
        burnSubtitles: Boolean = true,
        enableAutoLipSync: Boolean = false,
        maxBudgetCny: Double = 0.0,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "projectId 不能为空" }

        val cleanedEpisodeIds = episodeIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
                projectId = cleanProjectId,
                episodeIds = cleanedEpisodeIds,
                burnSubtitles = burnSubtitles,
                enableAutoLipSync = enableAutoLipSync,
                maxBudgetCny = maxBudgetCny.coerceAtLeast(0.0)
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    fun enqueueAssembleEpisode(
        context: Context,
        episodeId: String,
        burnSubtitles: Boolean = true,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanEpisodeId = episodeId.trim()
        require(cleanEpisodeId.isNotEmpty()) { "episodeId 不能为空" }

        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_ASSEMBLE_EPISODE,
                episodeId = cleanEpisodeId,
                burnSubtitles = burnSubtitles
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    fun enqueueMergeLongFilm(
        context: Context,
        projectId: String,
        episodeIds: List<String> = emptyList(),
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "projectId 不能为空" }

        val cleanedEpisodeIds = episodeIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_MERGE_LONG_FILM,
                projectId = cleanProjectId,
                episodeIds = cleanedEpisodeIds
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    fun enqueueBatchAdaptChapters(
        context: Context,
        projectId: String,
        episodeIds: List<String> = emptyList(),
        targetShotCount: Int = 8,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "projectId 不能为空" }

        val cleanedEpisodeIds = episodeIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return enqueue(
            context = context,
            spec = BackgroundJobSpec(
                mode = BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
                projectId = cleanProjectId,
                episodeIds = cleanedEpisodeIds,
                targetShotCount = targetShotCount.coerceAtLeast(1)
            ),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    /**
     * 以统一约束策略入队后台任务；[ignorePowerLimits] 为 true 时仅放开充电与电量约束，
     * 网络策略仍然生效。
     */
    internal fun resolveConstraintsForSpec(
        spec: BackgroundJobSpec,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): androidx.work.Constraints {
        val safePolicy = policy.sanitized()
        return if (spec.mode == BatchGenerationWorker.MODE_MERGE_LONG_FILM) {
            safePolicy.toLocalOnlyConstraints(ignorePowerLimits)
        } else {
            safePolicy.toConstraints(ignorePowerLimits)
        }
    }

    internal fun buildInputDataAndManifestRef(
        spec: BackgroundJobSpec,
        ignorePowerLimits: Boolean = false,
        manifestStore: WorkerPayloadManifestStore,
        existingWorkPolicy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
    ): Pair<Data, String?> {
        val workName = spec.workName
        val cleanedEpisodeIds = spec.episodeIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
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
            BatchGenerationWorker.KEY_EPISODE_ID to spec.episodeId,
            BatchGenerationWorker.KEY_PROJECT_ID to spec.projectId,
            BatchGenerationWorker.KEY_EPISODE_IDS to if (manifestPath != null) "" else cleanedEpisodeIds.joinToString(","),
            BatchGenerationWorker.KEY_EPISODE_IDS_MANIFEST to manifestPath.orEmpty(),
            BatchGenerationWorker.KEY_BURN_SUBTITLES to spec.burnSubtitles,
            BatchGenerationWorker.KEY_ENABLE_LIP_SYNC to spec.enableAutoLipSync,
            BatchGenerationWorker.KEY_MAX_BUDGET_CNY to spec.maxBudgetCny.coerceAtLeast(0.0),
            BatchGenerationWorker.KEY_TARGET_SHOT_COUNT to spec.targetShotCount.coerceAtLeast(1),
            BatchGenerationWorker.KEY_IGNORE_POWER_LIMITS to ignorePowerLimits
        )
        return data to manifestPath
    }

    fun enqueue(
        context: Context,
        spec: BackgroundJobSpec,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false,
        existingWorkPolicy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
    ): String {
        val workName = spec.workName
        require(workName.isNotBlank()) { "后台任务名称不能为空" }

        val manifestStore = WorkerPayloadManifestStore(context)
        val (inputData, manifestPath) = buildInputDataAndManifestRef(
            spec = spec,
            ignorePowerLimits = ignorePowerLimits,
            manifestStore = manifestStore,
            existingWorkPolicy = existingWorkPolicy
        )

        val resolvedConstraints = resolveConstraintsForSpec(
            spec = spec,
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
        val builder = OneTimeWorkRequestBuilder<BatchGenerationWorker>()
            .setInputData(inputData)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                WorkRequest.MIN_BACKOFF_MILLIS,
                TimeUnit.MILLISECONDS
            )
            .setConstraints(resolvedConstraints)

        builder.addTag(TAG_GENERATION_WORK)
        spec.toTags(manifestPath).forEach { builder.addTag(it) }
        if (ignorePowerLimits) {
            builder.addTag(TAG_IGNORE_POWER_LIMITS)
        }

        WorkManager.getInstance(context).enqueueUniqueWork(
            workName,
            existingWorkPolicy,
            builder.build()
        )
        return workName
    }

    /**
     * 暂停指定后台任务并持久化侧车断点；随后取消当前 WorkManager 调度。
     */
    fun pauseWork(
        context: Context,
        workName: String,
        fallbackSpec: BackgroundJobSpec? = null
    ): WorkerCheckpoint? {
        val cleanName = workName.trim()
        if (cleanName.isEmpty()) return null
        val store = WorkerCheckpointStore(context)
        val updated = store.update(cleanName) { existing ->
            when {
                existing != null -> existing.copy(
                    paused = true,
                    lastStage = "已手动暂停并保存断点",
                    updatedAtMs = System.currentTimeMillis()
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
                    enableAutoLipSync = fallbackSpec.enableAutoLipSync,
                    maxBudgetCny = fallbackSpec.maxBudgetCny,
                    targetShotCount = fallbackSpec.targetShotCount.coerceAtLeast(1)
                )
                else -> null
            }
        }
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(cleanName)
        }
        return updated
    }

    /**
     * 从侧车断点恢复执行已暂停或超时的后台任务。
     */
    fun resumeWork(
        context: Context,
        workName: String,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String? {
        val cleanName = workName.trim()
        if (cleanName.isEmpty()) return null
        val store = WorkerCheckpointStore(context)
        val checkpoint = store.load(cleanName) ?: return null
        store.markPaused(cleanName, paused = false)
        return enqueue(
            context = context,
            spec = checkpoint.toJobSpec(),
            policy = policy,
            ignorePowerLimits = ignorePowerLimits,
            existingWorkPolicy = ExistingWorkPolicy.REPLACE
        )
    }

    /**
     * 「忽略充电限制立即运行」：按原任务参数重建请求并替换排队中的旧任务。
     *
     * @return 新的 workName；无法从 tags 还原参数时返回 null。
     */
    fun runNowIgnoringPowerLimits(
        context: Context,
        tags: Collection<String>,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
    ): String? {
        val spec = BackgroundJobSpec.fromTags(tags) ?: return null
        return enqueue(
            context = context,
            spec = spec,
            policy = policy,
            ignorePowerLimits = true,
            existingWorkPolicy = ExistingWorkPolicy.REPLACE
        )
    }

    fun pruneCompletedWork(context: Context) {
        runCatching {
            WorkManager.getInstance(context).pruneWork()
        }
        runCatching {
            WorkerPayloadManifestStore(context).pruneOrphanedManifests()
        }
    }

    fun cancelAllGenerationWork(context: Context) {
        val app = context.applicationContext ?: context
        cleanupScope.launch {
            runCatching {
                val manager = WorkManager.getInstance(app)
                val active = manager.getWorkInfosByTag(TAG_GENERATION_WORK).get().filterNot { it.state.isFinished }
                active.forEach { cancel(app, it) }
            }
        }
    }

    const val TAG_GENERATION_WORK = "hg_generation_work"
    const val TAG_IGNORE_POWER_LIMITS = "hg_ignore_power_limits"
}
