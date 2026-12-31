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

@Serializable
internal data class DeletionCleanup(
    val projectId: String,
    val episodes: List<String>,
    val shots: List<String>,
    val paths: Set<String>,
    val wholeProject: Boolean = false,
    val characters: List<String> = emptyList(),
    val priorArcs: com.huangguo.drama.data.local.ProjectArcConfig? = null,
    val priorContinuity: String? = null,
    val deletedNumbers: Set<Int> = emptySet()
)

// Write ahead of the Room commit. Recovery checks that the deletion actually committed
// before touching any files (including after process death during the transaction).
internal suspend fun DramaRepository.journalDeletion(task: DeletionCleanup): File = withContext(Dispatchers.IO) {
    atomicWriteText(File(deletionQueue, "${UUID.randomUUID()}.json"), repoJson.encodeToString(task))
}

// Chapter sidecars live outside Room. If Room rolls back after the sidecars were
// shifted, replay their before-images only when the expected shift is still visible.
internal suspend fun DramaRepository.prepareChapterDeletion(task: DeletionCleanup) {
    val id = task.projectId
    val numbers = dao.getEpisodeSummaries(id).filter { it.id in task.episodes }.mapTo(hashSetOf()) { it.episodeNumber }
    val entries = continuityStateStore.entriesForArchive(id)
    journalDeletion(task.copy(priorArcs = projectArcStore().getArcConfig(id),
        priorContinuity = ContinuityStateStore.encodePayloadJson(id, entries), deletedNumbers = numbers))
    syncArcsAfterDeletion(id, task.episodes)
}

private suspend fun DramaRepository.rollbackChapterDeletion(task: DeletionCleanup) {
    val arcs = task.priorArcs ?: return
    if (task.episodes.any { dao.getEpisode(it)?.projectId != task.projectId }) return
    val shifted = arcs.arcs.map { arc -> arc.copy(episodeIds = arc.episodeIds - task.episodes.toSet()) }
    val store = projectArcStore()
    if (shifted != arcs.arcs && store.getArcConfig(task.projectId).arcs == shifted) store.saveArcConfig(arcs)
    val previous = ContinuityStateStore.parseArchiveEntries(requireNotNull(task.priorContinuity), task.projectId)
    val current = continuityStateStore.entriesForArchive(task.projectId).associateBy { it.id }
    val restore = previous.filter {
        val after = remapContinuity(it, deleted = task.deletedNumbers)
        after != it && current[it.id] == after
    }
    if (restore.isNotEmpty()) continuityStateStore.upsertEntriesBatch(restore)
}

internal suspend fun DramaRepository.deleteChaptersAtomically(block: suspend () -> Unit) {
    try {
        runInRoomTransaction(block)
    } catch (failure: Throwable) {
        retryDeletionCleanup()
        throw failure
    }
}

internal suspend fun DramaRepository.retryDeletionCleanupCoreImpl() = withContext(NonCancellable + Dispatchers.IO) {
    cleanupMutex.withLock {
        val files = deletionQueue.listFiles { file -> file.extension == "json" && !file.name.startsWith(".") }
        var pending = files == null && deletionQueue.exists()
        for (file in files.orEmpty()) {
            try {
                val task = repoJson.decodeFromString<DeletionCleanup>(file.readText())
                val committed = runInRoomTransaction {
                    (!task.wholeProject || dao.getProject(task.projectId) == null) &&
                        task.episodes.none { dao.getEpisode(it) != null } && task.shots.none { dao.getShot(it) != null }
                }
                if (committed) finishDeletion(task) else rollbackChapterDeletion(task)
                check(file.delete() || !file.exists())
            } catch (e: Exception) {
                pending = true
            }
        }
        cleanupPending.value = pending
    }
}

private suspend fun DramaRepository.finishDeletion(task: DeletionCleanup) {
    val projectId = task.projectId
    val comicStores = if (task.wholeProject) {
        listOf(sidecarRootDir, primarySidecarStoreDir()).distinctBy { it.canonicalPath }.map(::ComicBookStore)
    } else emptyList()
    comicStores.forEach { it.detachDeletedProject(projectId) }
    // A damaged surviving comic keeps this journal pending until its references can be verified.
    // Exclude the permanently deleted project's own bible/self-references so its exclusive media can be reclaimed.
    val retained = collectAllReferencedCanonicalPathsWave7(
        excludedProjectId = if (task.wholeProject) projectId else null
    )
    comicStores.forEach { it.purgeDeletedMedia(projectId, retained) }
    if (task.wholeProject) {
        listOf(sidecarRootDir, primarySidecarStoreDir()).distinctBy { it.canonicalPath }.forEach { root ->
            com.huangguo.drama.comic.ComicBibleStore(root).deleteBible(projectId)
        }
    }
    fun remove(file: File) {
        if (file.canonicalPath in retained) return
        check(!file.exists() || file.delete()) { "清理失败：${file.name}" }
    }
    task.paths.filter { File(it).isAbsolute }.forEach { remove(File(it)) }
    if (task.wholeProject) {
        sidecarRootDir.portableAssetDirectories().forEach { dir ->
            val owner = File(dir, PORTABLE_OWNER_FILE)
            if (!owner.isFile || owner.readText() != projectId) return@forEach
            // Includes extracted staging copies, replaced assets and snapshot-only media.
            val prefix = dir.canonicalPath + File.separator
            dir.walkBottomUp().onFail { _, error -> throw error }.forEach { file ->
                if (file != dir && file != owner && file.canonicalPath.startsWith(prefix)) {
                    if (file.isFile) remove(file) else if (file.isDirectory) file.delete()
                }
            }
            remove(owner)
            if (retained.none { it.startsWith(prefix) }) check(dir.delete() || !dir.exists())
        }
    }
    deleteShotImageInputs(projectId, task.shots, task.wholeProject)
    removeShotMixes(task.shots)
    removeLockedShotIds(task.shots.toSet())
    cleanupEpisodeBgmAssets(task.episodes, retained)
    task.episodes.forEach { id ->
        shotReviewNoteStore.deleteNotesForEpisode(id)
        episodeSnapshotStore.deleteSnapshotsForEpisode(id)
        removeLastActiveEpisodeIfMatches(projectId, id)
        episodeShotMutationLocks.remove(id)
    }
    if (!task.wholeProject) {
        shotReviewNoteStore.deleteNotesForShots(task.shots.toSet())
        removeDeletedShotVariantBindings(projectId, task.shots.toSet())
        return
    }
    purgeDeletedCharacterVariants(projectId)
    shotReviewNoteStore.deleteNotesForProject(projectId)
    episodeSnapshotStore.deleteSnapshotsForProject(projectId)
    deleteProjectStyleControls(projectId)
    // A storage failure must keep the deletion journal pending, not orphan paid drafts.
    listOfNotNull(primarySidecarStoreDir(), sidecarRootDir, appContext?.cacheDir)
        .distinctBy { it.canonicalPath }.forEach { root ->
            scriptGenerator.clearCheckpointsForProject(root, projectId)
        }
    task.characters.forEach { id ->
        remove(turnaroundFileFor(id))
        deleteCharacterVoiceSpeed(id)
    }
    removeLastActiveEpisodeForProject(projectId)
    glossaryMutex.withLock {
        remove(glossaryFile(projectId))
        remove(File(sidecarRootDir, "glossary_${sanitizeToken(projectId, "proj")}.json"))
    }
    listOfNotNull(sidecarRootDir, appContext?.filesDir).distinctBy { it.canonicalPath }.forEach { root ->
        val report = ProjectSidecarRegistry.purgeProjectSidecars(root, projectId, task.shots)
        check(!report.hasErrors) { report.errors.joinToString() }
    }
    continuityCandidateDirs().forEach { dir ->
        listOf(ContinuityStateStore.toSafeProjectId(projectId), sanitizeToken(projectId, "proj")).distinct().forEach {
            remove(File(dir, "continuity_$it.json"))
        }
    }
    continuityV2Store.deleteSnapshot(projectId)
    exportsDir.listFiles()?.filter { it.isFile && it.name.startsWith("longfilm_${projectId}_") }?.forEach(::remove)
}

internal suspend fun DramaRepository.deleteProjectCoreImpl(projectId: String) = trashLock(projectId).withLock {
    deleteProjectUnderTrashLock(projectId)
}

internal suspend fun DramaRepository.deleteProjectUnderTrashLockCoreImpl(projectId: String) {
    if (projectId.isBlank()) return
    val projectEpisodes = dao.getProjectEpisodes(projectId)
    val projectShots = dao.getProjectShots(projectId)
    val projectScenes = dao.getScenes(projectId)
    val projectCharacters = dao.getCharacters(projectId)

    val pathsToDelete = buildSet {
        projectShots.forEach { addAll(it.toDomain().localMediaPaths()) }
        projectScenes.forEach { addAll(it.toDomain().localMediaPaths()) }
        projectCharacters.forEach { addAll(it.toDomain().localMediaPaths()) }
        projectEpisodes.forEach { ep ->
            if (ep.exportedComicPath.isNotBlank()) add(ep.exportedComicPath)
        }
    }

    // Physical removal is journalled. Verify surviving references after commit, excluding self-references.
    runInRoomTransaction {
        check(dao.getProjectEpisodes(projectId) == projectEpisodes && dao.getProjectShots(projectId) == projectShots &&
            dao.getCharacters(projectId) == projectCharacters &&
            dao.getScenes(projectId) == projectScenes) { "删除期间项目内容已变更，请重试" }
        journalDeletion(DeletionCleanup(projectId, projectEpisodes.map { it.id }, projectShots.map { it.id },
            pathsToDelete, true, projectCharacters.map { it.id }))
        dao.deleteProjectCascade(projectId)
    }
    projectEpisodes.forEach { undoRedoManager.clearEpisode(it.id) }
    assetPreviews.remove(projectId)
    retryDeletionCleanup()
}

internal suspend fun DramaRepository.renumberAfterDeletion(projectId: String) {
    dao.getEpisodeSummaries(projectId).forEachIndexed { index, item ->
        if (item.episodeNumber != index + 1) check(dao.renumberEpisode(projectId, item.id, index + 1) == 1)
    }
}

internal suspend fun DramaRepository.deleteEpisodeCoreImpl(episodeId: String) {
    if (episodeId.isBlank()) return
    val initialEpisode = dao.getEpisode(episodeId) ?: return
    trashLock(initialEpisode.projectId).withLock {
        episodeShotMutationLock(episodeId).withLock {
            val episode = dao.getEpisode(episodeId) ?: return@withLock
            val episodeShots = dao.getEpisodeShots(episodeId)
            deleteEpisodeWithPrefetched(
                episodeId = episodeId,
                projectId = episode.projectId,
                exportedComicPath = episode.exportedComicPath,
                episodeShots = episodeShots
            )
        }
    }
}

private suspend fun DramaRepository.deleteEpisodeWithPrefetched(
    episodeId: String,
    projectId: String,
    exportedComicPath: String,
    episodeShots: List<StoryboardShotEntity>
) {
    val pathsToDelete = buildSet {
        if (exportedComicPath.isNotBlank()) add(exportedComicPath)
        episodeShots.forEach { addAll(it.toDomain().localMediaPaths()) }
    }

    deleteChaptersAtomically {
        check(dao.getEpisode(episodeId)?.projectId == projectId &&
            dao.getEpisode(episodeId)?.exportedComicPath == exportedComicPath &&
            dao.getEpisodeShots(episodeId).sortedBy { it.shotIndex } == episodeShots.sortedBy { it.shotIndex }) { "删除期间章节已变更，请重试" }
        episodeShots.forEach { requireShotEditable(it.toDomain()) }
        prepareChapterDeletion(DeletionCleanup(projectId, listOf(episodeId), episodeShots.map { it.id }, pathsToDelete))
        dao.deleteEpisodeCascade(episodeId)
        renumberAfterDeletion(projectId)
    }
    undoRedoManager.clearEpisode(episodeId)
    retryDeletionCleanup()
}

internal suspend fun DramaRepository.saveCharacterCoreImpl(character: CharacterAsset) {
    runInRoomTransaction {
        val previous = dao.getCharacter(character.id)
        require(previous == null || previous.projectId == character.projectId) { "角色不属于当前项目" }
        dao.upsertCharacter(character.toEntity())
        if (previous != null && (previous.name != character.name || previous.accentColor != character.accentColor)) {
            dao.invalidateProjectExports(character.projectId)
        }
    }
}

internal suspend fun DramaRepository.deleteCharacterCoreImpl(characterId: String) {
    if (characterId.isBlank()) return
    val projectId = dao.getCharacter(characterId)?.projectId ?: return
    val character = withCharacterRemoval(projectId, characterId, null) {
        val current = dao.getCharacter(characterId) ?: return@withCharacterRemoval null
        check(current.projectId == projectId) { "角色归属已变更" }
        rewriteCharacterBindings(current.projectId, characterId, null)
        dao.deleteCharacter(characterId)
        current.toDomain()
    } ?: return
    cleanupDeletedCharacter(character, collectAllReferencedCanonicalPathsWave7())
}

internal suspend fun DramaRepository.cleanupDeletedCharacterCoreImpl(character: CharacterAsset, retained: Set<String>) {
    deleteCharacterVoiceSpeed(character.id)
    withContext(Dispatchers.IO) {
        val paths = setOf(character.referenceImageUrl, turnaroundFileFor(character.id).absolutePath)
        paths.filter { it.startsWith("/") && canonicalOrAbsolute(it) !in retained }.forEach { path ->
            runCatching { File(path).delete() }
        }
    }
}

internal suspend fun DramaRepository.updateCharacterOutfitStateCoreImpl(
    projectId: String,
    characterId: String,
    outfitState: String
): CharacterAsset? = runInRoomTransaction {
    val character = dao.getCharacters(projectId)
        .firstOrNull { it.id == characterId }
        ?.toDomain()
        ?: return@runInRoomTransaction null
    val updated = character.copy(outfitState = outfitState.trim())
    dao.upsertCharacter(updated.toEntity())
    updated
}

internal suspend fun DramaRepository.bindCharacterVoiceReferenceCoreImpl(
    projectId: String,
    characterId: String,
    localAudioFile: File
): Result<CharacterAsset> =
    bindCharacterVoiceReferenceImpl(projectId, characterId, localAudioFile)

internal suspend fun DramaRepository.bindCharacterReferenceImageCoreImpl(
    projectId: String,
    characterId: String,
    localImageFile: File
): Result<CharacterAsset> =
    bindCharacterReferenceImageImpl(projectId, characterId, localImageFile)

internal suspend fun DramaRepository.bindSceneReferenceImageCoreImpl(
    projectId: String,
    sceneId: String,
    localImageFile: File
): Result<SceneAsset> =
    bindSceneReferenceImageImpl(projectId, sceneId, localImageFile)

internal suspend fun DramaRepository.saveSceneCoreImpl(scene: SceneAsset) {
    runInRoomTransaction {
        val previous = dao.getScene(scene.id)
        require(previous == null || previous.projectId == scene.projectId) { "场景不属于当前项目" }
        dao.upsertScene(scene.toEntity())
    }
}

internal suspend fun DramaRepository.deleteSceneCoreImpl(sceneId: String) {
    if (sceneId.isBlank()) return
    val projectId = dao.getScene(sceneId)?.projectId ?: return
    trashLock(projectId).withLock {
        val scene = runInRoomTransaction {
            val current = dao.getScene(sceneId) ?: return@runInRoomTransaction null
            check(current.projectId == projectId) { "场景归属已变更" }
            val affected = dao.getProjectShots(current.projectId).filter { it.sceneId == sceneId }
            val now = System.currentTimeMillis()
            if (affected.isNotEmpty()) dao.upsertShots(affected.map { entity ->
                val shot = entity.toDomain()
                requireShotEditable(shot)
                shot.copy(sceneId = "", updatedAt = now).invalidateChangedMedia(shot).toEntity()
            })
            affected.map { it.episodeId }.distinct().forEach { dao.invalidateEpisodeExport(it) }
            dao.deleteScene(sceneId)
            current
        } ?: return@withLock
        val localPath = scene.localImagePath
        if (localPath.isNotBlank() && canonicalOrAbsolute(localPath) !in collectAllReferencedCanonicalPathsWave7()) {
            withContext(Dispatchers.IO) {
                runCatching { File(localPath).delete() }
            }
        }
    }
}

internal suspend fun DramaRepository.saveShotCoreImpl(shot: StoryboardShot): Unit = runInRoomTransaction {
    requireProductionAllowed(shot.projectId)
    val current = dao.getShot(shot.id)?.toDomain()
    if (current != null) {
        require(current.projectId == shot.projectId && current.episodeId == shot.episodeId) { "分镜归属冲突" }
        requireShotEditable(current)
    } else {
        check(!isShotLocked(shot.id)) { "分镜已锁定" }
    }
    val updated = shot.copy(updatedAt = System.currentTimeMillis())
    val saved = if (current == null) updated else updated.invalidateChangedMedia(current)
    dao.upsertShot(saved.toEntity())
    if (current == null || saved != updated) dao.invalidateEpisodeExport(shot.episodeId)
}

/** Append a draft without ever turning an edit of a deleted row into a create. */
internal suspend fun DramaRepository.createStoryboardShotCoreImpl(draft: StoryboardShot): Result<StoryboardShot> = runSuspendCatching {
    requireProductionAllowed(draft.projectId)
    runInRoomTransaction {
        require(draft.id.isNotBlank() && draft.episodeId.isNotBlank() && draft.projectId.isNotBlank()) { "分镜归属不能为空" }
        val episode = dao.getEpisode(draft.episodeId) ?: error("章节已删除")
        require(episode.projectId == draft.projectId && dao.getProject(draft.projectId) != null) { "章节不属于当前项目" }
        check(dao.getShot(draft.id) == null) { "分镜已创建，请刷新后重试" }
        requireShotEditable(draft)
        val lastIndex = dao.getEpisodeShots(episode.id).maxOfOrNull { it.shotIndex } ?: 0
        val created = draft.copy(
            shotIndex = Math.addExact(lastIndex.coerceAtLeast(0), 1),
            status = ShotStatus.DRAFT, progressPercent = 0, errorMessage = "",
            remoteTaskId = "", remotePollEndpoint = "", keyframeLocalPath = "",
            updatedAt = System.currentTimeMillis()
        )
        dao.insertImportedShots(listOf(created.toEntity()))
        dao.invalidateEpisodeExport(episode.id)
        created
    }
}

internal suspend fun <T> DramaRepository.captureShotEditCoreImpl(
    episodeId: String, edit: suspend () -> T
): Triple<List<StoryboardShot>, T, List<StoryboardShot>> = runInRoomTransaction {
    val before = dao.getEpisodeShots(episodeId).map { it.toDomain() }
    val result = edit()
    Triple(before, result, dao.getEpisodeShots(episodeId).map { it.toDomain() })
}

internal suspend fun DramaRepository.saveDialogEditCoreImpl(base: StoryboardShot, edited: StoryboardShot): StoryboardShot = runInRoomTransaction {
    requireProductionAllowed(base.projectId)
    val current = dao.getShot(base.id)?.toDomain() ?: error("分镜已删除，未保存更改")
    val merged = current.mergeDialogChanges(base, edited)
    checkNotNull(saveShotEditableFields(merged)) { "分镜归属已变化，请重新打开" }
}

/**
 * 编辑类提交（编辑弹窗、预设套用、Agent 改写）专用：按字段合并，不再整行覆盖。
 *
 * 提交对象通常是打开界面时的旧快照；整行 `upsert` 会把期间后台任务写入的
 * 媒体路径、任务状态与分镜顺序全部回退。仅当版本一致时接受关键帧修改，
 * 画面内容变化时清除过期关键帧并重置生成状态。分镜已删除或归属变化时跳过写入。
 *
 * @return 合并后的分镜；分镜不存在时返回 `null`。
 */
internal suspend fun DramaRepository.saveShotEditableFieldsCoreImpl(shot: StoryboardShot): StoryboardShot? = runInRoomTransaction {
    requireProductionAllowed(shot.projectId)
    val current = dao.getShot(shot.id)?.toDomain() ?: return@runInRoomTransaction null
    if (current.episodeId != shot.episodeId || current.projectId != shot.projectId) return@runInRoomTransaction null
    val sameVersion = current.updatedAt == shot.updatedAt
    val canChangeProvider = sameVersion && current.status in setOf(ShotStatus.DRAFT, ShotStatus.COMPLETED, ShotStatus.FAILED)
    val merged = current.copy(
        scale = shot.scale,
        characterIds = shot.characterIds,
        visualPrompt = shot.visualPrompt,
        dialogue = shot.dialogue,
        narration = shot.narration,
        emotionMood = shot.emotionMood,
        sceneId = shot.sceneId,
        providerId = if (canChangeProvider) shot.providerId else current.providerId,
        modelName = if (sameVersion && shot.keyframeLocalPath != current.keyframeLocalPath) "" else current.modelName,
        keyframeLocalPath = if (sameVersion) shot.keyframeLocalPath else current.keyframeLocalPath,
        updatedAt = System.currentTimeMillis()
    )
    if (merged.copy(updatedAt = current.updatedAt) == current) return@runInRoomTransaction current
    requireShotEditable(current)
    val saved = merged.invalidateChangedMedia(current)
    dao.upsertShot(saved.toEntity())
    if (saved.copy(updatedAt = current.updatedAt) != current) dao.invalidateEpisodeExport(current.episodeId)
    saved
}

internal suspend fun DramaRepository.updateEpisodeBgmPathCoreImpl(episodeId: String, bgmPath: String): Episode? {
    if (episodeId.isBlank()) return null
    val updatedEpisode = runInRoomTransaction {
        val episode = dao.getEpisode(episodeId) ?: return@runInRoomTransaction null
        dao.invalidateEpisodeExport(episode.id)
        dao.getEpisode(episode.id)?.toDomain()
    } ?: return null
    withContext(Dispatchers.IO) {
        val safeId = sanitizeEpisodeBgmId(episodeId)
        atomicWriteText(File(episodeBgmDir, "$safeId.path"), bgmPath.trim())
    }
    return updatedEpisode
}

internal suspend fun DramaRepository.getEpisodeBgmPathCoreImpl(episodeId: String): String = withContext(Dispatchers.IO) {
    if (episodeId.isBlank()) return@withContext ""
    try {
        val safeId = sanitizeEpisodeBgmId(episodeId)
        val path = File(episodeBgmDir, "$safeId.path").takeIf { it.isFile }?.readText()?.trim().orEmpty()
        path.takeIf { candidate ->
            val file = File(candidate)
            file.isFile && file.length() > 0L
        }.orEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        ""
    }
}

/**
 * 级联清理章节级 BGM 资产：删除 `episode_bgm` sidecar、本地导入的 `bgm_<episodeId>_*`
 * 以及 `exports/bgm_<episodeId>_*` 内置情绪 BGM，避免删除章节后残留孤儿音频。
 */
internal suspend fun DramaRepository.removeShotMixes(ids: Collection<String>) = withContext(Dispatchers.IO) {
}

internal suspend fun DramaRepository.cleanupEpisodeBgmAssetsCoreImpl(episodeIds: Collection<String>, retained: Set<String> = emptySet()) {
    if (episodeIds.isEmpty()) return
    withContext(Dispatchers.IO) {
        val candidateDirs = listOf(episodeBgmDir, exportsDir)
        episodeIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { episodeId ->
            val safeId = sanitizeEpisodeBgmId(episodeId)
            val sidecar = File(episodeBgmDir, "$safeId.path")
            runCatching {
                if (sidecar.isFile) {
                    val referenced = sidecar.readText().trim()
                    if (referenced.isNotBlank()) {
                        val file = File(referenced)
                        val insideManagedDir = candidateDirs.any { it.canonicalFile == file.canonicalFile.parentFile }
                        if (insideManagedDir && file.isFile && file.canonicalPath !in retained && isEpisodeOwnedBgmFile(file.name, episodeId, safeId)) {
                            file.delete()
                        }
                    }
                }
            }
            runCatching { if (sidecar.exists()) sidecar.delete() }

            candidateDirs.forEach { dir ->
                runCatching {
                    dir.listFiles()?.forEach { file ->
                        if (file.isFile && file.canonicalPath !in retained && isEpisodeOwnedBgmFile(file.name, episodeId, safeId)) {
                            file.delete()
                        }
                    }
                }
            }
        }
    }
}

private fun DramaRepository.isEpisodeOwnedBgmFile(fileName: String, episodeId: String, safeId: String): Boolean {
    if (!fileName.startsWith("bgm_")) return false
    val prefixes = listOf("bgm_${episodeId}_", "bgm_${safeId}_").distinct()
    return prefixes.any { prefix ->
        if (!fileName.startsWith(prefix)) return@any false
        val remainder = fileName.removePrefix(prefix)
        val stem = remainder.substringBeforeLast('.', remainder)
        // 仅删除归属明确的文件：章节 ID 后的后缀（时间戳 / 情绪预设 ID）不得再含下划线，
        // 避免 "ep_1" 误删 "ep_1_2" 的资产。
        stem.isNotEmpty() && !stem.contains('_')
    }
}

internal fun DramaRepository.sanitizeEpisodeBgmIdCoreImpl(episodeId: String): String =
    episodeId.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")

internal suspend fun DramaRepository.updateEpisodeNovelSourceCoreImpl(
    episodeId: String,
    title: String,
    sourceNovelText: String
): Episode? {
    if (episodeId.isBlank()) return null
    val cleanTitle = title.trim()
    if (cleanTitle.isEmpty() || sourceNovelText.isBlank()) return null
    val expected = dao.getEpisode(episodeId) ?: return null
    return runInRoomTransaction {
        val current = dao.getEpisode(episodeId) ?: return@runInRoomTransaction null
        check(current.title == expected.title && current.sourceNovelText == expected.sourceNovelText &&
            current.projectId == expected.projectId) { "原著已被修改，请刷新后重新校对" }
        val updated = current.copy(title = cleanTitle, sourceNovelText = sourceNovelText)
        if (updated != current) {
            dao.upsertEpisode(updated)
            dao.invalidateEpisodeExport(episodeId)
        }
        dao.getEpisode(episodeId)?.toDomain()
    }
}

internal suspend fun DramaRepository.splitEpisodeInHalfCoreImpl(episodeId: String): Result<Pair<Episode, Episode>> =
    splitEpisodeInHalfImpl(episodeId)

internal suspend fun DramaRepository.mergeEpisodeWithNextCoreImpl(episodeId: String): Result<Episode> =
    mergeEpisodeWithNextImpl(episodeId)

internal suspend fun DramaRepository.mergeCharactersCoreImpl(
    projectId: String,
    sourceCharacterId: String,
    targetCharacterId: String
): Result<CharacterAsset> =
    mergeCharactersImpl(projectId, sourceCharacterId, targetCharacterId)

internal suspend fun DramaRepository.autoAssignCharacterVoicesCoreImpl(projectId: String): Result<Int> =
    Result.success(0)

internal fun DramaRepository.readLockedShotIdsFromDisk(): Result<Set<String>> {
    if (!lockedShotsFile.exists() || !lockedShotsFile.isFile) return Result.success(emptySet())
    return runCatching {
        val raw = lockedShotsFile.readText(Charsets.UTF_8).trim()
        if (raw.isEmpty()) {
            emptySet()
        } else {
            repoJson.decodeFromString<List<String>>(raw)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }
    }
}

internal fun DramaRepository.getLockedShotIdsCoreImpl(): Set<String> {
    cachedLockedShotIds?.let { return it }
    return synchronized(lockedShotsReadLock) {
        cachedLockedShotIds ?: readLockedShotIdsFromDisk().getOrElse { err ->
            throw IllegalStateException("分镜锁定状态文件不可读或已损坏，已拒绝降级解锁", err)
        }.also { loaded ->
            cachedLockedShotIds = loaded
        }
    }
}

internal fun DramaRepository.isShotLockedCoreImpl(shotId: String): Boolean {
    val cleanId = shotId.trim()
    if (cleanId.isEmpty()) return false
    return cleanId in getLockedShotIds()
}

internal fun DramaRepository.persistLockedShotIdsCoreImpl(ids: Set<String>) {
    val snapshot = ids.toSet()
    atomicWriteText(lockedShotsFile, repoJson.encodeToString(snapshot.sorted()))
    synchronized(lockedShotsReadLock) { cachedLockedShotIds = snapshot }
}

internal suspend fun DramaRepository.toggleShotLockedCoreImpl(shotId: String): Boolean {
    val cleanId = shotId.trim()
    require(cleanId.isNotEmpty()) { "分镜 ID 不能为空" }
    return changeShotLocks { current ->
        if (current.remove(cleanId)) return@changeShotLocks false
        dao.getShot(cleanId)?.let { requireNoActiveShotWork(it.toDomain()) }
        current.add(cleanId)
    }
}

// Serialize lock changes with Room writers, including nested edits which already hold
// lockedShotsMutex. Writers only read the lock snapshot; they never re-enter the mutex.
internal suspend fun <T> DramaRepository.changeShotLocksCoreImpl(change: suspend (MutableSet<String>) -> T): T = lockedShotsMutex.withLock {
    var toPersist: Set<String>? = null
    val result = runInRoomTransaction {
        val original = cachedLockedShotIds ?: readLockedShotIdsFromDisk().getOrThrow().also { loaded ->
            synchronized(lockedShotsReadLock) { cachedLockedShotIds = loaded }
        }
        val current = original.toMutableSet()
        val changed = change(current)
        if (current != original) {
            toPersist = current.toSet()
        }
        changed
    }
    toPersist?.let { updated -> withContext(Dispatchers.IO) { persistLockedShotIds(updated) } }
    result
}

internal suspend fun DramaRepository.insertStoryboardShotCoreImpl(
    episodeId: String,
    afterShotNumber: Int? = null,
    narration: String = "",
    dialogue: String = "",
    visualPrompt: String = ""
): Result<StoryboardShot> = runSuspendCatching {
    val cleanEpisodeId = episodeId.trim()
    require(cleanEpisodeId.isNotEmpty()) { "章节 ID 不能为空" }
    var insertedShot: StoryboardShot? = null
    episodeShotMutationLock(cleanEpisodeId).withLock {
        runInRoomTransaction {
            val episode = dao.getEpisode(cleanEpisodeId)?.toDomain() ?: error("章节不存在")
            val project = dao.getProject(episode.projectId)?.toDomain()
            val existingShots = dao.getEpisodeShots(cleanEpisodeId)
                .map { it.toDomain() }
                .sortedBy { it.shotIndex }

            val insertPos = when {
                afterShotNumber == null -> existingShots.size
                afterShotNumber <= 0 -> 0
                else -> {
                    val lastIdx = existingShots.indexOfLast { it.shotIndex <= afterShotNumber }
                    if (lastIdx >= 0) (lastIdx + 1).coerceAtMost(existingShots.size) else existingShots.size
                }
            }

            val now = System.currentTimeMillis()
            val newShotId = "shot_${UUID.randomUUID().toString().replace("-", "").take(10)}"
            val newShot = StoryboardShot(
                id = newShotId,
                episodeId = episode.id,
                projectId = episode.projectId,
                shotIndex = insertPos + 1,
                visualPrompt = visualPrompt.trim(),
                dialogue = dialogue.trim(),
                narration = narration.trim(),
                status = ShotStatus.DRAFT,
                updatedAt = now
            )

            val merged = existingShots.toMutableList().apply {
                add(insertPos, newShot)
            }
            val changed = merged.mapIndexedNotNull { idx, shot ->
                val targetIndex = idx + 1
                if (shot.shotIndex == targetIndex && shot.id != newShotId) {
                    null
                } else {
                    shot.copy(shotIndex = targetIndex, updatedAt = now)
                }
            }
            changed.forEach { requireShotEditable(it) }
            check(dao.getShot(newShotId) == null) { "分镜 ID 已存在，请重试" }
            dao.upsertShots(changed.map { it.toEntity() })
            dao.invalidateEpisodeExport(cleanEpisodeId)
            insertedShot = newShot
        }
    }
    checkNotNull(insertedShot) { "分镜插入失败" }
}

internal suspend fun DramaRepository.updateShotAssetBindingsCoreImpl(
    shotId: String,
    characterIds: List<String>,
    sceneId: String
): StoryboardShot? = runInRoomTransaction {
    if (shotId.isBlank()) return@runInRoomTransaction null
    val shot = dao.getShot(shotId)?.toDomain() ?: return@runInRoomTransaction null
    val cleanCharIds = characterIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    val updated = shot.copy(
        characterIds = cleanCharIds,
        sceneId = sceneId.trim(),
        updatedAt = System.currentTimeMillis()
    )
    saveShotEditableFields(updated)
}

internal suspend fun DramaRepository.reorderShotCoreImpl(episodeId: String, shotId: String, moveUp: Boolean,
    onCommitted: (StoryboardEditStep) -> Unit = {}): Boolean {
    val cleanEpisodeId = episodeId.trim()
    if (cleanEpisodeId.isEmpty() || shotId.isBlank()) return false
    val edit = episodeShotMutationLock(cleanEpisodeId).withLock {
        runInRoomTransaction {
            val shots = dao.getEpisodeShots(cleanEpisodeId).sortedBy { it.shotIndex }
            val idx = shots.indexOfFirst { it.id == shotId }
            if (idx < 0) return@runInRoomTransaction null
            val targetIdx = if (moveUp) idx - 1 else idx + 1
            if (targetIdx !in shots.indices) return@runInRoomTransaction null
            val current = shots[idx]
            val target = shots[targetIdx]
            requireShotEditable(current.toDomain())
            requireShotEditable(target.toDomain())
            val now = System.currentTimeMillis()
            val updatedCurrent = current.copy(shotIndex = target.shotIndex, updatedAt = now)
            val updatedTarget = target.copy(shotIndex = current.shotIndex, updatedAt = now)
            dao.upsertShots(listOf(updatedCurrent, updatedTarget))
            dao.invalidateEpisodeExport(cleanEpisodeId)
            StoryboardEditStep(if (moveUp) "上移分镜" else "下移分镜", shots.map { it.toDomain() },
                dao.getEpisodeShots(cleanEpisodeId).map { it.toDomain() })
        }
    } ?: return false
    onCommitted(edit)
    return true
}

internal suspend fun DramaRepository.deleteShotCoreImpl(shotId: String) {
    if (shotId.isBlank()) return
    val episodeId = dao.getShot(shotId)?.episodeId ?: return
    deleteEpisodeShotsAndMedia(episodeId, setOf(shotId), renumber = false)
}

internal suspend fun DramaRepository.deleteEpisodeShotsAndMediaCoreImpl(episodeId: String, ids: Set<String>, renumber: Boolean): Int =
    episodeShotMutationLock(episodeId).withLock {
        val deleted = runInRoomTransaction {
            val rows = dao.getEpisodeShots(episodeId)
            val locked = getLockedShotIds()
            val removed = rows.filter { row ->
                if (row.id !in ids) return@filter false
                if (!renumber) requireShotEditable(row.toDomain())
                row.id !in locked && !row.toDomain().hasActiveShotWork()
            }
            val deleted = removed.mapTo(hashSetOf()) { it.id }
            if (deleted.isEmpty()) return@runInRoomTransaction deleted
            val candidates = removed.map { it.keyframeLocalPath }
            journalDeletion(DeletionCleanup(removed.first().projectId, emptyList(), deleted.toList(),
                candidates.filter { it.isNotBlank() }.toSet()))
            deleted.forEach { dao.deleteShotCascade(it) }
            if (renumber) {
                val now = System.currentTimeMillis()
                var nextIndex = 1
                val changed = rows.filterNot { it.id in deleted }.mapNotNull { row ->
                    // Leave gaps before a running task rather than changing its persisted input.
                    if (row.toDomain().hasActiveShotWork()) nextIndex = maxOf(nextIndex, row.shotIndex)
                    val index = nextIndex++
                    if (row.shotIndex == index) null else row.copy(shotIndex = index, updatedAt = now)
                }
                if (changed.isNotEmpty()) dao.upsertShots(changed)
            }
            dao.invalidateEpisodeExport(episodeId)
            deleted
        }
        if (deleted.isNotEmpty()) retryDeletionCleanup()
        deleted.size
}

