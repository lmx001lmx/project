package com.huangguo.drama.data

import android.content.Context
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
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
    require(!isShotLocked(targetShot.id)) { "已锁定的分镜不支持拆分，请先解锁" }

    val episodeShots = observeEpisodeShots(targetShot.episodeId).first()
        .sortedBy { it.shotIndex }
    val pos = episodeShots.indexOfFirst { it.id == targetShot.id }
    require(pos >= 0) { "指定分镜不在对应剧集列表中" }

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
        localVideoPath = "",
        lipSyncedVideoPath = "",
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
        localVideoPath = "",
        lipSyncedVideoPath = "",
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

    replaceEpisodeShotsAtomically(targetShot.episodeId, renumbered)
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

    val episodeShots = observeEpisodeShots(shotA.episodeId).first()
        .sortedBy { it.shotIndex }
    val idxA = episodeShots.indexOfFirst { it.id == shotA.id }
    val idxB = episodeShots.indexOfFirst { it.id == shotB.id }
    require(idxA >= 0 && idxB >= 0 && abs(idxA - idxB) == 1) {
        "仅支持合并相邻的两个分镜"
    }

    val earlier = if (idxA < idxB) episodeShots[idxA] else episodeShots[idxB]
    val later = if (idxA < idxB) episodeShots[idxB] else episodeShots[idxA]

    val lockedIds = getLockedShotIds()
    require(earlier.id !in lockedIds && later.id !in lockedIds) {
        "已锁定的分镜不支持合并，请先解锁"
    }

    // 迁移后一分镜的审片批注至保留分镜（在删除 later 之前执行）
    val notesToMigrate = getShotReviewNotesForEpisode(earlier.episodeId)
        .filter { it.shotId == later.id }
    for (note in notesToMigrate) {
        val migrated = addShotReviewNote(
            projectId = note.projectId,
            episodeId = note.episodeId,
            shotId = earlier.id,
            tag = note.tag,
            comment = note.comment
        )
        if (note.resolved) {
            toggleShotReviewNoteResolved(migrated.id, true)
        }
        deleteShotReviewNote(note.id)
    }

    val now = System.currentTimeMillis()
    val mergedShot = earlier.copy(
        dialogue = joinMergedText(earlier.dialogue, later.dialogue, separator = " "),
        narration = joinMergedText(earlier.narration, later.narration, separator = " "),
        visualPrompt = joinMergedText(earlier.visualPrompt, later.visualPrompt, separator = "；"),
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
        localVideoPath = "",
        lipSyncedVideoPath = "",
        localAudioPath = "",
        audioDurationMs = 0L,
        errorMessage = "",
        trimStartMs = 0L,
        trimEndMs = 0L,
        updatedAt = now
    )

    // 先通过 deleteShot 清理被合并分镜的 Take 与本地媒体文件，再原子重排剩余分镜
    deleteShot(later.id)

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

    replaceEpisodeShotsAtomically(earlier.episodeId, remaining)
    remaining.first { it.id == earlier.id }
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

    val currentLocked = getLockedShotIds()
    var changedCount = 0
    for (id in cleanIds) {
        val isCurrentlyLocked = id in currentLocked
        if (isCurrentlyLocked != locked) {
            toggleShotLocked(id)
            changedCount++
        }
    }
    return changedCount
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

    val lockedIds = getLockedShotIds()
    return runInRoomTransaction {
        val editableStatuses = setOf(ShotStatus.DRAFT, ShotStatus.COMPLETED, ShotStatus.FAILED)
        val now = System.currentTimeMillis()
        val updates = dao.getEpisodeShots(cleanEpisodeId).mapNotNull { entity ->
            val shot = entity.toDomain()
            if (shot.id !in targetIds || shot.id in lockedIds || shot.status !in editableStatuses ||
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
    val lockedIds = getLockedShotIds()
    return runInRoomTransaction {
        val now = System.currentTimeMillis()
        val updates = dao.getEpisodeShots(cleanEpisodeId)
            .filter { it.id in targetIds && it.id !in lockedIds && it.durationSeconds != clampedDuration }
            .map { it.copy(durationSeconds = clampedDuration, updatedAt = now) }
        if (updates.isNotEmpty()) dao.upsertShots(updates)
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

    val lockedIds = getLockedShotIds()
    val shots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    val deletableIds = shots
        .filter { it.id in targetIds && it.id !in lockedIds }
        .map { it.id }
    if (deletableIds.isEmpty()) return 0

    for (id in deletableIds) {
        deleteShot(id)
    }

    val remaining = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    val now = System.currentTimeMillis()
    val renumbered = remaining.mapIndexed { idx, shot ->
        val expectedIndex = idx + 1
        if (shot.shotIndex == expectedIndex) shot else shot.copy(shotIndex = expectedIndex, updatedAt = now)
    }
    if (renumbered != remaining) {
        replaceEpisodeShotsAtomically(cleanEpisodeId, renumbered)
    }
    return deletableIds.size
}

/**
 * 将已应用对口型的分镜回滚至对口型前的原始视频。
 *
 * 优先查找 `applyLipSyncToShot` 自动备份的 `take_pre_lipsync_*`（或含「对口型前」备注的 Take），
 * 其次查找同分镜的其他历史 Take 与磁盘归档，最后清理 `lipSyncedVideoPath`。
 */
suspend fun DramaRepository.rollbackLipSyncToOriginal(
    shotId: String
): Result<StoryboardShot> = runWave7Catching {
    val cleanShotId = shotId.trim()
    require(cleanShotId.isNotEmpty()) { "分镜 ID 不能为空" }

    val (shot, takes) = findShotAndTakesWave7(cleanShotId)
        ?: error("未找到指定分镜: $cleanShotId")
    require(!isShotLocked(cleanShotId)) { "已锁定的分镜不能回滚对口型，请先解锁" }
    val lipSyncPath = shot.lipSyncedVideoPath.trim()
    require(lipSyncPath.isNotEmpty()) { "当前分镜尚未应用对口型，无需回滚" }

    val lipSyncCanonical = canonicalOrAbsolute(lipSyncPath)

    val preLipSyncTake = takes
        .filter { take ->
            val p = take.localVideoPath.trim()
            p.isNotEmpty() &&
                canonicalOrAbsolute(p) != lipSyncCanonical &&
                isExistingNonEmptyFile(p)
        }
        .sortedWith(
            compareByDescending<ShotTake> {
                it.id.startsWith("take_pre_lipsync_") || it.note.contains("对口型前")
            }.thenByDescending { it.createdAt }
        )
        .firstOrNull()

    val now = System.currentTimeMillis()
    if (preLipSyncTake != null) {
        selectShotTake(shot.id, preLipSyncTake)
        val restored = shot.copy(
            localVideoPath = preLipSyncTake.localVideoPath,
            remoteVideoUrl = preLipSyncTake.remoteVideoUrl.ifBlank { shot.remoteVideoUrl },
            lipSyncedVideoPath = "",
            status = ShotStatus.COMPLETED,
            progressPercent = 100,
            errorMessage = "",
            updatedAt = now
        )
        saveShot(restored)
        return@runWave7Catching restored
    }

    val diskBackup = listShotTakes(shot.id)
        .firstOrNull { rec ->
            val p = rec.filePath.trim()
            p.isNotEmpty() &&
                canonicalOrAbsolute(p) != lipSyncCanonical &&
                isExistingNonEmptyFile(p)
        }

    if (diskBackup != null) {
        val restored = shot.copy(
            localVideoPath = diskBackup.filePath,
            lipSyncedVideoPath = "",
            status = ShotStatus.COMPLETED,
            progressPercent = 100,
            errorMessage = "",
            updatedAt = now
        )
        saveShot(restored)
        return@runWave7Catching restored
    }

    if (shot.localVideoPath.isNotBlank() &&
        canonicalOrAbsolute(shot.localVideoPath) != lipSyncCanonical &&
        isExistingNonEmptyFile(shot.localVideoPath)
    ) {
        val restored = shot.copy(
            lipSyncedVideoPath = "",
            updatedAt = now
        )
        saveShot(restored)
        return@runWave7Catching restored
    }

    error("未找到对口型前的原始视频备份，无法回滚")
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

        fun scanManagedMediaDir(dir: File?) {
            if (dir == null || !dir.exists() || !dir.isDirectory) return
            dir.walkTopDown().forEach { file ->
                if (!file.isFile) return@forEach
                val canonical = canonicalOrAbsolute(file.absolutePath)
                if (!visited.add(canonical)) return@forEach
                val size = file.length().coerceAtLeast(0L)
                if (isWave7TempFile(file)) {
                    tempCount++
                    tempBytes += size
                    orphanPaths += file.absolutePath
                } else if (canonical !in referencedPaths) {
                    orphanMediaCount++
                    orphanMediaBytes += size
                    orphanPaths += file.absolutePath
                }
            }
        }

        scanManagedMediaDir(shotsDir)
        scanManagedMediaDir(keyframesDir)
        scanManagedMediaDir(audioDir)
        scanManagedMediaDir(exportsDir)

        // 侧车根目录仅巡检 .tmp / .tmp_* 临时残留，严禁触碰正式 JSON/JSONL 侧车文件
        sidecarRootDir?.takeIf { it.exists() && it.isDirectory }?.listFiles()?.forEach { file ->
            if (!file.isFile || !isWave7TempFile(file)) return@forEach
            val canonical = canonicalOrAbsolute(file.absolutePath)
            if (!visited.add(canonical)) return@forEach
            val size = file.length().coerceAtLeast(0L)
            tempCount++
            tempBytes += size
            orphanPaths += file.absolutePath
        }

        if (includeCacheDir) {
            fun scanCacheDir(dir: File?) {
                if (dir == null || !dir.exists() || !dir.isDirectory) return
                dir.walkTopDown().forEach { file ->
                    if (!file.isFile) return@forEach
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

    withContext(Dispatchers.IO) {
        var deletedCount = 0
        var freedBytes = 0L
        val failed = ArrayList<String>()

        for (rawPath in report.orphanedFilePaths) {
            currentCoroutineContext().ensureActive()
            val file = File(rawPath)
            if (!file.exists()) continue
            val size = file.length().coerceAtLeast(0L)
            val deleted = runCatching { file.delete() }.getOrDefault(false)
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
    val expiredIds = withContext(Dispatchers.IO) {
        store.listExpiredTrashProjectIds(retentionDays = retentionDays)
    }
    if (expiredIds.isEmpty()) return 0

    var purgedCount = 0
    for (projectId in expiredIds) {
        currentCoroutineContext().ensureActive()
        try {
            deleteProject(projectId)
            withContext(Dispatchers.IO) {
                store.purgeRecord(projectId)
            }
            purgedCount++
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

private suspend fun DramaRepository.findShotAndTakesWave7(
    shotId: String
): Pair<StoryboardShot, List<ShotTake>>? {
    val projects = projectsFlow.first()
    for (project in projects) {
        val shot = observeProjectShots(project.id).first()
            .firstOrNull { it.id == shotId }
        if (shot != null) {
            val takes = observeProjectTakes(project.id).first()
                .filter { it.shotId == shotId }
            return shot to takes
        }
    }
    return null
}

private suspend fun DramaRepository.collectAllReferencedCanonicalPathsWave7(): Set<String> {
    val referenced = HashSet<String>()

    fun recordIfLocal(rawPath: String?) {
        val trimmed = rawPath?.trim().orEmpty()
        if (trimmed.isEmpty()) return
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true)
        ) {
            return
        }
        referenced += canonicalOrAbsolute(trimmed)
    }

    val projects = projectsFlow.first()
    for (project in projects) {
        observeEpisodes(project.id).first().forEach { episode ->
            recordIfLocal(episode.exportedVideoPath)
            recordIfLocal(getEpisodeBgmPath(episode.id))
        }
        observeProjectShots(project.id).first().forEach { shot ->
            recordIfLocal(shot.localVideoPath)
            recordIfLocal(shot.lipSyncedVideoPath)
            recordIfLocal(shot.keyframeLocalPath)
            recordIfLocal(shot.localAudioPath)
            recordIfLocal(shot.firstFrameUrl)
            recordIfLocal(shot.lastFrameUrl)
        }
        observeProjectTakes(project.id).first().forEach { take ->
            recordIfLocal(take.localVideoPath)
        }
        observeCharacters(project.id).first().forEach { character ->
            recordIfLocal(character.referenceImageUrl)
            recordIfLocal(character.voiceReferencePath)
            recordIfLocal(getCharacterTurnaroundFile(character.id)?.absolutePath)
        }
        observeScenes(project.id).first().forEach { scene ->
            recordIfLocal(scene.localImagePath)
            recordIfLocal(scene.referenceImageUrl)
        }
        val styleControls = getProjectStyleControls(project.id)
        recordIfLocal(styleControls.moodboardLocalPath)
        val glossary = getProjectGlossary(project.id)
        recordIfLocal(glossary.introVideoPath)
        recordIfLocal(glossary.outroVideoPath)
        recordIfLocal(findLatestProjectCoverFile(project.id)?.absolutePath)
    }

    runWave7Catching { allTheaterEpisodesFlow.first() }.getOrDefault(emptyList()).forEach { ep ->
        recordIfLocal(ep.videoUri)
    }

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

private fun canonicalOrAbsolute(path: String): String {
    val file = File(path.trim())
    return runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
}

private fun isExistingNonEmptyFile(path: String): Boolean {
    val file = File(path.trim())
    return file.exists() && file.isFile && file.length() > 0L
}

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
