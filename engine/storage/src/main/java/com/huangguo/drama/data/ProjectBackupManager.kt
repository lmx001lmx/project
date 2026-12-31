@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package com.huangguo.drama.data
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.media.moveFileAtomically
import com.huangguo.drama.comic.COMIC_BIBLE_MEDIA_PREFIX
import com.huangguo.drama.comic.COMIC_MEDIA_PREFIX
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicProductionSettings
import com.huangguo.drama.comic.packComicBible
import com.huangguo.drama.comic.packComicChapters
import com.huangguo.drama.comic.restoreComicBible
import com.huangguo.drama.comic.restoreComicChapters

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ProjectBackupSummary(
    val projectId: String,
    val projectTitle: String,
    val episodeCount: Int,
    val characterCount: Int,
    val sceneCount: Int,
    val shotCount: Int,
    val filePath: String
)

internal data class ImportRollbackBackup(
    val target: File,
    val backup: File
)

/**
 * 跨设备工程包（archiveVersion = 2）导出时附带的 Sidecar 状态数据。
 * 所有字段均可选，缺省时与旧版工程包完全兼容。
 */
data class SidecarExportBundle(
    val glossaryJson: String? = null,
    val lockedShotIds: Set<String> = emptySet(),
    val episodeBgmFiles: Map<String, File> = emptyMap(),
    val shotTakeFiles: Map<String, List<File>> = emptyMap(),
    val costLedgerLines: List<String> = emptyList(),
    val lastActiveEpisodeId: String? = null,
    val reviewNotesJson: String? = null,
    val characterTurnaroundFiles: Map<String, File> = emptyMap(),
    val continuityStateJson: String? = null,
    val promptPresetsJson: String? = null,
    val continuityLedgerJson: String? = null,
    val styleControlsJson: String? = null,
    val characterVoiceSpeedsJson: String? = null,
    val episodeSnapshotsJson: String? = null,
    val modelRoutingJson: String? = null,
    val lifecycleRecordJson: String? = null,
    val characterVariantsJson: String? = null,
    val projectArcJson: String? = null,
    val shotSfxMixJson: String? = null,
    val filmPlansJson: String? = null,
    val comicChapters: List<ComicChapter> = emptyList(),
    val comicBible: ComicBibleState? = null,
    val comicProductionSettings: ComicProductionSettings? = null,
    val webtoonRelationshipsJson: String? = null,
    val webtoonPoseTemplatesJson: String? = null
) {
    fun isEmpty(): Boolean =
        glossaryJson.isNullOrBlank() &&
            lockedShotIds.isEmpty() &&
            episodeBgmFiles.isEmpty() &&
            shotTakeFiles.isEmpty() &&
            costLedgerLines.isEmpty() &&
            lastActiveEpisodeId.isNullOrBlank() &&
            reviewNotesJson.isNullOrBlank() &&
            characterTurnaroundFiles.isEmpty() &&
            continuityStateJson.isNullOrBlank() &&
            promptPresetsJson.isNullOrBlank() &&
            continuityLedgerJson.isNullOrBlank() &&
            styleControlsJson.isNullOrBlank() &&
            characterVoiceSpeedsJson.isNullOrBlank() &&
            episodeSnapshotsJson.isNullOrBlank() &&
            modelRoutingJson.isNullOrBlank() &&
            lifecycleRecordJson.isNullOrBlank() &&
            characterVariantsJson.isNullOrBlank() &&
            projectArcJson.isNullOrBlank() &&
            shotSfxMixJson.isNullOrBlank() && filmPlansJson.isNullOrBlank() && comicChapters.isEmpty() &&
            comicBible == null && comicProductionSettings == null &&
            webtoonRelationshipsJson.isNullOrBlank() && webtoonPoseTemplatesJson.isNullOrBlank()
}

/**
 * 跨设备工程包导入后还原出的 Sidecar 状态数据，
 * 所有 projectId / episodeId / shotId 均已重映射为新生成的 ID，
 * 媒体文件路径已指向解压目录中原子写入的本地文件。
 */
data class SidecarRestorePayload(
    val archiveVersion: Int = ProjectBackupManager.ARCHIVE_VERSION_V1,
    val glossaryJson: String? = null,
    val introVideoFile: File? = null,
    val outroVideoFile: File? = null,
    val lockedShotIds: Set<String> = emptySet(),
    val episodeBgmFiles: Map<String, File> = emptyMap(),
    val shotTakeFiles: Map<String, List<File>> = emptyMap(),
    val costLedgerLines: List<String> = emptyList(),
    val lastActiveEpisodeId: String? = null,
    val reviewNotesJson: String? = null,
    val characterTurnaroundFiles: Map<String, File> = emptyMap(),
    val continuityStateJson: String? = null,
    val continuityStateFile: File? = null,
    val promptPresetsJson: String? = null,
    val continuityLedgerJson: String? = null,
    val styleControlsJson: String? = null,
    val characterVoiceSpeedsJson: String? = null,
    val episodeSnapshotsJson: String? = null,
    val modelRoutingJson: String? = null,
    val lifecycleRecordJson: String? = null,
    val characterVariantsJson: String? = null,
    val projectArcJson: String? = null,
    val shotSfxMixJson: String? = null,
    val filmPlansJson: String? = null,
    val comicChapters: List<ComicChapter> = emptyList(),
    val comicBible: ComicBibleState? = null,
    val comicProductionSettings: ComicProductionSettings? = null,
    val webtoonRelationshipsJson: String? = null,
    val webtoonPoseTemplatesJson: String? = null
) {
    fun isEmpty(): Boolean =
        glossaryJson.isNullOrBlank() &&
            introVideoFile == null &&
            outroVideoFile == null &&
            lockedShotIds.isEmpty() &&
            episodeBgmFiles.isEmpty() &&
            shotTakeFiles.isEmpty() &&
            costLedgerLines.isEmpty() &&
            lastActiveEpisodeId.isNullOrBlank() &&
            reviewNotesJson.isNullOrBlank() &&
            characterTurnaroundFiles.isEmpty() &&
            continuityStateJson.isNullOrBlank() &&
            continuityStateFile == null &&
            promptPresetsJson.isNullOrBlank() &&
            continuityLedgerJson.isNullOrBlank() &&
            styleControlsJson.isNullOrBlank() &&
            characterVoiceSpeedsJson.isNullOrBlank() &&
            episodeSnapshotsJson.isNullOrBlank() &&
            modelRoutingJson.isNullOrBlank() &&
            lifecycleRecordJson.isNullOrBlank() &&
            characterVariantsJson.isNullOrBlank() &&
            projectArcJson.isNullOrBlank() &&
            shotSfxMixJson.isNullOrBlank() && filmPlansJson.isNullOrBlank() && comicChapters.isEmpty() &&
            comicBible == null && comicProductionSettings == null &&
            webtoonRelationshipsJson.isNullOrBlank() && webtoonPoseTemplatesJson.isNullOrBlank()
}

@Serializable
data class PortableArchiveSidecarManifest(
    val archiveVersion: Int = ProjectBackupManager.ARCHIVE_VERSION_V2,
    val minSupportedArchiveVersion: Int = ProjectBackupManager.ARCHIVE_VERSION_V2,
    val exportedAt: Long = System.currentTimeMillis(),
    val originalProjectId: String = "",
    val glossaryEntryPath: String? = null,
    val introVideoEntryPath: String? = null,
    val outroVideoEntryPath: String? = null,
    val lockedShotIds: List<String> = emptyList(),
    val episodeBgmEntries: Map<String, String> = emptyMap(),
    val shotTakeEntries: Map<String, List<String>> = emptyMap(),
    val costLedgerEntryPath: String? = null,
    val lastActiveEpisodeId: String? = null,
    val reviewNotesEntry: String = "",
    val characterTurnaroundEntries: Map<String, String> = emptyMap(),
    val continuityStateEntryPath: String? = null,
    val promptPresetsEntryPath: String? = null,
    val continuityLedgerEntryPath: String? = null,
    val styleControlsEntryPath: String? = null,
    val characterVoiceSpeedsEntryPath: String? = null,
    val episodeSnapshotsEntryPath: String? = null,
    val entrySha256: Map<String, String> = emptyMap(),
    val modelRoutingJson: String? = null,
    val lifecycleRecordJson: String? = null,
    val characterVariantsEntryPath: String? = null,
    val projectArcEntryPath: String? = null,
    val shotSfxMixEntryPath: String? = null,
    val comicChaptersEntryPath: String? = null,
    val comicBibleEntryPath: String? = null,
    val comicProductionSettingsEntryPath: String? = null,
    val webtoonRelationshipsEntryPath: String? = null,
    val webtoonPoseTemplatesEntryPath: String? = null,
    val filmPlansEntryPath: String? = null
)

@Serializable
data class ProjectBackupPayload(
    val schemaVersion: Int = ProjectBackupManager.SCHEMA_VERSION,
    val archiveVersion: Int = ProjectBackupManager.ARCHIVE_VERSION_V1,
    val exportedAt: Long = System.currentTimeMillis(),
    val project: DramaProject,
    val characters: List<CharacterAsset> = emptyList(),
    val scenes: List<SceneAsset> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    val shots: List<StoryboardShot> = emptyList()
)

data class RemappedProjectBackup(
    val project: DramaProject,
    val characters: List<CharacterAsset>,
    val scenes: List<SceneAsset>,
    val episodes: List<Episode>,
    val shots: List<StoryboardShot>,
    val archiveVersion: Int = ProjectBackupManager.ARCHIVE_VERSION_V1,
    val sidecar: SidecarRestorePayload = SidecarRestorePayload(archiveVersion = archiveVersion),
    internal val sourceProjectId: String = project.id
)

typealias ImportedProjectBundle = RemappedProjectBackup

object ProjectBackupManager {

    const val SCHEMA_VERSION = 1
    const val ARCHIVE_VERSION_V1 = 1
    const val ARCHIVE_VERSION_V2 = 2
    const val CURRENT_ARCHIVE_VERSION = ARCHIVE_VERSION_V2

    const val ARCHIVE_JSON_ENTRY = "project_backup.json"
    internal const val ARCHIVE_ASSETS_PREFIX = "assets/"
    internal const val ARCHIVE_SIDECAR_PREFIX = "sidecar/"
    const val ARCHIVE_SIDECAR_MANIFEST_ENTRY = "sidecar/manifest.json"
    internal const val ARCHIVE_SIDECAR_GLOSSARY_ENTRY = "sidecar/glossary.json"
    internal const val ARCHIVE_SIDECAR_COST_LEDGER_ENTRY = "sidecar/cost_ledger.jsonl"
    internal const val ARCHIVE_SIDECAR_MEDIA_PREFIX = "sidecar/media/"
    internal const val ARCHIVE_SIDECAR_BGM_PREFIX = "sidecar/episode_bgm/"
    internal const val ARCHIVE_SIDECAR_TAKES_PREFIX = "sidecar/shot_takes/"
    internal const val ARCHIVE_SIDECAR_REVIEW_NOTES_ENTRY = "sidecar/review_notes.json"
    internal const val ARCHIVE_SIDECAR_CHARACTER_TURNAROUNDS_PREFIX = "sidecar/character_turnarounds/"
    internal const val ARCHIVE_SIDECAR_CONTINUITY_PREFIX = "sidecar/continuity_"
    internal const val ARCHIVE_SIDECAR_PROMPT_PRESETS_ENTRY = "sidecar/prompt_presets.json"
    internal const val ARCHIVE_SIDECAR_CONTINUITY_LEDGER_ENTRY = "sidecar/continuity_ledger.json"
    internal const val ARCHIVE_SIDECAR_STYLE_CONTROLS_ENTRY = "sidecar/style_controls.json"
    internal const val ARCHIVE_SIDECAR_CHARACTER_VOICE_SPEEDS_ENTRY = "sidecar/character_voice_speeds.json"
    internal const val ARCHIVE_SIDECAR_EPISODE_SNAPSHOTS_ENTRY = "sidecar/episode_snapshots.json"
    internal const val ARCHIVE_SIDECAR_MODEL_ROUTING_ENTRY = "sidecar/model_routing.json"
    internal const val ARCHIVE_SIDECAR_PROJECT_LIFECYCLE_ENTRY = "sidecar/project_lifecycle.json"
    internal const val ARCHIVE_SIDECAR_CHARACTER_VARIANTS_ENTRY = "sidecar/character_variants.json"
    internal const val ARCHIVE_SIDECAR_PROJECT_ARC_ENTRY = "sidecar/project_arcs.json"
    internal const val ARCHIVE_SIDECAR_WEBTOON_RELATIONSHIPS_ENTRY = "sidecar/webtoon_relationships.json"
    internal const val ARCHIVE_SIDECAR_WEBTOON_POSE_TEMPLATES_ENTRY = "sidecar/webtoon_pose_templates.json"
    internal const val FILM_PLANS_ENTRY = "sidecar/film_timelines.json"
    internal const val COMIC_CHAPTERS_ENTRY = "sidecar/comic_chapters.json"
    internal const val COMIC_BIBLE_ENTRY = "sidecar/comic_bible.json"
    internal const val COMIC_SETTINGS_ENTRY = "sidecar/comic_production_settings.json"
    internal const val ARCHIVE_SIDECAR_SHOT_SFX_MIX_ENTRY = "sidecar/shot_sfx_mix.json"
    const val MAX_ZIP_TEXT_ENTRY_BYTES = 64L * 1024L * 1024L
    internal const val MAX_ZIP_BINARY_ENTRY_BYTES = 2L * 1024 * 1024 * 1024
    internal const val MAX_ZIP_TOTAL_BYTES = PORTABLE_ARCHIVE_LIMIT_BYTES
    internal const val MAX_ZIP_ENTRIES = 20_000
    const val MAX_PORTABLE_ARCHIVE_BYTES = MAX_ZIP_TOTAL_BYTES

    internal fun checkArchiveCapacity(count: Int, binarySizes: Sequence<Long>) {
        require(count <= MAX_ZIP_ENTRIES) { "工程包条目超过 $MAX_ZIP_ENTRIES 个" }
        var remaining = MAX_ZIP_TOTAL_BYTES
        binarySizes.forEach { bytes ->
            require(bytes in 0L..MAX_ZIP_BINARY_ENTRY_BYTES) { "工程包单个素材不能超过 2 GiB" }
            require(bytes <= remaining) { "工程包解压后不能超过 8 GiB" }
            remaining -= bytes
        }
    }

    // Check the actual serialized sizes, including the manifest and all sidecars, before publishing.
    internal fun checkStagedArchive(file: File, sidecarTexts: Set<String>) {
        require(file.length() <= MAX_PORTABLE_ARCHIVE_BYTES) { "工程包超过导入大小上限" }
        ZipFile(file).use { archive ->
            var remainingText = MAX_ZIP_TEXT_ENTRY_BYTES
            checkArchiveCapacity(archive.size(), archive.entries().asSequence().map { entry ->
                when (entry.name) {
                    ARCHIVE_JSON_ENTRY, ARCHIVE_SIDECAR_MANIFEST_ENTRY ->
                        require(entry.size <= MAX_ZIP_TEXT_ENTRY_BYTES) { "工程包主数据或清单超过 64 MiB" }
                    in sidecarTexts -> {
                        require(entry.size <= remainingText) { "工程包附属文本合计超过 64 MiB" }
                        remainingText -= entry.size
                    }
                }
                entry.size
            })
        }
    }

    internal fun ProjectBackupPayload.requireValidOwnership() {
        val episodeIds = episodes.mapTo(hashSetOf()) { it.id }
        val shotIds = shots.mapTo(hashSetOf()) { it.id }
        require(episodeIds.size == episodes.size && shots.size == shotIds.size &&
            episodes.all { it.projectId == project.id } &&
            shots.all { it.projectId == project.id && it.episodeId in episodeIds } &&
            characters.all { it.projectId == project.id } && scenes.all { it.projectId == project.id }) {
            "工程数据归属不完整或重复，请检查章节与分镜"
        }
    }
    internal val sha256Pattern = Regex("[0-9a-f]{64}")

    @PublishedApi
    internal val backupJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    internal val compactJson = Json {
        prettyPrint = false
        encodeDefaults = true
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    internal data class IdentifierRemapResult(
        val bundle: RemappedProjectBackup,
        val oldProjectId: String,
        val newProjectId: String,
        val characterIdMap: Map<String, String>,
        val episodeIdMap: Map<String, String>,
        val shotIdMap: Map<String, String>,
        val sceneIdMap: Map<String, String> = emptyMap()
    )

    fun exportProjectBackup(
        project: DramaProject,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        episodes: List<Episode>,
        shots: List<StoryboardShot>,
        outputDir: File
    ): ProjectBackupSummary {
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            throw IOException("无法创建备份目录: ${outputDir.absolutePath}")
        }

        val now = System.currentTimeMillis()
        val safeTitle = sanitizeFileSegment(project.title).ifBlank { "drama_project" }
        val safeId = sanitizeFileSegment(project.id).ifBlank { "proj" }
        val fileName = "huangguo_backup_${safeTitle}_${safeId}_$now.json"
        val targetFile = File(outputDir, fileName)

        return exportProjectToFile(
            project = project,
            characters = characters,
            scenes = scenes,
            episodes = episodes,
            shots = shots,
            outputFile = targetFile
        )
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun exportProjectToFile(
        project: DramaProject,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        episodes: List<Episode>,
        shots: List<StoryboardShot>,
        outputFile: File
    ): ProjectBackupSummary {
        outputFile.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("无法创建备份目录: ${parent.absolutePath}")
            }
        }

        val now = System.currentTimeMillis()
        val normalizedProject = project.copy(
            aspectRatio = project.aspectRatio.ifBlank { ComicAspectRatio.LANDSCAPE_16_9.ratio },
            storyBibleNotes = project.storyBibleNotes
        )
        val payload = ProjectBackupPayload(
            schemaVersion = SCHEMA_VERSION,
            archiveVersion = ARCHIVE_VERSION_V1,
            exportedAt = now,
            project = normalizedProject,
            characters = characters,
            scenes = scenes,
            episodes = episodes.sortedBy { it.episodeNumber }.map { episode ->
                episode.copy(sourceNovelText = episode.sourceNovelText)
            },
            shots = shots.sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex }).map { shot ->
                shot.copy(narration = shot.narration)
            }
        )

        payload.requireValidOwnership()
        val tempFile = File.createTempFile(".backup_", ".tmp", outputFile.absoluteFile.parentFile)
        try {
            FileOutputStream(tempFile).use { stream ->
                val buffered = BufferedOutputStream(stream)
                backupJson.encodeToStream(payload, buffered)
                buffered.flush()
                stream.fd.sync()
            }
            require(tempFile.length() <= MAX_ZIP_TEXT_ENTRY_BYTES) { "工程备份 JSON 超过可导入的 64 MiB 上限" }
            moveFileAtomically(tempFile, outputFile)
        } catch (e: CancellationException) {
            runCatching { if (tempFile.exists()) tempFile.delete() }
            throw e
        } catch (t: Throwable) {
            runCatching { if (tempFile.exists()) tempFile.delete() }
            throw t
        }

        return ProjectBackupSummary(
            projectId = project.id,
            projectTitle = project.title,
            episodeCount = episodes.size,
            characterCount = characters.size,
            sceneCount = scenes.size,
            shotCount = shots.size,
            filePath = outputFile.absolutePath
        )
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun exportPortableProjectArchive(
        project: DramaProject,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        episodes: List<Episode>,
        shots: List<StoryboardShot>,
        outputZipFile: File,
        sidecar: SidecarExportBundle? = null
    ): File = exportPortableArchiveZip(
        project = project,
        characters = characters,
        scenes = scenes,
        episodes = episodes,
        shots = shots,
        outputZipFile = outputZipFile,
        sidecar = sidecar
    )

    fun exportPortableArchiveZip(
        project: DramaProject,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        episodes: List<Episode>,
        shots: List<StoryboardShot>,
        outputZipFile: File,
        sidecar: SidecarExportBundle? = null
    ): File = exportPortableArchiveZipInternal(
        project = project,
        characters = characters,
        scenes = scenes,
        episodes = episodes,
        shots = shots,
        outputZipFile = outputZipFile,
        sidecar = sidecar
    )

    fun exportPortableArchiveZipInternal(
        project: DramaProject,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        episodes: List<Episode>,
        shots: List<StoryboardShot>,
        outputZipFile: File,
        sidecar: SidecarExportBundle? = null,
        outputStreamFactory: (File) -> OutputStream = { FileOutputStream(it) }
    ): File {
        outputZipFile.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("无法创建工程包输出目录: ${parent.absolutePath}")
            }
        }

        val canonicalToRelative = LinkedHashMap<String, String>()
        val relativeToFile = LinkedHashMap<String, File>()
        val usedEntryNames = HashSet<String>()

        fun allocateUniqueEntryPath(dirPrefix: String, prefix: String, sourceFile: File): String {
            val ext = sourceFile.extension
                .trim()
                .lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]"), "")
                .take(8)
            val safePrefix = sanitizeFileSegment(prefix).ifBlank { "asset" }
            val safeBase = sanitizeFileSegment(sourceFile.nameWithoutExtension).ifBlank { "file" }
            var candidateName = if (ext.isNotEmpty()) {
                "${safePrefix}_${safeBase}.$ext"
            } else {
                "${safePrefix}_${safeBase}"
            }
            var suffix = 1
            var fullPath = "$dirPrefix$candidateName"
            while (!usedEntryNames.add(fullPath)) {
                candidateName = if (ext.isNotEmpty()) {
                    "${safePrefix}_${safeBase}_${suffix}.$ext"
                } else {
                    "${safePrefix}_${safeBase}_${suffix}"
                }
                fullPath = "$dirPrefix$candidateName"
                suffix++
            }
            return fullPath
        }

        val missingMedia = linkedSetOf<String>()
        val episodeNumbers = episodes.associate { it.id to it.episodeNumber }
        val shotLabels = shots.associate { it.id to "第${episodeNumbers[it.episodeId]}章第${it.shotIndex}镜" }
        var owner = ""
        fun localMedia(rawPath: String, prefix: String): File? {
            val path = rawPath.trim()
            if (path.isEmpty() || path.startsWith("https://", true) || path.startsWith("http://", true)) return null
            if ((prefix.startsWith("shot_sfx_") || prefix.endsWith("_sfx")) &&
                !path.contains('/') && !path.contains('.') && !path.contains(':')) return null
            val file = resolveExistingLocalFile(path)
            if (file == null || !file.canRead() || file.length() <= 0L) {
                missingMedia += "$owner $prefix：$path"
                return null
            }
            return file
        }
        fun packLocalAsset(rawPath: String, prefix: String): String {
            val localFile = localMedia(rawPath, prefix) ?: return rawPath
            val canonical = runCatching { localFile.canonicalPath }.getOrElse { localFile.absolutePath }
            canonicalToRelative[canonical]?.let { return it }

            val relativePath = allocateUniqueEntryPath(ARCHIVE_ASSETS_PREFIX, prefix, localFile)
            canonicalToRelative[canonical] = relativePath
            relativeToFile[relativePath] = localFile
            return relativePath
        }

        val sidecarMediaCanonicalToRelative = LinkedHashMap<String, String>()
        val sidecarFilesToPack = LinkedHashMap<String, File>()
        val sidecarTextEntriesToPack = LinkedHashMap<String, String>()

        fun packSidecarMediaFile(rawPath: String, prefix: String): String? {
            val localFile = localMedia(rawPath, prefix) ?: return null
            val canonical = runCatching { localFile.canonicalPath }.getOrElse { localFile.absolutePath }
            sidecarMediaCanonicalToRelative[canonical]?.let { return it }

            val relativePath = allocateUniqueEntryPath(ARCHIVE_SIDECAR_MEDIA_PREFIX, prefix, localFile)
            sidecarMediaCanonicalToRelative[canonical] = relativePath
            sidecarFilesToPack[relativePath] = localFile
            return relativePath
        }

        val rewrittenCharacters = characters.map { character ->
            val charTag = sanitizeFileSegment(character.id).ifBlank { "char" }
            character.copy(
                referenceImageUrl = packLocalAsset(character.referenceImageUrl, "char_img_$charTag")
            )
        }

        val rewrittenScenes = scenes.map { scene ->
            val sceneTag = sanitizeFileSegment(scene.id).ifBlank { "scene" }
            scene.copy(
                localImagePath = packLocalAsset(scene.localImagePath, "scene_img_$sceneTag"),
                referenceImageUrl = packLocalAsset(scene.referenceImageUrl, "scene_ref_$sceneTag")
            )
        }

        val now = System.currentTimeMillis()
        val projectCharacterIds = characters.map { it.id }.toSet()
        val projectEpisodeIds = episodes.map { it.id }.toSet()
        val projectShotIds = shots.map { it.id }.toSet()

        val rewrittenShots = shots
            .sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex })
            .map { shot ->
                owner = shotLabels.getValue(shot.id)
                val shotTag = sanitizeFileSegment(shot.id).ifBlank { "shot" }
                shot.copy(
                    keyframeLocalPath = packLocalAsset(shot.keyframeLocalPath, "shot_keyframe_$shotTag"),
                    narration = shot.narration
                )
            }

        var glossaryEntryPath: String? = null
        var introVideoEntryPath: String? = null
        var outroVideoEntryPath: String? = null
        owner = ""
        val packedLockedShotIds = mutableListOf<String>()
        val packedEpisodeBgmEntries = LinkedHashMap<String, String>()
        val packedShotTakeEntries = LinkedHashMap<String, List<String>>()
        var costLedgerEntryPath: String? = null
        var packedLastActiveEpisodeId: String? = null
        var reviewNotesEntry = ""
        val packedCharacterTurnaroundEntries = LinkedHashMap<String, String>()
        var continuityStateEntryPath: String? = null
        var promptPresetsEntryPath: String? = null
        var continuityLedgerEntryPath: String? = null
        var styleControlsEntryPath: String? = null
        var characterVoiceSpeedsEntryPath: String? = null
        var episodeSnapshotsEntryPath: String? = null
        var modelRoutingEntryPath: String? = null
        var lifecycleRecordEntryPath: String? = null
        var characterVariantsEntryPath: String? = null
        var projectArcEntryPath: String? = null
        var shotSfxMixEntryPath: String? = null
        var webtoonRelationshipsEntryPath: String? = null
        var webtoonPoseTemplatesEntryPath: String? = null

        if (sidecar != null && !sidecar.isEmpty()) {
            // 1. Glossary JSON + intro/outro video assets
            val rawGlossary = sidecar.glossaryJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawGlossary != null) {
                val rewrittenGlossary = rewriteGlossaryForExport(
                    rawGlossaryJson = rawGlossary,
                    packIntro = { path ->
                        packSidecarMediaFile(path, "intro").also { packed ->
                            if (packed != null) introVideoEntryPath = packed
                        }
                    },
                    packOutro = { path ->
                        packSidecarMediaFile(path, "outro").also { packed ->
                            if (packed != null) outroVideoEntryPath = packed
                        }
                    }
                )
                glossaryEntryPath = ARCHIVE_SIDECAR_GLOSSARY_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_GLOSSARY_ENTRY] = rewrittenGlossary
            }

            // 2. Locked shot IDs belonging to this project
            sidecar.lockedShotIds
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && (projectShotIds.isEmpty() || it in projectShotIds) }
                .distinct()
                .sorted()
                .forEach { packedLockedShotIds.add(it) }

            // 3. Episode BGM files belonging to this project
            for ((episodeId, bgmFile) in sidecar.episodeBgmFiles) {
                val cleanEpisodeId = episodeId.trim()
                if (cleanEpisodeId.isEmpty()) continue
                if (projectEpisodeIds.isNotEmpty() && cleanEpisodeId !in projectEpisodeIds) continue
                if (localMedia(bgmFile.absolutePath, "第${episodeNumbers[cleanEpisodeId]}章配乐") == null) continue
                val epTag = sanitizeFileSegment(cleanEpisodeId).ifBlank { "ep" }
                val entryPath = allocateUniqueEntryPath(ARCHIVE_SIDECAR_BGM_PREFIX, "bgm_$epTag", bgmFile)
                sidecarFilesToPack[entryPath] = bgmFile
                packedEpisodeBgmEntries[cleanEpisodeId] = entryPath
            }

            // 4. Shot take files belonging to this project
            for ((shotId, takeFiles) in sidecar.shotTakeFiles) {
                val cleanShotId = shotId.trim()
                if (cleanShotId.isEmpty()) continue
                if (projectShotIds.isNotEmpty() && cleanShotId !in projectShotIds) continue
                val shotTag = sanitizeFileSegment(cleanShotId).ifBlank { "shot" }
                val shotDirPrefix = "$ARCHIVE_SIDECAR_TAKES_PREFIX$shotTag/"
                val entryPaths = mutableListOf<String>()
                for ((index, takeFile) in takeFiles.withIndex()) {
                    if (localMedia(takeFile.absolutePath, "${shotLabels[cleanShotId]}历史版本") == null) continue
                    val entryPath = allocateUniqueEntryPath(shotDirPrefix, "take_${index + 1}", takeFile)
                    sidecarFilesToPack[entryPath] = takeFile
                    entryPaths.add(entryPath)
                }
                if (entryPaths.isNotEmpty()) {
                    packedShotTakeEntries[cleanShotId] = entryPaths
                }
            }

            // 5. Cost ledger JSONL slice
            val validLedgerLines = sidecar.costLedgerLines
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (validLedgerLines.isNotEmpty()) {
                costLedgerEntryPath = ARCHIVE_SIDECAR_COST_LEDGER_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_COST_LEDGER_ENTRY] =
                    validLedgerLines.joinToString("\n")
            }

            // 6. Last active episode ID
            val activeEp = sidecar.lastActiveEpisodeId?.trim()?.takeIf { it.isNotEmpty() }
            if (activeEp != null && (projectEpisodeIds.isEmpty() || activeEp in projectEpisodeIds)) {
                packedLastActiveEpisodeId = activeEp
            }

            // 7. Director review notes JSON
            val rawReviewNotes = sidecar.reviewNotesJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawReviewNotes != null) {
                reviewNotesEntry = ARCHIVE_SIDECAR_REVIEW_NOTES_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_REVIEW_NOTES_ENTRY] = rawReviewNotes
            }

            // 8. Character turnaround sheet files belonging to this project
            var turnaroundIdx = 0
            for ((characterId, turnaroundFile) in sidecar.characterTurnaroundFiles) {
                val cleanCharacterId = characterId.trim()
                if (cleanCharacterId.isEmpty()) continue
                if (cleanCharacterId !in projectCharacterIds) continue
                if (localMedia(turnaroundFile.absolutePath, "角色${cleanCharacterId}三视图") == null) continue
                val entryPath = allocateUniqueEntryPath(
                    ARCHIVE_SIDECAR_CHARACTER_TURNAROUNDS_PREFIX,
                    "char_$turnaroundIdx",
                    turnaroundFile
                )
                sidecarFilesToPack[entryPath] = turnaroundFile
                packedCharacterTurnaroundEntries[cleanCharacterId] = entryPath
                turnaroundIdx++
            }

            // 9. Cross-episode continuity state JSON (continuity_<projectId>.json)
            val rawContinuity = sidecar.continuityStateJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawContinuity != null) {
                val safeProjectSegment = sanitizeFileSegment(project.id).ifBlank { "project" }
                val entryPath = "${ARCHIVE_SIDECAR_CONTINUITY_PREFIX}${safeProjectSegment}.json"
                continuityStateEntryPath = entryPath
                sidecarTextEntriesToPack[entryPath] = rawContinuity
            }

            // 10. Custom prompt presets JSON (prompt_presets.json)
            val rawPromptPresets = sidecar.promptPresetsJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawPromptPresets != null) {
                promptPresetsEntryPath = ARCHIVE_SIDECAR_PROMPT_PRESETS_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_PROMPT_PRESETS_ENTRY] = rawPromptPresets
            }

            // 12. Continuity ledger JSON (continuity_ledger.json)
            val rawContinuityLedger = sidecar.continuityLedgerJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawContinuityLedger != null) {
                continuityLedgerEntryPath = ARCHIVE_SIDECAR_CONTINUITY_LEDGER_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_CONTINUITY_LEDGER_ENTRY] = rawContinuityLedger
            }

            // 13. Project style controls JSON (style_controls.json)
            val rawStyleControls = sidecar.styleControlsJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawStyleControls != null) {
                styleControlsEntryPath = ARCHIVE_SIDECAR_STYLE_CONTROLS_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_STYLE_CONTROLS_ENTRY] = rewriteMoodboardPath(rawStyleControls) {
                    packLocalAsset(it, "project_moodboard")
                }
            }

            // 14. Character voice speeds JSON (character_voice_speeds.json)
            val rawCharacterVoiceSpeeds = sidecar.characterVoiceSpeedsJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawCharacterVoiceSpeeds != null) {
                characterVoiceSpeedsEntryPath = ARCHIVE_SIDECAR_CHARACTER_VOICE_SPEEDS_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_CHARACTER_VOICE_SPEEDS_ENTRY] = rawCharacterVoiceSpeeds
            }

            // 15. Episode snapshots JSON (episode_snapshots.json)
            val rawEpisodeSnapshots = sidecar.episodeSnapshotsJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawEpisodeSnapshots != null) {
                episodeSnapshotsEntryPath = ARCHIVE_SIDECAR_EPISODE_SNAPSHOTS_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_EPISODE_SNAPSHOTS_ENTRY] =
                    rewriteSnapshotMediaPaths(rawEpisodeSnapshots, ::packLocalAsset)
            }

            // 16. Project model routing JSON (model_routing.json)
            val rawModelRouting = sidecar.modelRoutingJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawModelRouting != null) {
                modelRoutingEntryPath = ARCHIVE_SIDECAR_MODEL_ROUTING_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_MODEL_ROUTING_ENTRY] = rawModelRouting
            }

            // 17. Project lifecycle record JSON (project_lifecycle.json)
            val rawLifecycleRecord = sidecar.lifecycleRecordJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawLifecycleRecord != null) {
                lifecycleRecordEntryPath = ARCHIVE_SIDECAR_PROJECT_LIFECYCLE_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_PROJECT_LIFECYCLE_ENTRY] = rawLifecycleRecord
            }

            // 18. Character visual variants JSON (character_variants.json)
            val rawCharacterVariants = sidecar.characterVariantsJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawCharacterVariants != null) {
                val rewrittenVariants = rewriteCharacterVariantsForExport(
                    rawVariantsJson = rawCharacterVariants,
                    packAsset = { path, prefix -> packLocalAsset(path, prefix) }
                )
                characterVariantsEntryPath = ARCHIVE_SIDECAR_CHARACTER_VARIANTS_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_CHARACTER_VARIANTS_ENTRY] = rewrittenVariants
            }

            // 19. Project story arcs JSON (project_arcs.json)
            val rawProjectArc = sidecar.projectArcJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawProjectArc != null) {
                projectArcEntryPath = ARCHIVE_SIDECAR_PROJECT_ARC_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_PROJECT_ARC_ENTRY] = rawProjectArc
            }

            // 20. Shot SFX mix JSON (shot_sfx_mix.json)
            sidecar.filmPlansJson?.let { sidecarTextEntriesToPack[FILM_PLANS_ENTRY] = it }
            if (sidecar.comicChapters.isNotEmpty()) {
                val chapters = packComicChapters(project.id, sidecar.comicChapters, sidecarFilesToPack)
                sidecarTextEntriesToPack[COMIC_CHAPTERS_ENTRY] = backupJson.encodeToString(chapters)
            }
            sidecar.comicBible?.let { bible ->
                val packedBible = packComicBible(project.id, bible, sidecarFilesToPack)
                sidecarTextEntriesToPack[COMIC_BIBLE_ENTRY] = backupJson.encodeToString(packedBible)
            }
            // Preferences only: no job manifest, approval, quote, or resume token is portable.
            sidecar.comicProductionSettings?.let { settings ->
                require(settings.maxBudgetCny.isFinite() && settings.maxBudgetCny >= 0.0) { "漫画制作预算无效" }
                sidecarTextEntriesToPack[COMIC_SETTINGS_ENTRY] = backupJson.encodeToString(settings)
            }
            val rawShotSfxMix = sidecar.shotSfxMixJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawShotSfxMix != null) {
                shotSfxMixEntryPath = ARCHIVE_SIDECAR_SHOT_SFX_MIX_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_SHOT_SFX_MIX_ENTRY] = rawShotSfxMix
            }
            // 21. Webtoon cross-chapter relationship cards & proposals
            val rawWebtoonRel = sidecar.webtoonRelationshipsJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawWebtoonRel != null) {
                webtoonRelationshipsEntryPath = ARCHIVE_SIDECAR_WEBTOON_RELATIONSHIPS_ENTRY
                sidecarTextEntriesToPack[ARCHIVE_SIDECAR_WEBTOON_RELATIONSHIPS_ENTRY] = rawWebtoonRel
            }
            // 22. Webtoon pose templates (with packed template reference images)
            val rawPoseTemplates = sidecar.webtoonPoseTemplatesJson?.trim()?.takeIf { it.isNotEmpty() }
            if (rawPoseTemplates != null) {
                val decodedTemplates = runCatching {
                    backupJson.decodeFromString<List<WebtoonPoseTemplate>>(rawPoseTemplates)
                }.getOrDefault(emptyList())
                if (decodedTemplates.isNotEmpty()) {
                    val rewritten = decodedTemplates.map { tpl ->
                        val packedImg = tpl.imagePath.takeIf { it.isNotBlank() }?.let { path ->
                            packLocalAsset(path, "pose_templates")
                        }.orEmpty()
                        tpl.copy(imagePath = packedImg)
                    }
                    webtoonPoseTemplatesEntryPath = ARCHIVE_SIDECAR_WEBTOON_POSE_TEMPLATES_ENTRY
                    sidecarTextEntriesToPack[ARCHIVE_SIDECAR_WEBTOON_POSE_TEMPLATES_ENTRY] = backupJson.encodeToString(rewritten)
                }
            }
        }

        val sidecarManifest = PortableArchiveSidecarManifest(
            archiveVersion = ARCHIVE_VERSION_V2,
            exportedAt = now,
            originalProjectId = project.id,
            glossaryEntryPath = glossaryEntryPath,
            introVideoEntryPath = introVideoEntryPath,
            outroVideoEntryPath = outroVideoEntryPath,
            lockedShotIds = packedLockedShotIds,
            episodeBgmEntries = packedEpisodeBgmEntries,
            shotTakeEntries = packedShotTakeEntries,
            costLedgerEntryPath = costLedgerEntryPath,
            lastActiveEpisodeId = packedLastActiveEpisodeId,
            reviewNotesEntry = reviewNotesEntry,
            characterTurnaroundEntries = packedCharacterTurnaroundEntries,
            continuityStateEntryPath = continuityStateEntryPath,
            promptPresetsEntryPath = promptPresetsEntryPath,
            continuityLedgerEntryPath = continuityLedgerEntryPath,
            styleControlsEntryPath = styleControlsEntryPath,
            characterVoiceSpeedsEntryPath = characterVoiceSpeedsEntryPath,
            episodeSnapshotsEntryPath = episodeSnapshotsEntryPath,
            modelRoutingJson = modelRoutingEntryPath,
            lifecycleRecordJson = lifecycleRecordEntryPath,
            characterVariantsEntryPath = characterVariantsEntryPath,
            projectArcEntryPath = projectArcEntryPath,
            shotSfxMixEntryPath = shotSfxMixEntryPath,
            comicChaptersEntryPath = COMIC_CHAPTERS_ENTRY.takeIf { it in sidecarTextEntriesToPack },
            comicBibleEntryPath = COMIC_BIBLE_ENTRY.takeIf { it in sidecarTextEntriesToPack },
            comicProductionSettingsEntryPath = COMIC_SETTINGS_ENTRY.takeIf { it in sidecarTextEntriesToPack },
            webtoonRelationshipsEntryPath = webtoonRelationshipsEntryPath,
            webtoonPoseTemplatesEntryPath = webtoonPoseTemplatesEntryPath,
            filmPlansEntryPath = FILM_PLANS_ENTRY.takeIf { it in sidecarTextEntriesToPack }
        )

        val normalizedProject = project.copy(
            aspectRatio = project.aspectRatio.ifBlank { ComicAspectRatio.LANDSCAPE_16_9.ratio },
            storyBibleNotes = project.storyBibleNotes
        )
        val payload = ProjectBackupPayload(
            schemaVersion = SCHEMA_VERSION,
            archiveVersion = ARCHIVE_VERSION_V2,
            exportedAt = now,
            project = normalizedProject,
            characters = rewrittenCharacters,
            scenes = rewrittenScenes,
            episodes = episodes.sortedBy { it.episodeNumber }.map { episode ->
                owner = "第${episode.episodeNumber}章成片"
                episode.copy(
                    exportedComicPath = packLocalAsset(episode.exportedComicPath, "episode_video_${sanitizeFileSegment(episode.id)}"),
                    sourceNovelText = episode.sourceNovelText
                )
            },
            shots = rewrittenShots
        )

        require(missingMedia.isEmpty()) { "无法完整迁移，以下本地素材缺失或为空：${missingMedia.joinToString("；")}" }
        payload.requireValidOwnership()
        checkArchiveCapacity(2 + relativeToFile.size + sidecarFilesToPack.size + sidecarTextEntriesToPack.size,
            (relativeToFile.values.asSequence() + sidecarFilesToPack.values.asSequence()).map { it.length() })
        val tempZipFile = File(
            outputZipFile.parentFile ?: File("."),
            ".${outputZipFile.name}.${UUID.randomUUID().toString().take(8)}.tmp"
        )
        var backupZipFile: File? = null
        var touchedOutputZip = false
        try {
            val entrySha256 = LinkedHashMap<String, String>()
            ZipOutputStream(BufferedOutputStream(outputStreamFactory(tempZipFile))).use { zos ->
                entrySha256[ARCHIVE_JSON_ENTRY] = writeZipJsonEntryWithSha256(
                    zos = zos,
                    entryName = ARCHIVE_JSON_ENTRY,
                    value = payload
                )

                for ((entryPath, sourceFile) in relativeToFile) {
                    zos.putNextEntry(ZipEntry(entryPath))
                    val digestHex = FileInputStream(sourceFile).use { fis ->
                        val size = fis.channel.size()
                        check(size > 0L) { "素材已变为空文件：$entryPath" }
                        val digest = copyStreamWithSha256(fis, zos)
                        check(fis.channel.position() == size && sourceFile.length() == size) { "打包过程中素材发生变化：$entryPath" }
                        digest
                    }
                    zos.closeEntry()
                    entrySha256[entryPath] = digestHex
                }

                for ((entryPath, textContent) in sidecarTextEntriesToPack) {
                    entrySha256[entryPath] = writeZipUtf8TextEntryWithSha256(
                        zos = zos,
                        entryName = entryPath,
                        textContent = textContent
                    )
                }

                for ((entryPath, sourceFile) in sidecarFilesToPack) {
                    zos.putNextEntry(ZipEntry(entryPath))
                    val digestHex = FileInputStream(sourceFile).use { fis ->
                        val size = fis.channel.size()
                        check(size > 0L) { "素材已变为空文件：$entryPath" }
                        val digest = copyStreamWithSha256(fis, zos)
                        check(fis.channel.position() == size && sourceFile.length() == size) { "打包过程中素材发生变化：$entryPath" }
                        digest
                    }
                    zos.closeEntry()
                    entrySha256[entryPath] = digestHex
                }

                val finalizedManifest = sidecarManifest.copy(
                    minSupportedArchiveVersion = ARCHIVE_VERSION_V2,
                    entrySha256 = entrySha256
                )
                zos.putNextEntry(ZipEntry(ARCHIVE_SIDECAR_MANIFEST_ENTRY))
                val manifestBos = BufferedOutputStream(zos)
                backupJson.encodeToStream(finalizedManifest, manifestBos)
                manifestBos.flush()
                zos.closeEntry()
            }
            checkStagedArchive(tempZipFile, sidecarTextEntriesToPack.keys)
            val movedAtomically = try {
                Files.move(
                    tempZipFile.toPath(),
                    outputZipFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
                true
            } catch (_: AtomicMoveNotSupportedException) {
                false
            } catch (_: UnsupportedOperationException) {
                false
            }
            if (!movedAtomically) {
                if (outputZipFile.exists()) {
                    val siblingBackup = File(
                        outputZipFile.parentFile ?: File("."),
                        ".${outputZipFile.name}.${UUID.randomUUID().toString().take(8)}.bak"
                    )
                    Files.move(
                        outputZipFile.toPath(),
                        siblingBackup.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                    backupZipFile = siblingBackup
                }
                touchedOutputZip = true
                val movedFallback = try {
                    Files.move(
                        tempZipFile.toPath(),
                        outputZipFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                    true
                } catch (_: IOException) {
                    false
                }
                if (!movedFallback) {
                    tempZipFile.copyTo(outputZipFile, overwrite = true)
                    runCatching { tempZipFile.delete() }
                }
                backupZipFile?.let { bak ->
                    runCatching { if (bak.exists()) bak.delete() }
                    backupZipFile = null
                }
            }
        } catch (e: CancellationException) {
            runCatching { if (tempZipFile.exists()) tempZipFile.delete() }
            val bak = backupZipFile
            if (bak != null && bak.exists()) {
                runCatching {
                    Files.move(
                        bak.toPath(),
                        outputZipFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
            } else if (touchedOutputZip) {
                runCatching { if (outputZipFile.exists()) outputZipFile.delete() }
            }
            throw e
        } catch (t: Throwable) {
            runCatching { if (tempZipFile.exists()) tempZipFile.delete() }
            val bak = backupZipFile
            if (bak != null && bak.exists()) {
                runCatching {
                    Files.move(
                        bak.toPath(),
                        outputZipFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
            } else if (touchedOutputZip) {
                runCatching { if (outputZipFile.exists()) outputZipFile.delete() }
            }
            throw t
        }

        return outputZipFile
    }

    fun importPortableProjectArchive(
        zipFile: File,
        assetsTargetDir: File
    ): ImportedProjectBundle = importPortableProjectArchiveImpl(zipFile = zipFile, assetsTargetDir = assetsTargetDir)

    fun importPortableArchiveZip(
        zipFile: File,
        assetsTargetDir: File
    ): ImportedProjectBundle = importPortableArchiveZipImpl(zipFile = zipFile, assetsTargetDir = assetsTargetDir)

    internal fun importPortableArchiveZipInternal(
        zipFile: File,
        assetsTargetDir: File,
        maxBinaryEntryBytes: Long = MAX_ZIP_BINARY_ENTRY_BYTES,
        maxTotalBytes: Long = MAX_ZIP_TOTAL_BYTES
    ): ImportedProjectBundle = importPortableArchiveZipInternalImpl(zipFile = zipFile, assetsTargetDir = assetsTargetDir, maxBinaryEntryBytes = maxBinaryEntryBytes, maxTotalBytes = maxTotalBytes)

    fun importProjectFromFile(backupFile: File): RemappedProjectBackup = importProjectFromFileImpl(backupFile = backupFile)

    fun importProjectBackup(backupFile: File): RemappedProjectBackup = importProjectBackupImpl(backupFile = backupFile)

    fun remapIdentifiers(payload: ProjectBackupPayload): RemappedProjectBackup = remapIdentifiersImpl(payload = payload)

    fun mergePromptPresetsJson(existingJson: String?, importedJson: String?): String? = mergePromptPresetsJsonImpl(existingJson = existingJson, importedJson = importedJson)

    fun readStreamUtf8Bounded(
        input: InputStream,
        maxBytes: Long = MAX_ZIP_TEXT_ENTRY_BYTES,
        entryName: String = ""
    ): String = readStreamUtf8BoundedImpl(input = input, maxBytes = maxBytes, entryName = entryName)

}
