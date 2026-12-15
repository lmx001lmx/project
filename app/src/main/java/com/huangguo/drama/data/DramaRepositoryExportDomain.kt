package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.comic.ComicBookStore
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.DramaCoverPosterGenerator
import com.huangguo.drama.media.ActiveMediaWork
import com.huangguo.drama.media.soundEffectParts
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
import com.huangguo.drama.media.isEpisodeSubtitle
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
import kotlinx.coroutines.sync.Mutex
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
    createdFiles: MutableList<File>,
    fromJson: Boolean
): CloneAssetsBundle = withContext(Dispatchers.IO) {
    val copiedByCanonical = LinkedHashMap<String, String>()
    val copyContext = currentCoroutineContext()
    // JSON contains references, not grants. Only reuse managed media or an existing source row's media.
    val managed = (listOf(shotsDir, keyframesDir, audioDir, exportsDir, shotTakesRootDir,
        File(sidecarRootDir, "lipsync"), characterTurnaroundsDir) + sidecarRootDir.portableAssetDirectories())
        .map { it.canonicalFile.toPath() }
    val existingPaths = if (fromJson) requireRoomTransaction {
        val id = remapped.sourceProjectId
        buildSet {
            dao.getEpisodeSummaries(id).forEach { add(it.exportedVideoPath) }
            dao.getProjectShots(id).forEach { addAll(it.toDomain().localMediaPaths()) }
            dao.getProjectTakes(id).forEach { add(it.localVideoPath) }
            dao.getCharacters(id).forEach { addAll(it.toDomain().localMediaPaths()) }
            dao.getScenes(id).forEach { addAll(it.toDomain().localMediaPaths()) }
        }
    } else emptySet<String>()
    val mediaExtensions = setOf("mp4", "mov", "webm", "mkv", "m4v", "jpg", "jpeg", "png", "webp",
        "avif", "heic", "gif", "wav", "aac", "m4a", "mp3", "ogg", "opus", "flac")
    fun cloneLocalPath(rawPath: String, targetDir: File, prefix: String): String {
        copyContext.ensureActive()
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty() ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true) ||
            trimmed.startsWith("android.resource://", ignoreCase = true)
        ) {
            if (fromJson && (trimmed.startsWith("content:", true) || trimmed.startsWith("android.resource:", true))) return ""
            return rawPath
        }
        val source = File(trimmed.removePrefix("file://"))
        if (!source.isAbsolute && prefix == "clone_sfx" && '/' !in trimmed && ':' !in trimmed) return rawPath
        val srcFile = source.canonicalFile
        if (fromJson) {
            if (!srcFile.isFile) return ""
            require(source.isAbsolute && srcFile.extension.lowercase(Locale.ROOT) in mediaExtensions &&
                (managed.any { srcFile.toPath().startsWith(it) } || srcFile.path in existingPaths)) {
                "JSON 备份引用了非工程素材，请改用便携工程包"
            }
        }
        if (!srcFile.isFile) return rawPath
        val canonicalKey = srcFile.path
        copiedByCanonical[canonicalKey]?.let { return it }
        if (!targetDir.exists()) targetDir.mkdirs()
        val ext = srcFile.extension
            .trim()
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]"), "")
            .ifBlank { "bin" }
        val dstFile = File.createTempFile("${prefix}_", ".$ext", targetDir)
        createdFiles.add(dstFile)
        atomicCopyFile(srcFile, dstFile)
        copiedByCanonical[canonicalKey] = dstFile.absolutePath
        return dstFile.absolutePath
    }

    val charsCloned = remapped.characters.map { ch ->
        ch.copy(
            voiceReferencePath = cloneLocalPath(ch.voiceReferencePath, audioDir, "clone_voice_${sanitizeToken(ch.id, "char")}"),
            voiceReferenceUrl = cloneLocalPath(ch.voiceReferenceUrl, audioDir, "clone_voice_ref_${sanitizeToken(ch.id, "char")}"),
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
            sfxCue = soundEffectParts(sh.sfxCue).joinToString(" + ") { cloneLocalPath(it, audioDir, "clone_sfx") },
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

internal fun episodeCoverFile(exportsDir: File, projectId: String, episodeId: String, ratio: String): File {
    val key = UUID.nameUUIDFromBytes("$projectId\u0000$episodeId".toByteArray())
    val slug = ratio.trim().replace(':', 'x')
    require(Regex("[0-9]+x[0-9]+").matches(slug)) { "封面画幅无效" }
    val safeId = projectId.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
    return File(exportsDir, "cover_${safeId}_id_${key}_$slug.png")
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
                name.startsWith("cover_${cleanId}_ep${episodeNumber}_") ||
                name.startsWith("cover_${safeId}_ep${episodeNumber}_")
        }
        return epCandidates.sortedWith(comparator).firstOrNull()
            ?: candidates.firstOrNull { it.name.startsWith("cover_custom_${safeId}_") }
    }
    return candidates.sortedWith(comparator).firstOrNull()
}

internal fun selectPublishSubtitles(files: List<File>, exportedAt: Long): Pair<List<File>, List<File>> =
    files.partition { it.parentFile?.name != "drafts" && it.isFile && it.length() > 0 && it.canRead() && it.lastModified() >= exportedAt }

internal fun DramaRepository.findEpisodeSubtitleFilesImpl(projectId: String, episodeId: String): List<File> {
    val cleanProjectId = projectId.trim()
    val cleanEpisodeId = episodeId.trim()
    if (cleanProjectId.isEmpty() && cleanEpisodeId.isEmpty()) return emptyList()
    if (!exportsDir.exists() || !exportsDir.isDirectory) return emptyList()
    val safeProjectId = if (cleanProjectId.isNotEmpty()) sanitizeToken(cleanProjectId, "proj") else ""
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
            if (cleanEpisodeId.isNotEmpty()) return@filter file.isEpisodeSubtitle(cleanEpisodeId)
            cleanProjectId.isNotEmpty() && (
                name.startsWith("longfilm_${cleanProjectId}_") ||
                    (safeProjectId.isNotEmpty() && name.startsWith("longfilm_${safeProjectId}_"))
                )
        }
        .distinctBy { it.absolutePath }
        .sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name })
}

private suspend fun DramaRepository.backupSnapshot(projectId: String) = requireRoomTransaction {
    ProjectBackupPayload(
        project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在"),
        characters = dao.getCharacters(projectId).map { it.toDomain() },
        scenes = dao.getScenes(projectId).map { it.toDomain() },
        episodes = dao.getProjectEpisodes(projectId).map { it.toDomain() },
        shots = dao.getProjectShots(projectId).map { it.toDomain() }
            .sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex }),
        takes = dao.getProjectTakes(projectId).map { it.toDomain() }
    )
}

internal suspend fun DramaRepository.exportProjectBackupJsonImpl(
    projectId: String,
    outputDir: File?): Result<ProjectBackupSummary> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val snapshot = backupSnapshot(projectId)
    val targetDir = outputDir ?: File(exportsDir, "backups")
    withContext(Dispatchers.IO) {
        ProjectBackupManager.exportProjectBackup(
            project = snapshot.project,
            characters = snapshot.characters,
            scenes = snapshot.scenes,
            episodes = snapshot.episodes,
            shots = snapshot.shots,
            takes = snapshot.takes,
            outputDir = targetDir
        )
    }
}

internal suspend fun DramaRepository.importProjectBackupJsonImpl(backupFile: File): Result<DramaProject> = runSuspendCatching {
    val remapped = withContext(Dispatchers.IO) {
        ProjectBackupManager.importProjectBackup(backupFile)
    }
    insertIndependentProject(remapped, fromJson = true)
}

private suspend fun DramaRepository.insertIndependentProject(remapped: RemappedProjectBackup, fromJson: Boolean = false): DramaProject {
    val created = mutableListOf<File>()
    var committed = false
    try {
        val cloned = cloneRemappedBackupMedia(remapped, created, fromJson)
        currentCoroutineContext().ensureActive()
        // importPortableRows 是 ABORT + @Transaction。提交结果确定前不响应取消，避免误删已提交的媒体。
        withContext(NonCancellable) {
            dao.importPortableRows(
                remapped.project.toEntity(), cloned.characters.map { it.toEntity() },
                cloned.scenes.map { it.toEntity() }, cloned.episodes.map { it.toEntity() },
                cloned.shots.map { it.toEntity() }, cloned.takes.map { it.toEntity() }
            )
            committed = true
        }
        return remapped.project
    } catch (t: Throwable) {
        if (committed) throw t
        withContext(NonCancellable + Dispatchers.IO) {
            for (file in created) {
                runCatching { java.nio.file.Files.deleteIfExists(file.toPath()) }.onFailure { t.addSuppressed(it) }
            }
            // 仅尝试移除已空的副本版本目录，绝不级联删除冲突 ID 对应的原有工程。
            created.mapNotNull { it.parentFile }.distinct().filter { it.parentFile == shotTakesRootDir }
                .forEach { dir -> runCatching { dir.delete() } }
        }
        throw t
    }
}

internal suspend fun DramaRepository.duplicateProjectImpl(projectId: String): Result<DramaProject> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val source = backupSnapshot(projectId)
    val remapped = ProjectBackupManager.remapIdentifiers(source)
    val clonedProject = remapped.project.copy(
        title = "${remapped.project.title} (副本)",
        isPublishedToTheater = false,
        updatedAt = System.currentTimeMillis()
    )
    insertIndependentProject(remapped.copy(project = clonedProject))
}

internal suspend fun DramaRepository.exportPortableProjectArchiveImpl(
    projectId: String,
    outputZipFile: File
): Result<File> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val snapshot = backupSnapshot(projectId)
    val project = snapshot.project
    val characters = snapshot.characters
    val scenes = snapshot.scenes
    val episodes = snapshot.episodes
    val shots = snapshot.shots
    val takes = snapshot.takes

    val projectEpisodeIds = episodes.map { it.id }.toSet()
    val projectShotIds = shots.map { it.id }.toSet()

    val sidecarBundle = withContext(Dispatchers.IO) {
        val glossaryJson = glossaryFile(projectId).takeUnless { java.nio.file.Files.notExists(it.toPath()) }
            ?.readText(Charsets.UTF_8)?.also { repoJson.decodeFromString<ProjectGlossaryConfig>(it) }

        val lockedShotIds = getLockedShotIds()
            .filterTo(LinkedHashSet()) { it in projectShotIds }

        val episodeBgmFiles = LinkedHashMap<String, File>()
        for (episode in episodes) {
            val pointer = File(episodeBgmDir, "${sanitizeEpisodeBgmId(episode.id)}.path")
            if (!java.nio.file.Files.notExists(pointer.toPath())) {
                val path = pointer.readText().trim()
                if (path.isEmpty()) continue // an explicit removal of a previous binding
                val file = File(path)
                require(file.isFile && file.canRead() && file.length() > 0L) { "第${episode.episodeNumber}章配乐缺失：${file.name}" }
                episodeBgmFiles[episode.id] = file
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
            ContinuityStateStore(dir).entriesForArchive(projectId)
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
                addAll(episodeSnapshotStore.snapshotsForReferences(projectId, episode.id))
            }
        }
        val episodeSnapshotsJson = allEpisodeSnapshots
            .takeIf { it.isNotEmpty() }
            ?.let { EpisodeSnapshotStore.encodeSnapshotsJson(it) }

        val modelRoutingJson = projectModelRoutingStore.getRouting(projectId)
            ?.takeIf { it.hasAnyOverride() }
            ?.let { repoJson.encodeToString(it) }

        val sidecarCandidateDirs = listOf(sidecarRootDir, primarySidecarStoreDir())
            .distinctBy { it.absolutePath }

        val lifecycleRecordJson = sidecarCandidateDirs
            .mapNotNull { dir -> ProjectLifecycleStore.inDirectory(dir).getRecord(projectId) }
            .firstOrNull()
            ?.let { repoJson.encodeToString(it) }

        val characterVariantsJson = run {
            val mergedVariants = LinkedHashMap<String, CharacterVisualVariant>()
            sidecarCandidateDirs.forEach { dir ->
                CharacterVariantStore(dir).variantsForMutation(projectId).forEach { variant ->
                    mergedVariants.putIfAbsent(variant.id, variant)
                }
            }
            mergedVariants.values.toList()
                .takeIf { it.isNotEmpty() }
                ?.let { repoJson.encodeToString(it) }
        }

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

        val plans = episodes.mapNotNull { ep ->
            val saved = filmPlanFile(ep.id, ep.exportedAt)
            if (ep.exportedVideoPath.isBlank() || java.nio.file.Files.notExists(saved.toPath())) return@mapNotNull null
            val plan = repoJson.decodeFromString<FilmPlan>(saved.readText())
            val film = File(ep.exportedVideoPath)
            require(plan.path == film.absolutePath && plan.bytes == film.length() && plan.modified == film.lastModified()) {
                "第${ep.episodeNumber}章成片缺失或与时间线不匹配"
            }
            // No device-local paths in the portable plan. Imported media and IDs are rebound on restore.
            ep.id to plan.copy(path = "", modified = 0L, intro = plan.intro?.let { "" to it.second },
                outro = plan.outro?.let { "" to it.second })
        }.toMap()
        val comics = ComicBookStore(primarySidecarStoreDir())
        SidecarExportBundle(
            comicChapters = comics.archiveChapters(projectId),
            comicProductionSettings = comics.loadProductionSettings(projectId),
            comicBible = ComicBibleStore(primarySidecarStoreDir()).archiveBible(projectId),
            filmPlansJson = plans.takeIf { it.isNotEmpty() }?.let { repoJson.encodeToString(it) },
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

private val portableImportMutex = Mutex()

/** No arbitrary filesystem paths are read from the recovery record. */
@kotlinx.serialization.Serializable
internal data class PortableImportJournal(
    val projectId: String = "",
    val episodeIds: List<String> = emptyList(),
    val shotIds: List<String> = emptyList(),
    val characterIds: List<String> = emptyList(),
    val ledger: List<String> = emptyList(),
    val presets: String? = null,
    val hasComics: Boolean = false
)

private suspend fun DramaRepository.finishPortableImport(journal: File) {
    val token = journal.nameWithoutExtension
    require(token.matches(Regex("[a-f0-9]{32}")))
    val record = repoJson.decodeFromString<PortableImportJournal>(journal.readText())
    val projectId = record.projectId
    val assetsDir = File(sidecarRootDir, "portable_assets_$token")
    if (projectId.isNotBlank() && dao.getProject(projectId) != null) {
        // The project row is committed only after project-scoped sidecars are durable.
        // Only the shared, transaction-ID / preset-ID deduplicated merges need replay.
        restoreImportedSidecar(projectId, SidecarRestorePayload(costLedgerLines = record.ledger))
        record.presets?.let { PromptPresetStore(primarySidecarStoreDir()).importCustomPresetsJson(it) }
    } else {
        if (projectId.isNotBlank()) {
            require(projectId.matches(Regex("proj_[a-f0-9]{12}")))
            require(record.shotIds.all { it.matches(Regex("shot_[a-f0-9]{12}")) })
            require(record.episodeIds.all { it.matches(Regex("ep_[a-f0-9]{12}")) })
            require(record.characterIds.all { it.matches(Regex("char_[a-f0-9]{12}")) })
            if (record.hasComics) ComicBookStore(primarySidecarStoreDir()).rollbackArchive(projectId)
            removeLockedShotIds(record.shotIds.toSet())
            removeLastActiveEpisodeForProject(projectId)
            cleanupEpisodeBgmAssets(record.episodeIds)
            record.episodeIds.forEach { check(filmPlanDir(it).deleteRecursively()) }
            episodeSnapshotStore.deleteSnapshotsForProject(projectId)
            deleteProjectStyleControls(projectId)
            record.characterIds.forEach {
                val file = turnaroundFileFor(it)
                check(!file.exists() || file.delete()) { "无法清理中断的角色三视图" }
                deleteCharacterVoiceSpeed(it)
            }
            record.shotIds.forEach { check(shotTakesDir(it).deleteRecursively()) }
            val glossary = glossaryFile(projectId)
            check(!glossary.exists() || glossary.delete()) { "无法清理中断的导入术语表" }
            listOf(sidecarRootDir, primarySidecarStoreDir()).distinct().forEach { root ->
                val report = ProjectSidecarRegistry.purgeProjectSidecars(root, projectId, record.shotIds)
                check(report.errors.isEmpty()) { report.errors.joinToString() }
            }
        }
        check(assetsDir.deleteRecursively()) { "无法清理中断的导入素材" }
    }
    check(journal.delete()) { "无法移除导入恢复记录" }
}

internal suspend fun DramaRepository.recoverPortableImports() = withContext(Dispatchers.IO) {
    portableImportMutex.withLock {
        File(sidecarRootDir, "portable_imports").listFiles().orEmpty().filter { it.extension == "json" }.forEach {
            try {
                finishPortableImport(it)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("PortableImport", "导入恢复暂未完成，保留记录供下次启动重试", e)
            }
        }
    }
}

internal suspend fun DramaRepository.importPortableProjectArchiveImpl(zipFile: File): Result<DramaProject> = runSuspendCatching {
    withContext(Dispatchers.IO) { portableImportMutex.withLock { importPortableProjectLocked(zipFile) } }
}

private suspend fun DramaRepository.importPortableProjectLocked(zipFile: File): DramaProject {
    val valid = withContext(Dispatchers.IO) {
        zipFile.exists() && zipFile.isFile && zipFile.length() > 0L
    }
    require(valid) { "可迁移工程 ZIP 文件不存在或为空：${zipFile.absolutePath}" }
    val token = UUID.randomUUID().toString().replace("-", "")
    val assetsTargetDir = File(sidecarRootDir, "portable_assets_$token")
    val journal = File(sidecarRootDir, "portable_imports/$token.json")
    atomicWriteText(journal, repoJson.encodeToString(PortableImportJournal()))
    try {
        val imported = ProjectBackupManager.importPortableProjectArchive(zipFile, assetsTargetDir)
        require(dao.getProject(imported.project.id) == null) { "导入项目 ID 已存在" }
        atomicWriteText(File(assetsTargetDir, PORTABLE_OWNER_FILE), imported.project.id)
        val journalEpisodes = imported.episodes.map { it.id }
        val journalShots = imported.shots.map { it.id }
        val journalCharacters = imported.characters.map { it.id }
        val ledgerLines = imported.sidecar.costLedgerLines.map { line ->
            val parsed = repoJson.parseToJsonElement(line) as? JsonObject ?: error("ZIP 账本记录格式无效")
            val fields = parsed.toMutableMap()
            fields["projectId"] = JsonPrimitive(imported.project.id)
            fields.remove("reservationId")
            fields.remove("operationId")
            fields.remove("historicalCopy")
            val normalized = JsonObject(fields).toString()
            ActualCostLedgerAnalyzer.parseLines(listOf(normalized), strict = true).single()
            normalized
        }
        val presets = imported.sidecar.promptPresetsJson?.let { raw ->
            val root = repoJson.parseToJsonElement(raw)
            val items = if (root is JsonObject) root["presets"] ?: root["items"] else root
            require(items is JsonArray) { "导入的导演预设格式无效" }
            PromptPresetStore.encodePresetsJson(items.map { item ->
                require(item is JsonObject) { "导入的导演预设格式无效" }
                val fields = item.toMutableMap()
                if ((fields["id"] as? JsonPrimitive)?.content.isNullOrBlank()) fields["id"] = JsonPrimitive("")
                val preset = repoJson.decodeFromString<PromptPreset>(JsonObject(fields).toString())
                require(preset.name.isNotBlank()) { "导入的导演预设名称为空" }
                if (preset.id.isNotBlank()) preset else preset.copy(id = "custom_${UUID.nameUUIDFromBytes(repoJson.encodeToString(preset).toByteArray())}")
            })
        }
        val ownedEpisodes = journalEpisodes.toSet()
        val ownedShots = journalShots.toSet()
        val ownedCharacters = journalCharacters.toSet()
        val episodeByShot = imported.shots.associate { it.id to it.episodeId }
        val variantShotIds = ownedShots.toMutableSet()
        imported.sidecar.episodeSnapshotsJson?.let { raw ->
            val snapshots = repoJson.decodeFromString<List<EpisodeSnapshot>>(raw)
            require(snapshots.all { snapshot ->
                snapshot.projectId == imported.project.id && snapshot.episodeId in ownedEpisodes && snapshot.hasValidTakes() &&
                    snapshot.shotCount == snapshot.shots.size &&
                    snapshot.shots.map { it.id }.distinct().size == snapshot.shots.size &&
                    snapshot.shots.all { shot ->
                        shot.id.isNotBlank() && shot.projectId == snapshot.projectId && shot.episodeId == snapshot.episodeId
                    }
            }) {
                "导入的分镜快照不属于当前工程"
            }
            snapshots.forEach { snapshot -> snapshot.shots.mapTo(variantShotIds) { it.id } }
        }
        imported.sidecar.characterVariantsJson?.let { raw ->
            val variants = repoJson.decodeFromString<List<CharacterVisualVariant>>(raw)
            require(variants.distinctBy { it.id }.size == variants.size && variants.all {
                it.id.isNotBlank() && it.projectId == imported.project.id && it.characterId in ownedCharacters &&
                    it.label.isNotBlank() && variantShotIds.containsAll(it.boundShotIds)
            }) { "导入的角色变体无效或不属于当前工程" }
        }
        imported.sidecar.projectArcJson?.let { raw ->
            require(repoJson.decodeFromString<ProjectArcConfig>(raw).arcs.all { ownedEpisodes.containsAll(it.episodeIds) }) {
                "导入的分卷包含不属于当前工程的章节"
            }
        }
        imported.sidecar.characterVoiceSpeedsJson?.let { raw ->
            require(ownedCharacters.containsAll(repoJson.decodeFromString<Map<String, Float>>(raw).keys)) {
                "导入的音色设置不属于当前工程"
            }
        }
        imported.sidecar.shotSfxMixJson?.let { raw ->
            require(ownedShots.containsAll(repoJson.decodeFromString<Map<String, ShotSfxMixSpec>>(raw).keys)) {
                "导入的混音设置不属于当前工程"
            }
        }
        imported.sidecar.reviewNotesJson?.let { raw ->
            require(repoJson.decodeFromString<List<ShotReviewNote>>(raw).all {
                it.projectId == imported.project.id && episodeByShot[it.shotId] == it.episodeId
            }) { "导入的分镜批注不属于当前工程" }
        }
        val hasComicRestore = imported.sidecar.comicChapters.isNotEmpty() || imported.sidecar.comicBible != null ||
            imported.sidecar.comicProductionSettings != null
        val journalState = PortableImportJournal(
            imported.project.id, journalEpisodes, journalShots, journalCharacters, ledgerLines,
            presets, hasComics = hasComicRestore
        )
        val importedEpisodes = withContext(Dispatchers.IO) {
            imported.episodes.map { ep ->
                val source = resolveExistingLocalFile(ep.exportedVideoPath)
                val copy = source?.takeIf { it.isFile && it.length() > 0L }?.let { original ->
                    if (original.canonicalPath.startsWith(assetsTargetDir.canonicalPath + File.separator)) return@let original
                    val ext = original.extension.ifBlank { "mp4" }
                    File(assetsTargetDir, "restored_${ep.id}.$ext").also { atomicCopyFile(original, it) }
                }
                ep.copy(
                    exportedVideoPath = copy?.absolutePath.orEmpty(),
                    exportedAt = if (copy != null) ep.exportedAt else 0L
                )
            }
        }
        // A conflict aborts before we claim ownership of any sidecar. A crash before
        // commit rolls back Room and the journal identifies the files to remove.
        lockedShotsMutex.withLock {
            requireRoomTransaction {
                dao.importPortableRows(imported.project.toEntity(), imported.characters.map { it.toEntity() },
                    imported.scenes.map { it.toEntity() }, importedEpisodes.map { it.toEntity() },
                    imported.shots.map { it.toEntity() }, imported.takes.map { it.toEntity() })
                val comicStore = if (journalState.hasComics) ComicBookStore(primarySidecarStoreDir()) else null
                comicStore?.requireImportDestination(imported.project.id)
                atomicWriteText(journal, repoJson.encodeToString(journalState))
                comicStore?.installArchive(
                    imported.project.id,
                    imported.sidecar.comicChapters,
                    assetsTargetDir,
                    imported.sidecar.comicBible,
                    imported.sidecar.comicProductionSettings
                )
                if (!imported.sidecar.isEmpty()) {
                    if (imported.sidecar.lockedShotIds.isNotEmpty()) {
                        persistLockedShotIds(getLockedShotIds() + imported.sidecar.lockedShotIds)
                    }
                    imported.sidecar.filmPlansJson?.let { raw ->
                        val plans = repoJson.decodeFromString<Map<String, FilmPlan>>(raw)
                        for ((id, plan) in plans) {
                            val episode = importedEpisodes.single { it.id == id }
                            val film = File(episode.exportedVideoPath)
                            val shots = imported.shots.filter { it.episodeId == id }.sortedBy { it.shotIndex }
                            require(film.isFile && film.length() == plan.bytes && plan.shots.isNotEmpty() &&
                                plan.shots.map { it.id to it.updatedAt } == shots.map { it.id to it.updatedAt } &&
                                plan.shots.all { it.durationMs > 0L && it.ranges.isNotEmpty() &&
                                    it.ranges.all { (start, end) -> start >= 0L && end > start && end <= it.sourceMs } &&
                                    it.ranges.sumOf { (start, end) -> end - start } == it.durationMs }) { "成片时间线与导入章节不一致" }
                            val restored = plan.copy(path = film.absolutePath, modified = film.lastModified(),
                                intro = plan.intro?.let { requireNotNull(imported.sidecar.introVideoFile).absolutePath to it.second },
                                outro = plan.outro?.let { requireNotNull(imported.sidecar.outroVideoFile).absolutePath to it.second })
                            atomicWriteText(filmPlanFile(id, episode.exportedAt), repoJson.encodeToString(restored))
                        }
                    }
                    restoreImportedSidecar(imported.project.id, imported.sidecar.copy(
                        lockedShotIds = emptySet(), costLedgerLines = emptyList(), promptPresetsJson = null))
                }
            }
        }
        withContext(NonCancellable) {
            try {
                finishPortableImport(journal)
            } catch (e: Exception) {
                android.util.Log.w("PortableImport", "已完成导入，后台可重放共享账本和预设", e)
            }
        }
        return imported.project
    } catch (t: Throwable) {
        withContext(NonCancellable + Dispatchers.IO) {
            if (journal.exists()) runCatching { finishPortableImport(journal) }.onFailure { t.addSuppressed(it) }
        }
        throw t
    }
}

// Called inside the ledger lock. Import holds its own mutex while acquiring this lock,
// so read atomic journal snapshots here without acquiring the import mutex in reverse.
internal suspend fun DramaRepository.mergePendingPortableLedgers() {
    val records = withContext(Dispatchers.IO) {
        val dir = File(sidecarRootDir, "portable_imports")
        if (java.nio.file.Files.notExists(dir.toPath())) return@withContext emptyList<PortableImportJournal>()
        val files = checkNotNull(dir.listFiles()) { "无法读取工程导入记录" }
        files.filter { it.extension == "json" && !it.name.startsWith('.') }.mapNotNull { file ->
            val text = try { file.readText() } catch (e: java.io.FileNotFoundException) {
                if (java.nio.file.Files.notExists(file.toPath())) return@mapNotNull null
                throw e
            }
            repoJson.decodeFromString<PortableImportJournal>(text).takeIf { it.ledger.isNotEmpty() }
        }
    }
    for (record in records) {
        check(record.projectId.isNotBlank()) { "导入账本缺少项目编号" }
        if (dao.getProject(record.projectId) != null) {
            restoreImportedSidecar(record.projectId, SidecarRestorePayload(costLedgerLines = record.ledger))
        }
    }
}

internal suspend fun DramaRepository.collectProjectCostLedgerLines(
    projectId: String,
    projectEpisodeIds: Set<String>,
    projectShotIds: Set<String>
): List<String> = BudgetLedgerCoordinator.withLedgerLock {
    mergePendingPortableLedgers()
    withContext(Dispatchers.IO) {
        if (java.nio.file.Files.notExists(costLedgerFile.toPath())) return@withContext emptyList()
        costLedgerFile.useLines { lines ->
            lines.map { it.trim() }.filter { it.isNotEmpty() }.filter { line ->
                val entry = ActualCostLedgerAnalyzer.parseLines(listOf(line), strict = true).single()
                if (entry.projectId.isNotBlank()) entry.projectId.trim() == projectId
                else entry.episodeId.trim() in projectEpisodeIds || entry.shotId.trim() in projectShotIds
            }.toList()
        }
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
        val decoded = rawGlossary?.let { repoJson.decodeFromString<ProjectGlossaryConfig>(it) } ?: ProjectGlossaryConfig()
        val resolvedIntro = decoded.introVideoPath.trim().let { current ->
            restoredIntroPath ?: current.takeIf { it.isNotEmpty() && File(it).isFile }.orEmpty()
        }
        val resolvedOutro = decoded.outroVideoPath.trim().let { current ->
            restoredOutroPath ?: current.takeIf { it.isNotEmpty() && File(it).isFile }.orEmpty()
        }
        // Restoring the original material alongside its matching export is not a creative edit.
        saveProjectGlossaryImpl(
            projectId = newProjectId,
            config = decoded.copy(
                introVideoPath = resolvedIntro,
                outroVideoPath = resolvedOutro
            )
        )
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
                require(cleanEpId.isNotEmpty() && sourceBgmFile.isFile && sourceBgmFile.length() > 0L) { "导入的章节配乐缺失" }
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
                    require(sourceTakeFile.isFile && sourceTakeFile.length() > 0L) { "导入的镜头版本缺失" }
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
    val candidateLedgerLines = sidecar.costLedgerLines
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (candidateLedgerLines.isNotEmpty()) {
        BudgetLedgerCoordinator.withLedgerLock {
            withContext(Dispatchers.IO) {
                costLedgerFile.parentFile?.let { parent ->
                    if (!parent.exists()) parent.mkdirs()
                }
                val existingText = if (!java.nio.file.Files.notExists(costLedgerFile.toPath())) {
                    costLedgerFile.readText(Charsets.UTF_8)
                } else {
                    ""
                }
                ActualCostLedgerAnalyzer.parseLines(existingText.lineSequence().asIterable(), strict = true)
                ActualCostLedgerAnalyzer.parseLines(candidateLedgerLines, strict = true)
                fun paymentId(obj: JsonObject) = (obj["id"] as? JsonPrimitive)?.content.orEmpty()
                    .ifBlank { legacyLedgerId(obj) }
                val payments = mutableSetOf<String>()
                val projectPayments = mutableSetOf<Pair<String, String>>()
                existingText.lineSequence().filter { it.isNotBlank() }.forEach { line ->
                    val obj = repoJson.parseToJsonElement(line) as JsonObject
                    val id = paymentId(obj)
                    payments.add(id)
                    projectPayments.add((obj["projectId"] as? JsonPrimitive)?.content.orEmpty() to id)
                }
                val validLedgerLines = candidateLedgerLines.mapNotNull { line ->
                    val obj = repoJson.parseToJsonElement(line) as JsonObject
                    val id = paymentId(obj)
                    if (!projectPayments.add(newProjectId to id)) return@mapNotNull null
                    val fields = obj.toMutableMap()
                    fields["id"] = JsonPrimitive(id)
                    fields["projectId"] = JsonPrimitive(newProjectId)
                    fields["historicalCopy"] = JsonPrimitive(!payments.add(id))
                    fields.remove("operationId")
                    fields.remove("reservationId")
                    JsonObject(fields).toString()
                }
                if (validLedgerLines.isEmpty()) return@withContext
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
            check(getLastActiveEpisodeId(newProjectId) == activeEpisodeId) { "导入章节进度写入失败" }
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
                require(cleanCharId.isNotEmpty() && sourceFile.isFile && sourceFile.length() > 0L) { "导入的角色三视图缺失" }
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
                PromptPresetStore(primarySidecarStoreDir()).importCustomPresetsJson(rawPresets)
            }
        }

    // 10. Restore imported continuity ledger entries for the new project
    val continuitySources = listOfNotNull(sidecar.continuityLedgerJson, sidecar.continuityStateJson)
    if (continuitySources.isNotEmpty()) {
        withContext(Dispatchers.IO) {
            // Keep legacy-only entries. For a shared ID the newer ledger is authoritative.
            val entries = continuitySources.flatMap { ContinuityStateStore.parseArchiveEntries(it, newProjectId) }
                .distinctBy { it.id }
            val restored = continuityStateStore.importJson(newProjectId, ContinuityStateStore.encodePayloadJson(newProjectId, entries))
            check(restored.size == entries.size) { "连续性记录恢复不完整" }
        }
    }

    // 11. Restore imported project style controls
    sidecar.styleControlsJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawControls ->
            val decoded = repoJson.decodeFromString<ProjectStyleControls>(rawControls)
            updateProjectStyleControls(
                projectId = newProjectId,
                moodboardLocalPath = decoded.moodboardLocalPath,
                moodboardUrl = decoded.moodboardUrl,
                globalSeed = decoded.globalSeed
            )
        }

    // 12. Restore imported character voice speeds
    sidecar.characterVoiceSpeedsJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawSpeeds ->
            val decoded = repoJson.decodeFromString<Map<String, Float>>(rawSpeeds)
            decoded.forEach { (charId, speed) ->
                if (charId.isNotBlank()) {
                    updateCharacterVoiceSpeedImpl(charId, speed, restoring = true)
                }
            }
        }

    // 13. Restore imported episode snapshots
    sidecar.episodeSnapshotsJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawSnapshots ->
            val snapshots = repoJson.decodeFromString<List<EpisodeSnapshot>>(rawSnapshots)
                .sortedBy { it.createdAt }
            for (snapshot in snapshots) {
                val targetEpisodeId = snapshot.episodeId.trim()
                if (targetEpisodeId.isEmpty()) continue
                episodeSnapshotStore.saveSnapshot(
                    projectId = newProjectId,
                    episodeId = targetEpisodeId,
                    label = snapshot.label,
                    preserveHistory = true,
                    shots = snapshot.shots.map { record ->
                        record.toStoryboardShot().copy(projectId = newProjectId, episodeId = targetEpisodeId)
                    },
                    takes = snapshot.takes
                )
            }
        }

    // 14. Restore imported project model routing overrides
    sidecar.modelRoutingJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawRouting ->
            val decoded = repoJson.decodeFromString<ProjectModelRoutingConfig>(rawRouting)
            if (decoded.hasAnyOverride()) {
                withContext(Dispatchers.IO) {
                    projectModelRoutingStore.saveRouting(
                        config = decoded.copy(projectId = newProjectId),
                        nowMs = decoded.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                    )
                }
            }
        }

    // 15. Restore imported project lifecycle record
    sidecar.lifecycleRecordJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawLifecycle ->
            val decoded = repoJson.decodeFromString<ProjectLifecycleRecord>(rawLifecycle)
                withContext(Dispatchers.IO) {
                    run {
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

    // 16. Restore imported character visual variants
    sidecar.characterVariantsJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawVariants ->
            val decoded = repoJson.decodeFromString<List<CharacterVisualVariant>>(rawVariants)
            if (decoded.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    val variantStore = CharacterVariantStore(sidecarRootDir)
                    decoded.forEach { variant ->
                        if (variant.characterId.isNotBlank() && variant.label.isNotBlank()) {
                            variantStore.upsertVariant(variant.copy(projectId = newProjectId))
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
            val decoded = repoJson.decodeFromString<ProjectArcConfig>(rawArcs)
            if (decoded.arcs.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    ProjectArcStore(sidecarRootDir).saveArcConfig(decoded.copy(projectId = newProjectId))
                }
            }
        }

    // 18. Restore imported shot SFX mix specs
    sidecar.shotSfxMixJson
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rawSfxMix ->
            val decoded = repoJson.decodeFromString<Map<String, ShotSfxMixSpec>>(rawSfxMix)
            if (decoded.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    val sfxMixStore = ShotSfxMixStore(sidecarRootDir)
                    decoded.forEach { (shotId, spec) ->
                        if (shotId.isNotBlank()) {
                            sfxMixStore.setSpec(shotId, spec)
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
        val outputFile = episodeCoverFile(exportsDir, project.id, episode.id,
            com.huangguo.drama.media.CoverAspectPreset.fromRatio(project.aspectRatio).ratio)
        DramaCoverPosterGenerator.generateCoverPoster(
            project = project,
            episode = episode,
            outputFile = outputFile,
            backdropImageFile = backdrop,
            aspectRatio = project.aspectRatio
        )
    }
}

internal suspend fun DramaRepository.deliveryBgm(episodeId: String, selected: File? = null): File? = withContext(Dispatchers.IO) {
    val pointer = File(episodeBgmDir, "${sanitizeEpisodeBgmId(episodeId)}.path")
    val bound = pointer.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotBlank() }?.let(::File)
    (selected ?: bound)?.also { com.huangguo.drama.media.requireDeliveryMedia("章节 $episodeId 配乐", it) }
}

internal suspend fun DramaRepository.exportJianyingDraftImpl(episodeId: String, bgmFile: File?): Result<String> = runSuspendCatching {
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
    val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    val sfxMixSpecs = loadShotSfxMixSpecs(shots.map { it.id }.toSet())
    val timeline = buildEpisodeTimeline(episodeId, shots, editing = true)
    val draftDir = withContext(Dispatchers.IO) {
        jianyingExporter.exportDraftBundle(
            project = project,
            episode = episode,
            shots = timeline.selectShots(shots),
            outputDir = File(exportsDir, "jianying"),
            bgmFile = deliveryBgm(episodeId, bgmFile),
            sfxMixSpecs = sfxMixSpecs,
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
        val sfxMixSpecs = loadShotSfxMixSpecs(shots.map { it.id }.toSet())
        val timeline = buildEpisodeTimeline(episodeId, shots, editing = true)
        withContext(Dispatchers.IO) {
            if (!exportsDir.exists()) exportsDir.mkdirs()
            jianyingExporter.exportDraftZip(
                project = project,
                episode = episode,
                shots = timeline.selectShots(shots),
                outputDir = exportsDir,
                bgmFile = deliveryBgm(episodeId, bgmFile),
                sfxMixSpecs = sfxMixSpecs,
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
    val boundaries: EpisodeBoundaryClips,
    val isDraft: Boolean = true
) {
    val hasFilmShots: Boolean get() = entries.isNotEmpty()
    val introDurationMs: Long get() = boundaries.intro?.durationMs ?: 0L

    val shotPlans = entries.associateBy { it.shotId }

    fun selectShots(shots: List<StoryboardShot>): List<StoryboardShot> {
        check(!hasFilmShots || (shots.size == entries.size && shots.all { it.id in shotPlans })) { "分镜与成片时间线不匹配" }
        return shots
    }

    fun subtitleDir(root: File): File = if (isDraft) File(root, "drafts").apply { mkdirs() } else root
}

internal fun DramaRepository.loadShotSfxMixSpecs(shotIds: Set<String>): Map<String, ShotSfxMixSpec> {
    if (shotIds.isEmpty()) return emptyMap()
    return listOf(sidecarRootDir, primarySidecarStoreDir())
        .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
        .flatMap { dir -> runCatching { ShotSfxMixStore(dir).getAllSpecs().toList() }.getOrDefault(emptyList()) }
        .filter { (shotId, _) -> shotId in shotIds }
        .associate { it }
}

internal fun probeLocalMediaDurationMs(file: File?): Long {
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

@kotlinx.serialization.Serializable
internal data class FilmShotPlan(
    val id: String, val updatedAt: Long, val sourceMs: Long, val trimStart: Long, val trimEnd: Long,
    val ranges: List<Pair<Long, Long>>, val durationMs: Long, val startMs: Long
)

@kotlinx.serialization.Serializable
internal data class FilmPlan(
    val path: String, val bytes: Long, val modified: Long, val shots: List<FilmShotPlan>,
    val intro: Pair<String, Long>?, val outro: Pair<String, Long>?
)

internal fun DramaRepository.filmPlanDir(id: String) =
    File(sidecarRootDir, "film_timelines/${UUID.nameUUIDFromBytes(id.toByteArray())}")

private fun DramaRepository.filmPlanFile(id: String, time: Long) = File(filmPlanDir(id), "$time.json")

internal data class FilmPosition(val shotId: String, val sourceMs: Long, val nextId: String?)

class FilmPlayback internal constructor(
    internal val episodeId: String, internal val exportedAt: Long, internal val plan: FilmPlan
) {
    internal fun locate(positionMs: Long): FilmPosition? {
        val index = plan.shots.binarySearchBy(positionMs) { it.startMs }.let { if (it >= 0) it else -it - 2 }
        val shot = plan.shots.getOrNull(index) ?: return null
        var elapsed = positionMs - shot.startMs
        if (elapsed !in 0L until shot.durationMs) return null
        for ((start, end) in shot.ranges) {
            if (elapsed < end - start) return FilmPosition(shot.id, start + elapsed, plan.shots.getOrNull(index + 1)?.id)
            elapsed -= end - start
        }
        return null
    }
}

internal suspend fun DramaRepository.loadFilmPlayback(id: String, generation: Long): FilmPlayback? = withContext(Dispatchers.IO) {
    val ep = dao.getEpisode(id)?.toDomain() ?: return@withContext null
    if (ep.exportedAt != generation || generation <= 0L) return@withContext null
    val file = File(ep.exportedVideoPath)
    val plan = runCatching { repoJson.decodeFromString<FilmPlan>(filmPlanFile(id, generation).readText()) }
        .getOrNull() ?: return@withContext null
    val shots = dao.getEpisodeShots(id).sortedBy { it.shotIndex }
    if (!file.isFile || file.length() <= 0 || plan.path != file.absolutePath || plan.bytes != file.length() ||
        plan.modified != file.lastModified() || plan.shots.isEmpty() ||
        plan.shots.map { it.id to it.updatedAt } != shots.map { it.id to it.updatedAt }) return@withContext null
    var cursor = plan.intro?.second ?: 0L
    for (shot in plan.shots) {
        if (cursor < 0 || shot.startMs != cursor || shot.durationMs <= 0 || shot.id.isBlank() ||
            shot.ranges.any { (start, end) -> start < 0 || start >= end || end > shot.sourceMs } ||
            shot.ranges.sumOf { it.second - it.first } != shot.durationMs) return@withContext null
        cursor += shot.durationMs
    }
    FilmPlayback(id, generation, plan)
}

// Reserve a distinct generation for new renders. Only Room's committed exportedAt makes
// a plan visible; losing a concurrent commit can never replace an earlier film's timeline.
internal suspend fun DramaRepository.persistFilmTimeline(
    episodeId: String, file: File, shots: List<StoryboardShot>, glossary: ProjectGlossaryConfig,
    mix: Map<String, ShotSfxMixSpec>
): Long = withContext(Dispatchers.IO) {
    val timeline = planDraftTimeline(shots.sortedBy { it.shotIndex }, glossary, mix)
    check(timeline.hasFilmShots && file.isFile && file.length() > 0L) { "无法记录成片时间线" }
    val revisions = shots.associate { it.id to it.updatedAt }
    val plan = FilmPlan(file.absolutePath, file.length(), file.lastModified(), timeline.entries.map {
        FilmShotPlan(it.shotId, revisions.getValue(it.shotId), it.sourceDurationMs, it.trimStartMs,
            it.trimEndMs, it.clipRanges, it.durationMs, it.startMs)
    }, timeline.boundaries.intro?.let { it.file.absolutePath to it.durationMs },
        timeline.boundaries.outro?.let { it.file.absolutePath to it.durationMs })
    var time = System.currentTimeMillis()
    filmPlanFile(episodeId, time).parentFile?.mkdirs()
    while (!filmPlanFile(episodeId, time).createNewFile()) time++
    atomicWriteText(filmPlanFile(episodeId, time), repoJson.encodeToString(plan))
    time
}

internal suspend fun DramaRepository.buildEpisodeTimeline(
    episodeId: String,
    shotSnapshot: List<StoryboardShot>? = null,
    glossarySnapshot: ProjectGlossaryConfig? = null,
    mixSnapshot: Map<String, ShotSfxMixSpec>? = null,
    editing: Boolean = false,
    merging: Boolean = false
): EpisodeTimeline = withContext(Dispatchers.IO) {
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val shots = (shotSnapshot ?: dao.getEpisodeShots(episodeId).map { it.toDomain() }).sortedBy { it.shotIndex }
        val film = File(episode.exportedVideoPath)
        if (film.isFile && film.length() > 0L) {
            val saved = filmPlanFile(episodeId, episode.exportedAt)
            if (java.nio.file.Files.notExists(saved.toPath())) {
                // Legacy exports have no generation sidecar. Never infer a shorter timeline
                // from today's surviving sources. A chapter without captions only needs the MP4.
                if (merging && shots.none { it.dialogue.isNotBlank() || it.narration.isNotBlank() }) {
                    return@withContext EpisodeTimeline(emptyList(), EpisodeBoundaryClips(), isDraft = false)
                }
                val missing = shots.filter { it.status != ShotStatus.COMPLETED || resolveShotVideoFile(it) == null }
                require(shots.isNotEmpty() && missing.isEmpty()) {
                    "第${episode.episodeNumber}章旧成片缺少完整时间线，请补齐分镜 ${missing.joinToString { it.shotIndex.toString() }} 后重新合成"
                }
                val glossary = glossarySnapshot ?: getProjectGlossary(episode.projectId)
                require(shots.none { episode.exportedAt > 0L && it.updatedAt > episode.exportedAt } &&
                    (listOf(glossary.introVideoPath, glossary.outroVideoPath) + shots.flatMap {
                        listOf(it.localAudioPath, it.lipSyncedVideoPath)
                    }).all { it.isBlank() || resolveExistingLocalFile(it) != null }) { "旧成片素材缺失或已变更，请重新合成" }
                val rebuilt = planDraftTimeline(shots, glossary, mixSnapshot)
                val expected = rebuilt.entries.sumOf { it.durationMs } + rebuilt.introDurationMs + (rebuilt.boundaries.outro?.durationMs ?: 0L)
                val actual = probeLocalMediaDurationMs(film)
                require(rebuilt.hasFilmShots && (actual <= 0L || kotlin.math.abs(actual - expected) <= 100L)) {
                    "第${episode.episodeNumber}章旧成片时长与分镜不一致，请重新合成"
                }
                return@withContext rebuilt.copy(isDraft = false)
            }
            val plan = runCatching { repoJson.decodeFromString<FilmPlan>(saved.readText()) }.getOrNull()
            require(plan != null && plan.path == film.absolutePath && plan.bytes == film.length() &&
                plan.modified == film.lastModified() && plan.shots.isNotEmpty() &&
                plan.shots.map { it.id to it.updatedAt } == shots.map { it.id to it.updatedAt }) {
                "第${episode.episodeNumber}章缺少匹配的成片时间线，请重新合成后导出"
            }
            if (editing) {
                val missing = shots.filter { resolveShotVideoFile(it) == null }
                require(missing.isEmpty()) { "第${episode.episodeNumber}章缺少分镜视频：${missing.joinToString { it.shotIndex.toString() }}" }
                require(listOfNotNull(plan.intro, plan.outro).all { File(it.first).isFile }) { "片头或片尾素材缺失" }
            }
            return@withContext EpisodeTimeline(plan.shots.map {
                EpisodeTimelinePlanner.ShotTimelineEntry(it.id, it.sourceMs, it.trimStart, it.trimEnd,
                    it.ranges, it.durationMs, it.startMs)
            }, EpisodeBoundaryClips(plan.intro?.let { EpisodeBoundaryClip(File(it.first), it.second) },
                plan.outro?.let { EpisodeBoundaryClip(File(it.first), it.second) }), isDraft = false)
        }
        planDraftTimeline(shots, glossarySnapshot ?: getProjectGlossary(episode.projectId), mixSnapshot)
    }

@OptIn(UnstableApi::class)
private suspend fun DramaRepository.planDraftTimeline(
    shots: List<StoryboardShot>, glossary: ProjectGlossaryConfig, mixSnapshot: Map<String, ShotSfxMixSpec>?
): EpisodeTimeline = withContext(Dispatchers.IO) {
        val mix = mixSnapshot ?: loadShotSfxMixSpecs(shots.mapTo(hashSetOf()) { it.id })
        fun boundary(path: String): EpisodeBoundaryClip? = resolveExistingLocalFile(path)
            ?.takeIf { it.canRead() }
            ?.let { EpisodeBoundaryClip(it, probeLocalMediaDurationMs(it).takeIf { duration -> duration > 0L } ?: 3000L) }

        val ready = shots.mapNotNull { shot ->
            if (shot.status != ShotStatus.COMPLETED) return@mapNotNull null
            val videoFile = resolveShotVideoFile(shot) ?: return@mapNotNull null
            val spec = mix[shot.id] ?: ShotSfxMixSpec()
            shot.id to shot.toRenderSegment(videoFile).copy(sfxOffsetMs = spec.sfxOffsetMs, sfxGain = spec.sfxGain)
        }
        if (ready.isEmpty() || ready.size != shots.size) return@withContext EpisodeTimeline(emptyList(), EpisodeBoundaryClips())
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
    shot.characterIds.firstOrNull()?.let { names[it] }.orEmpty().trim()

internal suspend fun DramaRepository.exportEpisodeSrtImpl(episodeId: String): Result<File> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        val episode = dao.getEpisode(episodeId)?.toDomain()
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        require(shots.isNotEmpty()) { "当前剧集暂无分镜，无法导出字幕" }
        val characterNameById = episode?.projectId?.let { projId ->
            dao.getCharacters(projId).map { it.toDomain() }.associate { it.id to it.name }
        }.orEmpty()
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val timeline = buildEpisodeTimeline(episodeId, shots)
        val outFile = File(timeline.subtitleDir(exportsDir), "Huangguo_${episodeId}.srt")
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
    val projectAtStart = dao.getProject(projectId) ?: error("项目不存在")
    val allEpisodes = dao.getProjectEpisodes(projectId)
        .map { it.toDomain() }
        .sortedBy { it.episodeNumber }
    require(allEpisodes.isNotEmpty()) { "当前项目暂无章节，无法合片" }

    val episodeById = allEpisodes.associateBy { it.id }
    val candidateEpisodes = if (episodeIds.isNotEmpty()) {
        val unknownIds = episodeIds.distinct().filterNot { it in episodeById }
        require(unknownIds.isEmpty()) { "指定的章节不存在或不属于当前项目：${unknownIds.joinToString()}" }
        episodeIds.mapNotNull { id -> episodeById[id] }.distinctBy { it.id }
    } else {
        allEpisodes
    }
    require(candidateEpisodes.isNotEmpty()) { "未找到指定的可合片章节" }

    val chapterFileResults = withContext(Dispatchers.IO) {
        candidateEpisodes.map { ep ->
            val path = ep.exportedVideoPath.trim()
            val videoFile = path.takeIf { it.isNotBlank() }?.let(::File)
            val reason = when {
                videoFile == null -> "没有已导出的成片"
                !videoFile.exists() -> "成片文件不存在"
                !videoFile.isFile || !videoFile.canRead() -> "成片不可读"
                videoFile.length() <= 0L -> "成片文件为空"
                else -> null
            }
            ep to (videoFile?.takeIf { reason == null } to reason)
        }
    }
    val invalidChapters = chapterFileResults.filter { (_, result) -> result.second != null }
    require(invalidChapters.isEmpty()) {
        "拒绝静默跳过未就绪章节：${invalidChapters.joinToString { (ep, result) -> "第${ep.episodeNumber}章 ${ep.title}（${result.second}）" }}"
    }
    val readyChapters = chapterFileResults.map { (ep, result) -> ep to requireNotNull(result.first) }
    require(readyChapters.isNotEmpty()) { "当前没有可用于合片的已成片章节，请先导出章节成片" }

    val selectedIds = candidateEpisodes.mapTo(hashSetOf()) { it.id }
    suspend fun selectedShots() = dao.getProjectShots(projectId)
        .filter { it.episodeId in selectedIds }
        .map { it.toDomain() }
        .groupBy { it.episodeId }
        .mapValues { (_, shots) -> shots.sortedBy { it.shotIndex } }
    val chapterShotsForFreshness = selectedShots()
    val staleChapters = readyChapters.mapNotNull { (ep, _) ->
        val chapterShots = chapterShotsForFreshness[ep.id].orEmpty()
        val newerShot = chapterShots.maxByOrNull { it.updatedAt }
            ?.takeIf { ep.exportedAt > 0L && it.updatedAt > ep.exportedAt &&
                chapterShots.any { shot -> shot.dialogue.isNotBlank() || shot.narration.isNotBlank() } }
        newerShot?.let { ep to it }
    }
    require(staleChapters.isEmpty()) {
        "拒绝交付字幕与旧成片版本不一致的长片；请先重新导出章节：${staleChapters.joinToString { (ep, shot) -> "第${ep.episodeNumber}章（分镜${shot.shotIndex}在成片导出后已修改）" }}"
    }

    val shots = chapterShotsForFreshness.values.flatten()
    val shotIds = shots.mapTo(hashSetOf()) { it.id }
    val glossary = getProjectGlossary(projectId)
    val mix = withContext(Dispatchers.IO) { loadShotSfxMixSpecs(shotIds) }
    val characterNameById = dao.getCharacters(projectId).associate { it.id to it.name }
    val inputPaths = buildSet {
        readyChapters.forEach { add(it.second.absolutePath) }
        add(glossary.introVideoPath)
        add(glossary.outroVideoPath)
        shots.forEach { shot ->
            add(shot.localVideoPath)
            add(shot.lipSyncedVideoPath)
            add(shot.localAudioPath)
            addAll(soundEffectParts(shot.sfxCue))
        }
    }.filter { File(it).isAbsolute }
    suspend fun inputVersions() = withContext(Dispatchers.IO) {
        inputPaths.associateWith { path ->
            val file = File(path)
            if (java.nio.file.Files.notExists(file.toPath())) null else {
                val attrs = java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
                Triple(attrs.fileKey()?.toString(), attrs.size(), attrs.lastModifiedTime())
            }
        }
    }
    val versions = inputVersions()
    val timelines = candidateEpisodes.associate { episode ->
        episode.id to buildEpisodeTimeline(episode.id, chapterShotsForFreshness[episode.id].orEmpty(), glossary, mix, merging = true)
    }
    require(timelines.values.none { it.isDraft } && timelines.values.filter { it.hasFilmShots }.map { it.boundaries }.distinct().size <= 1) {
        "章节成片时间线或片头片尾不一致，请重新合成后再合片"
    }
    val baseName = "longfilm_${projectId}_${System.currentTimeMillis()}_${UUID.randomUUID()}"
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

        val chapterItems = readyChapters.map { (ep, videoFile) ->
            currentCoroutineContext().ensureActive()
            val shots = timelines.getValue(ep.id).selectShots(chapterShotsForFreshness[ep.id].orEmpty())
            val durationMs = withContext(Dispatchers.IO) {
                val timeline = timelines.getValue(ep.id)
                probeLocalMediaDurationMs(videoFile).takeIf { it > 0L }
                    ?: if (timeline.hasFilmShots) timeline.entries.sumOf { it.durationMs } +
                        timeline.introDurationMs + (timeline.boundaries.outro?.durationMs ?: 0L)
                    else resolveVideoDurationMs(videoFile, shots)
            }
            Triple(ep, shots, durationMs)
        }

        val (introDurationMs, outroDurationMs) = withContext(Dispatchers.IO) {
            val boundaries = timelines.values.firstOrNull { it.hasFilmShots }?.boundaries
            (boundaries?.intro?.durationMs ?: 0L) to (boundaries?.outro?.durationMs ?: 0L)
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

        val currentGlossary = getProjectGlossary(projectId)
        require(currentGlossary.introVideoPath == glossary.introVideoPath &&
            currentGlossary.outroVideoPath == glossary.outroVideoPath &&
            withContext(Dispatchers.IO) { loadShotSfxMixSpecs(shotIds) } == mix && inputVersions() == versions) {
            "合片期间片头片尾、音效或源文件已变化，已取消交付"
        }
        runInRoomTransaction {
            val latestEpisodes = dao.getProjectEpisodes(projectId).associate { it.id to it.toDomain() }
            require(dao.getProject(projectId) == projectAtStart && candidateEpisodes.all { latestEpisodes[it.id] == it }) {
                "合片期间项目或章节成片版本已变化，已取消交付"
            }
            require(selectedShots() == chapterShotsForFreshness &&
                dao.getCharacters(projectId).associate { it.id to it.name } == characterNameById) {
                "合片期间分镜或角色名已变化，长片字幕无法与成片对应"
            }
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
        val unknownIds = episodeIds.distinct().filterNot { it in episodeById }
        require(unknownIds.isEmpty()) { "指定的章节不存在或不属于当前项目：${unknownIds.joinToString()}" }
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

    // Source clips are production assets, not disposable render cache. Only remove
    // temporary files below; current shots and Takes may still be used for editing,
    // re-rendering, or restoring an older selection.

    val deletedRawPaths = mutableSetOf<String>()
    val freedBytes = withContext(Dispatchers.IO) {
        val protectedCanonicalPaths = collectAllReferencedCanonicalPathsWave7()
        var totalFreed = 0L
        val deletedCanonical = mutableSetOf<String>()
        val nowMs = System.currentTimeMillis()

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
                if (runCatching { ActiveMediaWork.deleteStale(file) }.getOrDefault(false)) {
                    totalFreed += size
                    deletedCanonical.add(canonical)
                    deletedRawPaths.add(file.absolutePath)
                }
            }
        }

        val composerGapsDir = appContext?.cacheDir?.let { File(it, COMPOSER_GAPS_DIR_NAME) }
        if (composerGapsDir != null && composerGapsDir.exists() && composerGapsDir.isDirectory) {
            composerGapsDir.walkTopDown().forEach { file ->
                currentCoroutineContext().ensureActive()
                if (!file.isFile) return@forEach
                val isStaleGapFile = nowMs - file.lastModified() >= COMPOSER_GAPS_STALE_THRESHOLD_MS
                if (!isStaleGapFile) return@forEach
                val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                if (canonical in protectedCanonicalPaths || canonical in deletedCanonical) return@forEach
                val size = file.length().coerceAtLeast(0L)
                if (runCatching { ActiveMediaWork.deleteStale(file, COMPOSER_GAPS_STALE_THRESHOLD_MS) }.getOrDefault(false)) {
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
        val protectedCanonicalPaths = collectAllReferencedCanonicalPathsWave7()
        var freedBytes = 0L
        val deletedCanonical = mutableSetOf<String>()

        fun sweepTempFile(file: File) {
            if (!file.isFile || !isOrphanedTempFile(file)) return
            val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            if (canonical in protectedCanonicalPaths || canonical in deletedCanonical) return
            val size = file.length().coerceAtLeast(0L)
            if (runCatching { ActiveMediaWork.deleteStale(file) }.getOrDefault(false)) {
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
                val isStaleGapFile = nowMs - file.lastModified() >= COMPOSER_GAPS_STALE_THRESHOLD_MS
                if (!isStaleGapFile) return@forEach
                val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                if (canonical in protectedCanonicalPaths || canonical in deletedCanonical) return@forEach
                val size = file.length().coerceAtLeast(0L)
                if (runCatching { ActiveMediaWork.deleteStale(file, COMPOSER_GAPS_STALE_THRESHOLD_MS) }.getOrDefault(false)) {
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
        // 无声空镜可以跳过；有台词、旁白或明确绑定配音的分镜缺失时必须整集拒绝。
        val sources = shots.filter {
            it.dialogue.isNotBlank() || it.narration.isNotBlank() || it.localAudioPath.isNotBlank() || it.audioDurationMs > 0L
        }.map { shot ->
            val source = resolveExistingLocalFile(shot.localAudioPath)?.takeIf { it.canRead() }
            shot to requireNotNull(source) { "分镜 #${shot.shotIndex} 缺少必要配音或文件不可读，请先生成配音" }
        }
        require(sources.isNotEmpty()) { "当前章节暂无可用的分镜配音 WAV 文件，请先生成配音" }
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val tempDir = java.nio.file.Files.createTempDirectory(exportsDir.toPath(), ".audiobook_prepare_").toFile()
        val effectiveAudio = try {
            sources.mapIndexed { index, (shot, source) ->
                ensureActive()
                val prepared = File(tempDir, "$index.wav")
                val wav = GainAndFadeAudioProcessor.ensurePcm16MonoWav(source, prepared) { ensureActive() }
                val durationMs = GainAndFadeAudioProcessor.readWavDurationMs(wav)
                require(durationMs > 0L) { "配音 WAV 时长无效：分镜 ${shot.id}（${wav.absolutePath}）" }
                Triple(shot, wav, durationMs)
            }
        } catch (t: Throwable) {
            runCatching { tempDir.deleteRecursively() }
            throw t
        }
        val timestamp = "${System.currentTimeMillis()}_${UUID.randomUUID()}"
        val safeEpId = sanitizeToken(episode.id, "episode")
        val wavFile = File(exportsDir, "audiobook_${safeEpId}_$timestamp.wav")
        val lrcFile = File(exportsDir, "audiobook_${safeEpId}_$timestamp.lrc")
        try {
            GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
                wavFiles = effectiveAudio.map { it.second },
                silenceGapMs = 350,
                outputFile = wavFile,
                requireAllSegments = true,
                checkCancelled = { ensureActive() }
            )
            val durations = effectiveAudio.associate { it.first.id to it.third }
            SrtSubtitleExporter.exportLrc(
                shots = effectiveAudio.map { it.first },
                outputFile = lrcFile,
                durationProvider = { shot -> durations.getValue(shot.id) },
                gapBetweenShotsMs = 350L
            )
            check(dao.getEpisodeShots(episodeId).map { it.toDomain() } == shots) { "分镜或配音已发生变化，请重新导出有声剧" }
            wavFile to lrcFile
        } catch (t: Throwable) {
            runCatching { wavFile.delete() }
            runCatching { lrcFile.delete() }
            throw t
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }
}

internal suspend fun DramaRepository.exportEpisodeWebVttImpl(episodeId: String): Result<File> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    require(shots.isNotEmpty()) { "当前剧集暂无分镜，无法导出 WebVTT 字幕" }
    val timeline = buildEpisodeTimeline(episodeId, shots)
    val timelineShots = timeline.selectShots(shots)
    withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val outFile = File(timeline.subtitleDir(exportsDir), "Huangguo_${sanitizeToken(episodeId, "episode")}.vtt")
        SrtSubtitleExporter.exportWebVtt(
            shots = timelineShots,
            outputFile = outFile,
            durationProvider = { shot ->
                timeline.shotPlans[shot.id]?.durationMs ?: resolveProbedEffectiveShotDurationMs(shot)
            },
            startOffsetMs = if (timeline.hasFilmShots) timeline.introDurationMs else 0L
        )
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
                    dialogueLines.add(line)
                }
            }

            val originalLines = originalEntries.flatMap { it.text.lines() }
            val originalDialogueLines = originalLines.filter { stripNarrationPrefix(it) == null }
            val dialogue = if (dialogueLines.isEmpty() || dialogueLines == originalDialogueLines) {
                shot.dialogue
            } else {
                restoreSubtitleDialogue(dialogueLines, speaker, shot.dialogue)
            }
            val updated = when {
                hasExplicitNarrationTag -> shot.copy(
                    narration = if (narrationLines == originalLines.mapNotNull { stripNarrationPrefix(it) }) {
                        shot.narration
                    } else joinWrappedSubtitleLines(narrationLines),
                    dialogue = dialogue
                )
                shot.narration.isNotBlank() && shot.dialogue.isBlank() -> shot.copy(
                    narration = joinWrappedSubtitleLines(lines)
                )
                else -> shot.copy(dialogue = dialogue)
            }
            if (updated.narration != shot.narration || updated.dialogue != shot.dialogue) {
                updatedShots.add(updated)
            }
        }

        if (updatedShots.isNotEmpty()) {
            episodeShotMutationLock(episodeId).withLock {
                // 共用整集乐观校验、锁定/在途检查、回滚快照、媒体与成片失效的同一事务。
                commitAutomaticShotEdits(episode.projectId, episodeId, shots, updatedShots, "SRT 回导前自动备份")
            }
        }
        updatedShots.size
    }

private val subtitleSpeakerTag = Regex("^【([^】]{1,16})】\\s*(.+)$")

/** 导出时每个节拍都会重复说话人；回导为可继续配音、烧录的逐人对白。 */
private fun restoreSubtitleDialogue(lines: List<String>, defaultSpeaker: String, original: String): String {
    val turns = mutableListOf<Pair<String, MutableList<String>>>()
    for (line in lines) {
        val tag = subtitleSpeakerTag.matchEntire(line)
        val name = tag?.groupValues?.get(1) ?: turns.lastOrNull()?.first.orEmpty()
        if (turns.lastOrNull()?.first != name) turns.add(name to mutableListOf())
        turns.last().second.add(tag?.groupValues?.get(2) ?: line)
    }
    return turns.joinToString("\n") { (name, parts) ->
        val explicit = name.isNotBlank() && (turns.size > 1 || name != defaultSpeaker ||
            original.trimStart().startsWith("$name：") || original.trimStart().startsWith("$name:"))
        (if (explicit) "$name：" else "") + joinWrappedSubtitleLines(parts)
    }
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
        episodeIds.map { episodeById[it.trim()] ?: error("章节不存在：$it") }.distinctBy { it.id }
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
        episode.id to buildEpisodeTimeline(episode.id, shotsByEpisodeId[episode.id].orEmpty(), editing = true)
    }
    val chapters = targetEpisodes.map { ep ->
        val shots = shotsByEpisodeId[ep.id].orEmpty()
        ep to timelines.getValue(ep.id).selectShots(shots)
    }
    val sfxMixSpecs = loadShotSfxMixSpecs(chapters.flatMap { it.second }.map { it.id }.toSet())

    withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val safeProjId = sanitizeToken(project.id, "proj")
        val outputZipFile = File(exportsDir, "jianying_multi_${safeProjId}_${System.currentTimeMillis()}.zip")
        jianyingExporter.exportMultiChapterJianyingDraft(
            project = project,
            chapters = chapters,
            bgmFilesByEpisodeId = targetEpisodes.mapNotNull { ep -> deliveryBgm(ep.id)?.let { ep.id to it } }.toMap(),
            outputZipFile = outputZipFile,
            characters = characters,
            sfxMixSpecs = sfxMixSpecs,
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
        episodeIds.map { episodeById[it.trim()] ?: error("章节不存在：$it") }.distinctBy { it.id }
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
