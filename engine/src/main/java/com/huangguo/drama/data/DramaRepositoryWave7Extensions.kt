package com.huangguo.drama.data

import com.huangguo.drama.media.soundEffectParts

import android.content.Context
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.CharacterAsset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.abs

/**
 * Wave-7 孤立存储巡检报告。
 */
data class OrphanedStorageReport(
    val orphanedFilePaths: List<String>,
    val orphanedFileCount: Int,
    val orphanedTotalBytes: Long,
    val tempFileCount: Int,
    val tempTotalBytes: Long,
    val cacheFileCount: Int,
    val cacheTotalBytes: Long,
    val reclaimableBytes: Long
) {
    companion object {
        val EMPTY = OrphanedStorageReport(
            orphanedFilePaths = emptyList(),
            orphanedFileCount = 0,
            orphanedTotalBytes = 0L,
            tempFileCount = 0,
            tempTotalBytes = 0L,
            cacheFileCount = 0,
            cacheTotalBytes = 0L,
            reclaimableBytes = 0L
        )
    }
}

/**
 * Wave-7 孤立存储清理结果。
 */
data class OrphanedStorageCleanupResult(
    val deletedFileCount: Int,
    val freedBytes: Long,
    val failedPaths: List<String> = emptyList()
)

/**
 * Wave-7 仓库扩展协调层（Lane 8）。
 *
 * 在严禁修改 `DramaRepository.kt` 的前提下，通过同包扩展函数提供：
 * - 分镜拆分（[splitStoryboardShot]）与相邻分镜合并（[mergeAdjacentStoryboardShots]）
 * - 分镜批量锁定、批量切换引擎/模型、批量调整时长（自动跳过已锁分镜）与批量删除并重排 `shotIndex`
 * - 对口型回滚至对口型前原始视频（[rollbackLipSyncToOriginal]）
 * - 孤立存储巡检（[inspectOrphanedStorage]）与安全清理（[cleanupOrphanedStorage]）
 * - [ProjectLifecycleStore] 与 [ProjectModelRoutingStore] 工厂入口
 */

/**
 * 按句末/句中标点或中点拆分单个未锁定分镜的台词、旁白与时长，并在原位后插入新分镜后重排整集 `shotIndex`。
 */
suspend fun DramaRepository.splitStoryboardShot(
    shotId: String
): Result<Pair<StoryboardShot, StoryboardShot>> = runWave7Catching {
    val cleanShotId = shotId.trim()
    require(cleanShotId.isNotEmpty()) { "分镜 ID 不能为空" }

    val targetShot = findShotByIdWave7(cleanShotId)
        ?: error("未找到指定分镜: $cleanShotId")
    requireShotEditable(targetShot)

    val episodeShots = observeEpisodeShots(targetShot.episodeId).first()
        .sortedBy { it.shotIndex }
    val pos = episodeShots.indexOfFirst { it.id == targetShot.id }
    require(pos >= 0) { "指定分镜不在对应剧集列表中" }
    check(episodeShots[pos] == targetShot) { "分镜已修改，请刷新后重试" }

    val (firstDialogue, secondDialogue) = splitTextByPunctuationOrMidpoint(targetShot.dialogue)
    val (firstNarration, secondNarration) = splitTextByPunctuationOrMidpoint(targetShot.narration)

    val totalDuration = targetShot.durationSeconds.coerceAtLeast(1)
    val firstDuration = if (totalDuration <= 1) 1 else (totalDuration + 1) / 2
    val secondDuration = if (totalDuration <= 1) 1 else (totalDuration - firstDuration).coerceAtLeast(1)

    val now = System.currentTimeMillis()
    val firstShot = targetShot.copy(
        dialogue = firstDialogue,
        narration = firstNarration,
        durationSeconds = firstDuration,
        status = ShotStatus.DRAFT,
        progressPercent = 0,
        remoteTaskId = "",
        remoteVideoUrl = "",
        remotePollEndpoint = "",
        keyframeLocalPath = "",
        keyframeLocalPath = "",
        localAudioPath = "",
        audioDurationMs = 0L,
        errorMessage = "",
        trimStartMs = 0L,
        trimEndMs = 0L,
        updatedAt = now
    )

    val newShotId = "shot_${UUID.randomUUID().toString().replace("-", "").take(10)}"
    val secondShot = targetShot.copy(
        id = newShotId,
        dialogue = secondDialogue,
        narration = secondNarration,
        durationSeconds = secondDuration,
        status = ShotStatus.DRAFT,
        progressPercent = 0,
        remoteTaskId = "",
        remoteVideoUrl = "",
        remotePollEndpoint = "",
        keyframeLocalPath = "",
        keyframeLocalPath = "",
        localAudioPath = "",
        audioDurationMs = 0L,
        keyframeLocalPath = "",
        firstFrameUrl = "",
        lastFrameUrl = "",
        errorMessage = "",
        trimStartMs = 0L,
        trimEndMs = 0L,
        audioOffsetMs = 0L,
        updatedAt = now
    )

    val updatedList = episodeShots.toMutableList().apply {
        set(pos, firstShot)
        add(pos + 1, secondShot)
    }
    val renumbered = updatedList.mapIndexed { idx, shot ->
        val expectedIndex = idx + 1
        if (shot.shotIndex == expectedIndex && shot.id != firstShot.id && shot.id != secondShot.id) {
            shot
        } else {
            shot.copy(shotIndex = expectedIndex, updatedAt = now)
        }
    }

    replaceEpisodeShotsAtomically(targetShot.episodeId, renumbered, episodeShots)
    val finalFirst = renumbered.first { it.id == firstShot.id }
    val finalSecond = renumbered.first { it.id == secondShot.id }
    finalFirst to finalSecond
}

/**
 * 合并同一剧集内相邻的两个未锁定分镜：
 * - 校验同集、相邻且均未锁定
 * - 拼接台词、旁白、画面提示词、音效与角色列表，累加时长
 * - 将后一分镜的审片批注迁移至保留分镜
 * - 删除被合并分镜并重排整集 `shotIndex`
 */
suspend fun DramaRepository.mergeAdjacentStoryboardShots(
    firstShotId: String,
    secondShotId: String
): Result<StoryboardShot> = runWave7Catching {
    val cleanFirstId = firstShotId.trim()
    val cleanSecondId = secondShotId.trim()
    require(cleanFirstId.isNotEmpty() && cleanSecondId.isNotEmpty()) { "待合并的分镜 ID 不能为空" }
    require(cleanFirstId != cleanSecondId) { "不能将同一分镜与自身合并" }

    val shotA = findShotByIdWave7(cleanFirstId) ?: error("未找到分镜: $cleanFirstId")
    val shotB = findShotByIdWave7(cleanSecondId) ?: error("未找到分镜: $cleanSecondId")
    require(shotA.episodeId == shotB.episodeId && shotA.projectId == shotB.projectId) {
        "仅支持合并同一剧集内的分镜"
    }
    episodeShotMutationLock(shotA.episodeId).withLock {

    val episodeShots = observeEpisodeShots(shotA.episodeId).first()
        .sortedBy { it.shotIndex }
    val idxA = episodeShots.indexOfFirst { it.id == shotA.id }
    val idxB = episodeShots.indexOfFirst { it.id == shotB.id }
    require(idxA >= 0 && idxB >= 0 && abs(idxA - idxB) == 1) {
        "仅支持合并相邻的两个分镜"
    }

    val earlier = if (idxA < idxB) episodeShots[idxA] else episodeShots[idxB]
    val later = if (idxA < idxB) episodeShots[idxB] else episodeShots[idxA]

    requireShotEditable(earlier)
    requireShotEditable(later)

    val now = System.currentTimeMillis()
    val mergedShot = earlier.copy(
        dialogue = joinMergedText(earlier.dialogue, later.dialogue, separator = " "),
        narration = joinMergedText(earlier.narration, later.narration, separator = " "),
        visualPrompt = joinMergedText(earlier.visualPrompt, later.visualPrompt, separator = "；"),
        keyframeLocalPath = "", firstFrameUrl = "", lastFrameUrl = "",
        emotionMood = earlier.emotionMood.ifBlank { later.emotionMood },
        sfxCue = joinMergedText(earlier.sfxCue, later.sfxCue, separator = " + "),
        characterIds = (earlier.characterIds + later.characterIds).distinct(),
        sceneId = earlier.sceneId.ifBlank { later.sceneId },
        durationSeconds = (earlier.durationSeconds.coerceAtLeast(1) + later.durationSeconds.coerceAtLeast(1))
            .coerceAtMost(30),
        status = ShotStatus.DRAFT,
        progressPercent = 0,
        remoteTaskId = "",
        remoteVideoUrl = "",
        remotePollEndpoint = "",
        keyframeLocalPath = "",
        keyframeLocalPath = "",
        localAudioPath = "",
        audioDurationMs = 0L,
        errorMessage = "",
        trimStartMs = 0L,
        trimEndMs = 0L,
        updatedAt = now
    )

    val laterTakePaths = dao.getShotTakes(later.id).map { it.keyframeLocalPath }
    val laterMediaPaths = listOf(
        later.keyframeLocalPath,
        later.keyframeLocalPath,
        later.localAudioPath,
        later.keyframeLocalPath
    ) + laterTakePaths

    val remaining = episodeShots
        .filterNot { it.id == later.id }
        .map { if (it.id == earlier.id) mergedShot else it }
        .mapIndexed { idx, shot ->
            val expectedIndex = idx + 1
            if (shot.shotIndex == expectedIndex && shot.id != earlier.id) {
                shot
            } else {
                shot.copy(shotIndex = expectedIndex, updatedAt = now)
            }
        }

    replaceEpisodeShotsAtomicallyLocked(earlier.episodeId, remaining, episodeShots)
    shotReviewNoteStore.moveNotes(earlier.episodeId, earlier.episodeId, setOf(later.id), earlier.id)
    // The database replacement (including Takes) commits before deleting media.
    // Re-read references after the cascade so shared paths and snapshot-held paths survive.
    val referencedAfterMerge = collectAllReferencedCanonicalPathsWave7()
    val safeMediaPaths = laterMediaPaths.filter { path ->
        path.isNotBlank() && canonicalOrAbsolute(path) !in referencedAfterMerge
    }
    val laterTakesDir = shotTakesDir(later.id)
    val takesPrefix = canonicalOrAbsolute(laterTakesDir.absolutePath) + File.separator
    val canDeleteTakesDir = referencedAfterMerge.none { path -> path.startsWith(takesPrefix) }
    withContext(Dispatchers.IO) {
        safeMediaPaths.asSequence().distinct().forEach { path ->
            runCatching { File(path).delete() }
        }
        if (canDeleteTakesDir) runCatching { laterTakesDir.deleteRecursively() }
    }
    _readyVideoUris.update { it - safeMediaPaths }
    remaining.first { it.id == earlier.id }
    }
}

/**
 * 批量设置指定分镜的锁定/解锁状态，返回实际发生状态变更的分镜数量。
 */
suspend fun DramaRepository.batchSetShotsLocked(
    shotIds: Collection<String>,
    locked: Boolean
): Int {
    val cleanIds = shotIds.asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .toList()
    if (cleanIds.isEmpty()) return 0

    return changeShotLocks { current ->
        cleanIds.count { id ->
            if (!locked) current.remove(id)
            else id !in current && !isVideoGenerating(id) && dao.getShot(id)?.toDomain()?.hasActiveVideoWork() != true && current.add(id)
        }
    }
}

/**
 * 批量修改指定剧集内目标分镜的视频供应商与模型名，跳过锁定和生成中的分镜。
 */
suspend fun DramaRepository.batchUpdateShotsProvider(
    episodeId: String,
    shotIds: Collection<String>,
    providerId: String,
    modelName: String = ""
): Int {
    val cleanEpisodeId = episodeId.trim()
    val cleanProviderId = providerId.trim()
    val cleanModelName = modelName.trim()
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }
    require(cleanProviderId.isNotEmpty()) { "供应商 ID 不能为空" }

    val targetIds = shotIds.asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()
    if (targetIds.isEmpty()) return 0

    return runInRoomTransaction {
        val lockedIds = getLockedShotIds()
        val now = System.currentTimeMillis()
        val updates = dao.getEpisodeShots(cleanEpisodeId).mapNotNull { entity ->
            val shot = entity.toDomain()
            if (shot.id !in targetIds || shot.id in lockedIds || shot.hasActiveVideoWork() || isVideoGenerating(shot.id) ||
                (shot.providerId == cleanProviderId && shot.modelName == cleanModelName)
            ) return@mapNotNull null
            shot.copy(providerId = cleanProviderId, modelName = cleanModelName, updatedAt = now).toEntity()
        }
        if (updates.isNotEmpty()) dao.upsertShots(updates)
        updates.size
    }
}

/**
 * 批量修改指定剧集内目标分镜的时长（自动跳过已锁分镜），返回实际更新的分镜数量。
 */
suspend fun DramaRepository.batchUpdateShotsDuration(
    episodeId: String,
    shotIds: Collection<String>,
    durationSeconds: Int
): Int {
    val cleanEpisodeId = episodeId.trim()
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }
    require(durationSeconds > 0) { "分镜时长必须大于 0 秒" }

    val targetIds = shotIds.asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()
    if (targetIds.isEmpty()) return 0

    val clampedDuration = durationSeconds.coerceIn(1, 30)
    return runInRoomTransaction {
        val lockedIds = getLockedShotIds()
        val now = System.currentTimeMillis()
        val updates = dao.getEpisodeShots(cleanEpisodeId)
            .filter { it.id in targetIds && it.id !in lockedIds && it.durationSeconds != clampedDuration }
            .filterNot { isVideoGenerating(it.id) || it.toDomain().hasActiveVideoWork() }
            .map { row ->
                val shot = row.toDomain()
                shot.copy(durationSeconds = clampedDuration, updatedAt = now).invalidateChangedMedia(shot).toEntity()
            }
        if (updates.isNotEmpty()) {
            dao.upsertShots(updates)
            dao.invalidateEpisodeExport(cleanEpisodeId)
        }
        updates.size
    }
}

/**
 * 批量删除指定剧集内的未锁定分镜，并在删除后重新连续编排剩余分镜的 `shotIndex`（1..N）。
 */
suspend fun DramaRepository.batchDeleteShots(
    episodeId: String,
    shotIds: Collection<String>
): Int {
    val cleanEpisodeId = episodeId.trim()
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val targetIds = shotIds.asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()
    if (targetIds.isEmpty()) return 0

    return deleteEpisodeShotsAndMedia(cleanEpisodeId, targetIds, renumber = true)
}

/**
 * 将已应用对口型的分镜回滚至对口型前的原始视频。
 *
 * 仅接受分镜保留的独立原片或对应的口型前备份。其他历史版本由用户手动选片。
 */
suspend fun DramaRepository.rollbackLipSyncToOriginal(
    shotId: String
): Result<StoryboardShot> = runWave7Catching {
    val cleanShotId = shotId.trim()
    require(cleanShotId.isNotEmpty()) { "分镜 ID 不能为空" }

    lockedShotsMutex.withLock {
        runInRoomTransaction {
            val shot = dao.getShot(cleanShotId)?.toDomain() ?: error("未找到指定分镜: $cleanShotId")
            requireShotEditable(shot)
            require(shot.keyframeLocalPath.isNotBlank()) { "当前分镜尚未应用对口型，无需回滚" }
            persistVoiceAndResetLipSync(shot, shot.localAudioPath, shot.audioDurationMs, requireOriginal = true)
        }
    }
}

/**
 * 巡检未被引用的孤立媒体文件、残留临时文件与可选缓存目录文件。
 */
suspend fun DramaRepository.inspectOrphanedStorage(
    includeCacheDir: Boolean = true
): OrphanedStorageReport {
    val referencedPaths = collectAllReferencedCanonicalPathsWave7()

    val exportsDir = readPrivateFileFieldWave7("exportsDir")
    val shotsDir = readPrivateFileFieldWave7("shotsDir")
    val keyframesDir = readPrivateFileFieldWave7("keyframesDir")
    val audioDir = readPrivateFileFieldWave7("audioDir")
    val theaterCacheDir = readPrivateFileFieldWave7("theaterCacheDir")
    val sidecarRootDir = readPrivateFileFieldWave7("sidecarRootDir") ?: exportsDir?.parentFile
    val appContext = readPrivateContextFieldWave7()

    return withContext(Dispatchers.IO) {
        val visited = HashSet<String>()
        val orphanPaths = ArrayList<String>()
        var orphanMediaCount = 0
        var orphanMediaBytes = 0L
        var tempCount = 0
        var tempBytes = 0L
        var cacheCount = 0
        var cacheBytes = 0L

        fun scanManagedMediaDir(dir: File?, preserveNonTempFiles: Boolean = false) {
            if (dir == null || !dir.exists() || !dir.isDirectory) return
            dir.walkTopDown().forEach { file ->
                if (!file.isFile || file.name == PORTABLE_OWNER_FILE) return@forEach
                if (isRecentMediaFile(file)) return@forEach
                val canonical = canonicalOrAbsolute(file.absolutePath)
                if (!visited.add(canonical) || canonical in referencedPaths) return@forEach
                val backupDir = exportsDir?.let { File(it, "backups") }
                if (backupDir != null && isWithinDirectory(file, backupDir)) return@forEach
                // Export directories contain user-facing deliverables (long films,
                // subtitles, audio drama and editing projects) without Room rows.
                if (preserveNonTempFiles && !isWave7TempFile(file)) return@forEach
                val size = file.length().coerceAtLeast(0L)
                if (isWave7TempFile(file)) {
                    tempCount++
                    tempBytes += size
                    orphanPaths += file.absolutePath
                } else {
                    orphanMediaCount++
                    orphanMediaBytes += size
                    orphanPaths += file.absolutePath
                }
            }
        }

        scanManagedMediaDir(shotsDir)
        scanManagedMediaDir(keyframesDir)
        scanManagedMediaDir(audioDir, preserveNonTempFiles = true)
        scanManagedMediaDir(exportsDir, preserveNonTempFiles = true)
        sidecarRootDir?.portableAssetDirectories()?.forEach { dir ->
            if (!dir.hasPendingPortableImport()) scanManagedMediaDir(dir)
        }

        // 侧车根目录仅巡检 .tmp / .tmp_* 临时残留，严禁触碰正式 JSON/JSONL 侧车文件
        sidecarRootDir?.takeIf { it.exists() && it.isDirectory }?.listFiles()?.forEach { file ->
            if (!file.isFile || !isWave7TempFile(file) || isRecentMediaFile(file)) return@forEach
            val canonical = canonicalOrAbsolute(file.absolutePath)
            if (!visited.add(canonical) || canonical in referencedPaths) return@forEach
            val size = file.length().coerceAtLeast(0L)
            tempCount++
            tempBytes += size
            orphanPaths += file.absolutePath
        }

        if (includeCacheDir) {
            fun scanCacheDir(dir: File?) {
                if (dir == null || !dir.exists() || !dir.isDirectory) return
                dir.walkTopDown().onEnter { it.name != "script_resume" }.forEach { file ->
                    if (!file.isFile) return@forEach
                    if (isRecentMediaFile(file)) return@forEach
                    val canonical = canonicalOrAbsolute(file.absolutePath)
                    if (!visited.add(canonical)) return@forEach
                    if (canonical in referencedPaths) return@forEach
                    val size = file.length().coerceAtLeast(0L)
                    cacheCount++
                    cacheBytes += size
                    orphanPaths += file.absolutePath
                }
            }

            scanCacheDir(theaterCacheDir)

            val appCacheDir = appContext?.cacheDir
            if (appCacheDir != null && appCacheDir.exists() && appCacheDir.isDirectory) {
                val cacheCanonical = canonicalOrAbsolute(appCacheDir.absolutePath)
                val sidecarCanonical = sidecarRootDir?.let { canonicalOrAbsolute(it.absolutePath) }.orEmpty()
                // 若测试环境将仓库目录放在 cacheDir 下，避免误扫仓库目录本身
                val safeToScanAppCache = sidecarCanonical.isEmpty() ||
                    (sidecarCanonical != cacheCanonical && !sidecarCanonical.startsWith("$cacheCanonical${File.separator}"))
                if (safeToScanAppCache) {
                    scanCacheDir(appCacheDir)
                }
            }
        }

        val reclaimable = orphanMediaBytes + tempBytes + cacheBytes
        OrphanedStorageReport(
            orphanedFilePaths = orphanPaths,
            orphanedFileCount = orphanMediaCount + tempCount + cacheCount,
            orphanedTotalBytes = orphanMediaBytes,
            tempFileCount = tempCount,
            tempTotalBytes = tempBytes,
            cacheFileCount = cacheCount,
            cacheTotalBytes = cacheBytes,
            reclaimableBytes = reclaimable
        )
    }
}

/**
 * 清理所有未被引用的孤立媒体文件、残留临时文件及可选缓存目录文件。
 */
suspend fun DramaRepository.cleanupOrphanedStorage(
    includeCacheDir: Boolean = true
): Result<OrphanedStorageCleanupResult> = runWave7Catching {
    val report = inspectOrphanedStorage(includeCacheDir = includeCacheDir)
    if (report.orphanedFilePaths.isEmpty()) {
        return@runWave7Catching OrphanedStorageCleanupResult(
            deletedFileCount = 0,
            freedBytes = 0L,
            failedPaths = emptyList()
        )
    }

    // The report is only a preview. Re-read durable references immediately before the
    // deletion pass so a newly saved take, backup, or snapshot cannot be removed by a stale scan.
    val latestReferences = collectAllReferencedCanonicalPathsWave7()
    val exportsDir = readPrivateFileFieldWave7("exportsDir")
    val audioDir = readPrivateFileFieldWave7("audioDir")
    val backupDir = exportsDir?.let { File(it, "backups") }
    withContext(Dispatchers.IO) {
        var deletedCount = 0
        var freedBytes = 0L
        val failed = ArrayList<String>()

        for (rawPath in report.orphanedFilePaths) {
            currentCoroutineContext().ensureActive()
            val file = File(rawPath)
            if (file.name == PORTABLE_OWNER_FILE || generateSequence(file.parentFile) { it.parentFile }
                    .any { it.name.matches(portableAssetDirectoryName) && it.hasPendingPortableImport() }) continue
            if (generateSequence(file.parentFile) { it.parentFile }.any { it.name == "script_resume" }) continue
            if (!file.exists() || isRecentMediaFile(file)) continue
            if (canonicalOrAbsolute(file.absolutePath) in latestReferences) continue
            if (backupDir != null && isWithinDirectory(file, backupDir)) continue
            if (!isWave7TempFile(file) &&
                ((exportsDir != null && isWithinDirectory(file, exportsDir)) ||
                    (audioDir != null && isWithinDirectory(file, audioDir)))
            ) continue
            val size = file.length().coerceAtLeast(0L)
            val deleted = runCatching {
                com.huangguo.drama.media.ActiveMediaWork.deleteStale(file, COMPOSER_GAPS_STALE_THRESHOLD_MS)
            }.getOrDefault(false)
            if (deleted) {
                deletedCount++
                freedBytes += size
            } else if (file.exists()) {
                failed += rawPath
            }
        }

        OrphanedStorageCleanupResult(
            deletedFileCount = deletedCount,
            freedBytes = freedBytes,
            failedPaths = failed
        )
    }
}

/**
 * 获取基于 [baseDir] 的项目生命周期侧车存储实例（`project_lifecycle.json`）。
 */
fun DramaRepository.projectLifecycleStore(baseDir: File): ProjectLifecycleStore =
    ProjectLifecycleStore.inDirectory(baseDir)

// Shared by repository instances. Never hold a thread-bound sidecar lock over a suspension.
private val trashLocks = Array(64) { Mutex() }
fun trashLock(id: String) = trashLocks[id.hashCode() and (trashLocks.size - 1)]

suspend fun DramaRepository.restoreTrashedProject(baseDir: File, projectId: String) = withContext(Dispatchers.IO) {
    trashLock(projectId).withLock {
        check(dao.getProject(projectId) != null) { "项目已删除，无法恢复" }
        checkNotNull(projectLifecycleStore(baseDir).restoreProject(projectId)) { "未找到回收站记录" }
    }
}

suspend fun DramaRepository.purgeTrashedProjectIfUnchanged(
    baseDir: File,
    candidate: ProjectLifecycleRecord,
    retentionDays: Int = 0
): Boolean = withContext(Dispatchers.IO) {
    val id = candidate.projectId
    val store = projectLifecycleStore(baseDir)
    trashLock(id).withLock {
        val current = store.getRecord(id) ?: return@withLock false
        if (!current.isTrashed || current.deletedAtMs != candidate.deletedAtMs ||
            current !in store.expiredTrashRecords(retentionDays)) return@withLock false
        deleteProjectUnderTrashLock(id)
        store.purgeRecord(id)
        true
    }
}

/**
 * 获取基于 [baseDir] 的项目级模型路由覆盖侧车存储实例（`project_routing/routing_<safeId>.json`）。
 */
fun DramaRepository.projectModelRoutingStore(baseDir: File): ProjectModelRoutingStore =
    ProjectModelRoutingStore(baseDir)

/**
 * 自动清理回收站中已超过保留期（默认 14 天）的过期项目：
 * 逐项删除项目本体与关联资源并清理其生命周期侧车记录，单项失败隔离不中断其余项。
 */
suspend fun DramaRepository.purgeExpiredTrashedProjects(
    baseDir: File,
    retentionDays: Int = ProjectLifecycleStore.DEFAULT_RETENTION_DAYS
): Int {
    val store = projectLifecycleStore(baseDir)
    val expired = withContext(Dispatchers.IO) {
        store.expiredTrashRecords(retentionDays)
    }

    var purgedCount = 0
    for (candidate in expired) {
        currentCoroutineContext().ensureActive()
        try {
            if (purgeTrashedProjectIfUnchanged(baseDir, candidate, retentionDays)) purgedCount++
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 单项失败隔离，继续处理其余过期项目
        }
    }
    return purgedCount
}

// ==================== Internal helpers ====================

internal fun splitTextByPunctuationOrMidpoint(raw: String): Pair<String, String> {
    val text = raw.trim()
    if (text.isEmpty()) return "" to ""
    if (text.length < 2) return text to ""

    val mid = text.length / 2
    val minIdx = (text.length / 4).coerceAtLeast(0)
    val maxIdx = ((text.length * 3) / 4).coerceAtMost(text.length - 2)

    val strongPunct = setOf('。', '！', '？', '!', '?', '；', ';', '\n')
    val weakPunct = setOf('，', ',', '、', '：', ':')

    fun findBestSplitIndex(punctSet: Set<Char>): Int? {
        var bestIdx: Int? = null
        var bestDist = Int.MAX_VALUE
        for (i in minIdx..maxIdx) {
            if (text[i] in punctSet) {
                val dist = abs(i - mid)
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = i
                }
            }
        }
        return bestIdx
    }

    val splitIdx = findBestSplitIndex(strongPunct) ?: findBestSplitIndex(weakPunct)
    if (splitIdx != null && splitIdx < text.length - 1) {
        val left = text.substring(0, splitIdx + 1).trim()
        val right = text.substring(splitIdx + 1).trim()
        if (left.isNotEmpty() && right.isNotEmpty()) {
            return left to right
        }
    }

    val left = text.substring(0, mid).trim()
    val right = text.substring(mid).trim()
    return left to right
}

private fun joinMergedText(first: String, second: String, separator: String): String {
    val a = first.trim()
    val b = second.trim()
    return when {
        a.isEmpty() -> b
        b.isEmpty() -> a
        a == b -> a
        else -> "$a$separator$b"
    }
}

private suspend fun DramaRepository.findShotByIdWave7(shotId: String): StoryboardShot? {
    val projects = projectsFlow.first()
    for (project in projects) {
        val matched = observeProjectShots(project.id).first()
            .firstOrNull { it.id == shotId }
        if (matched != null) return matched
    }
    return null
}

internal const val PORTABLE_OWNER_FILE = ".project_owner"
private val portableAssetDirectoryName = Regex("portable_assets_[a-f0-9]{32}")

internal fun File.portableAssetDirectories() = listFiles().orEmpty().filter {
    it.isDirectory && it.name.matches(portableAssetDirectoryName) && it.canonicalFile.parentFile == canonicalFile
}

private fun File.hasPendingPortableImport(): Boolean =
    File(parentFile, "portable_imports/${name.removePrefix("portable_assets_")}.json").exists()

internal fun StoryboardShot.localMediaPaths() = (listOf(keyframeLocalPath, keyframeLocalPath, keyframeLocalPath,
    localAudioPath, firstFrameUrl, lastFrameUrl) + soundEffectParts(sfxCue)).absoluteMediaPaths()

internal fun SceneAsset.localMediaPaths() = listOf(localImagePath, referenceImageUrl).absoluteMediaPaths()

internal fun CharacterAsset.localMediaPaths() =
    listOf(referenceImageUrl, voiceReferencePath, voiceReferenceUrl).absoluteMediaPaths()

private fun List<String>.absoluteMediaPaths() = map { it.trim().removePrefix("file://") }.filter { it.startsWith('/') }

internal suspend fun DramaRepository.collectAllReferencedCanonicalPathsWave7(
    excludedShotId: String? = null,
    includeComics: Boolean = true,
    excludedProjectId: String? = null
): Set<String> {
    val referenced = HashSet<String>()
    if (includeComics) {
        for (root in listOf(sidecarRootDir, primarySidecarStoreDir()).distinctBy { it.canonicalPath }) {
            referenced += com.huangguo.drama.comic.ComicBookStore(root).allMediaPaths(includeTrash = true, excludedProjectId = excludedProjectId)
            referenced += com.huangguo.drama.comic.ComicBibleStore(root).allProtectedCanonicalPathsForAllProjects(excludedProjectId = excludedProjectId)
        }
    }

    fun recordIfLocal(rawPath: String?) {
        val trimmed = rawPath?.trim().orEmpty()
        if (trimmed.isEmpty()) return
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true)
        ) {
            return
        }
        referenced += canonicalOrAbsolute(trimmed.removePrefix("file://"))
    }

    fun recordShot(shot: StoryboardShot) {
        shot.localMediaPaths().forEach(::recordIfLocal)
    }

    val projects = projectsFlow.first()
    for (project in projects) {
        if (project.id == excludedProjectId) continue
        val episodes = dao.getEpisodeSummaries(project.id)
        episodes.forEach { episode ->
            recordIfLocal(episode.exportedComicPath)
            recordIfLocal(getEpisodeBgmPath(episode.id))
        }
        observeProjectShots(project.id).first().forEach { shot ->
            if (shot.id == excludedShotId) return@forEach
            recordShot(shot)
        }
        observeProjectTakes(project.id).first().forEach { take ->
            if (take.shotId == excludedShotId) return@forEach
            recordIfLocal(take.keyframeLocalPath)
        }
        episodes.forEach { episode ->
            episodeSnapshotStore.snapshotsForReferences(project.id, episode.id).forEach { snapshot ->
                snapshot.takes.orEmpty().forEach { recordIfLocal(it.keyframeLocalPath) }
                snapshot.shots.forEach { recordShot(it.toStoryboardShot()) }
            }
        }
        observeCharacters(project.id).first().forEach { character ->
            character.localMediaPaths().forEach(::recordIfLocal)
            recordIfLocal(getCharacterTurnaroundFile(character.id)?.absolutePath)
        }
        observeScenes(project.id).first().forEach { scene ->
            scene.localMediaPaths().forEach(::recordIfLocal)
        }
        characterVariantStores().flatMap { it.variantsForMutation(project.id) }.forEach {
            recordIfLocal(it.localImagePath)
        }
        val styleControls = getProjectStyleControls(project.id)
        recordIfLocal(styleControls.moodboardLocalPath)
        val glossary = getProjectGlossary(project.id)
        recordIfLocal(glossary.introVideoPath)
        recordIfLocal(glossary.outroVideoPath)
        recordIfLocal(findLatestProjectCoverFile(project.id)?.absolutePath)
    }

    allTheaterEpisodesFlow.first().forEach { ep ->
        recordIfLocal(ep.videoUri)
    }

    // JSON backups retain the source media paths so they can be restored later. Keep those
    // assets live even if their project rows have since been removed from Room.
    val backupDir = File(exportsDir, "backups")
    backupDir.listFiles()
        ?.filter { it.isFile && it.extension.equals("json", ignoreCase = true) }
        .orEmpty()
        .forEach { backupFile ->
            runCatching { ProjectBackupManager.importProjectBackup(backupFile) }
                .getOrNull()
                ?.let { backup ->
                    backup.episodes.forEach { recordIfLocal(it.exportedComicPath) }
                    backup.shots.forEach(::recordShot)
                    backup.takes.forEach { recordIfLocal(it.keyframeLocalPath) }
                    backup.characters.forEach { character ->
                        character.localMediaPaths().forEach(::recordIfLocal)
                    }
                    backup.scenes.forEach { scene ->
                        scene.localMediaPaths().forEach(::recordIfLocal)
                    }
                }
        }

    undoRedoManager.referencedShots().forEach(::recordShot)
    return referenced
}

private fun DramaRepository.readPrivateFileFieldWave7(fieldName: String): File? =
    runCatching {
        val field = DramaRepository::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        field.get(this) as? File
    }.getOrNull()

private fun DramaRepository.readPrivateContextFieldWave7(): Context? =
    runCatching {
        val field = DramaRepository::class.java.getDeclaredField("appContext")
        field.isAccessible = true
        field.get(this) as? Context
    }.getOrNull()

internal fun canonicalOrAbsolute(path: String): String {
    val file = File(path.trim())
    return runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
}

private fun isWithinDirectory(file: File, directory: File): Boolean {
    val childPath = canonicalOrAbsolute(file.absolutePath)
    val directoryPath = canonicalOrAbsolute(directory.absolutePath)
    return childPath == directoryPath || childPath.startsWith(directoryPath + File.separator)
}

// Downloads may already have a final .mp4 name while the worker is still writing them.
private fun isRecentMediaFile(file: File): Boolean =
    System.currentTimeMillis() - file.lastModified() < COMPOSER_GAPS_STALE_THRESHOLD_MS

private fun isWave7TempFile(file: File): Boolean =
    file.isFile && (
        file.name.endsWith(".tmp", ignoreCase = true) ||
            file.name.startsWith(".tmp_", ignoreCase = true)
        )

private inline fun <T> runWave7Catching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
