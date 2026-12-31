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
import com.huangguo.drama.HuangguoApp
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


@Serializable
internal data class EpisodeListManifest(
    val workName: String,
    val episodeIds: List<String>,
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * 大批量任务（如 500+ 章节 ID）的外置清单存储（`files/queue_manifests/<workName>_episodes.json`），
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
        nowMs: Long = System.currentTimeMillis(),
        protectedManifestRefs: Set<String> = emptySet()
    ): Int = lock.withLock {
        if (!manifestsDir.exists() || !manifestsDir.isDirectory) return@withLock 0
        val safeMaxAgeMs = maxAgeMs.coerceAtLeast(0L)
        val cutoffMs = nowMs - safeMaxAgeMs
        val protectedPaths = protectedManifestRefs.mapNotNull { raw ->
            raw.trim().takeIf { it.isNotEmpty() }?.let { path ->
                runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath }
            }
        }.toSet()
        var deletedCount = 0
        manifestsDir.listFiles { file ->
            file.isFile && file.name.endsWith("_episodes.json")
        }?.forEach { file ->
            val canonicalPath = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            if (canonicalPath in protectedPaths) return@forEach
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
            json: Json = defaultJson,
            expectedWorkName: String? = null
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
                    .also { require(expectedWorkName.isNullOrBlank() || it.workName == expectedWorkName) }
                    .episodeIds
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
            }.getOrDefault(emptyList())
        }

        fun deleteManifestAtPath(manifestRef: String?): Boolean {
            val raw = manifestRef?.trim().orEmpty()
            if (raw.isEmpty()) return false
            val file = File(raw)
            return !file.exists() || file.delete()
        }
    }
}
