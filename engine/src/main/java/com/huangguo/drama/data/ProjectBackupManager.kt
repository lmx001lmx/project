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

private data class ImportRollbackBackup(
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
    val webtoonPoseTemplatesEntryPath: String? = null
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
    private const val ARCHIVE_ASSETS_PREFIX = "assets/"
    private const val ARCHIVE_SIDECAR_PREFIX = "sidecar/"
    const val ARCHIVE_SIDECAR_MANIFEST_ENTRY = "sidecar/manifest.json"
    private const val ARCHIVE_SIDECAR_GLOSSARY_ENTRY = "sidecar/glossary.json"
    private const val ARCHIVE_SIDECAR_COST_LEDGER_ENTRY = "sidecar/cost_ledger.jsonl"
    private const val ARCHIVE_SIDECAR_MEDIA_PREFIX = "sidecar/media/"
    private const val ARCHIVE_SIDECAR_BGM_PREFIX = "sidecar/episode_bgm/"
    private const val ARCHIVE_SIDECAR_TAKES_PREFIX = "sidecar/shot_takes/"
    private const val ARCHIVE_SIDECAR_REVIEW_NOTES_ENTRY = "sidecar/review_notes.json"
    private const val ARCHIVE_SIDECAR_CHARACTER_TURNAROUNDS_PREFIX = "sidecar/character_turnarounds/"
    private const val ARCHIVE_SIDECAR_CONTINUITY_PREFIX = "sidecar/continuity_"
    private const val ARCHIVE_SIDECAR_PROMPT_PRESETS_ENTRY = "sidecar/prompt_presets.json"
    private const val ARCHIVE_SIDECAR_CONTINUITY_LEDGER_ENTRY = "sidecar/continuity_ledger.json"
    private const val ARCHIVE_SIDECAR_STYLE_CONTROLS_ENTRY = "sidecar/style_controls.json"
    private const val ARCHIVE_SIDECAR_CHARACTER_VOICE_SPEEDS_ENTRY = "sidecar/character_voice_speeds.json"
    private const val ARCHIVE_SIDECAR_EPISODE_SNAPSHOTS_ENTRY = "sidecar/episode_snapshots.json"
    private const val ARCHIVE_SIDECAR_MODEL_ROUTING_ENTRY = "sidecar/model_routing.json"
    private const val ARCHIVE_SIDECAR_PROJECT_LIFECYCLE_ENTRY = "sidecar/project_lifecycle.json"
    private const val ARCHIVE_SIDECAR_CHARACTER_VARIANTS_ENTRY = "sidecar/character_variants.json"
    private const val ARCHIVE_SIDECAR_PROJECT_ARC_ENTRY = "sidecar/project_arcs.json"
    private const val ARCHIVE_SIDECAR_WEBTOON_RELATIONSHIPS_ENTRY = "sidecar/webtoon_relationships.json"
    private const val ARCHIVE_SIDECAR_WEBTOON_POSE_TEMPLATES_ENTRY = "sidecar/webtoon_pose_templates.json"
    private const val FILM_PLANS_ENTRY = "sidecar/film_timelines.json"
    private const val COMIC_CHAPTERS_ENTRY = "sidecar/comic_chapters.json"
    private const val COMIC_BIBLE_ENTRY = "sidecar/comic_bible.json"
    private const val COMIC_SETTINGS_ENTRY = "sidecar/comic_production_settings.json"
    private const val ARCHIVE_SIDECAR_SHOT_SFX_MIX_ENTRY = "sidecar/shot_sfx_mix.json"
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
    private fun checkStagedArchive(file: File, sidecarTexts: Set<String>) {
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

    private fun ProjectBackupPayload.requireValidOwnership() {
        val episodeIds = episodes.mapTo(hashSetOf()) { it.id }
        val shotIds = shots.mapTo(hashSetOf()) { it.id }
        require(episodeIds.size == episodes.size && shots.size == shotIds.size &&
            episodes.all { it.projectId == project.id } &&
            shots.all { it.projectId == project.id && it.episodeId in episodeIds } &&
            characters.all { it.projectId == project.id } && scenes.all { it.projectId == project.id }) {
            "工程数据归属不完整或重复，请检查章节与分镜"
        }
    }
    private val sha256Pattern = Regex("[0-9a-f]{64}")

    private val backupJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    private val compactJson = Json {
        prettyPrint = false
        encodeDefaults = true
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    private data class IdentifierRemapResult(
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
            webtoonPoseTemplatesEntryPath = webtoonPoseTemplatesEntryPath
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
    ): ImportedProjectBundle = importPortableArchiveZip(
        zipFile = zipFile,
        assetsTargetDir = assetsTargetDir
    )

    @OptIn(ExperimentalSerializationApi::class)
    fun importPortableArchiveZip(
        zipFile: File,
        assetsTargetDir: File
    ): ImportedProjectBundle = importPortableArchiveZipInternal(zipFile, assetsTargetDir)

    internal fun importPortableArchiveZipInternal(
        zipFile: File,
        assetsTargetDir: File,
        maxBinaryEntryBytes: Long = MAX_ZIP_BINARY_ENTRY_BYTES,
        maxTotalBytes: Long = MAX_ZIP_TOTAL_BYTES
    ): ImportedProjectBundle {
        if (!zipFile.exists() || !zipFile.isFile) {
            throw IllegalArgumentException("工程压缩包不存在: ${zipFile.absolutePath}")
        }
        require(zipFile.length() <= MAX_PORTABLE_ARCHIVE_BYTES) { "工程包超过导入大小上限" }
        if (!assetsTargetDir.exists() && !assetsTargetDir.mkdirs()) {
            throw IOException("无法创建资产解压目录: ${assetsTargetDir.absolutePath}")
        }

        val targetRootCanonical = assetsTargetDir.canonicalFile
        val rootPathWithSep = targetRootCanonical.path.let { path ->
            if (path.endsWith(File.separator)) path else path + File.separator
        }

        var parsedPayloadFromZip: ProjectBackupPayload? = null
        var parsedSidecarManifest: PortableArchiveSidecarManifest? = null
        val extractedAssets = LinkedHashMap<String, String>()
        val extractedSidecarFiles = LinkedHashMap<String, File>()
        val extractedSidecarTexts = LinkedHashMap<String, String>()
        val actualEntrySha256 = LinkedHashMap<String, String>()
        val createdFiles = mutableListOf<File>()
        val rollbackBackups = mutableListOf<ImportRollbackBackup>()
        val seenEntries = HashSet<String>()
        val usableDiskBytes = targetRootCanonical.usableSpace
        val diskSafeBudget = if (usableDiskBytes > 0L) {
            (usableDiskBytes - 16L * 1024L * 1024L).coerceAtLeast(0L)
        } else {
            maxTotalBytes
        }
        val ratioSafeBudget = maxOf(
            64L * 1024L * 1024L,
            zipFile.length().coerceAtLeast(1L).let { len ->
                if (len > Long.MAX_VALUE / 100L) maxTotalBytes else len * 100L
            }
        )
        var remainingBytes = minOf(maxTotalBytes, diskSafeBudget, ratioSafeBudget)
        if (remainingBytes <= 0L) {
            throw IOException("设备剩余存储空间不足，无法安全解压工程包")
        }
        var remainingSidecarTextBytes = MAX_ZIP_TEXT_ENTRY_BYTES

        try {
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val normalizedName = validateAndNormalizeZipEntryName(
                        rawName = entry.name,
                        targetRootCanonical = targetRootCanonical,
                        rootPathWithSep = rootPathWithSep
                    )
                    val resolvedTarget = File(targetRootCanonical, normalizedName).canonicalFile
                    if (!seenEntries.add(resolvedTarget.path) || seenEntries.size > MAX_ZIP_ENTRIES) {
                        throw IOException("工程包条目重复或数量超限: $normalizedName")
                    }

                    if (entry.isDirectory) {
                        if (zis.read() != -1) throw IOException("工程包目录包含数据: $normalizedName")
                        zis.closeEntry()
                        continue
                    }

                    val limit = minOf(remainingBytes, maxBinaryEntryBytes)
                    if (entry.size > limit) throw IOException("ZIP 条目大小超过安全上限: $normalizedName")
                    // DEFLATED entries often have unknown sizes until EOF. Count the actual bytes.
                    val input = BoundedInputStream(zis, limit, normalizedName)
                    when {
                        normalizedName == ARCHIVE_JSON_ENTRY -> {
                            val (payload, digestHex) = decodeZipJsonEntryBoundedWithSha256<ProjectBackupPayload>(
                                zis = input,
                                entry = entry,
                                entryName = normalizedName,
                                emptyErrorMessage = "工程包缺少有效的 $ARCHIVE_JSON_ENTRY",
                                corruptErrorPrefix = "工程包 JSON 格式损坏或字段缺失"
                            )
                            parsedPayloadFromZip = payload
                            actualEntrySha256[normalizedName] = digestHex
                        }
                        normalizedName == ARCHIVE_SIDECAR_MANIFEST_ENTRY -> {
                            val (manifest, _) = decodeZipJsonEntryBoundedWithSha256<PortableArchiveSidecarManifest>(
                                zis = input,
                                entry = entry,
                                entryName = normalizedName,
                                emptyErrorMessage = null,
                                corruptErrorPrefix = "工程包 sidecar 清单格式损坏"
                            )
                            requireNotNull(manifest) { "工程包完整性校验失败：附属清单为空" }
                            val hashes = linkedMapOf<String, String>()
                            for ((path, hash) in manifest.entrySha256) {
                                val name = path.trim().replace('\\', '/')
                                require(hashes.put(name, hash.trim().lowercase(Locale.US)) == null) {
                                    "工程包完整性校验失败：清单条目重复"
                                }
                            }
                            parsedSidecarManifest = manifest.copy(entrySha256 = hashes)
                        }
                        normalizedName == ARCHIVE_SIDECAR_GLOSSARY_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_COST_LEDGER_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_REVIEW_NOTES_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_PROMPT_PRESETS_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_CONTINUITY_LEDGER_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_STYLE_CONTROLS_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_CHARACTER_VOICE_SPEEDS_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_EPISODE_SNAPSHOTS_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_MODEL_ROUTING_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_PROJECT_LIFECYCLE_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_CHARACTER_VARIANTS_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_PROJECT_ARC_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_WEBTOON_RELATIONSHIPS_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_WEBTOON_POSE_TEMPLATES_ENTRY ||
                            normalizedName == ARCHIVE_SIDECAR_SHOT_SFX_MIX_ENTRY ||
                            normalizedName == FILM_PLANS_ENTRY ||
                            normalizedName == COMIC_CHAPTERS_ENTRY ||
                            normalizedName == COMIC_BIBLE_ENTRY ||
                            normalizedName == COMIC_SETTINGS_ENTRY ||
                            (normalizedName.startsWith(ARCHIVE_SIDECAR_CONTINUITY_PREFIX) &&
                                normalizedName.endsWith(".json")) -> {
                            val (text, digestHex) = readZipEntryUtf8BoundedWithSha256(
                                input, entry, normalizedName, remainingSidecarTextBytes
                            )
                            remainingSidecarTextBytes -= input.totalBytesRead
                            extractedSidecarTexts[normalizedName] = text
                            actualEntrySha256[normalizedName] = digestHex
                        }
                        normalizedName.startsWith(ARCHIVE_ASSETS_PREFIX) -> {
                            val targetExisted = resolvedTarget.exists()
                            val digestHex = atomicWriteStreamWithSha256(input, resolvedTarget, rollbackBackups)
                            if (!targetExisted) createdFiles.add(resolvedTarget)
                            extractedAssets[normalizedName] = resolvedTarget.absolutePath
                            actualEntrySha256[normalizedName] = digestHex
                        }
                        normalizedName.startsWith(ARCHIVE_SIDECAR_CHARACTER_TURNAROUNDS_PREFIX) -> {
                            val turnaroundRelPath = normalizedName.removePrefix(ARCHIVE_SIDECAR_PREFIX)
                            validateAndNormalizeZipEntryName(
                                rawName = turnaroundRelPath,
                                targetRootCanonical = targetRootCanonical,
                                rootPathWithSep = rootPathWithSep
                            )
                            val turnaroundTarget = File(targetRootCanonical, turnaroundRelPath).canonicalFile
                            val targetExisted = turnaroundTarget.exists()
                            val digestHex = atomicWriteStreamWithSha256(input, turnaroundTarget, rollbackBackups)
                            if (!targetExisted) createdFiles.add(turnaroundTarget)
                            extractedSidecarFiles[normalizedName] = turnaroundTarget
                            actualEntrySha256[normalizedName] = digestHex
                        }
                        normalizedName.startsWith(ARCHIVE_SIDECAR_MEDIA_PREFIX) ||
                            normalizedName.startsWith(COMIC_MEDIA_PREFIX) ||
                            normalizedName.startsWith(COMIC_BIBLE_MEDIA_PREFIX) ||
                            normalizedName.startsWith(ARCHIVE_SIDECAR_BGM_PREFIX) ||
                            normalizedName.startsWith(ARCHIVE_SIDECAR_TAKES_PREFIX) -> {
                            val targetExisted = resolvedTarget.exists()
                            val digestHex = atomicWriteStreamWithSha256(input, resolvedTarget, rollbackBackups)
                            if (!targetExisted) createdFiles.add(resolvedTarget)
                            extractedSidecarFiles[normalizedName] = resolvedTarget
                            actualEntrySha256[normalizedName] = digestHex
                        }
                        else -> {
                            // Validate retired/unknown entries in legacy manifests without restoring them.
                            actualEntrySha256[normalizedName] = copyStreamWithSha256(input, null)
                        }
                    }
                    remainingBytes -= input.totalBytesRead
                    zis.closeEntry()
                }
            }

            val parsedPayload = parsedPayloadFromZip
                ?: throw IllegalArgumentException("工程包缺少有效的 $ARCHIVE_JSON_ENTRY")

            if (parsedPayload.schemaVersion !in 1..SCHEMA_VERSION) {
                throw IllegalArgumentException("不支持的备份 schemaVersion: ${parsedPayload.schemaVersion}")
            }

            val effectiveArchiveVersion = maxOf(
                parsedPayload.archiveVersion,
                parsedSidecarManifest?.archiveVersion ?: ARCHIVE_VERSION_V1
            )
            if (effectiveArchiveVersion !in ARCHIVE_VERSION_V1..CURRENT_ARCHIVE_VERSION) {
                throw IllegalArgumentException("不支持的工程包 archiveVersion: $effectiveArchiveVersion")
            }

            if (effectiveArchiveVersion == ARCHIVE_VERSION_V2) {
                require(parsedSidecarManifest?.archiveVersion == ARCHIVE_VERSION_V2 &&
                    parsedSidecarManifest.entrySha256.isNotEmpty() &&
                    parsedSidecarManifest.originalProjectId == parsedPayload.project.id && parsedPayload.project.id.isNotBlank()) {
                    "V2 工程包缺少有效的附属清单，或清单与工程不匹配"
                }
            }
            if (parsedSidecarManifest != null) {
                if (parsedSidecarManifest.minSupportedArchiveVersion !in ARCHIVE_VERSION_V1..CURRENT_ARCHIVE_VERSION) {
                    throw IllegalArgumentException(
                        "不支持的工程包最低版本要求 minSupportedArchiveVersion: ${parsedSidecarManifest.minSupportedArchiveVersion}"
                    )
                }
                if (parsedSidecarManifest.entrySha256.isNotEmpty()) {
                    for ((rawEntryPath, rawExpectedHash) in parsedSidecarManifest.entrySha256) {
                        val normalizedEntry = rawEntryPath.trim().replace('\\', '/')
                        val expectedHash = rawExpectedHash.trim().lowercase(Locale.US)
                        if (normalizedEntry.isEmpty() ||
                            normalizedEntry == ARCHIVE_SIDECAR_MANIFEST_ENTRY ||
                            !sha256Pattern.matches(expectedHash)
                        ) {
                            throw IOException("工程包完整性校验失败：条目 $normalizedEntry SHA-256 无效")
                        }
                        val actualHash = actualEntrySha256[normalizedEntry]
                            ?: throw IOException("工程包完整性校验失败：缺少条目 $normalizedEntry")
                        if (actualHash != expectedHash) {
                            throw IOException("工程包完整性校验失败：条目 $normalizedEntry SHA-256 校验不匹配")
                        }
                    }
                    require(actualEntrySha256.keys == parsedSidecarManifest.entrySha256.keys) {
                        "工程包完整性校验失败：清单未覆盖全部条目"
                    }
                }
            }

        fun restoreAssetPath(rawPath: String): String {
            val normalized = rawPath.trim().replace('\\', '/')
            if (!normalized.startsWith(ARCHIVE_ASSETS_PREFIX)) {
                require(!normalized.startsWith('/') && !normalized.startsWith("file:", true) &&
                    !normalized.startsWith("content:", true)) { "工程包仍引用源设备本地文件：$normalized" }
                return rawPath
            }
            return extractedAssets[normalized]?.takeIf { File(it).length() > 0L }
                ?: throw IOException("工程包引用的素材缺失或为空：$normalized")
        }

        fun resolveExtractedSidecarFile(rawEntryPath: String?): File? {
            val normalized = rawEntryPath?.trim()?.replace('\\', '/')?.takeIf { it.isNotEmpty() } ?: return null
            if (!normalized.startsWith(ARCHIVE_SIDECAR_PREFIX)) return null
            validateAndNormalizeZipEntryName(normalized, targetRootCanonical, rootPathWithSep)
            extractedSidecarFiles[normalized]?.takeIf { it.exists() && it.isFile }?.let { return it }
            if (normalized.startsWith(ARCHIVE_SIDECAR_CHARACTER_TURNAROUNDS_PREFIX)) {
                val turnaroundRelPath = normalized.removePrefix(ARCHIVE_SIDECAR_PREFIX)
                resolveSafeSubFile(turnaroundRelPath, targetRootCanonical, rootPathWithSep)
                    ?.takeIf { it.exists() && it.isFile }
                    ?.let { return it }
            }
            val candidate = resolveSafeSubFile(normalized, targetRootCanonical, rootPathWithSep)
            return candidate?.takeIf { it.exists() && it.isFile }
        }

        val restoredPayload = parsedPayload.copy(
            characters = parsedPayload.characters.map { character ->
                character.copy(
                    referenceImageUrl = restoreAssetPath(character.referenceImageUrl)
                )
            },
            scenes = parsedPayload.scenes.map { scene ->
                scene.copy(
                    localImagePath = restoreAssetPath(scene.localImagePath),
                    referenceImageUrl = restoreAssetPath(scene.referenceImageUrl)
                )
            },
            episodes = parsedPayload.episodes.map { episode ->
                episode.copy(exportedComicPath = restoreAssetPath(episode.exportedComicPath))
            },
            shots = parsedPayload.shots.map { shot ->
                shot.copy(
                    keyframeLocalPath = restoreAssetPath(shot.keyframeLocalPath)
                )
            }
        )

        val remapResult = remapIdentifiersInternal(restoredPayload)

        val restoredSidecar = if (parsedSidecarManifest == null) {
            SidecarRestorePayload(archiveVersion = effectiveArchiveVersion)
        } else {
            fun requiredMedia(path: String): File = resolveExtractedSidecarFile(path)?.takeIf { it.length() > 0L }
                ?: throw IOException("工程包声明的媒体缺失或为空：$path")
            val introFile = parsedSidecarManifest.introVideoEntryPath?.takeIf { it.isNotBlank() }?.let(::requiredMedia)
            val outroFile = parsedSidecarManifest.outroVideoEntryPath?.takeIf { it.isNotBlank() }?.let(::requiredMedia)
            listOfNotNull(parsedSidecarManifest.glossaryEntryPath, parsedSidecarManifest.costLedgerEntryPath,
                parsedSidecarManifest.reviewNotesEntry, parsedSidecarManifest.continuityStateEntryPath,
                parsedSidecarManifest.promptPresetsEntryPath, parsedSidecarManifest.continuityLedgerEntryPath,
                parsedSidecarManifest.styleControlsEntryPath, parsedSidecarManifest.characterVoiceSpeedsEntryPath,
                parsedSidecarManifest.episodeSnapshotsEntryPath).filter { it.isNotBlank() }.forEach { raw ->
                val path = raw.trim().replace('\\', '/')
                if (extractedSidecarTexts[path].isNullOrBlank()) requiredMedia(path)
            }

            val glossaryEntry = parsedSidecarManifest.glossaryEntryPath
                ?.trim()
                ?.replace('\\', '/')
                ?.takeIf { it.isNotEmpty() }
            val rawRestoredGlossary = glossaryEntry?.let { entryKey ->
                validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
                extractedSidecarTexts[entryKey]
                    ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
            }
            val restoredGlossary = rawRestoredGlossary?.let { rawText ->
                rewriteGlossaryForImport(
                    rawGlossaryJson = rawText,
                    resolveSidecarFile = { entryPath -> resolveExtractedSidecarFile(entryPath) },
                    fallbackIntroFile = introFile,
                    fallbackOutroFile = outroFile
                )
            }

            val restoredLockedShotIds = parsedSidecarManifest.lockedShotIds
                .mapNotNull { oldShotId -> remapResult.shotIdMap[oldShotId.trim()] }
                .toCollection(LinkedHashSet())

            val restoredEpisodeBgmFiles = LinkedHashMap<String, File>()
            for ((oldEpisodeId, entryPath) in parsedSidecarManifest.episodeBgmEntries) {
                val newEpisodeId = remapResult.episodeIdMap[oldEpisodeId.trim()] ?: continue
                val file = requiredMedia(entryPath)
                restoredEpisodeBgmFiles[newEpisodeId] = file
            }

            val restoredShotTakeFiles = LinkedHashMap<String, List<File>>()
            for ((oldShotId, entryPaths) in parsedSidecarManifest.shotTakeEntries) {
                val newShotId = remapResult.shotIdMap[oldShotId.trim()] ?: continue
                val files = entryPaths.map(::requiredMedia)
                if (files.isNotEmpty()) {
                    restoredShotTakeFiles[newShotId] = files
                }
            }

            val ledgerEntry = parsedSidecarManifest.costLedgerEntryPath
                ?.trim()
                ?.replace('\\', '/')
                ?.takeIf { it.isNotEmpty() }
            val rawLedgerText = ledgerEntry?.let { entryKey ->
                validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
                extractedSidecarTexts[entryKey]
                    ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
            }
            val oldProjectIdForLedger = parsedSidecarManifest.originalProjectId.ifBlank {
                remapResult.oldProjectId
            }
            val restoredCostLedgerLines = rawLedgerText
                ?.lineSequence()
                ?.mapNotNull { line ->
                    remapCostLedgerLine(
                        rawLine = line,
                        oldProjectId = oldProjectIdForLedger,
                        newProjectId = remapResult.newProjectId,
                        episodeIdMap = remapResult.episodeIdMap,
                        shotIdMap = remapResult.shotIdMap
                    )
                }
                ?.toList()
                .orEmpty()

            val restoredLastActiveEpisodeId = parsedSidecarManifest.lastActiveEpisodeId
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { oldEpId -> remapResult.episodeIdMap[oldEpId] }

            val reviewNotesEntryPath = parsedSidecarManifest.reviewNotesEntry
                .trim()
                .replace('\\', '/')
                .takeIf { it.isNotEmpty() }
            val rawReviewNotesText = reviewNotesEntryPath?.let { entryKey ->
                validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
                extractedSidecarTexts[entryKey]
                    ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
            }
            val restoredReviewNotesJson = rawReviewNotesText?.let { rawText ->
                remapReviewNotesJson(
                    rawReviewNotesJson = rawText,
                    newProjectId = remapResult.newProjectId,
                    episodeIdMap = remapResult.episodeIdMap,
                    shotIdMap = remapResult.shotIdMap
                )
            }

            val restoredCharacterTurnaroundFiles = LinkedHashMap<String, File>()
            for ((oldCharacterId, entryPath) in parsedSidecarManifest.characterTurnaroundEntries) {
                val normalizedEntryPath = entryPath.trim().replace('\\', '/')
                if (normalizedEntryPath.isNotEmpty()) {
                    validateAndNormalizeZipEntryName(normalizedEntryPath, targetRootCanonical, rootPathWithSep)
                }
                val newCharacterId = remapResult.characterIdMap[oldCharacterId.trim()] ?: continue
                val file = requiredMedia(normalizedEntryPath)
                restoredCharacterTurnaroundFiles[newCharacterId] = file
            }

            val continuityEntryPath = parsedSidecarManifest.continuityStateEntryPath
                ?.trim()
                ?.replace('\\', '/')
                ?.takeIf { it.isNotEmpty() }
            val rawContinuityText = continuityEntryPath?.let { entryKey ->
                validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
                extractedSidecarTexts[entryKey]
                    ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
            }
            val restoredContinuityJson = rawContinuityText?.let { rawText ->
                remapContinuityStateJson(
                    rawContinuityJson = rawText,
                    oldProjectId = oldProjectIdForLedger,
                    newProjectId = remapResult.newProjectId,
                    characterIdMap = remapResult.characterIdMap,
                    episodeIdMap = remapResult.episodeIdMap,
                    shotIdMap = remapResult.shotIdMap
                )
            }
            val restoredContinuityFile = restoredContinuityJson?.let { remappedText ->
                val fileName = "continuity_${remapResult.newProjectId}.json"
                val targetFile = resolveSafeSubFile(fileName, targetRootCanonical, rootPathWithSep)
                if (targetFile != null) {
                    val targetExisted = targetFile.exists()
                    atomicWriteStream(
                        remappedText.toByteArray(Charsets.UTF_8).inputStream(),
                        targetFile,
                        rollbackBackups
                    )
                    if (!targetExisted) createdFiles.add(targetFile)
                }
                targetFile
            }

            val promptPresetsEntryPath = parsedSidecarManifest.promptPresetsEntryPath
                ?.trim()
                ?.replace('\\', '/')
                ?.takeIf { it.isNotEmpty() }
            val restoredPromptPresetsJson = promptPresetsEntryPath?.let { entryKey ->
                validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
                extractedSidecarTexts[entryKey]
                    ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
            }?.trim()?.takeIf { it.isNotEmpty() }

            val continuityLedgerEntryPath = parsedSidecarManifest.continuityLedgerEntryPath
                ?.trim()
                ?.replace('\\', '/')
                ?.takeIf { it.isNotEmpty() }
            val rawContinuityLedgerText = continuityLedgerEntryPath?.let { entryKey ->
                validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
                extractedSidecarTexts[entryKey]
                    ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
            }
            val restoredContinuityLedgerJson = rawContinuityLedgerText?.let { rawText ->
                remapContinuityLedgerJson(
                    rawLedgerJson = rawText,
                    oldProjectId = oldProjectIdForLedger,
                    newProjectId = remapResult.newProjectId,
                    characterIdMap = remapResult.characterIdMap,
                    episodeIdMap = remapResult.episodeIdMap,
                    shotIdMap = remapResult.shotIdMap
                )
            }

            val styleControlsEntryPath = parsedSidecarManifest.styleControlsEntryPath
                ?.trim()
                ?.replace('\\', '/')
                ?.takeIf { it.isNotEmpty() }
            val restoredStyleControlsJson = styleControlsEntryPath?.let { entryKey ->
                validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
                extractedSidecarTexts[entryKey]
                    ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
            }?.trim()?.takeIf { it.isNotEmpty() }?.let { rewriteMoodboardPath(it, ::restoreAssetPath) }

            val characterVoiceSpeedsEntryPath = parsedSidecarManifest.characterVoiceSpeedsEntryPath
                ?.trim()
                ?.replace('\\', '/')
                ?.takeIf { it.isNotEmpty() }
            val rawCharacterVoiceSpeedsText = characterVoiceSpeedsEntryPath?.let { entryKey ->
                validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
                extractedSidecarTexts[entryKey]
                    ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
            }
            val restoredCharacterVoiceSpeedsJson = rawCharacterVoiceSpeedsText?.let { rawText ->
                remapCharacterVoiceSpeedsJson(
                    rawVoiceSpeedsJson = rawText,
                    oldProjectId = oldProjectIdForLedger,
                    newProjectId = remapResult.newProjectId,
                    characterIdMap = remapResult.characterIdMap
                )
            }

            val episodeSnapshotsEntryPath = parsedSidecarManifest.episodeSnapshotsEntryPath
                ?.trim()
                ?.replace('\\', '/')
                ?.takeIf { it.isNotEmpty() }
            val rawEpisodeSnapshotsText = episodeSnapshotsEntryPath?.let { entryKey ->
                validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
                extractedSidecarTexts[entryKey]
                    ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
            }
            // A variant may be bound to a shot that exists only in a rollback snapshot.
            val snapshotShotIds = remapResult.shotIdMap.toMutableMap()
            val restoredEpisodeSnapshotsJson = rawEpisodeSnapshotsText?.let { rawText ->
                remapEpisodeSnapshotsJson(
                    rawSnapshotsJson = rawText,
                    oldProjectId = oldProjectIdForLedger,
                    newProjectId = remapResult.newProjectId,
                    characterIdMap = remapResult.characterIdMap,
                    episodeIdMap = remapResult.episodeIdMap,
                    shotIdMap = snapshotShotIds,
                    sceneIdMap = remapResult.sceneIdMap,
                    restoreAsset = ::restoreAssetPath
                )
            }

            fun readManifestSidecarJsonOrInline(manifestField: String?, defaultEntryPath: String): String? {
                val trimmed = manifestField?.trim()?.takeIf { it.isNotEmpty() }
                if (trimmed != null) {
                    val normalized = trimmed.replace('\\', '/')
                    if (normalized.startsWith(ARCHIVE_SIDECAR_PREFIX)) {
                        validateAndNormalizeZipEntryName(normalized, targetRootCanonical, rootPathWithSep)
                        return extractedSidecarTexts[normalized]?.takeIf { it.isNotBlank() }
                            ?: readFileUtf8Bounded(requiredMedia(normalized))
                    }
                    return trimmed
                }
                return extractedSidecarTexts[defaultEntryPath]
                    ?: resolveExtractedSidecarFile(defaultEntryPath)?.let { readFileUtf8Bounded(it) }
            }

            val rawModelRoutingText = readManifestSidecarJsonOrInline(
                manifestField = parsedSidecarManifest.modelRoutingJson,
                defaultEntryPath = ARCHIVE_SIDECAR_MODEL_ROUTING_ENTRY
            )
            val restoredModelRoutingJson = rawModelRoutingText?.let { rawText ->
                remapProjectScopedSidecarJson(
                    rawJson = rawText,
                    oldProjectId = oldProjectIdForLedger,
                    newProjectId = remapResult.newProjectId
                )
            }

            val rawLifecycleRecordText = readManifestSidecarJsonOrInline(
                manifestField = parsedSidecarManifest.lifecycleRecordJson,
                defaultEntryPath = ARCHIVE_SIDECAR_PROJECT_LIFECYCLE_ENTRY
            )
            val restoredLifecycleRecordJson = rawLifecycleRecordText?.let { rawText ->
                remapProjectScopedSidecarJson(
                    rawJson = rawText,
                    oldProjectId = oldProjectIdForLedger,
                    newProjectId = remapResult.newProjectId
                )
            }

            val rawCharacterVariantsText = readManifestSidecarJsonOrInline(
                manifestField = parsedSidecarManifest.characterVariantsEntryPath,
                defaultEntryPath = ARCHIVE_SIDECAR_CHARACTER_VARIANTS_ENTRY
            )
            val restoredCharacterVariantsJson = rawCharacterVariantsText?.let { rawText ->
                remapCharacterVariantsJson(
                    rawVariantsJson = rawText,
                    oldProjectId = oldProjectIdForLedger,
                    newProjectId = remapResult.newProjectId,
                    characterIdMap = remapResult.characterIdMap,
                    episodeIdMap = remapResult.episodeIdMap,
                    shotIdMap = snapshotShotIds,
                    restoreAsset = { path -> restoreAssetPath(path) }
                )
            }

            val rawProjectArcText = readManifestSidecarJsonOrInline(
                manifestField = parsedSidecarManifest.projectArcEntryPath,
                defaultEntryPath = ARCHIVE_SIDECAR_PROJECT_ARC_ENTRY
            )
            val restoredProjectArcJson = rawProjectArcText?.let { rawText ->
                remapProjectArcJson(
                    rawArcJson = rawText,
                    oldProjectId = oldProjectIdForLedger,
                    newProjectId = remapResult.newProjectId,
                    episodeIdMap = remapResult.episodeIdMap
                )
            }

            val rawShotSfxMixText = readManifestSidecarJsonOrInline(
                manifestField = parsedSidecarManifest.shotSfxMixEntryPath,
                defaultEntryPath = ARCHIVE_SIDECAR_SHOT_SFX_MIX_ENTRY
            )
            val restoredShotSfxMixJson = rawShotSfxMixText?.let { rawText ->
                remapShotSfxMixJson(
                    rawSfxMixJson = rawText,
                    oldProjectId = oldProjectIdForLedger,
                    newProjectId = remapResult.newProjectId,
                    shotIdMap = remapResult.shotIdMap
                )
            }

            val rawWebtoonRelText = readManifestSidecarJsonOrInline(
                manifestField = parsedSidecarManifest.webtoonRelationshipsEntryPath,
                defaultEntryPath = ARCHIVE_SIDECAR_WEBTOON_RELATIONSHIPS_ENTRY
            )
            val restoredWebtoonRelationshipsJson = rawWebtoonRelText?.let { rawText ->
                val decoded = backupJson.decodeFromString<ProjectWebtoonScriptState>(rawText)
                fun remapProp(p: RelationshipUpdateProposal) = p.copy(
                    projectId = remapResult.newProjectId,
                    characterAId = remapResult.characterIdMap[p.characterAId] ?: p.characterAId,
                    characterBId = remapResult.characterIdMap[p.characterBId] ?: p.characterBId
                )
                backupJson.encodeToString(
                    decoded.copy(
                        projectId = remapResult.newProjectId,
                        relationships = decoded.relationships.map { card ->
                            card.copy(
                                projectId = remapResult.newProjectId,
                                characterAId = remapResult.characterIdMap[card.characterAId] ?: card.characterAId,
                                characterBId = remapResult.characterIdMap[card.characterBId] ?: card.characterBId
                            )
                        },
                        pendingProposals = decoded.pendingProposals.map(::remapProp),
                        archivedProposals = decoded.archivedProposals.map(::remapProp)
                    )
                )
            }

            val rawPoseTemplatesText = readManifestSidecarJsonOrInline(
                manifestField = parsedSidecarManifest.webtoonPoseTemplatesEntryPath,
                defaultEntryPath = ARCHIVE_SIDECAR_WEBTOON_POSE_TEMPLATES_ENTRY
            )
            val restoredWebtoonPoseTemplatesJson = rawPoseTemplatesText?.let { rawText ->
                val decoded = backupJson.decodeFromString<List<WebtoonPoseTemplate>>(rawText)
                val remapped = decoded.mapNotNull { tpl ->
                    val restoredPath = tpl.imagePath.takeIf { it.isNotBlank() }?.let { restoreAssetPath(it) }.orEmpty()
                    if (restoredPath.isBlank()) null else tpl.copy(
                        projectId = remapResult.newProjectId,
                        imagePath = restoredPath
                    )
                }
                if (remapped.isEmpty()) null else backupJson.encodeToString(remapped)
            }

            val comicEntry = parsedSidecarManifest.comicChaptersEntryPath
            val comicText = extractedSidecarTexts[COMIC_CHAPTERS_ENTRY]
            require(if (comicEntry == null) comicText == null else comicEntry == COMIC_CHAPTERS_ENTRY &&
                comicText != null && comicEntry in parsedSidecarManifest.entrySha256) { "工程包漫画清单不完整" }
            val comics = restoreComicChapters(parsedPayload.project.id, remapResult.newProjectId,
                comicText?.let { backupJson.decodeFromString<List<ComicChapter>>(it) }.orEmpty(),
                extractedSidecarFiles, parsedSidecarManifest.entrySha256)
            val bibleEntry = parsedSidecarManifest.comicBibleEntryPath
            val bibleText = extractedSidecarTexts[COMIC_BIBLE_ENTRY]
            require(if (bibleEntry == null) {
                bibleText == null && extractedSidecarFiles.keys.none { it.startsWith(COMIC_BIBLE_MEDIA_PREFIX) }
            } else {
                bibleEntry == COMIC_BIBLE_ENTRY &&
                    bibleText != null &&
                    bibleEntry in parsedSidecarManifest.entrySha256
            }) { "工程包角色视觉圣经清单不完整" }
            val restoredBible = bibleText?.let { raw ->
                restoreComicBible(
                    sourceId = parsedPayload.project.id,
                    projectId = remapResult.newProjectId,
                    bible = backupJson.decodeFromString<ComicBibleState>(raw),
                    files = extractedSidecarFiles,
                    checksums = parsedSidecarManifest.entrySha256
                )
            }
            val settingsEntry = parsedSidecarManifest.comicProductionSettingsEntryPath
            val settingsText = extractedSidecarTexts[COMIC_SETTINGS_ENTRY]
            require(if (settingsEntry == null) settingsText == null else settingsEntry == COMIC_SETTINGS_ENTRY &&
                settingsText != null && settingsEntry in parsedSidecarManifest.entrySha256) { "工程包漫画制作设置清单不完整" }
            val settings = settingsText?.let { raw ->
                backupJson.decodeFromString<ComicProductionSettings>(raw).also {
                    require(it.maxBudgetCny.isFinite() && it.maxBudgetCny >= 0.0) { "工程包制作预算配置无效" }
                }
            }
            SidecarRestorePayload(
                archiveVersion = effectiveArchiveVersion,
                comicProductionSettings = settings,
                comicChapters = comics,
                comicBible = restoredBible,
                glossaryJson = restoredGlossary,
                introVideoFile = introFile,
                outroVideoFile = outroFile,
                lockedShotIds = restoredLockedShotIds,
                episodeBgmFiles = restoredEpisodeBgmFiles,
                shotTakeFiles = restoredShotTakeFiles,
                costLedgerLines = restoredCostLedgerLines,
                lastActiveEpisodeId = restoredLastActiveEpisodeId,
                reviewNotesJson = restoredReviewNotesJson,
                characterTurnaroundFiles = restoredCharacterTurnaroundFiles,
                continuityStateJson = restoredContinuityJson,
                continuityStateFile = restoredContinuityFile,
                promptPresetsJson = restoredPromptPresetsJson,
                continuityLedgerJson = restoredContinuityLedgerJson,
                styleControlsJson = restoredStyleControlsJson,
                characterVoiceSpeedsJson = restoredCharacterVoiceSpeedsJson,
                episodeSnapshotsJson = restoredEpisodeSnapshotsJson,
                modelRoutingJson = restoredModelRoutingJson,
                lifecycleRecordJson = restoredLifecycleRecordJson,
                characterVariantsJson = restoredCharacterVariantsJson,
                projectArcJson = restoredProjectArcJson,
                shotSfxMixJson = restoredShotSfxMixJson,
                webtoonRelationshipsJson = restoredWebtoonRelationshipsJson,
                webtoonPoseTemplatesJson = restoredWebtoonPoseTemplatesJson
            )
        }

            cleanupRollbackBackups(rollbackBackups)
            return remapResult.bundle.copy(
                archiveVersion = effectiveArchiveVersion,
                sidecar = restoredSidecar
            )
        } catch (e: CancellationException) {
            cleanupFiles(createdFiles)
            restoreRollbackBackups(rollbackBackups)
            throw e
        } catch (t: Throwable) {
            cleanupFiles(createdFiles)
            restoreRollbackBackups(rollbackBackups)
            throw t
        }
    }

    fun importProjectFromFile(backupFile: File): RemappedProjectBackup =
        importProjectBackup(backupFile)

    @OptIn(ExperimentalSerializationApi::class)
    fun importProjectBackup(backupFile: File): RemappedProjectBackup {
        if (!backupFile.exists() || !backupFile.isFile) {
            throw IllegalArgumentException("备份文件不存在: ${backupFile.absolutePath}")
        }
        if (backupFile.length() == 0L) {
            throw IllegalArgumentException("备份文件内容为空")
        }

        val payload = try {
            FileInputStream(backupFile).use { fis ->
                val tracking = BoundedInputStream(fis, MAX_ZIP_TEXT_ENTRY_BYTES, backupFile.name)
                val bis = BufferedInputStream(tracking)
                try {
                    backupJson.decodeFromStream<ProjectBackupPayload>(bis)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    if (!tracking.sawNonWhitespace) {
                        throw IllegalArgumentException("备份文件内容为空")
                    }
                    throw IllegalArgumentException("备份文件 JSON 格式损坏或字段缺失: ${t.message}", t)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (t: Throwable) {
            throw IllegalArgumentException("备份文件 JSON 格式损坏或字段缺失: ${t.message}", t)
        }

        if (payload.schemaVersion !in 1..SCHEMA_VERSION) {
            throw IllegalArgumentException("不支持的备份 schemaVersion: ${payload.schemaVersion}")
        }

        return remapIdentifiers(payload)
    }

    fun remapIdentifiers(payload: ProjectBackupPayload): RemappedProjectBackup =
        remapIdentifiersInternal(payload).bundle

    /** 任务归原工程所有；包括快照在内的副本不得恢复轮询或下载原任务。 */
    private fun StoryboardShot.detachSourceTask(): StoryboardShot {
        val pending = hasActiveShotWork()
        return copy(
            status = if (pending) ShotStatus.DRAFT else status,
            progressPercent = if (pending) 0 else progressPercent,
            errorMessage = if (pending) "" else errorMessage,
            remoteTaskId = "",
            remotePollEndpoint = ""
        )
    }

    private fun remapIdentifiersInternal(payload: ProjectBackupPayload): IdentifierRemapResult {
        payload.requireValidOwnership()
        val now = System.currentTimeMillis()
        val oldProjectId = payload.project.id
        val newProjectId = newId("proj")

        val characterIdMap = LinkedHashMap<String, String>(payload.characters.size)
        val remappedCharacters = payload.characters.map { character ->
            val mappedId = characterIdMap.getOrPut(character.id) { newId("char") }
            character.copy(
                id = mappedId,
                projectId = newProjectId
            )
        }

        val sceneIdMap = LinkedHashMap<String, String>(payload.scenes.size)
        val remappedScenes = payload.scenes.map { scene ->
            val mappedId = sceneIdMap.getOrPut(scene.id) { newId("scene") }
            scene.copy(
                id = mappedId,
                projectId = newProjectId
            )
        }

        val episodeIdMap = LinkedHashMap<String, String>(payload.episodes.size)
        val remappedEpisodes = payload.episodes.map { episode ->
            val mappedId = episodeIdMap.getOrPut(episode.id) { newId("ep") }
            episode.copy(
                id = mappedId,
                projectId = newProjectId,
                sourceNovelText = episode.sourceNovelText
            )
        }

        val shotIdMap = LinkedHashMap<String, String>(payload.shots.size)
        val remappedShots = payload.shots.map { shot ->
            val mappedEpisodeId = episodeIdMap.getValue(shot.episodeId)
            val mappedShotId = shotIdMap.getOrPut(shot.id) { newId("shot") }
            val mappedCharacterIds = shot.characterIds
                .mapNotNull { oldCharId -> characterIdMap[oldCharId] }
                .distinct()
            val mappedSceneId = if (shot.sceneId.isBlank()) {
                ""
            } else {
                sceneIdMap[shot.sceneId].orEmpty()
            }
            shot.detachSourceTask().copy(
                id = mappedShotId,
                projectId = newProjectId,
                episodeId = mappedEpisodeId,
                characterIds = mappedCharacterIds,
                sceneId = mappedSceneId,
                narration = shot.narration,
                updatedAt = shot.updatedAt
            )
        }

        val remappedProject = payload.project.copy(
            id = newProjectId,
            title = payload.project.title.ifBlank { "导入漫画" },
            aspectRatio = payload.project.aspectRatio.ifBlank { ComicAspectRatio.LANDSCAPE_16_9.ratio },
            storyBibleNotes = payload.project.storyBibleNotes,
            updatedAt = now
        )

        val bundle = RemappedProjectBackup(
            project = remappedProject,
            characters = remappedCharacters,
            scenes = remappedScenes,
            episodes = remappedEpisodes,
            shots = remappedShots,
            archiveVersion = payload.archiveVersion,
            sourceProjectId = oldProjectId,
            sidecar = SidecarRestorePayload(archiveVersion = payload.archiveVersion)
        )
        return IdentifierRemapResult(
            bundle = bundle,
            oldProjectId = oldProjectId,
            newProjectId = newProjectId,
            characterIdMap = characterIdMap,
            episodeIdMap = episodeIdMap,
            shotIdMap = shotIdMap,
            sceneIdMap = sceneIdMap
        )
    }

    private fun rewriteMoodboardPath(raw: String, rewrite: (String) -> String): String {
        val obj = backupJson.parseToJsonElement(raw) as? JsonObject ?: error("工程包风格设置格式无效")
        val path = (obj["moodboardLocalPath"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return raw
        return JsonObject(obj + ("moodboardLocalPath" to JsonPrimitive(rewrite(path)))).toString()
    }

    private fun rewriteGlossaryForExport(
        rawGlossaryJson: String,
        packIntro: (String) -> String?,
        packOutro: (String) -> String?
    ): String {
        val element = try {
            backupJson.parseToJsonElement(rawGlossaryJson)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return rawGlossaryJson
        }
        val obj = element as? JsonObject ?: return rawGlossaryJson
        val rewritten = buildJsonObject {
            for ((key, value) in obj) {
                val primitive = value as? JsonPrimitive
                val strVal = if (primitive != null && primitive.isString) primitive.content else null
                val updated = when (key) {
                    "introVideoPath" -> {
                        val packed = strVal?.let { packIntro(it) }
                        if (packed != null) JsonPrimitive(packed) else value
                    }
                    "outroVideoPath" -> {
                        val packed = strVal?.let { packOutro(it) }
                        if (packed != null) JsonPrimitive(packed) else value
                    }
                    else -> value
                }
                put(key, updated)
            }
        }
        return backupJson.encodeToString(JsonObject.serializer(), rewritten)
    }

    private fun rewriteGlossaryForImport(
        rawGlossaryJson: String,
        resolveSidecarFile: (String) -> File?,
        fallbackIntroFile: File?,
        fallbackOutroFile: File?
    ): String {
        val element = try {
            backupJson.parseToJsonElement(rawGlossaryJson)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return rawGlossaryJson
        }
        val obj = element as? JsonObject ?: return rawGlossaryJson
        val rewritten = buildJsonObject {
            for ((key, value) in obj) {
                val primitive = value as? JsonPrimitive
                val strVal = if (primitive != null && primitive.isString) primitive.content else null
                val updated = when (key) {
                    "introVideoPath" -> {
                        val restored = strVal?.let { resolveSidecarFile(it) } ?: fallbackIntroFile
                        require(restored != null || strVal.isNullOrBlank() || strVal.startsWith("https://", true) ||
                            strVal.startsWith("http://", true)) { "工程包缺少片头或片尾：$strVal" }
                        if (restored != null) JsonPrimitive(restored.absolutePath) else value
                    }
                    "outroVideoPath" -> {
                        val restored = strVal?.let { resolveSidecarFile(it) } ?: fallbackOutroFile
                        require(restored != null || strVal.isNullOrBlank() || strVal.startsWith("https://", true) ||
                            strVal.startsWith("http://", true)) { "工程包缺少片头或片尾：$strVal" }
                        if (restored != null) JsonPrimitive(restored.absolutePath) else value
                    }
                    else -> value
                }
                put(key, updated)
            }
        }
        return backupJson.encodeToString(JsonObject.serializer(), rewritten)
    }

    private fun remapCostLedgerLine(
        rawLine: String,
        oldProjectId: String,
        newProjectId: String,
        episodeIdMap: Map<String, String>,
        shotIdMap: Map<String, String>
    ): String? {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) return null
        val element = try {
            compactJson.parseToJsonElement(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return trimmed
        }
        val obj = element as? JsonObject ?: return trimmed
        val remapped = buildJsonObject {
            val originalId = (obj["id"] as? JsonPrimitive)?.content.orEmpty()
            put("id", JsonPrimitive(originalId.ifBlank { legacyLedgerId(obj) }))
            for ((key, value) in obj) {
                if (key in setOf("id", "historicalCopy", "reservationId", "operationId")) continue
                val primitive = value as? JsonPrimitive
                val strVal = if (primitive != null && primitive.isString) primitive.content else null
                val updated = when (key) {
                    "shotId" -> {
                        val mapped = strVal?.let { shotIdMap[it] }
                        if (mapped != null) JsonPrimitive(mapped) else value
                    }
                    "episodeId" -> {
                        val mapped = strVal?.let { episodeIdMap[it] }
                        if (mapped != null) JsonPrimitive(mapped) else value
                    }
                    "projectId" -> {
                        if (strVal != null && (strVal == oldProjectId || oldProjectId.isBlank())) {
                            JsonPrimitive(newProjectId)
                        } else {
                            value
                        }
                    }
                    else -> value
                }
                put(key, updated)
            }
        }
        return compactJson.encodeToString(JsonObject.serializer(), remapped)
    }

    private fun remapReviewNotesJson(
        rawReviewNotesJson: String,
        newProjectId: String,
        episodeIdMap: Map<String, String>,
        shotIdMap: Map<String, String>
    ): String? {
        val trimmed = rawReviewNotesJson.trim()
        if (trimmed.isEmpty()) return null
        val array = backupJson.parseToJsonElement(trimmed) as? JsonArray ?: error("工程包分镜批注格式无效")
        val remappedItems = ArrayList<JsonObject>(array.size)
        for (item in array) {
            val obj = item as? JsonObject ?: error("工程包分镜批注格式无效")
            val oldShotId = (obj["shotId"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            val mappedShotId = oldShotId?.let { shotIdMap[it] } ?: continue
            val remappedObj = buildJsonObject {
                for ((key, value) in obj) {
                    val primitive = value as? JsonPrimitive
                    val strVal = if (primitive != null && primitive.isString) primitive.content else null
                    val updated = when (key) {
                        "id" -> JsonPrimitive(UUID.randomUUID().toString())
                        "shotId" -> JsonPrimitive(mappedShotId)
                        "episodeId" -> {
                            val mapped = strVal?.trim()?.let { episodeIdMap[it] }
                            if (mapped != null) JsonPrimitive(mapped) else value
                        }
                        "projectId" -> JsonPrimitive(newProjectId)
                        else -> value
                    }
                    put(key, updated)
                }
            }
            remappedItems.add(remappedObj)
        }
        if (remappedItems.isEmpty()) return null
        return backupJson.encodeToString(JsonArray.serializer(), JsonArray(remappedItems))
    }

    /**
     * 合并导入的自定义画面预设 JSON 与现有预设 JSON：
     * 保留全部现有预设，按 id（缺省按 name）去重后追加新导入预设。
     * 支持顶层 JsonArray 或包含 presets/items 数组的 JsonObject。
     */
    fun mergePromptPresetsJson(existingJson: String?, importedJson: String?): String? {
        val cleanExisting = existingJson?.trim()?.takeIf { it.isNotEmpty() }
        val cleanImported = importedJson?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanImported == null) return cleanExisting
        if (cleanExisting == null) return cleanImported

        val existingElem = try {
            backupJson.parseToJsonElement(cleanExisting)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return cleanExisting
        }
        val importedElem = try {
            backupJson.parseToJsonElement(cleanImported)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return cleanExisting
        }

        fun extractPresetKey(element: JsonElement): String? {
            val obj = element as? JsonObject ?: return null
            val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            if (!id.isNullOrEmpty()) return "id:$id"
            val name = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            if (!name.isNullOrEmpty()) return "name:${name.lowercase(Locale.US)}"
            return null
        }

        fun mergeArrays(base: JsonArray, incoming: JsonArray): JsonArray {
            val merged = ArrayList<JsonElement>(base.size + incoming.size)
            val seenKeys = HashSet<String>()
            for (item in base) {
                merged.add(item)
                extractPresetKey(item)?.let { seenKeys.add(it) }
            }
            for (item in incoming) {
                val key = extractPresetKey(item)
                if (key == null || seenKeys.add(key)) {
                    merged.add(item)
                }
            }
            return JsonArray(merged)
        }

        if (existingElem is JsonArray && importedElem is JsonArray) {
            return backupJson.encodeToString(JsonArray.serializer(), mergeArrays(existingElem, importedElem))
        }
        if (existingElem is JsonObject && importedElem is JsonObject) {
            val arrayKey = when {
                existingElem["presets"] is JsonArray && importedElem["presets"] is JsonArray -> "presets"
                existingElem["items"] is JsonArray && importedElem["items"] is JsonArray -> "items"
                else -> null
            }
            if (arrayKey != null) {
                val mergedArr = mergeArrays(
                    existingElem[arrayKey] as JsonArray,
                    importedElem[arrayKey] as JsonArray
                )
                val mergedObj = buildJsonObject {
                    for ((k, v) in existingElem) {
                        put(k, if (k == arrayKey) mergedArr else v)
                    }
                }
                return backupJson.encodeToString(JsonObject.serializer(), mergedObj)
            }
        }
        return cleanExisting
    }

    private fun remapContinuityStateJson(
        rawContinuityJson: String,
        oldProjectId: String,
        newProjectId: String,
        characterIdMap: Map<String, String>,
        episodeIdMap: Map<String, String>,
        shotIdMap: Map<String, String>
    ): String? {
        ContinuityStateStore.parseArchiveEntries(rawContinuityJson, oldProjectId)
        val element = backupJson.parseToJsonElement(rawContinuityJson)
        val remapped = remapJsonElementIds(
            element = element,
            oldProjectId = oldProjectId,
            newProjectId = newProjectId,
            characterIdMap = characterIdMap,
            episodeIdMap = episodeIdMap,
            shotIdMap = shotIdMap,
            remapMapKeys = false
        )
        return backupJson.encodeToString(JsonElement.serializer(), remapped)
    }

    private fun remapContinuityLedgerJson(
        rawLedgerJson: String,
        oldProjectId: String,
        newProjectId: String,
        characterIdMap: Map<String, String>,
        episodeIdMap: Map<String, String>,
        shotIdMap: Map<String, String>
    ): String? {
        ContinuityStateStore.parseArchiveEntries(rawLedgerJson, oldProjectId)
        val element = backupJson.parseToJsonElement(rawLedgerJson)
        val remapped = remapJsonElementIds(
            element = element,
            oldProjectId = oldProjectId,
            newProjectId = newProjectId,
            characterIdMap = characterIdMap,
            episodeIdMap = episodeIdMap,
            shotIdMap = shotIdMap,
            remapMapKeys = true
        )
        return backupJson.encodeToString(JsonElement.serializer(), remapped)
    }

    private fun remapCharacterVoiceSpeedsJson(
        rawVoiceSpeedsJson: String,
        oldProjectId: String,
        newProjectId: String,
        characterIdMap: Map<String, String>
    ): String? {
        val trimmed = rawVoiceSpeedsJson.trim()
        if (trimmed.isEmpty()) return null
        val element = try {
            backupJson.parseToJsonElement(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return trimmed
        }
        val remapped = remapJsonElementIds(
            element = element,
            oldProjectId = oldProjectId,
            newProjectId = newProjectId,
            characterIdMap = characterIdMap,
            episodeIdMap = emptyMap(),
            shotIdMap = emptyMap(),
            remapMapKeys = true
        )
        return backupJson.encodeToString(JsonElement.serializer(), remapped)
    }

    private fun remapEpisodeSnapshotsJson(
        rawSnapshotsJson: String,
        oldProjectId: String,
        newProjectId: String,
        characterIdMap: Map<String, String>,
        episodeIdMap: Map<String, String>,
        shotIdMap: MutableMap<String, String>,
        sceneIdMap: Map<String, String> = emptyMap(),
        restoreAsset: (String) -> String = { it }
    ): String? {
        val trimmed = rawSnapshotsJson.trim()
        if (trimmed.isEmpty()) return null
        val element = try {
            backupJson.parseToJsonElement(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return trimmed
        }
        val snapshots = if (element is JsonArray) element else listOf(element)
        val remapped = snapshots.map { raw ->
            val snapshot = backupJson.decodeFromJsonElement(EpisodeSnapshot.serializer(), raw)
            require(snapshot.projectId == oldProjectId) { "快照或镜头版本归属不符" }
            val episodeId = requireNotNull(episodeIdMap[snapshot.episodeId]) { "快照章节不存在" }
            // 先分配历史镜头 ID；快照里的版本可能已不在当前分镜表中。
            val shots = snapshot.shots.map { record ->
                require(record.id.isNotBlank() && record.projectId == oldProjectId && record.episodeId == snapshot.episodeId) {
                    "快照镜头不属于当前章节"
                }
                val shot = record.toStoryboardShot().detachSourceTask()
                SnapshotShotRecord.fromShot(shot.copy(
                    id = shotIdMap.getOrPut(shot.id) { newId("shot") },
                    projectId = newProjectId,
                    episodeId = episodeId,
                    characterIds = shot.characterIds.mapNotNull { characterIdMap[it] },
                    sceneId = sceneIdMap[shot.sceneId].orEmpty(),
                    keyframeLocalPath = restoreAsset(shot.keyframeLocalPath)
                ))
            }
            snapshot.copy(id = newId("snap"), projectId = newProjectId, episodeId = episodeId, shots = shots)
        }
        return EpisodeSnapshotStore.encodeSnapshotsJson(remapped)
    }

    private fun rewriteSnapshotMediaPaths(
        rawSnapshotsJson: String,
        packAsset: (String, String) -> String
    ): String {
        val element = runCatching { backupJson.parseToJsonElement(rawSnapshotsJson) }.getOrNull() ?: return rawSnapshotsJson
        fun rewriteSnapshot(snapshot: JsonElement): JsonElement {
            val obj = snapshot as? JsonObject ?: return snapshot
            return buildJsonObject {
                for ((key, value) in obj) {
                    if (key == "shots" && value is JsonArray) {
                        put(key, JsonArray(value.map { shot ->
                            val shotObj = shot as? JsonObject ?: return@map shot
                            val id = (shotObj["id"] as? JsonPrimitive)?.content.orEmpty()
                            buildJsonObject {
                                for ((shotKey, shotValue) in shotObj) {
                                    if (shotKey == "sfxCue" && shotValue is JsonPrimitive && shotValue.isString) {
                                        put(shotKey, JsonPrimitive(shotValue.content.split("+").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" + ") {
                                            packAsset(it, "snapshot_${sanitizeFileSegment(id)}_sfx")
                                        }))
                                    } else if (shotKey in SNAPSHOT_MEDIA_PATH_KEYS && shotValue is JsonPrimitive && shotValue.isString) {
                                        put(shotKey, JsonPrimitive(packAsset(shotValue.content, "snapshot_${sanitizeFileSegment(id)}_$shotKey")))
                                    } else put(shotKey, shotValue)
                                }
                            }
                        }))
                    } else put(key, value)
                }
            }
        }
        val rewritten = when (element) {
            is JsonArray -> JsonArray(element.map(::rewriteSnapshot))
            is JsonObject -> rewriteSnapshot(element)
            else -> element
        }
        return backupJson.encodeToString(JsonElement.serializer(), rewritten)
    }

    private val SNAPSHOT_MEDIA_PATH_KEYS = setOf(
        "keyframeLocalPath"
    )

    private fun remapProjectScopedSidecarJson(
        rawJson: String,
        oldProjectId: String,
        newProjectId: String
    ): String? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return null
        val element = try {
            backupJson.parseToJsonElement(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return trimmed
        }
        val remapped = remapJsonElementIds(
            element = element,
            oldProjectId = oldProjectId,
            newProjectId = newProjectId,
            characterIdMap = emptyMap(),
            episodeIdMap = emptyMap(),
            shotIdMap = emptyMap(),
            remapMapKeys = true
        )
        return backupJson.encodeToString(JsonElement.serializer(), remapped)
    }

    private fun rewriteCharacterVariantsForExport(
        rawVariantsJson: String,
        packAsset: (rawPath: String, prefix: String) -> String
    ): String {
        val element = try {
            backupJson.parseToJsonElement(rawVariantsJson)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return rawVariantsJson
        }
        var variantIndex = 0
        fun rewriteElement(el: JsonElement): JsonElement = when (el) {
            is JsonObject -> {
                val idVal = (el["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
                val variantTag = sanitizeFileSegment(idVal).ifBlank { "v${variantIndex++}" }
                buildJsonObject {
                    for ((key, value) in el) {
                        if (key == "localImagePath") {
                            val primitive = value as? JsonPrimitive
                            val strVal = if (primitive != null && primitive.isString) primitive.content else null
                            val packed = strVal?.takeIf { it.isNotBlank() }?.let {
                                packAsset(it, "char_variant_$variantTag")
                            }
                            put(key, if (packed != null) JsonPrimitive(packed) else value)
                        } else {
                            put(key, rewriteElement(value))
                        }
                    }
                }
            }
            is JsonArray -> JsonArray(el.map { rewriteElement(it) })
            else -> el
        }
        return backupJson.encodeToString(JsonElement.serializer(), rewriteElement(element))
    }

    private fun remapCharacterVariantsJson(
        rawVariantsJson: String,
        oldProjectId: String,
        newProjectId: String,
        characterIdMap: Map<String, String>,
        episodeIdMap: Map<String, String>,
        shotIdMap: Map<String, String>,
        restoreAsset: (String) -> String = { it }
    ): String? {
        val trimmed = rawVariantsJson.trim()
        if (trimmed.isEmpty()) return null
        val element = try {
            backupJson.parseToJsonElement(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return trimmed
        }
        val remapped = remapJsonElementIds(
            element = element,
            oldProjectId = oldProjectId,
            newProjectId = newProjectId,
            characterIdMap = characterIdMap,
            episodeIdMap = episodeIdMap,
            shotIdMap = shotIdMap,
            remapMapKeys = true
        )
        fun restoreLocalImagePaths(el: JsonElement): JsonElement = when (el) {
            is JsonObject -> buildJsonObject {
                for ((key, value) in el) {
                    if (key == "localImagePath") {
                        val primitive = value as? JsonPrimitive
                        val strVal = if (primitive != null && primitive.isString) primitive.content else null
                        val restored = strVal?.takeIf { it.isNotBlank() }?.let { restoreAsset(it) }
                        put(key, if (restored != null) JsonPrimitive(restored) else value)
                    } else {
                        put(key, restoreLocalImagePaths(value))
                    }
                }
            }
            is JsonArray -> JsonArray(el.map { restoreLocalImagePaths(it) })
            else -> el
        }
        return backupJson.encodeToString(JsonElement.serializer(), restoreLocalImagePaths(remapped))
    }

    private fun remapProjectArcJson(
        rawArcJson: String,
        oldProjectId: String,
        newProjectId: String,
        episodeIdMap: Map<String, String>
    ): String? {
        val trimmed = rawArcJson.trim()
        if (trimmed.isEmpty()) return null
        val element = try {
            backupJson.parseToJsonElement(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return trimmed
        }
        val remapped = remapJsonElementIds(
            element = element,
            oldProjectId = oldProjectId,
            newProjectId = newProjectId,
            characterIdMap = emptyMap(),
            episodeIdMap = episodeIdMap,
            shotIdMap = emptyMap(),
            remapMapKeys = true
        )
        return backupJson.encodeToString(JsonElement.serializer(), remapped)
    }

    private fun remapShotSfxMixJson(
        rawSfxMixJson: String,
        oldProjectId: String,
        newProjectId: String,
        shotIdMap: Map<String, String>
    ): String? {
        val trimmed = rawSfxMixJson.trim()
        if (trimmed.isEmpty()) return null
        val element = try {
            backupJson.parseToJsonElement(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return trimmed
        }
        val remapped = remapJsonElementIds(
            element = element,
            oldProjectId = oldProjectId,
            newProjectId = newProjectId,
            characterIdMap = emptyMap(),
            episodeIdMap = emptyMap(),
            shotIdMap = shotIdMap,
            remapMapKeys = true
        )
        return backupJson.encodeToString(JsonElement.serializer(), remapped)
    }

    private fun remapJsonElementIds(
        element: JsonElement,
        oldProjectId: String,
        newProjectId: String,
        characterIdMap: Map<String, String>,
        episodeIdMap: Map<String, String>,
        shotIdMap: Map<String, String>,
        remapMapKeys: Boolean,
        sceneIdMap: Map<String, String> = emptyMap()
    ): JsonElement = when (element) {
        is JsonObject -> buildJsonObject {
            for ((rawKey, value) in element) {
                val mappedKey = if (remapMapKeys) {
                    characterIdMap[rawKey]
                        ?: characterIdMap[rawKey.trim()]
                        ?: episodeIdMap[rawKey]
                        ?: shotIdMap[rawKey]
                        ?: sceneIdMap[rawKey]
                        ?: if (rawKey == oldProjectId && oldProjectId.isNotBlank()) newProjectId else rawKey
                } else {
                    rawKey
                }
                val primitive = value as? JsonPrimitive
                val strVal = if (primitive != null && primitive.isString) primitive.content else null
                val updatedValue = when (rawKey) {
                    "projectId" -> JsonPrimitive(newProjectId)
                    "episodeId" -> {
                        val mapped = strVal?.trim()?.let { episodeIdMap[it] }
                        if (mapped != null) JsonPrimitive(mapped) else value
                    }
                    "characterId" -> {
                        val mapped = strVal?.trim()?.let { characterIdMap[it] }
                        if (mapped != null) JsonPrimitive(mapped) else value
                    }
                    "characterIds" -> {
                        val arr = value as? JsonArray
                        if (arr != null && characterIdMap.isNotEmpty()) {
                            JsonArray(arr.map { item ->
                                val p = item as? JsonPrimitive
                                val s = if (p != null && p.isString) p.content.trim() else null
                                val mapped = s?.let { characterIdMap[it] }
                                if (mapped != null) JsonPrimitive(mapped) else item
                            })
                        } else {
                            value
                        }
                    }
                    "sceneId" -> {
                        val mapped = strVal?.trim()?.let { sceneIdMap[it] }
                        if (mapped != null) JsonPrimitive(mapped) else value
                    }
                    "shotId" -> {
                        val mapped = strVal?.trim()?.let { shotIdMap[it] }
                        if (mapped != null) JsonPrimitive(mapped) else value
                    }
                    "boundShotIds" -> {
                        val arr = value as? JsonArray
                        if (arr != null && shotIdMap.isNotEmpty()) {
                            JsonArray(arr.map { item ->
                                val p = item as? JsonPrimitive
                                val s = if (p != null && p.isString) p.content.trim() else null
                                val mapped = s?.let { shotIdMap[it] }
                                if (mapped != null) JsonPrimitive(mapped) else item
                            })
                        } else {
                            value
                        }
                    }
                    "episodeIds" -> {
                        val arr = value as? JsonArray
                        if (arr != null && episodeIdMap.isNotEmpty()) {
                            JsonArray(arr.map { item ->
                                val p = item as? JsonPrimitive
                                val s = if (p != null && p.isString) p.content.trim() else null
                                val mapped = s?.let { episodeIdMap[it] }
                                if (mapped != null) JsonPrimitive(mapped) else item
                            })
                        } else {
                            value
                        }
                    }
                    else -> remapJsonElementIds(
                        element = value,
                        oldProjectId = oldProjectId,
                        newProjectId = newProjectId,
                        characterIdMap = characterIdMap,
                        episodeIdMap = episodeIdMap,
                        shotIdMap = shotIdMap,
                        remapMapKeys = remapMapKeys,
                        sceneIdMap = sceneIdMap
                    )
                }
                put(mappedKey, updatedValue)
            }
        }
        is JsonArray -> JsonArray(
            element.map { item ->
                remapJsonElementIds(
                    element = item,
                    oldProjectId = oldProjectId,
                    newProjectId = newProjectId,
                    characterIdMap = characterIdMap,
                    episodeIdMap = episodeIdMap,
                    shotIdMap = shotIdMap,
                    remapMapKeys = remapMapKeys,
                    sceneIdMap = sceneIdMap
                )
            }
        )
        else -> element
    }

    private fun readZipEntryUtf8Bounded(
        zis: ZipInputStream,
        entry: ZipEntry,
        entryName: String,
        maxBytes: Long = MAX_ZIP_TEXT_ENTRY_BYTES
    ): String = readZipEntryUtf8BoundedWithSha256(zis, entry, entryName, maxBytes).first

    private class BoundedInputStream(
        input: InputStream,
        private val maxBytes: Long,
        private val entryName: String
    ) : FilterInputStream(input) {
        var totalBytesRead: Long = 0L
            private set
        var sawNonWhitespace: Boolean = false
            private set

        private fun checkLimit(added: Int) {
            if (added <= 0) return
            totalBytesRead += added
            if (totalBytesRead > maxBytes) {
                throw IOException("ZIP 条目大小超过安全上限 (${maxBytes} bytes): $entryName")
            }
        }

        private fun inspectByte(b: Int) {
            if (!sawNonWhitespace && b != ' '.code && b != '\t'.code && b != '\r'.code && b != '\n'.code) {
                sawNonWhitespace = true
            }
        }

        override fun read(): Int {
            val b = `in`.read()
            if (b >= 0) {
                checkLimit(1)
                inspectByte(b)
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val read = `in`.read(b, off, len)
            if (read > 0) {
                checkLimit(read)
                if (!sawNonWhitespace) {
                    for (i in off until off + read) {
                        val v = b[i].toInt() and 0xFF
                        if (v != ' '.code && v != '\t'.code && v != '\r'.code && v != '\n'.code) {
                            sawNonWhitespace = true
                            break
                        }
                    }
                }
            }
            return read
        }

        override fun close() {
            // Do not close the underlying stream (e.g. ZipInputStream) when closing wrappers.
        }
    }

    private inline fun <reified E : Throwable> findCause(t: Throwable): E? {
        var current: Throwable? = t
        while (current != null) {
            if (current is E) return current
            current = current.cause
        }
        return null
    }

    @OptIn(ExperimentalSerializationApi::class)
    private inline fun <reified T> writeZipJsonEntryWithSha256(
        zos: ZipOutputStream,
        entryName: String,
        value: T
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        zos.putNextEntry(ZipEntry(entryName))
        val dos = DigestOutputStream(zos, digest)
        val bos = BufferedOutputStream(dos)
        backupJson.encodeToStream(value, bos)
        bos.flush()
        dos.flush()
        zos.closeEntry()
        return digest.digest().toHexLower()
    }

    private fun writeZipUtf8TextEntryWithSha256(
        zos: ZipOutputStream,
        entryName: String,
        textContent: String
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        zos.putNextEntry(ZipEntry(entryName))
        val dos = DigestOutputStream(zos, digest)
        val writer = BufferedWriter(OutputStreamWriter(dos, Charsets.UTF_8))
        writer.write(textContent)
        writer.flush()
        dos.flush()
        zos.closeEntry()
        return digest.digest().toHexLower()
    }

    @OptIn(ExperimentalSerializationApi::class)
    private inline fun <reified T> decodeZipJsonEntryBoundedWithSha256(
        zis: InputStream,
        entry: ZipEntry,
        entryName: String,
        maxBytes: Long = MAX_ZIP_TEXT_ENTRY_BYTES,
        emptyErrorMessage: String?,
        corruptErrorPrefix: String
    ): Pair<T?, String> {
        if (entry.size > maxBytes) {
            throw IOException("ZIP 条目大小超过安全上限 (${maxBytes} bytes): $entryName")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val bounded = BoundedInputStream(zis, maxBytes, entryName)
        val dis = DigestInputStream(bounded, digest)
        val bis = BufferedInputStream(dis)
        val decoded: T? = try {
            backupJson.decodeFromStream<T>(bis)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            findCause<IOException>(t)?.let { throw it }
            if (!bounded.sawNonWhitespace) {
                if (emptyErrorMessage != null) {
                    throw IllegalArgumentException(emptyErrorMessage)
                }
                null
            } else {
                throw IllegalArgumentException("$corruptErrorPrefix: ${t.message}", t)
            }
        }
        val drainBuf = ByteArray(8192)
        while (dis.read(drainBuf) >= 0) {
            // Drain remaining bytes so SHA-256 and maxBytes cover the full ZIP entry
        }
        return decoded to digest.digest().toHexLower()
    }

    private fun readZipEntryUtf8BoundedWithSha256(
        zis: InputStream,
        entry: ZipEntry,
        entryName: String,
        maxBytes: Long = MAX_ZIP_TEXT_ENTRY_BYTES
    ): Pair<String, String> {
        if (entry.size > maxBytes) {
            throw IOException("ZIP 条目大小超过安全上限 (${maxBytes} bytes): $entryName")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val bounded = BoundedInputStream(zis, maxBytes, entryName)
        val dis = DigestInputStream(bounded, digest)
        val reader = InputStreamReader(BufferedInputStream(dis), Charsets.UTF_8)
        val sb = StringBuilder()
        val charBuf = CharArray(8192)
        while (true) {
            val read = reader.read(charBuf)
            if (read < 0) break
            sb.append(charBuf, 0, read)
        }
        val drainBuf = ByteArray(1024)
        while (dis.read(drainBuf) >= 0) {
            // Ensure full digest coverage
        }
        return sb.toString() to digest.digest().toHexLower()
    }

    private fun copyStreamWithSha256(input: InputStream, output: OutputStream?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
            output?.write(buffer, 0, read)
        }
        return digest.digest().toHexLower()
    }

    private fun ByteArray.toHexLower(): String =
        joinToString(separator = "") { byte -> "%02x".format(Locale.US, byte.toInt() and 0xFF) }

    fun readStreamUtf8Bounded(
        input: InputStream,
        maxBytes: Long = MAX_ZIP_TEXT_ENTRY_BYTES,
        entryName: String = ""
    ): String {
        val bounded = BoundedInputStream(input, maxBytes, entryName)
        val reader = InputStreamReader(BufferedInputStream(bounded), Charsets.UTF_8)
        val sb = StringBuilder()
        val charBuf = CharArray(8192)
        while (true) {
            val read = reader.read(charBuf)
            if (read < 0) break
            sb.append(charBuf, 0, read)
        }
        return sb.toString()
    }

    private fun readFileUtf8Bounded(
        file: File,
        maxBytes: Long = MAX_ZIP_TEXT_ENTRY_BYTES
    ): String {
        if (file.length() > maxBytes) {
            throw IOException("Sidecar 文件大小超过安全上限 (${maxBytes} bytes): ${file.name}")
        }
        return FileInputStream(file).use { fis ->
            readStreamUtf8Bounded(fis, maxBytes, file.name)
        }
    }

    private fun validateAndNormalizeZipEntryName(
        rawName: String,
        targetRootCanonical: File,
        rootPathWithSep: String
    ): String {
        if (rawName.indexOf('\u0000') >= 0) {
            throw SecurityException("检测到非法 Zip Slip 空字节条目: $rawName")
        }
        val normalizedName = rawName.replace('\\', '/')
        if (normalizedName.isBlank() ||
            normalizedName.startsWith("/") ||
            Regex("^[a-zA-Z]:/").containsMatchIn(normalizedName) ||
            normalizedName.split('/').any { it == ".." }
        ) {
            throw SecurityException("检测到非法 Zip Slip 路径穿越条目: $rawName")
        }
        val resolvedTarget = File(targetRootCanonical, normalizedName).canonicalFile
        if (resolvedTarget != targetRootCanonical && !resolvedTarget.path.startsWith(rootPathWithSep)) {
            throw SecurityException("检测到非法 Zip Slip 路径穿越条目: $rawName")
        }
        return normalizedName
    }

    private fun resolveSafeSubFile(
        normalizedRelativePath: String,
        targetRootCanonical: File,
        rootPathWithSep: String
    ): File? {
        if (normalizedRelativePath.isBlank() ||
            normalizedRelativePath.startsWith("/") ||
            normalizedRelativePath.split('/').any { it == ".." }
        ) {
            return null
        }
        val candidate = File(targetRootCanonical, normalizedRelativePath).canonicalFile
        return if (candidate.path.startsWith(rootPathWithSep)) candidate else null
    }

    private fun atomicWriteStream(
        input: InputStream,
        targetFile: File,
        rollbackBackups: MutableList<ImportRollbackBackup>? = null
    ) {
        atomicWriteStreamWithSha256(input, targetFile, rollbackBackups)
    }

    private fun atomicWriteStreamWithSha256(
        input: InputStream,
        targetFile: File,
        rollbackBackups: MutableList<ImportRollbackBackup>? = null
    ): String {
        targetFile.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("无法创建目标目录: ${parent.absolutePath}")
            }
        }
        val tempFile = File(
            targetFile.parentFile ?: File("."),
            ".${targetFile.name}.${UUID.randomUUID().toString().take(8)}.tmp"
        )
        val targetExistedBeforeWrite = targetFile.exists()
        var existingBackup: File? = null
        try {
            if (rollbackBackups != null && targetFile.isFile) {
                val backup = File(
                    targetFile.parentFile ?: File("."),
                    ".${targetFile.name}.${UUID.randomUUID().toString().take(8)}.rollback"
                )
                try {
                    targetFile.copyTo(backup, overwrite = false)
                } catch (t: Throwable) {
                    runCatching { backup.delete() }
                    throw t
                }
                existingBackup = backup
                rollbackBackups.add(ImportRollbackBackup(targetFile, backup))
            }
            val digestHex = FileOutputStream(tempFile).use { fos ->
                val hex = copyStreamWithSha256(input, fos)
                fos.fd.sync()
                hex
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                try {
                    Files.move(
                        tempFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (_: UnsupportedOperationException) {
                    if (!tempFile.renameTo(targetFile)) {
                        tempFile.copyTo(targetFile, overwrite = true)
                        tempFile.delete()
                    }
                }
            } catch (_: UnsupportedOperationException) {
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }
            }
            return digestHex
        } catch (e: CancellationException) {
            runCatching { if (tempFile.exists()) tempFile.delete() }
            restoreFailedWrite(targetFile, existingBackup, rollbackBackups, targetExistedBeforeWrite)
            throw e
        } catch (t: Throwable) {
            runCatching { if (tempFile.exists()) tempFile.delete() }
            restoreFailedWrite(targetFile, existingBackup, rollbackBackups, targetExistedBeforeWrite)
            throw t
        }
    }

    private fun restoreFailedWrite(
        targetFile: File,
        backup: File?,
        rollbackBackups: MutableList<ImportRollbackBackup>?,
        targetExistedBeforeWrite: Boolean
    ) {
        if (backup != null) {
            val restored = runCatching {
                Files.copy(backup.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }.isSuccess
            if (restored) {
                rollbackBackups?.removeAll { it.backup == backup }
                runCatching { backup.delete() }
            }
        } else if (!targetExistedBeforeWrite) {
            runCatching { targetFile.delete() }
        }
    }

    private fun restoreRollbackBackups(backups: List<ImportRollbackBackup>) {
        backups.asReversed().forEach { item ->
            val restored = runCatching {
                Files.move(
                    item.backup.toPath(),
                    item.target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
                true
            }.recoverCatching {
                Files.copy(item.backup.toPath(), item.target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            }.getOrDefault(false)
            if (restored) {
                runCatching { item.backup.delete() }
            }
        }
    }

    private fun cleanupRollbackBackups(backups: List<ImportRollbackBackup>) {
        backups.forEach { runCatching { it.backup.delete() } }
    }

    private fun cleanupFiles(files: List<File>) {
        for (file in files) {
            runCatching { if (file.exists()) file.delete() }
        }
    }

    private fun resolveExistingLocalFile(rawPath: String): File? {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true)
        ) {
            return null
        }
        val cleanedPath = if (trimmed.startsWith("file:", ignoreCase = true)) {
            runCatching { File(java.net.URI(trimmed)).path }.getOrElse { trimmed.removePrefix("file://") }
        } else {
            trimmed
        }
        val file = File(cleanedPath)
        return if (file.exists() && file.isFile) file else null
    }

    private fun newId(prefix: String): String =
        "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(12)}"

    private fun sanitizeFileSegment(raw: String): String =
        raw.trim()
            .replace(Regex("[^\\p{L}\\p{N}_-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
            .take(32)
}
