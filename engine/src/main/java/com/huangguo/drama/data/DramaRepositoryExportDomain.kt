package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.CharacterVisualVariant
import com.huangguo.drama.data.local.ProjectArcConfig
import com.huangguo.drama.data.local.ProjectArcStore
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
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
import com.huangguo.drama.domain.model.StoryboardShot
import androidx.annotation.OptIn
import android.media.MediaMetadataRetriever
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

const val COMPOSER_GAPS_DIR_NAME = "composer_gaps"
const val COMPOSER_GAPS_STALE_THRESHOLD_MS = 30L * 60L * 1000L

internal data class CloneAssetsBundle(
    val characters: List<CharacterAsset>,
    val scenes: List<SceneAsset>,
    val episodes: List<Episode>,
    val shots: List<StoryboardShot>,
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
            dao.getEpisodeSummaries(id).forEach { add(it.exportedComicPath) }
            dao.getProjectShots(id).forEach { addAll(it.toDomain().localMediaPaths()) }
            dao.getProjectTakes(id).forEach { add(it.keyframeLocalPath) }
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
            exportedComicPath = cloneLocalPath(ep.exportedComicPath, exportsDir, "clone_ep_${sanitizeToken(ep.id, "ep")}")
        )
    }
    val shotsCloned = remapped.shots.map { sh ->
        sh.copy(
            keyframeLocalPath = cloneLocalPath(sh.keyframeLocalPath, shotsDir, "clone_shot_${sanitizeToken(sh.id, "shot")}"),
            keyframeLocalPath = cloneLocalPath(sh.keyframeLocalPath, shotsDir, "clone_lipsync_${sanitizeToken(sh.id, "shot")}"),
            keyframeLocalPath = cloneLocalPath(sh.keyframeLocalPath, keyframesDir, "clone_kf_${sanitizeToken(sh.id, "shot")}"),
        )
    }
    val takesCloned = remapped.takes.map { tk ->
        tk.copy(
            keyframeLocalPath = cloneLocalPath(tk.keyframeLocalPath, shotTakesDir(tk.shotId), "clone_take_${sanitizeToken(tk.id, "take")}")
        )
    }
    CloneAssetsBundle(charsCloned, scenesCloned, epsCloned, shotsCloned, takesCloned)
}

fun episodeCoverFile(exportsDir: File, projectId: String, episodeId: String, ratio: String): File {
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

fun selectPublishSubtitles(files: List<File>, exportedAt: Long): Pair<List<File>, List<File>> =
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
            sidecarCandidateDirs.forEach { dir ->
                    .filterKeys { it in projectShotIds }
                    .forEach { (shotId, spec) -> mergedSpecs.putIfAbsent(shotId, spec) }
            }
            mergedSpecs
                .takeIf { it.isNotEmpty() }
                ?.let { repoJson.encodeToString(it) }
        }.getOrNull()

        val plans = episodes.mapNotNull { ep ->
            val saved = filmPlanFile(ep.id, ep.exportedAt)
            if (ep.exportedComicPath.isBlank() || java.nio.file.Files.notExists(saved.toPath())) return@mapNotNull null
            val plan = repoJson.decodeFromString<FilmPlan>(saved.readText())
            val film = File(ep.exportedComicPath)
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
data class PortableImportJournal(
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

suspend fun DramaRepository.recoverPortableImports() = withContext(Dispatchers.IO) {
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
                val source = resolveExistingLocalFile(ep.exportedComicPath)
                val copy = source?.takeIf { it.isFile && it.length() > 0L }?.let { original ->
                    if (original.canonicalPath.startsWith(assetsTargetDir.canonicalPath + File.separator)) return@let original
                    val ext = original.extension.ifBlank { "mp4" }
                    File(assetsTargetDir, "restored_${ep.id}.$ext").also { atomicCopyFile(original, it) }
                }
                ep.copy(
                    exportedComicPath = copy?.absolutePath.orEmpty(),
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
                            val film = File(episode.exportedComicPath)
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

suspend fun DramaRepository.collectProjectCostLedgerLines(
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

suspend fun DramaRepository.restoreImportedSidecar(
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
            if (decoded.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    decoded.forEach { (shotId, spec) ->
                        if (shotId.isNotBlank()) {
                            sfxMixStore.setSpec(shotId, spec)
                        }
                    }
                }
            }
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
                    val scaleLabel = shot.scale.label
                    appendLine(
                        "| #${shot.shotIndex} | ${escapeMarkdownCell(scaleLabel)} | " +
                            "${escapeMarkdownCell(shot.visualPrompt)} | " +
                            "${escapeMarkdownCell(shot.narration)} | " +
                            "${escapeMarkdownCell(shot.dialogue)} |"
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
                if (runCatching { file.delete() }.getOrDefault(false)) {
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

suspend fun DramaRepository.cleanupOrphanedTempFilesImpl(): Result<Long> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        val protectedCanonicalPaths = collectAllReferencedCanonicalPathsWave7()
        var freedBytes = 0L
        val deletedCanonical = mutableSetOf<String>()

        fun sweepTempFile(file: File) {
            if (!file.isFile || !isOrphanedTempFile(file)) return
            val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            if (canonical in protectedCanonicalPaths || canonical in deletedCanonical) return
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
                val isStaleGapFile = nowMs - file.lastModified() >= COMPOSER_GAPS_STALE_THRESHOLD_MS
                if (!isStaleGapFile) return@forEach
                val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                if (canonical in protectedCanonicalPaths || canonical in deletedCanonical) return@forEach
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
suspend fun DramaRepository.exportStoryboardHtmlImpl(episodeId: String): Result<File> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
    val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    val charactersById = dao.getCharacters(project.id).map { it.toDomain() }.associateBy { it.id }
    val scenesById = dao.getScenes(project.id).map { it.toDomain() }.associateBy { it.id }
    val reviewNotesByShotId = shotReviewNoteStore.getNotesForEpisode(episodeId).groupBy { it.shotId }
    val totalDurationSec = 0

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
                            writeLine("<div class=\"shot-title\">格 #${shot.shotIndex} · ${escapeHtml(shot.scale.label)}</div>")
                            writeLine("<div class=\"badges\">")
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

fun DramaRepository.resolveBestCoverBackdrop(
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
