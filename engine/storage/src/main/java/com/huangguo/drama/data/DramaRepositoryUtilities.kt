package com.huangguo.drama.data
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.SeedDataFactory
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import android.content.Context
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.createHighConcurrencyConnectionPool
import com.huangguo.drama.data.remote.createHighConcurrencyOkHttpDispatcher
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.ImageHostUploader
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.data.remote.PreflightAgentSlots
import com.huangguo.drama.data.remote.PreflightProfile
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.ProviderHealthStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.data.remote.ComfyUiImageClient
import com.huangguo.drama.data.remote.ComfyUiWorkflowBuilder
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import android.os.StatFs
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.work.BackgroundWorkPolicy
import kotlinx.serialization.Serializable
import java.io.InputStream
import java.util.Locale

import com.huangguo.drama.data.DramaRepository.Companion.LIVE_ACTION_VISUAL_STYLE
import com.huangguo.drama.data.DramaRepository.Companion.MAX_SHOT_TAKE_HISTORY
import com.huangguo.drama.data.DramaRepository.Companion.MAX_HTML_INLINE_IMAGE_BYTES
import com.huangguo.drama.data.DramaRepository.Companion.parseDialogueTurns

internal suspend fun DramaRepository.updateProjectMetadataCoreImpl(
    projectId: String,
    title: String,
    genre: DramaGenre,
    aspectRatio: String,
    visualStyle: String? = null
): Result<DramaProject> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val cleanTitle = title.trim()
    require(cleanTitle.isNotEmpty()) { "项目标题不能为空" }
    runInRoomTransaction {
        val existing = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val resolvedRatio = if (aspectRatio.isNotBlank()) ComicAspectRatio.fromRatio(aspectRatio).ratio else existing.aspectRatio
        val resolvedStyle = visualStyle?.trim()?.takeIf { it.isNotEmpty() } ?: existing.visualStyle
        val updated = existing.copy(
            title = cleanTitle,
            genre = genre,
            aspectRatio = resolvedRatio,
            visualStyle = resolvedStyle,
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertProject(updated.toEntity())
        if (existing.title != cleanTitle || existing.aspectRatio != resolvedRatio) dao.invalidateProjectExports(projectId)
        updated
    }
}

private suspend fun <T> DramaRepository.withSortedEpisodeShotMutationLocks(
    episodeIds: List<String>,
    index: Int = 0,
    block: suspend () -> T
): T {
    if (index >= episodeIds.size) return block()
    return episodeShotMutationLock(episodeIds[index]).withLock {
        withSortedEpisodeShotMutationLocks(episodeIds, index + 1, block)
    }
}

internal suspend fun DramaRepository.batchDeleteEpisodesCoreImpl(
    projectId: String,
    episodeIds: List<String>
): Result<Int> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val targetSet = episodeIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    if (targetSet.isEmpty()) return@runSuspendCatching 0
    trashLock(projectId).withLock {
        withSortedEpisodeShotMutationLocks(targetSet.sorted()) {
            dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
            val initialEpisodeRows = dao.getProjectEpisodes(projectId)
            val allEpisodes = initialEpisodeRows
                .map { it.toDomain() }
                .sortedBy { it.episodeNumber }
            val toDelete = allEpisodes.filter { it.id in targetSet }
            if (toDelete.isEmpty()) return@withSortedEpisodeShotMutationLocks 0

            val initialShots = dao.getProjectShots(projectId)
            val deletedShots = initialShots.filter { it.episodeId in targetSet }
            val deletedIds = deletedShots.mapTo(hashSetOf()) { it.id }
            val candidates = buildSet<String> {
                toDelete.forEach { ep -> ep.exportedComicPath.takeIf(String::isNotBlank)?.let(::add) }
                deletedShots.forEach { addAll(it.toDomain().localMediaPaths()) }
            }
            deleteChaptersAtomically {
                check(dao.getProjectEpisodes(projectId) == initialEpisodeRows && dao.getProjectShots(projectId) == initialShots) {
                    "批量删除期间项目内容已变更，请重试"
                }
                deletedShots.forEach { requireShotEditable(it.toDomain()) }
                val ids = toDelete.map { it.id }
                prepareChapterDeletion(DeletionCleanup(projectId, ids, deletedIds.toList(), candidates))
                toDelete.forEach { ep -> dao.deleteEpisodeCascade(ep.id) }
                renumberAfterDeletion(projectId)
            }
            toDelete.forEach { undoRedoManager.clearEpisode(it.id) }
            retryDeletionCleanup()
            toDelete.size
        }
    }
}

internal suspend fun DramaRepository.updateEpisodeStoryMemoryCoreImpl(
    episodeId: String,
    storyMemorySummary: String
): Result<Episode> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "章节 ID 不能为空" }
    runInRoomTransaction {
        check(dao.updateEpisodeMemory(episodeId, storyMemorySummary.trim()) == 1) { "章节不存在" }
        dao.getEpisode(episodeId)?.toDomain() ?: error("章节不存在")
    }
}

internal suspend fun DramaRepository.deriveSceneVariantCoreImpl(
    projectId: String,
    sceneId: String,
    variantLabel: String
): Result<SceneAsset> =
    deriveSceneVariantImpl(projectId, sceneId, variantLabel)

internal suspend fun DramaRepository.buildCharacterAppearanceIndexCoreImpl(projectId: String): Map<String, Pair<List<Int>, Int>> =
    buildCharacterAppearanceIndexImpl(projectId)


internal suspend fun DramaRepository.findUnusedProjectAssetsCoreImpl(projectId: String): UnusedProjectAssets =
    findUnusedProjectAssetsImpl(projectId).also { assetPreviews[projectId] = it }

internal suspend fun DramaRepository.cleanupUnusedProjectAssetsCoreImpl(projectId: String, preview: UnusedProjectAssets): Result<Int> {
    assetPreviews.remove(projectId, preview)
    return cleanupUnusedProjectAssetsImpl(projectId, preview)
}

/** Compatibility for callers which already obtained a preview on this repository. */
internal suspend fun DramaRepository.cleanupUnusedProjectAssetsCoreImpl(projectId: String): Result<Int> =
    assetPreviews.remove(projectId)?.let { cleanupUnusedProjectAssetsImpl(projectId, it) } ?: Result.success(0)



internal fun DramaRepository.getProjectGlossaryCoreImpl(projectId: String): ProjectGlossaryConfig = getProjectGlossaryImpl(projectId)

internal suspend fun DramaRepository.saveProjectGlossaryCoreImpl(projectId: String, config: ProjectGlossaryConfig) {
    val previous = withContext(Dispatchers.IO) { getProjectGlossary(projectId) }
    val mediaChanged = previous.introVideoPath != config.introVideoPath.trim() ||
        previous.outroVideoPath != config.outroVideoPath.trim()
    if (mediaChanged) {
        runInRoomTransaction {
            dao.invalidateProjectExports(projectId.trim())
        }
    }
    saveProjectGlossaryImpl(projectId, config)
}

internal suspend fun DramaRepository.analyzeEpisodeNovelFidelityCoreImpl(episodeId: String): Result<NovelFidelityReport> =
    runSuspendCatching {
        require(episodeId.isNotBlank()) { "章节 ID 不能为空" }
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("章节不存在")
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        val characters = dao.getCharacters(episode.projectId).map { it.toDomain() }
        NovelFidelityChecker.analyze(episode, shots, characters)
    }

internal suspend fun DramaRepository.previewCompiledShotPromptCoreImpl(
    projectId: String,
    shotId: String
): Result<CompiledPromptPreview> =
    previewCompiledShotPromptImpl(projectId, shotId)

internal suspend fun DramaRepository.resolveContinuityDirectivesForShotCoreImpl(
    projectId: String,
    shot: StoryboardShot,
    characters: List<CharacterAsset>,
    scene: SceneAsset? = null
): String =
    resolveContinuityDirectivesForShotImpl(projectId, shot, characters, scene)

internal fun DramaRepository.primarySidecarStoreDirCoreImpl(): File = appContext?.filesDir ?: sidecarRootDir

internal suspend fun DramaRepository.removeLockedShotIdsCoreImpl(shotIds: Set<String>) {
    val cleanIds = shotIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    if (cleanIds.isEmpty()) return
    lockedShotsMutex.withLock {
        withContext(Dispatchers.IO) {
            val current = synchronized(lockedShotsReadLock) {
                (cachedLockedShotIds ?: readLockedShotIdsFromDisk().getOrDefault(emptySet())).toMutableSet()
            }
            if (current.removeAll(cleanIds)) {
                persistLockedShotIds(current)
            }
        }
    }
}

internal fun DramaRepository.removeLastActiveEpisodeForProjectCoreImpl(projectId: String) {
    val cleanId = projectId.trim()
    if (cleanId.isEmpty()) return
    synchronized(lastActiveEpisodesLock) {
        val current = readLastActiveEpisodesMap().toMutableMap()
        if (current.remove(cleanId) != null) {
            runCatching {
                atomicWriteText(lastActiveEpisodesFile, repoJson.encodeToString(current))
            }
        }
    }
}

internal fun DramaRepository.removeLastActiveEpisodeIfMatches(projectId: String, episodeId: String) {
    val cleanProj = projectId.trim()
    val cleanEp = episodeId.trim()
    if (cleanProj.isEmpty() || cleanEp.isEmpty()) return
    synchronized(lastActiveEpisodesLock) {
        val current = readLastActiveEpisodesMap().toMutableMap()
        if (current[cleanProj] == cleanEp) {
            current.remove(cleanProj)
            runCatching {
                atomicWriteText(lastActiveEpisodesFile, repoJson.encodeToString(current))
            }
        }
    }
}

internal fun DramaRepository.getLastActiveEpisodeIdCoreImpl(projectId: String): String? {
    val cleanId = projectId.trim()
    if (cleanId.isEmpty()) return null
    return synchronized(lastActiveEpisodesLock) {
        readLastActiveEpisodesMap()[cleanId]?.takeIf { it.isNotBlank() }
    }
}

internal fun DramaRepository.saveLastActiveEpisodeIdCoreImpl(projectId: String, episodeId: String) {
    val cleanProj = projectId.trim()
    val cleanEp = episodeId.trim()
    if (cleanProj.isEmpty() || cleanEp.isEmpty()) return
    synchronized(lastActiveEpisodesLock) {
        val current = readLastActiveEpisodesMap().toMutableMap()
        current[cleanProj] = cleanEp
        runCatching {
            atomicWriteText(lastActiveEpisodesFile, repoJson.encodeToString(current))
        }
    }
}

internal suspend fun DramaRepository.buildPublishMetadataKitCoreImpl(
    projectId: String,
    episodeIds: List<String> = emptyList()
): Result<String> =
    Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画导出，请使用 PDF/CBZ 发布前检查"))

internal fun DramaRepository.checkAvailableDiskSpaceBytesCoreImpl(): Long {
    val parentDir = exportsDir.parentFile
    val targetDir = when {
        exportsDir.exists() -> exportsDir
        parentDir != null && parentDir.exists() -> parentDir
        appContext?.filesDir?.exists() == true -> appContext.filesDir
        else -> exportsDir.apply { runCatching { mkdirs() } }
    }
    return runCatching {
        StatFs(targetDir.absolutePath).availableBytes.coerceAtLeast(0L)
    }.getOrElse {
        runCatching {
            (appContext?.filesDir ?: targetDir).usableSpace.coerceAtLeast(0L)
        }.getOrDefault(0L)
    }
}

internal suspend fun DramaRepository.summarizeModelCallLogsCoreImpl(): ModelCallStats {
    val logs = dao.observeTaskLogs().first().map { it.toDomain() }
    val total = logs.size
    val successCount = logs.count { it.success }
    val failureCount = total - successCount
    val rate = if (total > 0) ((successCount * 100.0) / total).toInt().coerceIn(0, 100) else 0
    val durations = logs.mapNotNull { extractDurationMsFromMessage(it.message) }
    val avgDurationMs = if (durations.isNotEmpty()) durations.sum() / durations.size else 0L
    val byCategory = linkedMapOf<String, Int>()
    logs.forEach { entry ->
        val cat = entry.action.trim().uppercase(Locale.US).ifBlank { "OTHER" }
        byCategory[cat] = (byCategory[cat] ?: 0) + 1
    }
    return ModelCallStats(
        totalCalls = total,
        successCount = successCount,
        failureCount = failureCount,
        successRatePercent = rate,
        avgDurationMs = avgDurationMs,
        byCategory = byCategory
    )
}

// region 旧后台策略（仅为配置兼容保留，不参与调度）

internal suspend fun DramaRepository.getBackgroundWorkPolicyCoreImpl(): BackgroundWorkPolicy =
    runSuspendCatching { configStore.getBackgroundWorkPolicy() }
        .getOrDefault(BackgroundWorkPolicy.SAFE_DEFAULT)

internal suspend fun DramaRepository.saveBackgroundWorkPolicyCoreImpl(policy: BackgroundWorkPolicy) {
    configStore.saveBackgroundWorkPolicy(policy)
}

// endregion

// region 实际花费账本

/** 读取账本原始条目；文件缺失或损坏行安全跳过。 */
internal suspend fun DramaRepository.readActualCostLedgerEntriesCoreImpl(): List<ActualCostLedgerEntry> =
    readActualCostLedgerEntriesImpl()

/** 聚合账本：总量 + 项目 / 章节 / 引擎维度 + 最近条目。 */
internal suspend fun DramaRepository.summarizeActualCostLedgerCoreImpl(recentLimit: Int = 20): ActualCostLedgerSummary =
    summarizeActualCostLedgerImpl(recentLimit)

/** 指定项目的实际累计花费（CNY），用于项目预算展示。 */
internal suspend fun DramaRepository.getProjectActualCostCnyCoreImpl(projectId: String, strict: Boolean = false): Double =
    getProjectActualCostCnyImpl(projectId, strict)

/** 核实项目状态和记账参数，不按累计费用中断生产。 */
internal suspend fun DramaRepository.assertWithinBudgetCoreImpl(
    projectId: String,
    estimatedNextCostCny: Double,
    stageLabel: String
) =
    assertWithinBudgetImpl(projectId, estimatedNextCostCny, stageLabel)

/** 导出账本 CSV 到 exports 目录。 */
internal suspend fun DramaRepository.exportActualCostLedgerCsvCoreImpl(): Result<File> = exportActualCostLedgerCsvImpl()

/** 清空账本，返回被清除的条目数。 */
internal suspend fun DramaRepository.clearActualCostLedgerCoreImpl(): Int = clearActualCostLedgerImpl()

// endregion

internal suspend fun DramaRepository.exportSanitizedEngineConfigJsonCoreImpl(includeSecrets: Boolean = false): String =
    configStore.exportSanitizedConfigJson(includeSecrets)

internal suspend fun DramaRepository.importEngineConfigJsonCoreImpl(jsonText: String): Result<Int> =
    configStore.importConfigJson(jsonText)

internal suspend fun DramaRepository.pruneCompletedGenerationWorkCoreImpl() {
    val ctx = appContext
        ?: runCatching { EngineRuntimeBridge.storageHost?.applicationContextOrNull }.getOrNull()
        ?: error("后台调度服务不可用")
    EngineRuntimeBridge.batchWorkScheduler?.pruneCompletedWork(ctx)
}

internal suspend fun DramaRepository.cancelAllGenerationWorkCoreImpl(): Int {
    val ctx = appContext
        ?: runCatching { EngineRuntimeBridge.storageHost?.applicationContextOrNull }.getOrNull()
        ?: error("后台调度服务不可用")
    return EngineRuntimeBridge.batchWorkScheduler?.cancelAllGenerationWork(ctx) ?: 0
}

private fun DramaRepository.readLastActiveEpisodesMap(): Map<String, String> {
    if (!lastActiveEpisodesFile.exists() || !lastActiveEpisodesFile.isFile) return emptyMap()
    return runCatching {
        val raw = lastActiveEpisodesFile.readText(Charsets.UTF_8).trim()
        if (raw.isEmpty()) emptyMap() else repoJson.decodeFromString<Map<String, String>>(raw)
    }.getOrDefault(emptyMap())
}

internal fun DramaRepository.stripNarrationPrefixCoreImpl(line: String): String? {
    val prefixes = listOf("【旁白】", "[旁白]", "（旁白）", "(旁白)", "旁白：", "旁白:")
    for (prefix in prefixes) {
        if (line.startsWith(prefix)) {
            return line.removePrefix(prefix).trim()
        }
    }
    return null
}

internal fun DramaRepository.formatMediaTimestampCoreImpl(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return if (hours > 0) {
        String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

private fun DramaRepository.extractDurationMsFromMessage(message: String): Long? {
    val msMatch = Regex("(\\d+)\\s*ms", RegexOption.IGNORE_CASE).find(message)
    if (msMatch != null) {
        return msMatch.groupValues[1].toLongOrNull()
    }
    val secMatch = Regex("(\\d+(?:\\.\\d+)?)\\s*s\\b", RegexOption.IGNORE_CASE).find(message)
    if (secMatch != null) {
        return secMatch.groupValues[1].toDoubleOrNull()?.let { (it * 1000.0).toLong() }
    }
    return null
}

internal fun DramaRepository.sanitizeTokenCoreImpl(raw: String, fallback: String): String =
    raw.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { fallback }

internal fun DramaRepository.isImageHostReadyCoreImpl(hostCfg: ImageHostConfig): Boolean =
    hostCfg.mode == ImageHostMode.LITTERBOX_FREE || hostCfg.uploadUrl.isNotBlank()

internal fun DramaRepository.resolveExistingLocalFileCoreImpl(path: String): File? {
    val trimmed = path.trim()
    if (trimmed.isBlank()) return null
    if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        return null
    }
    val normalized = trimmed.removePrefix("file://")
    return File(normalized).takeIf { it.exists() && it.isFile && it.length() > 0L }
}

internal fun DramaRepository.resolveShotVideoFileCoreImpl(shot: StoryboardShot): File? =
    shot.keyframeLocalPath.takeIf { it.isNotBlank() }
        ?.let(::File)
        ?.takeIf { it.exists() && it.length() > 0L }

internal fun DramaRepository.isFileInsideDirectoryCoreImpl(file: File, directory: File): Boolean {
    val canonicalFile = runCatching { file.canonicalFile }.getOrElse { file.absoluteFile }
    val canonicalDir = runCatching { directory.canonicalFile }.getOrElse { directory.absoluteFile }
    val dirPath = canonicalDir.path
    val prefix = if (dirPath.endsWith(File.separator)) dirPath else dirPath + File.separator
    return canonicalFile.path.startsWith(prefix)
}

internal fun DramaRepository.atomicCopyFileCoreImpl(source: File, target: File): File {
    target.parentFile?.let { parent ->
        if (!parent.exists()) parent.mkdirs()
    }
    val sameFile = runCatching { source.canonicalFile == target.canonicalFile }.getOrDefault(false)
    if (sameFile) return target
    val tmpFile = File(target.parentFile ?: exportsDir, ".tmp_${System.nanoTime()}_${target.name}")
    try {
        source.inputStream().use { input ->
            FileOutputStream(tmpFile).use { output ->
                input.copyTo(output)
                output.flush()
                runCatching { output.fd.sync() }
            }
        }
        replaceFileAtomically(tmpFile, target)
        return target
    } catch (t: Throwable) {
        runCatching { if (tmpFile.exists()) tmpFile.delete() }
        throw t
    }
}

internal fun DramaRepository.atomicWriteTextCoreImpl(target: File, content: String): File {
    target.parentFile?.let { parent ->
        if (!parent.exists()) parent.mkdirs()
    }
    val tmpFile = File(target.parentFile ?: exportsDir, ".tmp_${System.nanoTime()}_${target.name}")
    try {
        FileOutputStream(tmpFile).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        replaceFileAtomically(tmpFile, target)
        if (target.absolutePath == lockedShotsFile.absolutePath) {
            synchronized(lockedShotsReadLock) {
                cachedLockedShotIds = null
            }
        }
        return target
    } catch (t: Throwable) {
        runCatching { if (tmpFile.exists()) tmpFile.delete() }
        throw t
    }
}

internal fun DramaRepository.replaceFileAtomicallyCoreImpl(tmpFile: File, target: File) {
    try {
        Files.move(
            tmpFile.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE
        )
        return
    } catch (_: AtomicMoveNotSupportedException) {
        // Fall through to backup-rename with rollback
    } catch (_: UnsupportedOperationException) {
        // Fall through to backup-rename with rollback
    }

    val backupFile = File(target.parentFile ?: exportsDir, ".bak_${System.nanoTime()}_${target.name}")
    var movedTargetToBackup = false
    if (target.exists()) {
        try {
            Files.move(
                target.toPath(),
                backupFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: UnsupportedOperationException) {
            if (!target.renameTo(backupFile)) {
                throw IOException("Failed to back up existing target file: ${target.absolutePath}")
            }
        }
        movedTargetToBackup = true
    }

    try {
        try {
            Files.move(
                tmpFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: UnsupportedOperationException) {
            if (!tmpFile.renameTo(target)) {
                throw IOException("Failed to move temp file into target: ${target.absolutePath}")
            }
        }
    } catch (t: Throwable) {
        if (movedTargetToBackup && backupFile.exists()) {
            runCatching {
                Files.move(
                    backupFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }.onFailure {
                runCatching { backupFile.renameTo(target) }
            }
        }
        throw t
    }

    if (movedTargetToBackup && backupFile.exists()) {
        runCatching { backupFile.delete() }
    }
}

inline fun <T> runSuspendCatching(block: () -> T): Result<T> {
    return try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }
}

internal fun DramaRepository.reorderPreferredCoreImpl(pool: List<String>, preferred: String): List<String> {
    if (preferred !in pool) return pool
    return listOf(preferred) + pool.filter { it != preferred }
}


// ==================== Wave-2 方案三：导演审片批注与返修清单 ====================

internal suspend fun DramaRepository.getShotReviewNotesForEpisodeCoreImpl(episodeId: String): List<ShotReviewNote> =
    if (episodeId.isBlank()) emptyList() else shotReviewNoteStore.getNotesForEpisode(episodeId)

internal suspend fun DramaRepository.getShotReviewNotesForProjectCoreImpl(projectId: String): List<ShotReviewNote> =
    if (projectId.isBlank()) emptyList() else shotReviewNoteStore.getNotesForProject(projectId)

internal suspend fun DramaRepository.addShotReviewNoteCoreImpl(
    projectId: String,
    episodeId: String,
    shotId: String,
    tag: ReviewIssueTag,
    comment: String,
    timestampMs: Long = -1L
): ShotReviewNote = shotReviewNoteStore.addNote(
    projectId = projectId,
    episodeId = episodeId,
    shotId = shotId,
    tag = tag,
    comment = comment,
    timestampMs = timestampMs
)

internal suspend fun DramaRepository.toggleShotReviewNoteResolvedCoreImpl(noteId: String, resolved: Boolean): ShotReviewNote? =
    if (noteId.isBlank()) null else shotReviewNoteStore.toggleResolved(noteId, resolved)

internal suspend fun DramaRepository.deleteShotReviewNoteCoreImpl(noteId: String): Boolean =
    if (noteId.isBlank()) false else shotReviewNoteStore.deleteNote(noteId)

// ==================== Wave-2 方案四：角色三视图 / 多角度设定表 ====================

internal suspend fun DramaRepository.generateCharacterTurnaroundSheetCoreImpl(
    projectId: String,
    characterId: String
): Result<File> =
    generateCharacterTurnaroundSheetImpl(projectId, characterId)

internal fun DramaRepository.getCharacterTurnaroundFileCoreImpl(characterId: String): File? = getCharacterTurnaroundFileImpl(characterId)

internal suspend fun DramaRepository.getTurnaroundCharacterIdsCoreImpl(projectId: String): Set<String> =
    getTurnaroundCharacterIdsImpl(projectId)

// ==================== Wave-2 方案六：章节分镜版本快照与一键回滚 ====================

internal suspend fun DramaRepository.saveEpisodeSnapshotCoreImpl(
    projectId: String,
    episodeId: String,
    label: String
): Result<EpisodeSnapshot> =
    saveEpisodeSnapshotImpl(projectId, episodeId, label)

internal suspend fun DramaRepository.listEpisodeSnapshotsCoreImpl(episodeId: String): List<EpisodeSnapshot> =
    if (episodeId.isBlank()) emptyList() else episodeSnapshotStore.listSnapshots(episodeId)

internal suspend fun DramaRepository.restoreEpisodeSnapshotCoreImpl(
    episodeId: String,
    snapshotId: String
): Result<List<StoryboardShot>> = episodeShotMutationLock(episodeId).withLock {
    restoreEpisodeSnapshotImpl(episodeId, snapshotId)
}

internal fun DramaRepository.validateExistingMediaPathCoreImpl(rawPath: String): String {
    val trimmed = rawPath.trim()
    if (trimmed.isEmpty()) return ""
    val localPath = if (trimmed.startsWith("file://", ignoreCase = true)) {
        runCatching { java.net.URI(trimmed).path }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: trimmed.substring(7)
    } else {
        trimmed
    }
    val file = File(localPath)
    return if (file.exists() && file.isFile && file.length() > 0L) localPath else ""
}

internal suspend fun <T> DramaRepository.requireRoomTransactionCoreImpl(block: suspend () -> T): T =
    checkNotNull(resolveRoomDatabase()) { "无法获取工程数据库事务" }.withTransaction { block() }

internal suspend fun <T> DramaRepository.runInRoomTransactionCoreImpl(block: suspend () -> T): T {
    val db = resolveRoomDatabase()
    return if (db != null) {
        db.withTransaction { block() }
    } else {
        java.util.logging.Logger.getLogger("DramaRepository")
            .warning("roomDatabase unresolved; falling back to non-transactional execution")
        block()
    }
}

internal suspend fun <T : Any> DramaRepository.saveProducedMediaCoreImpl(
    file: File,
    missingMessage: String,
    write: suspend () -> T?
): T {
    val updated = lockedShotsMutex.withLock { runInRoomTransaction(write) }
    if (updated != null) return updated
    withContext(Dispatchers.IO + NonCancellable) { file.delete() }
    error(missingMessage)
}

internal fun DramaRepository.resolveRoomDatabase(): RoomDatabase? {
    roomDatabase?.let { return it }
    // 仓库可能使用独立的 Room 实例，事务必须与当前 DAO 使用同一连接池。
    val daoDatabase = runCatching {
        val field = dao.javaClass.getDeclaredField("__db")
        field.isAccessible = true
        field.get(dao) as? RoomDatabase
    }.getOrNull()
    return daoDatabase ?: ((appContext?.applicationContext as? EngineStorageHost) ?: EngineRuntimeBridge.storageHost)?.let { host ->
        runCatching { host.databaseOrNull }.getOrNull()
    }
}

internal suspend fun DramaRepository.deleteEpisodeSnapshotCoreImpl(episodeId: String, snapshotId: String): Boolean =
    if (episodeId.isBlank() || snapshotId.isBlank()) false
    else episodeSnapshotStore.deleteSnapshot(episodeId, snapshotId)

// ==================== Wave-2 方案七：跨集 / 全书分镜提示词批量查找替换 ====================

internal suspend fun DramaRepository.previewBatchReplaceShotsCoreImpl(
    projectId: String,
    episodeId: String?,
    findText: String,
    replaceText: String,
    scope: BatchReplaceFieldScope = BatchReplaceFieldScope.ALL,
    ignoreCase: Boolean = false
): BatchReplacePreview =
    previewBatchReplaceShotsImpl(projectId, episodeId, findText, replaceText, scope, ignoreCase)

internal suspend fun DramaRepository.applyBatchReplaceShotsCoreImpl(
    projectId: String,
    episodeId: String?,
    findText: String,
    replaceText: String,
    scope: BatchReplaceFieldScope = BatchReplaceFieldScope.ALL,
    ignoreCase: Boolean = false
): Result<BatchReplacePreview> =
    applyBatchReplaceShotsImpl(projectId, episodeId, findText, replaceText, scope, ignoreCase)

// ==================== Wave-2 方案八：全书风格情绪板与全局随机种子 ====================

internal suspend fun DramaRepository.getProjectStyleControlsCoreImpl(projectId: String): ProjectStyleControls =
    getProjectStyleControlsImpl(projectId)

internal suspend fun DramaRepository.updateProjectStyleControlsCoreImpl(
    projectId: String,
    moodboardLocalPath: String = "",
    moodboardUrl: String = "",
    globalSeed: Long? = null
): ProjectStyleControls =
    updateProjectStyleControlsImpl(projectId, moodboardLocalPath, moodboardUrl, globalSeed)

internal suspend fun DramaRepository.preflightAgentSlotsCoreImpl(): PreflightAgentSlots? = withContext(Dispatchers.IO) {
    val store = ((appContext?.applicationContext as? EngineStorageHost) ?: EngineRuntimeBridge.storageHost)?.agentModelSlotStore
        ?: return@withContext null
    store.awaitBootstrap()
    fun resolve(slot: AgentModelSlot) = store.resolveProfile(slot)?.let { profile ->
        PreflightProfile(profile, store.hasApiKey(profile.apiKeyAlias), store.resolveProfileWithApiKey(slot)?.second.orEmpty())
    }
    PreflightAgentSlots(
        director = resolve(AgentModelSlot.DIRECTOR),
        vision = resolve(AgentModelSlot.VISION),
        script = resolve(AgentModelSlot.SCRIPT),
        image = resolve(AgentModelSlot.IMAGE),
        imageFallback = resolve(AgentModelSlot.IMAGE_FALLBACK)
    )
}

internal fun DramaRepository.getProviderHealthStatusesCoreImpl(): List<ProviderHealthStatus> =
    ProviderCircuitBreaker.shared.snapshotTrackedStatuses()

internal fun DramaRepository.resetProviderCircuitCoreImpl(providerId: String? = null) {
    if (providerId.isNullOrBlank()) {
        ProviderCircuitBreaker.shared.resetAll()
    } else {
        ProviderCircuitBreaker.shared.reset(providerId)
    }
}

// ==================== Wave-2 方案十：角色独立语速控制 & 任意时间戳精准抽帧 ====================

internal suspend fun DramaRepository.getCharacterVoiceSpeedMapCoreImpl(): Map<String, Float> = getCharacterVoiceSpeedMapImpl()

internal suspend fun DramaRepository.getCharacterVoiceSpeedCoreImpl(characterId: String): Float = getCharacterVoiceSpeedImpl(characterId)

internal suspend fun DramaRepository.updateCharacterVoiceSpeedCoreImpl(characterId: String, speed: Float): Float =
    updateCharacterVoiceSpeedImpl(characterId, speed)

