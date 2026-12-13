package com.huangguo.drama.data

import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.CharacterVisualVariant
import com.huangguo.drama.data.local.ProjectArcConfig
import com.huangguo.drama.data.local.ProjectArcStore
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.local.ShotSfxMixSpec
import com.huangguo.drama.data.local.ShotSfxMixStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.DramaCoverPosterGenerator
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.huangguo.drama.media.GainAndFadeAudioProcessor
import android.media.MediaMetadataRetriever
import com.huangguo.drama.media.StorageSpaceGuard
import com.huangguo.drama.media.EpisodeAudioMixPipeline
import com.huangguo.drama.media.EpisodeBoundaryClip
import com.huangguo.drama.media.EpisodeBoundaryClips
import com.huangguo.drama.media.EpisodeTimelinePlanner
import com.huangguo.drama.media.ParsedSrtEntry
import com.huangguo.drama.media.SrtSubtitleExporter
import com.huangguo.drama.media.hasReplacementAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.util.UUID
import android.util.Base64
import java.util.Locale

// SRT/WebVTT/HTML/Markdown/Jianying export, long-film merge/cover, cache cleanup, and portable backup.

internal const val COMPOSER_GAPS_DIR_NAME = "composer_gaps"
internal const val COMPOSER_GAPS_STALE_THRESHOLD_MS = 30L * 60L * 1000L

internal data class CloneAssetsBundle(
    val characters: List<CharacterAsset>,
    val scenes: List<SceneAsset>,
    val episodes: List<Episode>,
    val shots: List<StoryboardShot>,
    val takes: List<ShotTake>
)

/**
 * 把备份包中引用的本地媒体文件复制到本项目自己的目录，并返回改写路径后的资产集合。
 *
 * 项目克隆与 JSON 备份导入共用：导入后的项目若继续指向原项目的本地文件，
 * 任意一方删除项目都会删掉对方仍在使用的媒体（跨项目互相破坏）。
 *
 * @param createdFiles 本次新创建的文件；调用方在写入失败时负责清理。
 */
internal suspend fun DramaRepository.cloneRemappedBackupMedia(
    remapped: RemappedProjectBackup,
    createdFiles: MutableList<File>
): CloneAssetsBundle = withContext(Dispatchers.IO) {
    val copiedByCanonical = LinkedHashMap<String, String>()
    fun cloneLocalPath(rawPath: String, targetDir: File, prefix: String): String {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty() ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true) ||
            trimmed.startsWith("android.resource://", ignoreCase = true)
        ) {
            return rawPath
        }
        val srcFile = File(trimmed)
        if (!srcFile.exists() || !srcFile.isFile) return rawPath
        val canonicalKey = runCatching { srcFile.canonicalPath }.getOrDefault(srcFile.absolutePath)
        copiedByCanonical[canonicalKey]?.let { return it }
        if (!targetDir.exists()) targetDir.mkdirs()
        val ext = srcFile.extension
            .trim()
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]"), "")
            .ifBlank { "bin" }
        val dstFile = File(targetDir, "${prefix}_${UUID.randomUUID().toString().take(8)}.$ext")
        atomicCopyFile(srcFile, dstFile)
        createdFiles.add(dstFile)
        copiedByCanonical[canonicalKey] = dstFile.absolutePath
        return dstFile.absolutePath
    }

    val charsCloned = remapped.characters.map { ch ->
        ch.copy(
            voiceReferencePath = cloneLocalPath(ch.voiceReferencePath, audioDir, "clone_voice_${sanitizeToken(ch.id, "char")}"),
            referenceImageUrl = cloneLocalPath(ch.referenceImageUrl, keyframesDir, "clone_char_${sanitizeToken(ch.id, "char")}")
        )
    }
    val scenesCloned = remapped.scenes.map { sc ->
        sc.copy(
            localImagePath = cloneLocalPath(sc.localImagePath, keyframesDir, "clone_scene_${sanitizeToken(sc.id, "scene")}"),
            referenceImageUrl = cloneLocalPath(sc.referenceImageUrl, keyframesDir, "clone_scene_ref_${sanitizeToken(sc.id, "scene")}")
        )
    }
    val epsCloned = remapped.episodes.map { ep ->
        ep.copy(
            exportedVideoPath = cloneLocalPath(ep.exportedVideoPath, exportsDir, "clone_ep_${sanitizeToken(ep.id, "ep")}")
        )
    }
    val shotsCloned = remapped.shots.map { sh ->
        sh.copy(
            localVideoPath = cloneLocalPath(sh.localVideoPath, shotsDir, "clone_shot_${sanitizeToken(sh.id, "shot")}"),
            lipSyncedVideoPath = cloneLocalPath(sh.lipSyncedVideoPath, shotsDir, "clone_lipsync_${sanitizeToken(sh.id, "shot")}"),
            keyframeLocalPath = cloneLocalPath(sh.keyframeLocalPath, keyframesDir, "clone_kf_${sanitizeToken(sh.id, "shot")}"),
            firstFrameUrl = cloneLocalPath(sh.firstFrameUrl, keyframesDir, "clone_ff_${sanitizeToken(sh.id, "shot")}"),
            lastFrameUrl = cloneLocalPath(sh.lastFrameUrl, keyframesDir, "clone_lf_${sanitizeToken(sh.id, "shot")}"),
            localAudioPath = cloneLocalPath(sh.localAudioPath, audioDir, "clone_audio_${sanitizeToken(sh.id, "shot")}")
        )
    }
    val takesCloned = remapped.takes.map { tk ->
        tk.copy(
            localVideoPath = cloneLocalPath(tk.localVideoPath, shotTakesDir(tk.shotId), "clone_take_${sanitizeToken(tk.id, "take")}")
        )
    }
    CloneAssetsBundle(charsCloned, scenesCloned, epsCloned, shotsCloned, takesCloned)
}

internal fun DramaRepository.findLatestProjectCoverFileImpl(projectId: String, episodeNumber: Int?): File? {
    val cleanId = projectId.trim()
    if (cleanId.isEmpty() || !exportsDir.exists() || !exportsDir.isDirectory) return null
    val safeId = sanitizeToken(cleanId, "proj")
    val imageExts = setOf("png", "jpg", "jpeg", "webp")
    val candidates = exportsDir.listFiles()
        ?.filter { file ->
            if (!file.isFile || file.length() <= 0L) return@filter false
            if (file.extension.lowercase(Locale.ROOT) !in imageExts) return@filter false
            val name = file.name
            name.startsWith("cover_${cleanId}_") ||
                name.startsWith("cover_${safeId}_") ||
                name.startsWith("cover_custom_${cleanId}_") ||
                name.startsWith("cover_custom_${safeId}_")
        }
        .orEmpty()
    if (candidates.isEmpty()) return null
    val comparator = compareByDescending<File> { it.lastModified() }.thenByDescending { it.name }
    if (episodeNumber != null) {
        val epCandidates = candidates.filter { file ->
            val name = file.name
            name.startsWith("cover_${cleanId}_ep${episodeNumber}.") ||
                name.startsWith("cover_${safeId}_ep${episodeNumber}.") ||
                name.contains("_ep${episodeNumber}.")
        }
        if (epCandidates.isNotEmpty()) {
            return epCandidates.sortedWith(comparator).firstOrNull()
        }
    }
    return candidates.sortedWith(comparator).firstOrNull()
}

internal fun DramaRepository.findEpisodeSubtitleFilesImpl(projectId: String, episodeId: String): List<File> {
    val cleanProjectId = projectId.trim()
    val cleanEpisodeId = episodeId.trim()
    if (cleanProjectId.isEmpty() && cleanEpisodeId.isEmpty()) return emptyList()
    if (!exportsDir.exists() || !exportsDir.isDirectory) return emptyList()
    val safeProjectId = if (cleanProjectId.isNotEmpty()) sanitizeToken(cleanProjectId, "proj") else ""
    val safeEpisodeId = if (cleanEpisodeId.isNotEmpty()) sanitizeToken(cleanEpisodeId, "episode") else ""
    val subExts = setOf("srt", "ass", "vtt")
    val searchDirs = buildList {
        add(exportsDir)
        val subDir = File(exportsDir, "subtitles")
        if (subDir.exists() && subDir.isDirectory) add(subDir)
    }
    return searchDirs
        .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
        .filter { file ->
            if (!file.isFile || file.length() <= 0L) return@filter false
            if (file.extension.lowercase(Locale.ROOT) !in subExts) return@filter false
            val name = file.name
            val matchesEpisode = cleanEpisodeId.isNotEmpty() && (
                name.contains(cleanEpisodeId) ||
                    (safeEpisodeId.isNotEmpty() && name.contains(safeEpisodeId))
                )
            val matchesProjectLongFilm = cleanProjectId.isNotEmpty() && (
                name.startsWith("longfilm_${cleanProjectId}_") ||
                    (safeProjectId.isNotEmpty() && name.startsWith("longfilm_${safeProjectId}_"))
                )
            matchesEpisode || matchesProjectLongFilm
        }
        .distinctBy { it.absolutePath }
        .sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name })
}

internal suspend fun DramaRepository.exportProjectBackupJsonImpl(
    projectId: String,
    outputDir: File?): Result<ProjectBackupSummary> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val scenes = dao.getScenes(projectId).map { it.toDomain() }
    val episodes = dao.getProjectEpisodes(projectId)
        .map { it.toDomain() }
        .sortedBy { it.episodeNumber }
    val shots = dao.getProjectShots(projectId)
        .map { it.toDomain() }
        .sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex })
    val takes = dao.getProjectTakes(projectId).map { it.toDomain() }
    val targetDir = outputDir ?: File(exportsDir, "backups")
    withContext(Dispatchers.IO) {
        ProjectBackupManager.exportProjectBackup(
            project = project,
            characters = characters,
            scenes = scenes,
            episodes = episodes,
            shots = shots,
            takes = takes,
            outputDir = targetDir
        )
    }
}

internal suspend fun DramaRepository.importProjectBackupJsonImpl(backupFile: File): Result<DramaProject> = runSuspendCatching {
    val remapped = withContext(Dispatchers.IO) {
        ProjectBackupManager.importProjectBackup(backupFile)
    }
    // 备份里的本地媒体路径指向导出方设备上的文件：能取到的必须复制到本项目自己的目录，
    // 否则导入项目与原项目共享同一批文件，删除任意一方都会破坏另一方。
    val createdImportedFiles = mutableListOf<File>()
    try {
        val cloned = cloneRemappedBackupMedia(remapped, createdImportedFiles)
        runInRoomTransaction {
            dao.upsertProject(remapped.project.toEntity())
            if (cloned.characters.isNotEmpty()) {
                dao.upsertCharacters(cloned.characters.map { it.toEntity() })
            }
            cloned.scenes.forEach { dao.upsertScene(it.toEntity()) }
            if (cloned.episodes.isNotEmpty()) {
                dao.upsertEpisodes(cloned.episodes.map { it.toEntity() })
            }
            if (cloned.shots.isNotEmpty()) {
                dao.upsertShots(cloned.shots.map { it.toEntity() })
            }
            cloned.takes.forEach { dao.upsertShotTake(it.toEntity()) }
        }
        remapped.project
    } catch (t: Throwable) {
        withContext(NonCancellable) {
            runCatching { dao.deleteProjectCascadeAll(remapped.project.id, emptyList()) }
            withContext(Dispatchers.IO) {
                createdImportedFiles.forEach { file -> runCatching { file.delete() } }
            }
        }
        throw t
    }
}

internal suspend fun DramaRepository.duplicateProjectImpl(projectId: String): Result<DramaProject> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val scenes = dao.getScenes(projectId).map { it.toDomain() }
    val episodes = dao.getProjectEpisodes(projectId)
        .map { it.toDomain() }
        .sortedBy { it.episodeNumber }
    val shots = dao.getProjectShots(projectId)
        .map { it.toDomain() }
        .sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex })
    val takes = dao.getProjectTakes(projectId).map { it.toDomain() }

    val remapped = withContext(Dispatchers.IO) {
        val backupDir = File(exportsDir, "backups").apply { if (!exists()) mkdirs() }
        val tempBackupFile = File(backupDir, ".tmp_clone_${UUID.randomUUID().toString().take(8)}.json")
        try {
            ProjectBackupManager.exportProjectToFile(
                project = project,
                characters = characters,
                scenes = scenes,
                episodes = episodes,
                shots = shots,
                takes = takes,
                outputFile = tempBackupFile
            )
            ProjectBackupManager.importProjectBackup(tempBackupFile)
        } finally {
            runCatching { if (tempBackupFile.exists()) tempBackupFile.delete() }
        }
    }

    val clonedProject = remapped.project.copy(
        title = "${remapped.project.title} (副本)",
        isPublishedToTheater = false,
        updatedAt = System.currentTimeMillis()
    )
    val createdClonedFiles = mutableListOf<File>()
    val clonedBundle = cloneRemappedBackupMedia(
        remapped = remapped,
        createdFiles = createdClonedFiles
    )
    val clonedCharacters = clonedBundle.characters
    val clonedScenes = clonedBundle.scenes
    val clonedEpisodes = clonedBundle.episodes
    val clonedShots = clonedBundle.shots
    val clonedTakes = clonedBundle.takes
    try {
        dao.upsertProject(clonedProject.toEntity())
        if (clonedCharacters.isNotEmpty()) {
            dao.upsertCharacters(clonedCharacters.map { it.toEntity() })
        }
        clonedScenes.forEach { dao.upsertScene(it.toEntity()) }
        if (clonedEpisodes.isNotEmpty()) {
            dao.upsertEpisodes(clonedEpisodes.map { it.toEntity() })
        }
        if (clonedShots.isNotEmpty()) {
            dao.upsertShots(clonedShots.map { it.toEntity() })
        }
        clonedTakes.forEach { dao.upsertShotTake(it.toEntity()) }
        clonedProject
    } catch (t: Throwable) {
        withContext(NonCancellable) {
            runCatching { dao.deleteProjectCascadeAll(clonedProject.id, emptyList()) }
            withContext(Dispatchers.IO) {
                createdClonedFiles.forEach { file -> runCatching { file.delete() } }
            }
        }
        throw t
    }
}

internal suspend fun DramaRepository.exportPortableProjectArchiveImpl(
    projectId: String,
    outputZipFile: File
): Result<File> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val scenes = dao.getScenes(projectId).map { it.toDomain() }
    val episodes = dao.getProjectEpisodes(projectId)
        .map { it.toDomain() }
        .sortedBy { it.episodeNumber }
    val shots = dao.getProjectShots(projectId)
        .map { it.toDomain() }
        .sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex })
    val takes = dao.getProjectTakes(projectId).map { it.toDomain() }

    val projectEpisodeIds = episodes.map { it.id }.toSet()
    val projectShotIds = shots.map { it.id }.toSet()

    val sidecarBundle = withContext(Dispatchers.IO) {
        val glossaryJson = try {
            glossaryFile(projectId)
                .takeIf { it.exists() && it.isFile }
                ?.readText(Charsets.UTF_8)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        val lockedShotIds = getLockedShotIds()
            .filterTo(LinkedHashSet()) { it in projectShotIds }

        val episodeBgmFiles = LinkedHashMap<String, File>()
        for (episode in episodes) {
            val bgmPath = getEpisodeBgmPath(episode.id)
            if (bgmPath.isNotBlank()) {
                val file = File(bgmPath)
                if (file.exists() && file.isFile && file.length() > 0L) {
                    episodeBgmFiles[episode.id] = file
                }
            }
        }

        val shotTakeFiles = LinkedHashMap<String, List<File>>()
        for (shot in shots) {
            val dir = shotTakesDir(shot.id)
            if (dir.exists() && dir.isDirectory) {
                val files = dir.listFiles()
                    ?.filter { it.isFile && it.length() > 0L && !isOrphanedTempFile(it) }
                    ?.sortedBy { parseTakeTimestamp(it) }
                    .orEmpty()
                if (files.isNotEmpty()) {
                    shotTakeFiles[shot.id] = files
                }
            }
        }

        val costLedgerLines = collectProjectCostLedgerLines(
            projectId = projectId,
            projectEpisodeIds = projectEpisodeIds,
            projectShotIds = projectShotIds
        )

        val lastActiveEpisodeId = getLastActiveEpisodeId(projectId)
            ?.takeIf { projectEpisodeIds.isEmpty() || it in projectEpisodeIds }

        val reviewNotesJson = shotReviewNoteStore.exportProjectNotesJson(projectId)

        val characterTurnaroundFiles = LinkedHashMap<String, File>()
        for (character in characters) {
            val turnaroundFile = getCharacterTurnaroundFile(character.id)
            if (turnaroundFile != null) {
                characterTurnaroundFiles[character.id] = turnaroundFile
            }
        }

        val mergedPresets = LinkedHashMap<String, PromptPreset>()
        listOf(primarySidecarStoreDir(), sidecarRootDir)
            .distinctBy { it.absolutePath }
            .forEach { dir ->
                runCatching { PromptPresetStore(dir).listCustomPresets() }
                    .getOrDefault(emptyList())
                    .forEach { preset -> mergedPresets.putIfAbsent(preset.id, preset) }
            }
        val promptPresetsJson = mergedPresets.values.toList()
            .takeIf { it.isNotEmpty() }
            ?.let { PromptPresetStore.encodePresetsJson(it) }

        val mergedContinuity = LinkedHashMap<String, ContinuityEntry>()
        continuityCandidateDirs().forEach { dir ->
            runCatching { ContinuityStateStore(dir).listEntries(projectId) }
                .getOrDefault(emptyList())
                .forEach { entry -> mergedContinuity.putIfAbsent(entry.id, entry) }
        }
        val continuityLedgerJson = mergedContinuity.values.toList()
            .takeIf { it.isNotEmpty() }
            ?.let { ContinuityStateStore.encodePayloadJson(projectId, it) }

        val styleControls = getProjectStyleControls(projectId)
        val styleControlsJson = if (
            styleControls.moodboardLocalPath.isNotBlank() ||
            styleControls.moodboardUrl.isNotBlank() ||
            styleControls.globalSeed != null
        ) {
            runCatching { repoJson.encodeToString(styleControls) }.getOrNull()
        } else {
            null
        }

        val projectCharIds = characters.map { it.id }.toSet()
        val projectVoiceSpeeds = getCharacterVoiceSpeedMap()
            .filterKeys { it in projectCharIds }
        val characterVoiceSpeedsJson = projectVoiceSpeeds
            .takeIf { it.isNotEmpty() }
            ?.let { runCatching { repoJson.encodeToString(it) }.getOrNull() }

        val allEpisodeSnapshots = buildList {
            for (episode in episodes) {
                addAll(episodeSnapshotStore.listSnapshots(episode.id))
            }
        }
        val episodeSnapshotsJson = allEpisodeSnapshots
            .takeIf { it.isNotEmpty() }
            ?.let { EpisodeSnapshotStore.encodeSnapshotsJson(it) }

        val modelRoutingJson = runCatching {
            projectModelRoutingStore.getRouting(projectId)
                ?.takeIf { it.hasAnyOverride() }
                ?.let { repoJson.encodeToString(it) }
        }.getOrNull()

        val sidecarCandidateDirs = listOf(sidecarRootDir, primarySidecarStoreDir())
            .distinctBy { it.absolutePath }

        val lifecycleRecordJson = runCatching {
            sidecarCandidateDirs
                .firstNotNullOfOrNull { dir -> ProjectLifecycleStore.inDirectory(dir).getRecord(projectId) }
                ?.let { repoJson.encodeToString(it) }
        }.getOrNull()

        val characterVariantsJson = runCatching {
            val mergedVariants = LinkedHashMap<String, CharacterVisualVariant>()
            sidecarCandidateDirs.forEach { dir ->
                CharacterVariantStore(dir).listVariants(projectId).forEach { variant ->
                    mergedVariants.putIfAbsent(variant.id, variant)
                }
            }
            mergedVariants.values.toList()
                .takeIf { it.isNotEmpty() }
                ?.let { repoJson.encodeToString(it) }
        }.getOrNull()

        val projectArcJson = runCatching {
            sidecarCandidateDirs
                .map { dir -> ProjectArcStore(dir).getArcConfig(projectId) }
                .firstOrNull { it.arcs.isNotEmpty() }
                ?.let { repoJson.encodeToString(it) }
        }.getOrNull()

        val shotSfxMixJson = runCatching {
            val mergedSpecs = LinkedHashMap<String, ShotSfxMixSpec>()
            sidecarCandidateDirs.forEach { dir ->
                ShotSfxMixStore(dir).getAllSpecs()
                    .filterKeys { it in projectShotIds }
                    .forEach { (shotId, spec) -> mergedSpecs.putIfAbsent(shotId, spec) }
            }
            mergedSpecs
                .takeIf { it.isNotEmpty() }
                ?.let { repoJson.encodeToString(it) }
        }.getOrNull()

        SidecarExportBundle(
            glossaryJson = glossaryJson,
            lockedShotIds = lockedShotIds,
            episodeBgmFiles = episodeBgmFiles,
            shotTakeFiles = shotTakeFiles,
            costLedgerLines = costLedgerLines,
            lastActiveEpisodeId = lastActiveEpisodeId,
            reviewNotesJson = reviewNotesJson,
            characterTurnaroundFiles = characterTurnaroundFiles,
            promptPresetsJson = promptPresetsJson,
            continuityLedgerJson = continuityLedgerJson,
            styleControlsJson = styleControlsJson,
            characterVoiceSpeedsJson = characterVoiceSpeedsJson,
            episodeSnapshotsJson = episodeSnapshotsJson,
            modelRoutingJson = modelRoutingJson,
            lifecycleRecordJson = lifecycleRecordJson,
            characterVariantsJson = characterVariantsJson,
            projectArcJson = projectArcJson,
            shotSfxMixJson = shotSfxMixJson
        )
    }

    withContext(Dispatchers.IO) {
        ProjectBackupManager.exportPortableProjectArchive(
            project = project,
            characters = characters,
            scenes = scenes,
            episodes = episodes,
            shots = shots,
            outputZipFile = outputZipFile,
            sidecar = sidecarBundle,
            takes = takes
        )
    }
}

internal suspend fun DramaRepository.importPortableProjectArchiveImpl(zipFile: File): Result<DramaProject> = runSuspendCatching {
    val valid = withContext(Dispatchers.IO) {
        zipFile.exists() && zipFile.isFile && zipFile.length() > 0L
    }
    require(valid) { "可迁移工程 ZIP 文件不存在或为空：${zipFile.absolutePath}" }
    val assetsTargetDir = File(
        exportsDir.parentFile ?: exportsDir,
        "portable_assets_${UUID.randomUUID().toString().take(8)}"
    )
    val imported = withContext(Dispatchers.IO) {
        ProjectBackupManager.importPortableProjectArchive(
            zipFile = zipFile,
            assetsTargetDir = assetsTargetDir
        )
    }
    try {
        dao.upsertProject(imported.project.toEntity())
        if (imported.characters.isNotEmpty()) {
            dao.upsertCharacters(imported.characters.map { it.toEntity() })
        }
        imported.scenes.forEach { dao.upsertScene(it.toEntity()) }
        if (imported.episodes.isNotEmpty()) {
            dao.upsertEpisodes(imported.episodes.map { it.toEntity() })
        }
        if (imported.shots.isNotEmpty()) {
            dao.upsertShots(imported.shots.map { it.toEntity() })
        }
        imported.takes.forEach { dao.upsertShotTake(it.toEntity()) }

        if (!imported.sidecar.isEmpty()) {
            restoreImportedSidecar(
                newProjectId = imported.project.id,
                sidecar = imported.sidecar
            )
        }
        imported.project
    } catch (t: Throwable) {
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching { dao.deleteProjectCascadeAll(imported.project.id, emptyList()) }
            runCatching {
                if (assetsTargetDir.exists()) {
                    assetsTargetDir.deleteRecursively()
                }
            }
            val sidecarRoots = listOf(sidecarRootDir, primarySidecarStoreDir())
                .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
            val importedShotIds = imported.shots.map { it.id }
            sidecarRoots.forEach { rootDir ->
                runCatching {
                    ProjectSidecarRegistry.purgeProjectSidecars(
                        baseDir = rootDir,
                        projectId = imported.project.id,
                        shotIds = importedShotIds
                    )
                }
            }
        }
        throw t
    }
}

internal fun DramaRepository.collectProjectCostLedgerLines(
    projectId: String,
    projectEpisodeIds: Set<String>,
    projectShotIds: Set<String>
): List<String> {
    if (!costLedgerFile.exists() || !costLedgerFile.isFile) return emptyList()
    return try {
        val matched = mutableListOf<String>()
        for (rawLine in costLedgerFile.readLines(Charsets.UTF_8)) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val belongs = try {
                val obj = repoJson.parseToJsonElement(trimmed) as? JsonObject
                if (obj != null) {
                    val lineProjectId = (obj["projectId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                    val lineEpisodeId = (obj["episodeId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                    val lineShotId = (obj["shotId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                    lineProjectId == projectId ||
                        (lineEpisodeId != null && lineEpisodeId in projectEpisodeIds) ||
                        (lineShotId != null && lineShotId in projectShotIds)
                } else {
                    false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (belongs) {
                matched.add(trimmed)
            }
        }
        matched
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }
}

internal suspend fun DramaRepository.restoreImportedSidecar(
    newProjectId: String,
    sidecar: SidecarRestorePayload
) {
    // 1. Glossary JSON + intro/outro local video paths
    val rawGlossary = sidecar.glossaryJson?.trim()?.takeIf { it.isNotEmpty() }
    val restoredIntroPath = sidecar.introVideoFile
        ?.takeIf { it.exists() && it.isFile }
        ?.absolutePath
    val restoredOutroPath = sidecar.outroVideoFile
        ?.takeIf { it.exists() && it.isFile }
        ?.absolutePath
    if (rawGlossary != null || restoredIntroPath != null || restoredOutroPath != null) {
        val decoded = if (rawGlossary != null) {
            try {
                repoJson.decodeFromString<ProjectGlossaryConfig>(rawGlossary)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } else {
            ProjectGlossaryConfig()
        }
        if (decoded != null) {
            val resolvedIntro = decoded.introVideoPath.trim().let { current ->
                if (current.isNotEmpty() && File(current).isFile) current else restoredIntroPath.orEmpty()
            }
            val resolvedOutro = decoded.outroVideoPath.trim().let { current ->
                if (current.isNotEmpty() && File(current).isFile) current else restoredOutroPath.orEmpty()
            }
            saveProjectGlossary(
                projectId = newProjectId,
                config = decoded.copy(
                    introVideoPath = resolvedIntro,
                    outroVideoPath = resolvedOutro
                )
            )
        } else if (rawGlossary != null) {
            glossaryMutex.withLock {
                withContext(Dispatchers.IO) {
                    atomicWriteText(glossaryFile(newProjectId), rawGlossary)
                }
            }
        }
    }

    // 2. Merge locked shot IDs into locked_shots.json
    if (sidecar.lockedShotIds.isNotEmpty()) {
        lockedShotsMutex.withLock {
            withContext(Dispatchers.IO) {
                val merged = getLockedShotIds().toMutableSet()
                sidecar.lockedShotIds
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { merged.add(it) }
                persistLockedShotIds(merged)
            }
        }
    }

    // 3. Copy episode BGM files into standard episode_bgm/ directory and write .path pointer
    if (sidecar.episodeBgmFiles.isNotEmpty()) {
        withContext(Dispatchers.IO) {
            if (!episodeBgmDir.exists()) episodeBgmDir.mkdirs()
            val baseTs = System.currentTimeMillis()
            var idx = 0
            for ((newEpisodeId, sourceBgmFile) in sidecar.episodeBgmFiles) {
                val cleanEpId = newEpisodeId.trim()
                if (cleanEpId.isEmpty() || !sourceBgmFile.exists() || !sourceBgmFile.isFile || sourceBgmFile.length() <= 0L) {
                    continue
                }
                val safeId = sanitizeEpisodeBgmId(cleanEpId)
                val ext = sourceBgmFile.extension
                    .trim()
                    .lowercase(Locale.US)
                    .replace(Regex("[^a-z0-9]"), "")
                    .ifBlank { "wav" }
                val targetBgmFile = File(episodeBgmDir, "bgm_${safeId}_${baseTs + idx}.$ext")
                idx++
                atomicCopyFile(sourceBgmFile, targetBgmFile)
                atomicWriteText(File(episodeBgmDir, "$safeId.path"), targetBgmFile.absolutePath)
            }
        }
    }

    // 4. Copy shot take files into standard shot_takes/<shotId>/ directory
    if (sidecar.shotTakeFiles.isNotEmpty()) {
        withContext(Dispatchers.IO) {
            val baseTs = System.currentTimeMillis()
            for ((newShotId, takeFiles) in sidecar.shotTakeFiles) {
                val cleanShotId = newShotId.trim()
                if (cleanShotId.isEmpty() || takeFiles.isEmpty()) continue
                val targetDir = shotTakesDir(cleanShotId)
                if (!targetDir.exists()) targetDir.mkdirs()
                for ((index, sourceTakeFile) in takeFiles.withIndex()) {
                    if (!sourceTakeFile.exists() || !sourceTakeFile.isFile || sourceTakeFile.length() <= 0L) {
                        continue
                    }
                    val ext = sourceTakeFile.extension
                        .trim()
                        .lowercase(Locale.US)
                        .replace(Regex("[^a-z0-9]"), "")
                        .ifBlank { "mp4" }
                    val targetFile = File(
                        targetDir,
                        "take_${baseTs + index}_${UUID.randomUUID().toString().take(4)}.$ext"
                    )
                    atomicCopyFile(sourceTakeFile, targetFile)
                }
            }
        }
    }

    // 5. Safely append cost ledger JSONL lines into actual_cost_ledger.jsonl
    val validLedgerLines = sidecar.costLedgerLines
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (validLedgerLines.isNotEmpty()) {
        BudgetLedgerCoordinator.withLedgerLock {
            withContext(Dispatchers.IO) {
                costLedgerFile.parentFile?.let { parent ->
                    if (!parent.exists()) parent.mkdirs()
                }
                val existingText = if (costLedgerFile.exists() && costLedgerFile.isFile) {
                    costLedgerFile.readText(Charsets.UTF_8)
                } else {
                    ""
                }
                val builder = StringBuilder(existingText)
                if (builder.isNotEmpty() && !builder.endsWith("\n")) {
                    builder.append('\n')
                }
                validLedgerLines.forEach { line ->
                    builder.append(line).append('\n')
                }
                atomicWriteText(costLedgerFile, builder.toString())
                BudgetLedgerCoordinator.bumpLedgerVersion(costLedgerFile)
            }
        }
    }

    // 6. Restore last active episode ID for the imported project
    sidecar.lastActiveEpisodeId
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { activeEpisodeId ->
            saveLastActiveEpisodeId(newProjectId, activeEpisodeId)
        }

    // 7. Merge imported shot review notes
    sidecar.reviewNotesJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { notesJson ->
            shotReviewNoteStore.mergeImportedNotesJson(notesJson)
        }

    // 8. Copy imported character turnaround sheets into character_turnarounds/
    if (sidecar.characterTurnaroundFiles.isNotEmpty()) {
        withContext(Dispatchers.IO) {
            if (!characterTurnaroundsDir.exists()) characterTurnaroundsDir.mkdirs()
            for ((newCharId, sourceFile) in sidecar.characterTurnaroundFiles) {
                val cleanCharId = newCharId.trim()
                if (cleanCharId.isEmpty() || !sourceFile.exists() || !sourceFile.isFile || sourceFile.length() <= 0L) {
                    continue
                }
                atomicCopyFile(sourceFile, turnaroundFileFor(cleanCharId))
            }
        }
    }

    // 9. Merge imported custom prompt presets
    sidecar.promptPresetsJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawPresets ->
            withContext(Dispatchers.IO) {
                runCatching {
                    PromptPresetStore(primarySidecarStoreDir()).importCustomPresetsJson(rawPresets)
                }
            }
        }

    // 10. Restore imported continuity ledger entries for the new project
    val rawContinuity = sidecar.continuityLedgerJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: sidecar.continuityStateJson?.trim()?.takeIf { it.isNotEmpty() }
    if (rawContinuity != null) {
        withContext(Dispatchers.IO) {
            runCatching {
                continuityStateStore.importJson(newProjectId, rawContinuity)
            }
        }
    }

    // 11. Restore imported project style controls
    sidecar.styleControlsJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawControls ->
            val decoded = try {
                repoJson.decodeFromString<ProjectStyleControls>(rawControls)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (decoded != null) {
                updateProjectStyleControls(
                    projectId = newProjectId,
                    moodboardLocalPath = decoded.moodboardLocalPath,
                    moodboardUrl = decoded.moodboardUrl,
                    globalSeed = decoded.globalSeed
                )
            }
        }

    // 12. Restore imported character voice speeds
    sidecar.characterVoiceSpeedsJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawSpeeds ->
            val decoded = try {
                repoJson.decodeFromString<Map<String, Float>>(rawSpeeds)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            decoded?.forEach { (charId, speed) ->
                if (charId.isNotBlank()) {
                    updateCharacterVoiceSpeed(charId, speed)
                }
            }
        }

    // 13. Restore imported episode snapshots
    sidecar.episodeSnapshotsJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawSnapshots ->
            val snapshots = EpisodeSnapshotStore.parseSnapshotsJson(rawSnapshots)
                .sortedBy { it.createdAt }
            for (snapshot in snapshots) {
                val targetEpisodeId = snapshot.episodeId.trim()
                if (targetEpisodeId.isEmpty()) continue
                try {
                    episodeSnapshotStore.saveSnapshot(
                        projectId = newProjectId,
                        episodeId = targetEpisodeId,
                        label = snapshot.label,
                        shots = snapshot.shots.map { record ->
                            record.toStoryboardShot().copy(
                                projectId = newProjectId,
                                episodeId = targetEpisodeId
                            )
                        }
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Skip malformed snapshot entry without aborting restore
                }
            }
        }

    // 14. Restore imported project model routing overrides
    sidecar.modelRoutingJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawRouting ->
            val decoded = try {
                repoJson.decodeFromString<ProjectModelRoutingConfig>(rawRouting)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (decoded != null && decoded.hasAnyOverride()) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        projectModelRoutingStore.saveRouting(
                            config = decoded.copy(projectId = newProjectId),
                            nowMs = decoded.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                        )
                    }
                }
            }
        }

    // 15. Restore imported project lifecycle record
    sidecar.lifecycleRecordJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawLifecycle ->
            val decoded = try {
                repoJson.decodeFromString<ProjectLifecycleRecord>(rawLifecycle)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (decoded != null) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val lifecycleStore = ProjectLifecycleStore.inDirectory(sidecarRootDir)
                        val ts = decoded.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                        if (decoded.tags.isNotEmpty()) {
                            lifecycleStore.setTags(newProjectId, decoded.tags, nowMs = ts)
                        }
                        if (decoded.isArchived) {
                            lifecycleStore.setArchived(
                                projectId = newProjectId,
                                archived = true,
                                nowMs = decoded.archivedAtMs?.takeIf { it > 0L } ?: ts
                            )
                        }
                        if (decoded.isPinned && !decoded.isTrashed) {
                            lifecycleStore.setPinned(
                                projectId = newProjectId,
                                pinned = true,
                                nowMs = decoded.pinnedAtMs?.takeIf { it > 0L } ?: ts
                            )
                        }
                        if (decoded.isTrashed) {
                            lifecycleStore.softDeleteProject(
                                projectId = newProjectId,
                                nowMs = decoded.deletedAtMs?.takeIf { it > 0L } ?: ts
                            )
                        }
                    }
                }
            }
        }

    // 16. Restore imported character visual variants
    sidecar.characterVariantsJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawVariants ->
            val decoded = try {
                repoJson.decodeFromString<List<CharacterVisualVariant>>(rawVariants)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (!decoded.isNullOrEmpty()) {
                withContext(Dispatchers.IO) {
                    val variantStore = CharacterVariantStore(sidecarRootDir)
                    decoded.forEach { variant ->
                        if (variant.characterId.isNotBlank() && variant.label.isNotBlank()) {
                            runCatching {
                                variantStore.upsertVariant(variant.copy(projectId = newProjectId))
                            }
                        }
                    }
                }
            }
        }

    // 17. Restore imported project story arcs
    sidecar.projectArcJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawArcs ->
            val decoded = try {
                repoJson.decodeFromString<ProjectArcConfig>(rawArcs)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (decoded != null && decoded.arcs.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        ProjectArcStore(sidecarRootDir).saveArcConfig(
                            decoded.copy(projectId = newProjectId)
                        )
                    }
                }
            }
        }

    // 18. Restore imported shot SFX mix specs
    sidecar.shotSfxMixJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawSfxMix ->
            val decoded = try {
                repoJson.decodeFromString<Map<String, ShotSfxMixSpec>>(rawSfxMix)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (!decoded.isNullOrEmpty()) {
                withContext(Dispatchers.IO) {
                    val sfxMixStore = ShotSfxMixStore(sidecarRootDir)
                    decoded.forEach { (shotId, spec) ->
                        if (shotId.isNotBlank()) {
                            runCatching {
                                sfxMixStore.setSpec(shotId, spec)
                            }
                        }
                    }
                }
            }
        }
}

internal suspend fun DramaRepository.generateEpisodeCoverPosterImpl(episodeId: String): Result<File> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        val characters = dao.getCharacters(project.id).map { it.toDomain() }
        val scenes = dao.getScenes(project.id).map { it.toDomain() }
        val backdrop = resolveBestCoverBackdrop(shots, characters, scenes)
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val outputFile = File(exportsDir, "cover_${project.id}_ep${episode.episodeNumber}.png")
        DramaCoverPosterGenerator.generateCoverPoster(
            project = project,
            episode = episode,
            outputFile = outputFile,
            backdropImageFile = backdrop,
            aspectRatio = project.aspectRatio
        )
    }
}

internal suspend fun DramaRepository.exportJianyingDraftImpl(episodeId: String, bgmFile: File?): Result<String> = runSuspendCatching {
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
    val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    val timeline = buildEpisodeTimeline(episodeId, shots)
    val draftDir = withContext(Dispatchers.IO) {
        jianyingExporter.exportDraftBundle(
            project = project,
            episode = episode,
            shots = timeline.selectShots(shots),
            outputDir = File(exportsDir, "jianying"),
            bgmFile = bgmFile,
            shotPlans = timeline.shotPlans,
            boundaries = timeline.boundaries
        )
    }
    draftDir.absolutePath
}

internal suspend fun DramaRepository.exportJianyingDraftZipImpl(episodeId: String, bgmFile: File?): Result<File> =
    runSuspendCatching {
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        val timeline = buildEpisodeTimeline(episodeId, shots)
        withContext(Dispatchers.IO) {
            if (!exportsDir.exists()) exportsDir.mkdirs()
            jianyingExporter.exportDraftZip(
                project = project,
                episode = episode,
                shots = timeline.selectShots(shots),
                outputDir = exportsDir,
                bgmFile = bgmFile,
                shotPlans = timeline.shotPlans,
                boundaries = timeline.boundaries
            )
        }
    }

/**
 * 成片时间线：字幕与剪辑工程导出的唯一时长来源。
 *
 * 之前 SRT/ASS 与剪映/FCPXML 各自估算镜头时长，既不计片头，也不复用成片的
 * 裁剪、循环衔接与配音扩展规则，导出的时间码与片段边界会偏离成片。
 */
internal data class EpisodeTimeline(
    val entries: List<EpisodeTimelinePlanner.ShotTimelineEntry>,
    val boundaries: EpisodeBoundaryClips
) {
    val hasFilmShots: Boolean get() = entries.isNotEmpty()
    val introDurationMs: Long get() = boundaries.intro?.durationMs ?: 0L

    val shotPlans = entries.associateBy { it.shotId }

    fun selectShots(shots: List<StoryboardShot>): List<StoryboardShot> =
        if (hasFilmShots) shots.filter { it.id in shotPlans } else shots
}

private fun probeLocalMediaDurationMs(file: File?): Long {
    if (file == null || !file.exists() || !file.isFile) return 0L
    return runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: 0L
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrDefault(0L)
}

/**
 * 按成片规则生成整集时间线：只包含真正进入成片的镜头（已完成且视频文件可用），
 * 时长与源区间全部来自 [EpisodeTimelinePlanner]，并计入片头/片尾。
 */
@OptIn(UnstableApi::class)
internal suspend fun DramaRepository.buildEpisodeTimeline(
    episodeId: String,
    shotSnapshot: List<StoryboardShot>? = null
): EpisodeTimeline =
    withContext(Dispatchers.IO) {
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val shots = (shotSnapshot ?: dao.getEpisodeShots(episodeId).map { it.toDomain() }).sortedBy { it.shotIndex }
        val glossary = getProjectGlossary(episode.projectId)
        fun boundary(path: String): EpisodeBoundaryClip? = resolveExistingLocalFile(path)
            ?.takeIf { it.canRead() }
            ?.let { EpisodeBoundaryClip(it, probeLocalMediaDurationMs(it).takeIf { duration -> duration > 0L } ?: 3000L) }

        val ready = shots.mapNotNull { shot ->
            if (shot.status != ShotStatus.COMPLETED) return@mapNotNull null
            val videoFile = resolveShotVideoFile(shot) ?: return@mapNotNull null
            shot.id to shot.toRenderSegment(videoFile)
        }
        if (ready.isEmpty()) return@withContext EpisodeTimeline(emptyList(), EpisodeBoundaryClips())
        val boundaries = EpisodeBoundaryClips(boundary(glossary.introVideoPath), boundary(glossary.outroVideoPath))
        val introDurationMs = boundaries.intro?.durationMs ?: 0L
        val inputs = ready.map { (shotId, segment) ->
            val fallbackDurationMs = segment.durationMs.coerceAtLeast(1000L)
            EpisodeTimelinePlanner.ShotTimelineInput(
                shotId = shotId,
                sourceDurationMs = probeLocalMediaDurationMs(segment.videoFile).takeIf { it > 0L }
                    ?: fallbackDurationMs,
                trimStartMs = segment.trimStartMs,
                trimEndMs = segment.trimEndMs,
                audioDurationMs = 0L,
                fallbackDurationMs = fallbackDurationMs
            )
        }
        val basePlan = EpisodeTimelinePlanner.planShots(inputs, introDurationMs)
        val segments = ready.map { it.second }
        if (segments.none { it.hasReplacementAudio() }) return@withContext EpisodeTimeline(basePlan, boundaries)

        // 复用合片的解码、配音偏移和音效规则，取得实际音轨占用的时长。
        val cacheDir = appContext?.cacheDir ?: exportsDir.apply { mkdirs() }
        val tempDir = java.nio.file.Files.createTempDirectory(cacheDir.toPath(), "timeline_audio_").toFile()
        try {
            val audioPlan = EpisodeAudioMixPipeline.buildSegmentAudioTrack(
                gapDir = tempDir,
                validSegments = segments,
                effectiveDurationsMs = basePlan.map { it.durationMs },
                validIntroVideoFile = null,
                probedIntroDurationMs = 0L,
                introHasAudio = false,
                validOutroVideoFile = null,
                probedOutroDurationMs = 0L,
                outroHasAudio = false,
                generatedGapFiles = mutableListOf(),
                probeDurationMs = { file, fallback -> probeLocalMediaDurationMs(file).takeIf { it > 0L } ?: fallback },
                alignShotDurationMs = { index, _, target ->
                    val plan = basePlan[index]
                    EpisodeTimelinePlanner.resolveAchievableClipTargetMs(plan.trimStartMs, plan.trimEndMs, target)
                },
                includeAudioItems = false,
                checkCancelled = { ensureActive() }
            )
            EpisodeTimeline(
                EpisodeTimelinePlanner.planShots(inputs, introDurationMs, audioPlan.effectiveShotDurationsMs),
                boundaries
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

private fun DramaRepository.resolveProbedEffectiveShotDurationMs(shot: StoryboardShot): Long {
    val videoFile = resolveShotVideoFile(shot)
    val probedVideoMs = if (videoFile != null) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(videoFile.absolutePath)
                retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?: 0L
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrDefault(0L)
    } else {
        0L
    }
    val effectiveVideoMs = if (probedVideoMs > 0L) {
        val safeStart = shot.trimStartMs.coerceIn(0L, probedVideoMs)
        val rawEnd = if (shot.trimEndMs > 0L) shot.trimEndMs.coerceAtMost(probedVideoMs) else probedVideoMs
        if (rawEnd > safeStart) (rawEnd - safeStart) else probedVideoMs
    } else {
        0L
    }
    return SrtSubtitleExporter.resolveEffectiveShotDurationMs(
        shot = shot,
        probedVideoDurationMs = effectiveVideoMs
    )
}

private fun resolveSubtitleSpeaker(shot: StoryboardShot, names: Map<String, String>): String =
    shot.characterIds.firstNotNullOfOrNull { names[it]?.takeIf { name -> name.isNotBlank() } }.orEmpty()

internal suspend fun DramaRepository.exportEpisodeSrtImpl(episodeId: String): Result<File> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        val episode = dao.getEpisode(episodeId)?.toDomain()
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        require(shots.isNotEmpty()) { "当前剧集暂无分镜，无法导出字幕" }
        val characterNameById = episode?.projectId?.let { projId ->
            dao.getCharacters(projId).map { it.toDomain() }.associate { it.id to it.name }
        }.orEmpty()
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val outFile = File(exportsDir, "Huangguo_${episodeId}.srt")
        // 有成片时严格对齐成片时间线（只导出进成片的镜头、计入片头、复用循环/配音扩展时长）；
        // 尚未生成任何分镜视频时退回估算时长，避免无法导出。
        val timeline = buildEpisodeTimeline(episodeId, shots)
        val timelineShots = timeline.selectShots(shots)
        require(timelineShots.isNotEmpty()) { "当前剧集暂无可导出的分镜，无法导出字幕" }
        SrtSubtitleExporter.exportEpisodeToSrt(
            shots = timelineShots,
            durationResolverMs = { shot ->
                timeline.shotPlans[shot.id]?.durationMs ?: resolveProbedEffectiveShotDurationMs(shot)
            },
            speakerResolver = { shot -> resolveSubtitleSpeaker(shot, characterNameById) },
            startOffsetMs = if (timeline.hasFilmShots) timeline.introDurationMs else 0L,
            outputFile = outFile
        )
    }
}

internal suspend fun DramaRepository.mergeChaptersToLongFilmImpl(
    projectId: String,
    episodeIds: List<String>,
    onProgress: (Int) -> Unit = {}
): Result<Pair<File, File>> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val allEpisodes = dao.getProjectEpisodes(projectId)
        .map { it.toDomain() }
        .sortedBy { it.episodeNumber }
    require(allEpisodes.isNotEmpty()) { "当前项目暂无章节，无法合片" }

    val episodeById = allEpisodes.associateBy { it.id }
    val candidateEpisodes = if (episodeIds.isNotEmpty()) {
        episodeIds.mapNotNull { id -> episodeById[id] }.distinctBy { it.id }
    } else {
        allEpisodes
    }
    require(candidateEpisodes.isNotEmpty()) { "未找到指定的可合片章节" }

    val readyChapters = withContext(Dispatchers.IO) {
        candidateEpisodes.mapNotNull { ep ->
            val path = ep.exportedVideoPath.trim()
            if (path.isBlank()) return@mapNotNull null
            val videoFile = File(path)
            if (videoFile.exists() && videoFile.isFile && videoFile.length() > 0L) {
                ep to videoFile
            } else {
                null
            }
        }
    }
    require(readyChapters.isNotEmpty()) { "当前没有可用于合片的已成片章节，请先导出章节成片" }

    val timestamp = System.currentTimeMillis()
    val baseName = "longfilm_${projectId}_$timestamp"
    val (outFilmFile, outSrtFile, outChaptersFile) = withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val estimatedBytes = estimateRequiredExportBytes(readyChapters.map { it.second })
        StorageSpaceGuard.requireAvailableBytes(
            targetDir = exportsDir,
            requiredBytes = estimatedBytes
        ).getOrThrow()
        Triple(
            File(exportsDir, "$baseName.mp4"),
            File(exportsDir, "$baseName.srt"),
            File(exportsDir, "$baseName.chapters.txt")
        )
    }

    try {
        val clipFiles = readyChapters.map { it.second }
        episodeAssembler.mergeShotsToEpisodeMp4(clipFiles, outFilmFile, onProgress)

        val filmValid = withContext(Dispatchers.IO) {
            outFilmFile.exists() && outFilmFile.isFile && outFilmFile.length() > 0L
        }
        if (!filmValid) {
            error("多章合片失败：输出成片文件为空")
        }

        val characterNameById = dao.getCharacters(projectId)
            .map { it.toDomain() }
            .associate { it.id to it.name }

        val shotsByEpisodeId = dao.getProjectShots(projectId)
            .map { it.toDomain() }
            .groupBy { it.episodeId }
            .mapValues { (_, list) -> list.sortedBy { it.shotIndex } }

        val timelines = readyChapters.associate { (episode, _) ->
            episode.id to buildEpisodeTimeline(episode.id, shotsByEpisodeId[episode.id].orEmpty())
        }
        val chapterItems = readyChapters.map { (ep, videoFile) ->
            currentCoroutineContext().ensureActive()
            val shots = timelines.getValue(ep.id).selectShots(shotsByEpisodeId[ep.id].orEmpty())
            val durationMs = withContext(Dispatchers.IO) {
                resolveVideoDurationMs(videoFile, shots)
            }
            Triple(ep, shots, durationMs)
        }

        val glossary = getProjectGlossary(projectId)
        val (introDurationMs, outroDurationMs) = withContext(Dispatchers.IO) {
            val boundaries = timelines.values.firstOrNull { it.hasFilmShots }?.boundaries
            (boundaries?.intro?.durationMs ?: probeLocalMediaDurationMs(resolveExistingLocalFile(glossary.introVideoPath))) to
                (boundaries?.outro?.durationMs ?: probeLocalMediaDurationMs(resolveExistingLocalFile(glossary.outroVideoPath)))
        }

        withContext(Dispatchers.IO) {
            val shotPlans = timelines.values.flatMap { it.entries }.associateBy { it.shotId }
            val probedShotDurationsById = chapterItems
                .asSequence()
                .flatMap { it.second.asSequence() }
                .associate { shot -> shot.id to (shotPlans[shot.id]?.durationMs ?: resolveProbedEffectiveShotDurationMs(shot)) }
            val shotDurationResolver: (StoryboardShot) -> Long = { shot ->
                probedShotDurationsById[shot.id] ?: SrtSubtitleExporter.resolveEffectiveShotDurationMs(shot)
            }
            SrtSubtitleExporter.mergeChapterSrtFiles(
                chapterItems = chapterItems,
                outputFile = outSrtFile,
                characterNameById = characterNameById,
                introDurationMs = introDurationMs,
                outroDurationMs = outroDurationMs,
                shotDurationResolverMs = shotDurationResolver
            )
            SrtSubtitleExporter.exportChapterTimestamps(
                chapterItems = chapterItems,
                outputFile = outChaptersFile,
                introDurationMs = introDurationMs,
                outroDurationMs = outroDurationMs,
                shotDurationResolverMs = shotDurationResolver
            )
        }
    } catch (t: Throwable) {
        withContext(Dispatchers.IO + NonCancellable) {
            runCatching { if (outFilmFile.exists()) outFilmFile.delete() }
            runCatching { if (outSrtFile.exists()) outSrtFile.delete() }
            runCatching { if (outChaptersFile.exists()) outChaptersFile.delete() }
        }
        throw t
    }

    outFilmFile to outSrtFile
}

internal suspend fun DramaRepository.buildLongFilmChapterTimestampsImpl(
    projectId: String,
    episodeIds: List<String>): Result<String> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val allEpisodes = dao.getProjectEpisodes(projectId)
        .map { it.toDomain() }
        .sortedBy { it.episodeNumber }
    require(allEpisodes.isNotEmpty()) { "当前项目暂无章节，无法生成章节时间码" }

    val episodeById = allEpisodes.associateBy { it.id }
    val candidateEpisodes = if (episodeIds.isNotEmpty()) {
        episodeIds.mapNotNull { id -> episodeById[id] }.distinctBy { it.id }
    } else {
        val exportedEpisodes = withContext(Dispatchers.IO) {
            allEpisodes.filter { ep ->
                val path = ep.exportedVideoPath.trim()
                path.isNotBlank() && File(path).let { it.exists() && it.isFile && it.length() > 0L }
            }
        }
        exportedEpisodes.ifEmpty { allEpisodes }
    }
    require(candidateEpisodes.isNotEmpty()) { "未找到可用于生成时间码目录的章节" }

    val shotsByEpisodeId = dao.getProjectShots(projectId)
        .map { it.toDomain() }
        .groupBy { it.episodeId }
        .mapValues { (_, list) -> list.sortedBy { it.shotIndex } }

    val chapterItems = candidateEpisodes.map { ep ->
        currentCoroutineContext().ensureActive()
        val shots = shotsByEpisodeId[ep.id].orEmpty()
        val durationMs = withContext(Dispatchers.IO) {
            val exportedFile = ep.exportedVideoPath.trim()
                .takeIf { it.isNotBlank() }
                ?.let(::File)
                ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
            if (exportedFile != null) {
                resolveVideoDurationMs(exportedFile, shots)
            } else {
                shots.sumOf { shot ->
                    shot.audioDurationMs.takeIf { it > 0L }
                        ?: (shot.durationSeconds.coerceAtLeast(1) * 1000L)
                }.coerceAtLeast(1000L)
            }
        }
        Triple(ep, shots, durationMs)
    }

    withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val outputFile = File(exportsDir, "longfilm_${projectId}_chapters.txt")
        SrtSubtitleExporter.exportChapterTimestamps(
            chapterItems = chapterItems,
            outputFile = outputFile
        )
    }
}

internal suspend fun DramaRepository.exportStoryboardScriptMarkdownImpl(
    projectId: String,
    episodeId: String?): Result<File> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val scenes = dao.getScenes(projectId).map { it.toDomain() }
    val allEpisodes = dao.getProjectEpisodes(projectId)
        .map { it.toDomain() }
        .sortedBy { it.episodeNumber }
    val cleanEpisodeId = episodeId?.trim().orEmpty()
    val targetEpisodes = if (cleanEpisodeId.isNotEmpty()) {
        allEpisodes.filter { it.id == cleanEpisodeId }
    } else {
        allEpisodes
    }
    require(targetEpisodes.isNotEmpty()) {
        if (cleanEpisodeId.isNotEmpty()) "未找到指定章节，无法导出分镜脚本" else "当前项目暂无章节，无法导出分镜脚本"
    }

    val shotsByEpisodeId = dao.getProjectShots(projectId)
        .map { it.toDomain() }
        .groupBy { it.episodeId }
        .mapValues { (_, list) -> list.sortedBy { it.shotIndex } }
    val episodeShotsMap = linkedMapOf<String, List<StoryboardShot>>()
    for (ep in targetEpisodes) {
        currentCoroutineContext().ensureActive()
        episodeShotsMap[ep.id] = shotsByEpisodeId[ep.id].orEmpty()
    }

    val markdown = buildString {
        appendLine("# ${project.title} — 分镜脚本文档")
        appendLine()
        appendLine("## 项目元信息")
        appendLine("- **项目 ID**：`${project.id}`")
        appendLine("- **题材类型**：${project.genre.label}")
        appendLine("- **画幅比例**：${project.aspectRatio}")
        appendLine("- **视觉风格**：${project.visualStyle}")
        appendLine("- **旁白音色**：${project.narratorVoiceId}")
        appendLine("- **核心梗概**：${project.logline}")
        appendLine()
        appendLine("## Story Bible 摘要")
        if (project.storyBibleNotes.isNotBlank()) {
            appendLine(project.storyBibleNotes.trim())
            appendLine()
        } else {
            appendLine("（暂无全书圣经备注）")
            appendLine()
        }
        if (characters.isNotEmpty()) {
            appendLine("### 角色卡（${characters.size}）")
            characters.forEach { c ->
                appendLine("- **${c.name}**（${c.roleTag}）：外貌「${c.appearancePrompt}」，服装「${c.wardrobePrompt}」")
            }
            appendLine()
        }
        if (scenes.isNotEmpty()) {
            appendLine("### 场景卡（${scenes.size}）")
            scenes.forEach { s ->
                appendLine("- **${s.name}**：环境「${s.environmentPrompt}」，光影「${s.lightingStyle}」")
            }
            appendLine()
        }

        targetEpisodes.forEach { ep ->
            val epTitle = ep.title.trim().ifBlank { "第${ep.episodeNumber}章" }
            appendLine("## 第${ep.episodeNumber}章：$epTitle")
            if (ep.synopsis.isNotBlank()) {
                appendLine("> 剧情梗概：${ep.synopsis.trim()}")
                appendLine()
            }
            if (ep.hookEnding.isNotBlank()) {
                appendLine("> 尾钩悬念：${ep.hookEnding.trim()}")
                appendLine()
            }
            val shots = episodeShotsMap[ep.id].orEmpty()
            appendLine("| 镜号 | 景别 | 画面描述 | 旁白 | 对白 | 时长 |")
            appendLine("| --- | --- | --- | --- | --- | --- |")
            if (shots.isEmpty()) {
                appendLine("| - | - | （本章节暂无分镜） | - | - | 0s |")
            } else {
                shots.forEach { shot ->
                    val scaleLabel = "${shot.scale.label}/${shot.cameraMovement.label}"
                    appendLine(
                        "| #${shot.shotIndex} | ${escapeMarkdownCell(scaleLabel)} | " +
                            "${escapeMarkdownCell(shot.visualPrompt)} | " +
                            "${escapeMarkdownCell(shot.narration)} | " +
                            "${escapeMarkdownCell(shot.dialogue)} | ${shot.durationSeconds}s |"
                    )
                }
            }
            appendLine()
        }
    }

    withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val outFile = File(exportsDir, "storyboard_${projectId}_${System.currentTimeMillis()}.md")
        atomicWriteText(outFile, markdown)
    }
}

internal suspend fun DramaRepository.exportLongFilmToGalleryImpl(
    videoPath: String,
    displayTitle: String
): Result<String> = runSuspendCatching {
    val cleanPath = videoPath.trim()
    require(cleanPath.isNotBlank()) { "成片视频路径不能为空" }
    val videoFile = File(cleanPath)
    val valid = withContext(Dispatchers.IO) {
        videoFile.exists() && videoFile.isFile && videoFile.length() > 0L
    }
    require(valid) { "成片视频文件不存在或为空：$cleanPath" }
    val safeTitle = displayTitle.trim()
        .ifBlank { videoFile.nameWithoutExtension.ifBlank { "Huangguo_LongFilm" } }
    episodeAssembler.saveToPublicMovies(videoFile, safeTitle)
}

internal suspend fun DramaRepository.cleanupCompletedEpisodeTempCacheImpl(projectId: String): Result<Long> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val episodes = dao.getProjectEpisodes(projectId).map { it.toDomain() }
    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val scenes = dao.getScenes(projectId).map { it.toDomain() }

    val protectedCanonicalPaths = withContext(Dispatchers.IO) {
        buildSet {
            episodes.forEach { ep ->
                resolveExistingLocalFile(ep.exportedVideoPath)?.let { file ->
                    add(runCatching { file.canonicalPath }.getOrElse { file.absolutePath })
                }
            }
            characters.forEach { char ->
                resolveExistingLocalFile(char.referenceImageUrl)?.let { file ->
                    add(runCatching { file.canonicalPath }.getOrElse { file.absolutePath })
                }
                resolveExistingLocalFile(char.voiceReferencePath)?.let { file ->
                    add(runCatching { file.canonicalPath }.getOrElse { file.absolutePath })
                }
            }
            scenes.forEach { scene ->
                resolveExistingLocalFile(scene.localImagePath)?.let { file ->
                    add(runCatching { file.canonicalPath }.getOrElse { file.absolutePath })
                }
                resolveExistingLocalFile(scene.referenceImageUrl)?.let { file ->
                    add(runCatching { file.canonicalPath }.getOrElse { file.absolutePath })
                }
            }
        }
    }

    val completedEpisodes = withContext(Dispatchers.IO) {
        episodes.filter { ep ->
            val path = ep.exportedVideoPath.trim()
            path.isNotBlank() && File(path).let { it.exists() && it.isFile && it.length() > 0L }
        }
    }

    val completedShots = if (completedEpisodes.isEmpty()) {
        emptyList()
    } else {
        val shotsByEpisodeId = dao.getProjectShots(projectId)
            .map { it.toDomain() }
            .groupBy { it.episodeId }
        completedEpisodes.flatMap { ep -> shotsByEpisodeId[ep.id].orEmpty() }
    }

    val deletedRawPaths = mutableSetOf<String>()
    val freedBytes = withContext(Dispatchers.IO) {
        var totalFreed = 0L
        val deletedCanonical = mutableSetOf<String>()

        for (shot in completedShots) {
            currentCoroutineContext().ensureActive()
            val rawPath = shot.localVideoPath.trim()
            if (rawPath.isBlank()) continue
            val clipFile = File(rawPath)
            if (!clipFile.exists() || !clipFile.isFile) continue
            if (clipFile.extension.equals("json", ignoreCase = true)) continue
            if (!isFileInsideDirectory(clipFile, shotsDir)) continue
            val canonical = runCatching { clipFile.canonicalPath }.getOrElse { clipFile.absolutePath }
            if (canonical in protectedCanonicalPaths || canonical in deletedCanonical) continue
            val size = clipFile.length()
            if (runCatching { clipFile.delete() }.getOrDefault(false)) {
                totalFreed += size
                deletedCanonical.add(canonical)
                deletedRawPaths.add(rawPath)
            }
        }

        listOf(shotsDir, audioDir, keyframesDir).forEach { dir ->
            if (!dir.exists() || !dir.isDirectory) return@forEach
            dir.walkTopDown().forEach { file ->
                currentCoroutineContext().ensureActive()
                if (!file.isFile) return@forEach
                val isTempFile = file.name.endsWith(".tmp", ignoreCase = true) ||
                    file.name.startsWith(".tmp_", ignoreCase = true)
                if (!isTempFile) return@forEach
                if (file.extension.equals("json", ignoreCase = true)) return@forEach
                val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                if (canonical in protectedCanonicalPaths || canonical in deletedCanonical) return@forEach
                val size = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    totalFreed += size
                    deletedCanonical.add(canonical)
                    deletedRawPaths.add(file.absolutePath)
                }
            }
        }

        val nowMs = System.currentTimeMillis()
        val composerGapsDir = appContext?.cacheDir?.let { File(it, COMPOSER_GAPS_DIR_NAME) }
        if (composerGapsDir != null && composerGapsDir.exists() && composerGapsDir.isDirectory) {
            composerGapsDir.walkTopDown().forEach { file ->
                currentCoroutineContext().ensureActive()
                if (!file.isFile) return@forEach
                val isStaleGapFile = isOrphanedTempFile(file) ||
                    (nowMs - file.lastModified() >= COMPOSER_GAPS_STALE_THRESHOLD_MS)
                if (!isStaleGapFile) return@forEach
                val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                if (canonical in protectedCanonicalPaths || canonical in deletedCanonical) return@forEach
                val size = file.length().coerceAtLeast(0L)
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    totalFreed += size
                    deletedCanonical.add(canonical)
                    deletedRawPaths.add(file.absolutePath)
                }
            }
        }

        totalFreed
    }

    if (deletedRawPaths.isNotEmpty()) {
        _readyVideoUris.update { it - deletedRawPaths }
    }
    freedBytes
}

internal suspend fun DramaRepository.inspectStorageUsageImpl(): StorageUsageReport = withContext(Dispatchers.IO) {
    var exportedVideosBytes = 0L
    var shotClipsBytes = 0L
    var visualAssetsBytes = 0L
    var audioBytes = 0L
    var tempFilesBytes = 0L
    var fileCount = 0
    val visitedCanonical = mutableSetOf<String>()

    fun scanDir(dir: File, onRegularFile: (Long) -> Unit) {
        if (!dir.exists() || !dir.isDirectory) return
        dir.walkTopDown().forEach { file ->
            if (!file.isFile) return@forEach
            val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            if (!visitedCanonical.add(canonical)) return@forEach
            val size = file.length().coerceAtLeast(0L)
            fileCount++
            if (isOrphanedTempFile(file)) {
                tempFilesBytes += size
            } else {
                onRegularFile(size)
            }
        }
    }

    scanDir(exportsDir) { exportedVideosBytes += it }
    scanDir(shotsDir) { shotClipsBytes += it }
    scanDir(keyframesDir) { visualAssetsBytes += it }
    scanDir(audioDir) { audioBytes += it }

    exportsDir.parentFile?.takeIf { it.exists() && it.isDirectory }?.listFiles()?.forEach { file ->
        if (!file.isFile || !isOrphanedTempFile(file)) return@forEach
        val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        if (!visitedCanonical.add(canonical)) return@forEach
        val size = file.length().coerceAtLeast(0L)
        fileCount++
        tempFilesBytes += size
    }

    val totalBytes = exportedVideosBytes + shotClipsBytes + visualAssetsBytes + audioBytes + tempFilesBytes
    StorageUsageReport(
        exportedVideosBytes = exportedVideosBytes,
        shotClipsBytes = shotClipsBytes,
        visualAssetsBytes = visualAssetsBytes,
        audioBytes = audioBytes,
        tempFilesBytes = tempFilesBytes,
        totalBytes = totalBytes,
        fileCount = fileCount
    )
}

internal suspend fun DramaRepository.cleanupOrphanedTempFilesImpl(): Result<Long> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        var freedBytes = 0L
        val deletedCanonical = mutableSetOf<String>()

        fun sweepTempFile(file: File) {
            if (!file.isFile || !isOrphanedTempFile(file)) return
            val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            if (canonical in deletedCanonical) return
            val size = file.length().coerceAtLeast(0L)
            if (runCatching { file.delete() }.getOrDefault(false)) {
                deletedCanonical.add(canonical)
                freedBytes += size
            }
        }

        listOf(exportsDir, shotsDir, keyframesDir, audioDir).forEach { dir ->
            if (!dir.exists() || !dir.isDirectory) return@forEach
            dir.walkTopDown().forEach { file ->
                currentCoroutineContext().ensureActive()
                sweepTempFile(file)
            }
        }

        exportsDir.parentFile?.takeIf { it.exists() && it.isDirectory }?.listFiles()?.forEach { file ->
            currentCoroutineContext().ensureActive()
            sweepTempFile(file)
        }

        val nowMs = System.currentTimeMillis()
        val composerGapsDir = appContext?.cacheDir?.let { File(it, COMPOSER_GAPS_DIR_NAME) }
        if (composerGapsDir != null && composerGapsDir.exists() && composerGapsDir.isDirectory) {
            composerGapsDir.walkTopDown().forEach { file ->
                currentCoroutineContext().ensureActive()
                if (!file.isFile) return@forEach
                val isStaleGapFile = isOrphanedTempFile(file) ||
                    (nowMs - file.lastModified() >= COMPOSER_GAPS_STALE_THRESHOLD_MS)
                if (!isStaleGapFile) return@forEach
                val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                if (canonical in deletedCanonical) return@forEach
                val size = file.length().coerceAtLeast(0L)
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deletedCanonical.add(canonical)
                    freedBytes += size
                }
            }
        }

        freedBytes
    }
}

@OptIn(UnstableApi::class)
internal suspend fun DramaRepository.exportEpisodeAudiobookImpl(episodeId: String): Result<Pair<File, File>> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    require(shots.isNotEmpty()) { "当前章节暂无分镜，无法导出有声剧" }

    withContext(Dispatchers.IO) {
        val wavFiles = shots.mapNotNull { shot ->
            resolveExistingLocalFile(shot.localAudioPath)
        }
        require(wavFiles.isNotEmpty()) { "当前章节暂无可用的分镜配音 WAV 文件，请先生成配音" }
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val timestamp = System.currentTimeMillis()
        val safeEpId = sanitizeToken(episode.id, "episode")
        val wavFile = File(exportsDir, "audiobook_${safeEpId}_$timestamp.wav")
        val lrcFile = File(exportsDir, "audiobook_${safeEpId}_$timestamp.lrc")

        GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
            wavFiles = wavFiles,
            silenceGapMs = 350,
            outputFile = wavFile
        )
        SrtSubtitleExporter.exportLrc(shots, lrcFile) { shot ->
            resolveShotAudioOrFallbackDurationMs(shot)
        }
        wavFile to lrcFile
    }
}

internal suspend fun DramaRepository.exportEpisodeWebVttImpl(episodeId: String): Result<File> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    require(shots.isNotEmpty()) { "当前剧集暂无分镜，无法导出 WebVTT 字幕" }
    withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val outFile = File(exportsDir, "Huangguo_${sanitizeToken(episodeId, "episode")}.vtt")
        SrtSubtitleExporter.exportWebVtt(shots, outFile) { shot ->
            resolveShotSubtitleDurationMs(shot)
        }
    }
}

internal suspend fun DramaRepository.importEditedSrtToEpisodeImpl(episodeId: String, srtContent: String): Result<Int> =
    runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        require(srtContent.isNotBlank()) { "SRT 字幕内容不能为空" }
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        require(shots.isNotEmpty()) { "当前剧集暂无分镜，无法回导字幕" }

        val entries = SrtSubtitleExporter.parseSrtEntries(srtContent)
        require(entries.isNotEmpty()) { "未从 SRT 文本中解析出有效字幕条目" }

        // 按时间线映射镜头：一镜可导出多条字幕，无对白镜头没有条目，
        // 逐条按序号回写会把第一镜的后续条目写进第二镜。无法对应到任何镜头的条目一律拒绝。
        val windows = withContext(Dispatchers.IO) { buildSrtImportWindows(episodeId, shots) }
        val windowsByShotId = windows.associateBy { it.shotId }
        val characterNames = dao.getCharacters(episode.projectId).associate { it.id to it.name }
        val entriesByShotId = LinkedHashMap<String, MutableList<ParsedSrtEntry>>()
        for (entry in entries) {
            val window = windows.firstOrNull {
                entry.startMs >= it.startMs && entry.endMs <= it.endMs && entry.endMs > entry.startMs
            }
            requireNotNull(window) { "第 ${entry.index} 条字幕无法对应到单个分镜时间线，请检查时间码" }
            entriesByShotId.getOrPut(window.shotId) { mutableListOf() }.add(entry)
        }

        val now = System.currentTimeMillis()
        val updatedShots = mutableListOf<StoryboardShot>()
        for (shot in shots) {
            val shotEntries = entriesByShotId[shot.id]?.sortedBy { it.startMs } ?: continue
            val window = windowsByShotId.getValue(shot.id)
            val speaker = resolveSubtitleSpeaker(shot, characterNames)
            val originalEntries = SrtSubtitleExporter.parseSrtEntries(
                SrtSubtitleExporter.buildEpisodeSrt(
                    shots = listOf(shot),
                    durationResolverMs = { window.endMs - window.startMs },
                    speakerResolver = { speaker },
                    startOffsetMs = window.startMs
                )
            )
            if (shotEntries.map { it.text } == originalEntries.map { it.text }) continue

            val rawText = shotEntries
                .joinToString("\n") { it.text.trim() }
                .trim()
            if (rawText.isEmpty()) continue

            val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val narrationLines = mutableListOf<String>()
            val dialogueLines = mutableListOf<String>()
            var hasExplicitNarrationTag = false

            for (line in lines) {
                val stripped = stripNarrationPrefix(line)
                if (stripped != null) {
                    hasExplicitNarrationTag = true
                    if (stripped.isNotEmpty()) narrationLines.add(stripped)
                } else {
                    dialogueLines.add(if (speaker.isNotEmpty()) line.removePrefix("【$speaker】").trimStart() else line)
                }
            }

            val updated = when {
                hasExplicitNarrationTag -> shot.copy(
                    narration = joinWrappedSubtitleLines(narrationLines),
                    dialogue = if (dialogueLines.isNotEmpty()) {
                        joinWrappedSubtitleLines(dialogueLines)
                    } else {
                        shot.dialogue
                    },
                    updatedAt = now
                )
                shot.narration.isNotBlank() && shot.dialogue.isBlank() -> shot.copy(
                    narration = joinWrappedSubtitleLines(lines),
                    updatedAt = now
                )
                else -> shot.copy(
                    dialogue = joinWrappedSubtitleLines(dialogueLines),
                    updatedAt = now
                )
            }
            if (updated.narration != shot.narration || updated.dialogue != shot.dialogue) {
                updatedShots.add(updated)
            }
        }

        if (updatedShots.isNotEmpty()) {
            episodeShotMutationLock(episodeId).withLock {
                runInRoomTransaction {
                    for (edited in updatedShots) {
                        val current = dao.getShot(edited.id)?.toDomain()
                        require(current?.episodeId == episodeId) { "分镜已变更，请重新导出字幕后再回导" }
                        val original = shots.first { it.id == edited.id }
                        require(current.narration == original.narration && current.dialogue == original.dialogue) {
                            "分镜对白或旁白已变更，请重新导出字幕后再回导"
                        }
                        dao.upsertShot(current.copy(
                            narration = edited.narration,
                            dialogue = edited.dialogue,
                            updatedAt = now
                        ).toEntity())
                    }
                }
            }
        }
        updatedShots.size
    }

/** SRT 回导用的镜头时间窗口（与导出侧使用同一套时长规则）。 */
private data class SrtImportWindow(
    val shotId: String,
    val startMs: Long,
    val endMs: Long
)

private suspend fun DramaRepository.buildSrtImportWindows(
    episodeId: String,
    shots: List<StoryboardShot>
): List<SrtImportWindow> {
    val timeline = buildEpisodeTimeline(episodeId, shots)
    if (timeline.hasFilmShots) {
        return timeline.entries.map { entry ->
            SrtImportWindow(
                shotId = entry.shotId,
                startMs = entry.startMs,
                endMs = entry.startMs + entry.durationMs
            )
        }
    }
    // 尚未生成成片：退回与导出侧一致的估算时长
    var cursorMs = 0L
    return shots.map { shot ->
        val durationMs = resolveProbedEffectiveShotDurationMs(shot).coerceAtLeast(1L)
        val window = SrtImportWindow(shotId = shot.id, startMs = cursorMs, endMs = cursorMs + durationMs)
        cursorMs += durationMs
        window
    }
}

/**
 * 合并被导出侧换行拆开的字幕行：中文之间不补空格（否则原样往返会凭空多出空格），
 * 其他情况补一个空格。
 */
private fun joinWrappedSubtitleLines(lines: List<String>): String {
    if (lines.isEmpty()) return ""
    val builder = StringBuilder(lines.first())
    for (i in 1 until lines.size) {
        val prev = builder.lastOrNull()
        val next = lines[i].firstOrNull()
        val bothCjk = prev != null && next != null && isCjkChar(prev) && isCjkChar(next)
        if (!bothCjk) builder.append(' ')
        builder.append(lines[i])
    }
    return builder.toString()
}

private fun isCjkChar(ch: Char): Boolean {
    val code = ch.code
    return code in 0x4E00..0x9FFF ||
        code in 0x3400..0x4DBF ||
        code in 0x3000..0x303F ||
        code in 0xFF00..0xFFEF
}

internal suspend fun DramaRepository.exportStoryboardHtmlImpl(episodeId: String): Result<File> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
    val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    val charactersById = dao.getCharacters(project.id).map { it.toDomain() }.associateBy { it.id }
    val scenesById = dao.getScenes(project.id).map { it.toDomain() }.associateBy { it.id }
    val reviewNotesByShotId = shotReviewNoteStore.getNotesForEpisode(episodeId).groupBy { it.shotId }
    val totalDurationSec = shots.sumOf { it.durationSeconds.coerceAtLeast(1) }

    withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val outFile = File(exportsDir, "storyboard_${sanitizeToken(episode.id, "ep")}_${System.currentTimeMillis()}.html")
        val tmpFile = File(outFile.parentFile ?: exportsDir, ".tmp_${System.nanoTime()}_${outFile.name}")
        try {
            FileOutputStream(tmpFile).use { fos ->
                BufferedWriter(OutputStreamWriter(fos, Charsets.UTF_8), 16 * 1024).use { writer ->
                    fun writeLine(line: String) {
                        writer.write(line)
                        writer.write("\n")
                    }

                    writeLine("<!DOCTYPE html>")
                    writeLine("<html lang=\"zh-CN\">")
                    writeLine("<head>")
                    writeLine("<meta charset=\"UTF-8\" />")
                    writeLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\" />")
                    writeLine("<title>${escapeHtml(project.title)} · 第${episode.episodeNumber}章 图文分镜导演表</title>")
                    writeLine("<style>")
                    writeLine("body{font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;margin:0;padding:24px;background:#0f172a;color:#e2e8f0;line-height:1.6;}")
                    writeLine(".header{border-bottom:2px solid #f59e0b;padding-bottom:16px;margin-bottom:24px;}")
                    writeLine(".header h1{margin:0 0 8px 0;font-size:24px;color:#fbbf24;}")
                    writeLine(".meta{font-size:13px;color:#94a3b8;display:flex;flex-wrap:wrap;gap:14px;}")
                    writeLine(".shot-card{display:flex;gap:16px;background:#1e293b;border:1px solid #334155;border-radius:10px;padding:14px;margin-bottom:16px;page-break-inside:avoid;}")
                    writeLine(".thumb{width:220px;min-width:220px;height:132px;border-radius:8px;overflow:hidden;background:#020617;display:flex;align-items:center;justify-content:center;color:#64748b;font-size:12px;border:1px solid #334155;}")
                    writeLine(".thumb img{width:100%;height:100%;object-fit:cover;}")
                    writeLine(".body{flex:1;min-width:0;}")
                    writeLine(".shot-title{font-weight:700;color:#f8fafc;margin-bottom:6px;font-size:15px;}")
                    writeLine(".badges{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:8px;}")
                    writeLine(".badge{background:#334155;color:#fcd34d;padding:2px 8px;border-radius:999px;font-size:11px;}")
                    writeLine(".field{font-size:13px;margin:4px 0;}")
                    writeLine(".label{color:#94a3b8;font-weight:600;}")
                    writeLine("@media print{body{background:#ffffff;color:#111827;padding:12px;}.header{border-bottom-color:#111827;}.header h1{color:#111827;}.meta,.label{color:#4b5563;}.shot-card{background:#ffffff;border:1px solid #d1d5db;box-shadow:none;}.shot-title{color:#111827;}.badge{background:#f3f4f6;color:#111827;border:1px solid #d1d5db;}.thumb{background:#f9fafb;border-color:#d1d5db;}}")
                    writeLine("</style>")
                    writeLine("</head>")
                    writeLine("<body>")
                    writeLine("<div class=\"header\">")
                    writeLine("<h1>${escapeHtml(project.title)} · 第${episode.episodeNumber}章 ${escapeHtml(episode.title)}</h1>")
                    writeLine("<div class=\"meta\">")
                    writeLine("<span>题材：${escapeHtml(project.genre.label)}</span>")
                    writeLine("<span>画幅：${escapeHtml(project.aspectRatio)}</span>")
                    writeLine("<span>总镜数：${shots.size} 镜</span>")
                    writeLine("<span>预计时长：${totalDurationSec} 秒</span>")
                    writeLine("</div>")
                    if (episode.synopsis.isNotBlank()) {
                        writeLine("<p class=\"field\"><span class=\"label\">剧情梗概：</span>${escapeHtml(episode.synopsis)}</p>")
                    }
                    if (episode.hookEnding.isNotBlank()) {
                        writeLine("<p class=\"field\"><span class=\"label\">尾钩悬念：</span>${escapeHtml(episode.hookEnding)}</p>")
                    }
                    writeLine("</div>")

                    if (shots.isEmpty()) {
                        writeLine("<p>当前章节暂无分镜。</p>")
                    } else {
                        shots.forEach { shot ->
                            currentCoroutineContext().ensureActive()
                            val kfFile = resolveExistingLocalFile(shot.keyframeLocalPath)
                                ?.takeIf { it.length() <= DramaRepository.MAX_HTML_INLINE_IMAGE_BYTES && it.canRead() }
                            val sceneName = scenesById[shot.sceneId]?.name.orEmpty().ifBlank { "未绑定场景" }
                            val charNames = shot.characterIds.mapNotNull { charactersById[it]?.name }
                                .joinToString("、")
                                .ifBlank { "无绑定角色" }
                            writeLine("<div class=\"shot-card\">")
                            writeLine("<div class=\"thumb\">")
                            if (kfFile != null) {
                                val mime = resolveInlineImageMimeType(kfFile)
                                writer.write("<img src=\"data:$mime;base64,")
                                streamFileAsBase64(kfFile, writer)
                                writeLine("\" alt=\"镜#${shot.shotIndex}\" />")
                            } else {
                                writeLine("<span>镜 #${shot.shotIndex} 暂无关键帧</span>")
                            }
                            writeLine("</div>")
                            writeLine("<div class=\"body\">")
                            writeLine("<div class=\"shot-title\">镜 #${shot.shotIndex} · ${escapeHtml(shot.scale.label)} / ${escapeHtml(shot.cameraMovement.label)}</div>")
                            writeLine("<div class=\"badges\">")
                            writeLine("<span class=\"badge\">${shot.durationSeconds}s</span>")
                            writeLine("<span class=\"badge\">情绪：${escapeHtml(shot.emotionMood.ifBlank { "常规" })}</span>")
                            writeLine("<span class=\"badge\">场景：${escapeHtml(sceneName)}</span>")
                            writeLine("<span class=\"badge\">角色：${escapeHtml(charNames)}</span>")
                            if (shot.transitionType.isNotBlank()) {
                                writeLine("<span class=\"badge\">转场：${escapeHtml(shot.transitionType)}</span>")
                            }
                            writeLine("</div>")
                            writeLine("<div class=\"field\"><span class=\"label\">画面描述：</span>${escapeHtml(shot.visualPrompt.ifBlank { "-" })}</div>")
                            if (shot.narration.isNotBlank()) {
                                writeLine("<div class=\"field\"><span class=\"label\">旁白：</span>${escapeHtml(shot.narration)}</div>")
                            }
                            if (shot.dialogue.isNotBlank()) {
                                writeLine("<div class=\"field\"><span class=\"label\">对白：</span>${escapeHtml(shot.dialogue)}</div>")
                            }
                            if (shot.sfxCue.isNotBlank()) {
                                writeLine("<div class=\"field\"><span class=\"label\">音效提示：</span>${escapeHtml(shot.sfxCue)}</div>")
                            }
                            val shotNotes = reviewNotesByShotId[shot.id].orEmpty()
                            if (shotNotes.isNotEmpty()) {
                                val notesSummary = shotNotes.joinToString("；") { note ->
                                    val statusText = if (note.resolved) "已解决" else "待返修"
                                    "[${note.tag.label}/$statusText] ${note.comment}"
                                }
                                writeLine("<div class=\"field\"><span class=\"label\">导演审片批注：</span>${escapeHtml(notesSummary)}</div>")
                            }
                            writeLine("</div>")
                            writeLine("</div>")
                        }
                    }
                    writeLine("</body>")
                    writeLine("</html>")
                    writer.flush()
                    runCatching { fos.fd.sync() }
                }
            }
            replaceFileAtomically(tmpFile, outFile)
            outFile
        } catch (t: Throwable) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw t
        }
    }
}

internal suspend fun DramaRepository.exportMultiChapterJianyingDraftImpl(
    projectId: String,
    episodeIds: List<String>
): Result<File> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val allEpisodes = dao.getProjectEpisodes(projectId)
        .map { it.toDomain() }
        .sortedBy { it.episodeNumber }
    require(allEpisodes.isNotEmpty()) { "当前项目暂无章节，无法导出多章剪映草稿" }

    val episodeById = allEpisodes.associateBy { it.id }
    val targetEpisodes = if (episodeIds.isNotEmpty()) {
        episodeIds.mapNotNull { episodeById[it.trim()] }.distinctBy { it.id }
    } else {
        allEpisodes
    }
    require(targetEpisodes.isNotEmpty()) { "未找到指定的可导出章节" }

    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val shotsByEpisodeId = dao.getProjectShots(projectId)
        .map { it.toDomain() }
        .groupBy { it.episodeId }
        .mapValues { (_, list) -> list.sortedBy { it.shotIndex } }
    val timelines = targetEpisodes.associate { episode ->
        episode.id to buildEpisodeTimeline(episode.id, shotsByEpisodeId[episode.id].orEmpty())
    }
    val chapters = targetEpisodes.map { ep ->
        val shots = shotsByEpisodeId[ep.id].orEmpty()
        ep to timelines.getValue(ep.id).selectShots(shots)
    }

    withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val safeProjId = sanitizeToken(project.id, "proj")
        val outputZipFile = File(exportsDir, "jianying_multi_${safeProjId}_${System.currentTimeMillis()}.zip")
        jianyingExporter.exportMultiChapterJianyingDraft(
            project = project,
            chapters = chapters,
            outputZipFile = outputZipFile,
            characters = characters,
            shotPlans = timelines.values.flatMap { it.entries }.associateBy { it.shotId },
            boundariesByEpisode = timelines.mapValues { it.value.boundaries }
        )
    }
}

internal suspend fun DramaRepository.generateCustomLongFilmCoverImpl(
    projectId: String,
    customTitle: String,
    customSubtitle: String,
    badgeText: String
): Result<File> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val episodes = dao.getProjectEpisodes(projectId).map { it.toDomain() }.sortedBy { it.episodeNumber }
    val shots = dao.getProjectShots(projectId).map { it.toDomain() }.sortedBy { it.shotIndex }
    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val scenes = dao.getScenes(projectId).map { it.toDomain() }

    val coverEpisode = episodes.firstOrNull() ?: Episode(
        id = "ep_cover_${project.id}",
        projectId = project.id,
        episodeNumber = 1,
        title = customTitle.trim().ifBlank { project.title },
        synopsis = customSubtitle.trim().ifBlank { project.logline }
    )

    withContext(Dispatchers.IO) {
        val backdrop = resolveBestCoverBackdrop(shots, characters, scenes)
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val outputFile = File(exportsDir, "cover_custom_${sanitizeToken(project.id, "proj")}_${System.currentTimeMillis()}.png")
        DramaCoverPosterGenerator.generateCoverPoster(
            project = project,
            episode = coverEpisode,
            outputFile = outputFile,
            backdropImageFile = backdrop,
            aspectRatio = project.aspectRatio,
            customTitle = customTitle.trim(),
            customSubtitle = customSubtitle.trim(),
            badgeText = badgeText.trim()
        )
    }
}

internal suspend fun DramaRepository.buildPublishMetadataKitImpl(
    projectId: String,
    episodeIds: List<String>): Result<String> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val allEpisodes = dao.getProjectEpisodes(projectId)
        .map { it.toDomain() }
        .sortedBy { it.episodeNumber }
    require(allEpisodes.isNotEmpty()) { "当前项目暂无章节，无法生成发布物料包" }

    val episodeById = allEpisodes.associateBy { it.id }
    val targetEpisodes = if (episodeIds.isNotEmpty()) {
        episodeIds.mapNotNull { episodeById[it.trim()] }.distinctBy { it.id }
    } else {
        allEpisodes
    }
    require(targetEpisodes.isNotEmpty()) { "未找到指定的发布章节" }

    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val firstEp = targetEpisodes.first()
    val lastEp = targetEpisodes.last()
    val hookSnippet = targetEpisodes.firstNotNullOfOrNull { it.hookEnding.trim().takeIf { h -> h.isNotBlank() } }
        ?: project.logline.take(24)

    val shotsByEpisodeId = dao.getProjectShots(projectId)
        .map { it.toDomain() }
        .groupBy { it.episodeId }
        .mapValues { (_, list) -> list.sortedBy { it.shotIndex } }

    var cursorMs = 0L
    val timestampLines = mutableListOf<String>()
    for (ep in targetEpisodes) {
        val shots = shotsByEpisodeId[ep.id].orEmpty()
        val epLabel = ep.title.trim().ifBlank { "第${ep.episodeNumber}章" }
        timestampLines.add("${formatMediaTimestamp(cursorMs)} 第${ep.episodeNumber}章 $epLabel")
        val epDurationMs = withContext(Dispatchers.IO) {
            val exported = resolveExistingLocalFile(ep.exportedVideoPath)
            if (exported != null) {
                resolveVideoDurationMs(exported, shots)
            } else {
                shots.sumOf { s ->
                    s.audioDurationMs.takeIf { it > 0L } ?: (s.durationSeconds.coerceAtLeast(1) * 1000L)
                }.coerceAtLeast(1000L)
            }
        }
        cursorMs += epDurationMs
    }

    val leadNames = characters.take(4).joinToString("、") { it.name }.ifBlank { "原著核心主角" }
    val rangeLabel = if (targetEpisodes.size == 1) {
        "第${firstEp.episodeNumber}章"
    } else {
        "第${firstEp.episodeNumber}-${lastEp.episodeNumber}章合集"
    }

    buildString {
        appendLine("【备选爆款标题（3个）】")
        appendLine("1. 《${project.title}》$rangeLabel｜$hookSnippet")
        appendLine("2. 一口气看完《${project.title}》(${targetEpisodes.size}章连播)：${project.genre.label}高能名场面全收录")
        appendLine("3. 【AI影视长片】《${project.title}》$rangeLabel · ${project.aspectRatio}电影级原著忠实改编")
        appendLine()
        appendLine("【作品简介】")
        appendLine("《${project.title}》改编自原著小说（${project.genre.label}），本片收录$rangeLabel，围绕${leadNames}展开：${project.logline.trim()}")
        appendLine()
        appendLine("【章节时间码】")
        timestampLines.forEach { appendLine(it) }
        appendLine()
        appendLine("【推荐发布标签】")
        val cleanTagTitle = project.title.replace(Regex("\\s+"), "")
        val cleanTagGenre = project.genre.label.replace(Regex("\\s+"), "")
        appendLine("#AI短剧 #$cleanTagGenre #$cleanTagTitle #小说影视化 #AI电影 #一口气看完")
        appendLine()
        appendLine("【AI 创作声明】")
        appendLine("本视频由 AI 辅助创作生成（包含 AI 分镜、画面合成与智能配音），剧情为虚构演绎，仅供娱乐欣赏。")
    }.trim()
}

internal fun DramaRepository.resolveInlineImageMimeType(file: File): String =
    when (file.extension.lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        else -> "image/png"
    }

internal fun DramaRepository.streamFileAsBase64(file: File, writer: BufferedWriter) {
    val chunkSize = 12 * 1024 // Multiple of 3 bytes (4096 * 3) to avoid mid-stream Base64 padding
    val buffer = ByteArray(chunkSize)
    BufferedInputStream(FileInputStream(file)).use { input ->
        while (true) {
            var filled = 0
            while (filled < chunkSize) {
                val read = input.read(buffer, filled, chunkSize - filled)
                if (read < 0) break
                filled += read
            }
            if (filled == 0) break
            writer.write(Base64.encodeToString(buffer, 0, filled, Base64.NO_WRAP))
            if (filled < chunkSize) break
        }
    }
}

internal fun DramaRepository.encodeImageFileAsDataUri(path: String): String? {
    val file = resolveExistingLocalFile(path) ?: return null
    if (file.length() > DramaRepository.MAX_HTML_INLINE_IMAGE_BYTES) return null
    return runCatching {
        val bytes = file.readBytes()
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val mime = resolveInlineImageMimeType(file)
        "data:$mime;base64,$b64"
    }.getOrNull()
}

internal fun DramaRepository.escapeHtml(raw: String): String = raw
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")
    .replace("'", "&#39;")

internal fun DramaRepository.escapeMarkdownCell(raw: String): String {
    val cleaned = raw.trim()
        .replace("\r\n", " ")
        .replace("\n", " ")
        .replace("\r", " ")
        .replace("|", "\\|")
    return cleaned.ifBlank { "-" }
}

internal fun DramaRepository.resolveBestCoverBackdrop(
    shots: List<StoryboardShot>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>
): File? {
    shots.firstNotNullOfOrNull { resolveExistingLocalFile(it.keyframeLocalPath) }?.let { return it }
    characters.firstNotNullOfOrNull { resolveExistingLocalFile(it.referenceImageUrl) }?.let { return it }
    scenes.firstNotNullOfOrNull {
        resolveExistingLocalFile(it.localImagePath) ?: resolveExistingLocalFile(it.referenceImageUrl)
    }?.let { return it }
    return null
}

internal fun DramaRepository.isOrphanedTempFile(file: File): Boolean =
    file.isFile && (
        file.name.endsWith(".tmp", ignoreCase = true) ||
            file.name.startsWith(".tmp_", ignoreCase = true)
        )

internal fun DramaRepository.estimateRequiredExportBytes(
    inputFiles: Collection<File>,
    multiplier: Double = 1.5,
    minBytes: Long = 32L * 1024L * 1024L
): Long {
    val totalInputBytes = inputFiles.fold(0L) { acc, file ->
        val len = if (file.exists() && file.isFile) file.length().coerceAtLeast(0L) else 0L
        if (Long.MAX_VALUE - acc < len) Long.MAX_VALUE else acc + len
    }
    val scaled = (totalInputBytes.toDouble() * multiplier.coerceAtLeast(1.0)).toLong().coerceAtLeast(0L)
    return maxOf(scaled, minBytes)
}
