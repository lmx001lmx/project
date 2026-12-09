package com.huangguo.drama.data

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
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

@Serializable
data class ProjectBackupPayload(
    val schemaVersion: Int = ProjectBackupManager.SCHEMA_VERSION,
    val exportedAt: Long = System.currentTimeMillis(),
    val project: DramaProject,
    val characters: List<CharacterAsset> = emptyList(),
    val scenes: List<SceneAsset> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    val shots: List<StoryboardShot> = emptyList(),
    val takes: List<ShotTake> = emptyList()
)

data class RemappedProjectBackup(
    val project: DramaProject,
    val characters: List<CharacterAsset>,
    val scenes: List<SceneAsset>,
    val episodes: List<Episode>,
    val shots: List<StoryboardShot>,
    val takes: List<ShotTake>
)

typealias ImportedProjectBundle = RemappedProjectBackup

object ProjectBackupManager {

    const val SCHEMA_VERSION = 1
    private const val ARCHIVE_JSON_ENTRY = "project_backup.json"
    private const val ARCHIVE_ASSETS_PREFIX = "assets/"

    private val backupJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    fun exportProjectBackup(
        project: DramaProject,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        episodes: List<Episode>,
        shots: List<StoryboardShot>,
        takes: List<ShotTake>,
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
            takes = takes,
            outputFile = targetFile
        )
    }

    fun exportProjectToFile(
        project: DramaProject,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        episodes: List<Episode>,
        shots: List<StoryboardShot>,
        takes: List<ShotTake>,
        outputFile: File
    ): ProjectBackupSummary {
        outputFile.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("无法创建备份目录: ${parent.absolutePath}")
            }
        }

        val now = System.currentTimeMillis()
        val normalizedProject = project.copy(
            aspectRatio = project.aspectRatio.ifBlank { VideoAspectRatio.LANDSCAPE_16_9.ratio },
            narratorVoiceId = project.narratorVoiceId,
            storyBibleNotes = project.storyBibleNotes
        )
        val payload = ProjectBackupPayload(
            schemaVersion = SCHEMA_VERSION,
            exportedAt = now,
            project = normalizedProject,
            characters = characters,
            scenes = scenes,
            episodes = episodes.sortedBy { it.episodeNumber }.map { episode ->
                episode.copy(sourceNovelText = episode.sourceNovelText)
            },
            shots = shots.sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex }).map { shot ->
                shot.copy(narration = shot.narration)
            },
            takes = takes
        )

        val tempFile = File(outputFile.parentFile ?: File("."), "${outputFile.name}.tmp")
        val encoded = backupJson.encodeToString(payload)
        try {
            tempFile.writeText(encoded, Charsets.UTF_8)
            if (outputFile.exists()) {
                outputFile.delete()
            }
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }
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

    fun exportPortableArchiveZip(
        project: DramaProject,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        episodes: List<Episode>,
        shots: List<StoryboardShot>,
        outputZipFile: File
    ): File {
        outputZipFile.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("无法创建工程包输出目录: ${parent.absolutePath}")
            }
        }

        val canonicalToRelative = LinkedHashMap<String, String>()
        val relativeToFile = LinkedHashMap<String, File>()
        val usedEntryNames = HashSet<String>()

        fun packLocalAsset(rawPath: String, prefix: String): String {
            val localFile = resolveExistingLocalFile(rawPath) ?: return rawPath
            val canonical = runCatching { localFile.canonicalPath }.getOrElse { localFile.absolutePath }
            canonicalToRelative[canonical]?.let { return it }

            val ext = localFile.extension
                .trim()
                .lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]"), "")
                .take(8)
            val safePrefix = sanitizeFileSegment(prefix).ifBlank { "asset" }
            val safeBase = sanitizeFileSegment(localFile.nameWithoutExtension).ifBlank { "file" }
            var candidateName = if (ext.isNotEmpty()) {
                "${safePrefix}_${safeBase}.$ext"
            } else {
                "${safePrefix}_${safeBase}"
            }
            var suffix = 1
            while (!usedEntryNames.add(candidateName)) {
                candidateName = if (ext.isNotEmpty()) {
                    "${safePrefix}_${safeBase}_${suffix}.$ext"
                } else {
                    "${safePrefix}_${safeBase}_${suffix}"
                }
                suffix++
            }
            val relativePath = "$ARCHIVE_ASSETS_PREFIX$candidateName"
            canonicalToRelative[canonical] = relativePath
            relativeToFile[relativePath] = localFile
            return relativePath
        }

        val rewrittenCharacters = characters.map { character ->
            val charTag = sanitizeFileSegment(character.id).ifBlank { "char" }
            character.copy(
                referenceImageUrl = packLocalAsset(character.referenceImageUrl, "char_img_$charTag"),
                voiceReferencePath = packLocalAsset(character.voiceReferencePath, "char_voice_$charTag")
            )
        }

        val rewrittenScenes = scenes.map { scene ->
            val sceneTag = sanitizeFileSegment(scene.id).ifBlank { "scene" }
            scene.copy(
                localImagePath = packLocalAsset(scene.localImagePath, "scene_img_$sceneTag"),
                referenceImageUrl = packLocalAsset(scene.referenceImageUrl, "scene_ref_$sceneTag")
            )
        }

        val normalizedProject = project.copy(
            aspectRatio = project.aspectRatio.ifBlank { VideoAspectRatio.LANDSCAPE_16_9.ratio },
            narratorVoiceId = project.narratorVoiceId,
            storyBibleNotes = project.storyBibleNotes
        )
        val payload = ProjectBackupPayload(
            schemaVersion = SCHEMA_VERSION,
            exportedAt = System.currentTimeMillis(),
            project = normalizedProject,
            characters = rewrittenCharacters,
            scenes = rewrittenScenes,
            episodes = episodes.sortedBy { it.episodeNumber }.map { episode ->
                episode.copy(sourceNovelText = episode.sourceNovelText)
            },
            shots = shots.sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex }).map { shot ->
                shot.copy(narration = shot.narration)
            },
            takes = emptyList()
        )

        val tempZipFile = File(outputZipFile.parentFile ?: File("."), "${outputZipFile.name}.tmp")
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tempZipFile))).use { zos ->
                val jsonBytes = backupJson.encodeToString(payload).toByteArray(Charsets.UTF_8)
                zos.putNextEntry(ZipEntry(ARCHIVE_JSON_ENTRY))
                zos.write(jsonBytes)
                zos.closeEntry()

                for ((entryPath, sourceFile) in relativeToFile) {
                    zos.putNextEntry(ZipEntry(entryPath))
                    FileInputStream(sourceFile).use { fis ->
                        fis.copyTo(zos)
                    }
                    zos.closeEntry()
                }
            }
            if (outputZipFile.exists()) {
                outputZipFile.delete()
            }
            if (!tempZipFile.renameTo(outputZipFile)) {
                tempZipFile.copyTo(outputZipFile, overwrite = true)
                tempZipFile.delete()
            }
        } catch (t: Throwable) {
            runCatching { if (tempZipFile.exists()) tempZipFile.delete() }
            throw t
        }

        return outputZipFile
    }

    fun importPortableArchiveZip(
        zipFile: File,
        assetsTargetDir: File
    ): ImportedProjectBundle {
        if (!zipFile.exists() || !zipFile.isFile) {
            throw IllegalArgumentException("工程压缩包不存在: ${zipFile.absolutePath}")
        }
        if (!assetsTargetDir.exists() && !assetsTargetDir.mkdirs()) {
            throw IOException("无法创建资产解压目录: ${assetsTargetDir.absolutePath}")
        }

        val targetRootCanonical = assetsTargetDir.canonicalFile
        val rootPathWithSep = targetRootCanonical.path.let { path ->
            if (path.endsWith(File.separator)) path else path + File.separator
        }

        var rawBackupJson: String? = null
        val extractedAssets = LinkedHashMap<String, String>()

        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val normalizedName = entry.name.replace('\\', '/')
                if (normalizedName.startsWith("/") || normalizedName.contains("..")) {
                    throw SecurityException("检测到非法 Zip Slip 路径穿越条目: ${entry.name}")
                }
                val resolvedTarget = File(targetRootCanonical, normalizedName).canonicalFile
                if (resolvedTarget != targetRootCanonical && !resolvedTarget.path.startsWith(rootPathWithSep)) {
                    throw SecurityException("检测到非法 Zip Slip 路径穿越条目: ${entry.name}")
                }

                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }

                when {
                    normalizedName == ARCHIVE_JSON_ENTRY -> {
                        rawBackupJson = zis.readBytes().toString(Charsets.UTF_8)
                    }
                    normalizedName.startsWith(ARCHIVE_ASSETS_PREFIX) -> {
                        resolvedTarget.parentFile?.let { parent ->
                            if (!parent.exists() && !parent.mkdirs()) {
                                throw IOException("无法创建资产子目录: ${parent.absolutePath}")
                            }
                        }
                        FileOutputStream(resolvedTarget).use { fos ->
                            zis.copyTo(fos)
                        }
                        extractedAssets[normalizedName] = resolvedTarget.absolutePath
                    }
                }
                zis.closeEntry()
            }
        }

        val jsonText = rawBackupJson?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("工程包缺少有效的 $ARCHIVE_JSON_ENTRY")

        val parsedPayload = try {
            backupJson.decodeFromString<ProjectBackupPayload>(jsonText)
        } catch (t: Throwable) {
            throw IllegalArgumentException("工程包 JSON 格式损坏或字段缺失: ${t.message}", t)
        }

        fun restoreAssetPath(rawPath: String): String {
            val normalized = rawPath.trim().replace('\\', '/')
            if (!normalized.startsWith(ARCHIVE_ASSETS_PREFIX)) {
                return rawPath
            }
            extractedAssets[normalized]?.let { return it }
            val candidate = File(targetRootCanonical, normalized).canonicalFile
            return if (candidate.path.startsWith(rootPathWithSep) && candidate.exists() && candidate.isFile) {
                candidate.absolutePath
            } else {
                rawPath
            }
        }

        val restoredPayload = parsedPayload.copy(
            characters = parsedPayload.characters.map { character ->
                character.copy(
                    referenceImageUrl = restoreAssetPath(character.referenceImageUrl),
                    voiceReferencePath = restoreAssetPath(character.voiceReferencePath)
                )
            },
            scenes = parsedPayload.scenes.map { scene ->
                scene.copy(
                    localImagePath = restoreAssetPath(scene.localImagePath),
                    referenceImageUrl = restoreAssetPath(scene.referenceImageUrl)
                )
            }
        )

        val tempJsonFile = File.createTempFile("portable_import_", ".json", assetsTargetDir)
        return try {
            tempJsonFile.writeText(backupJson.encodeToString(restoredPayload), Charsets.UTF_8)
            importProjectBackup(tempJsonFile)
        } finally {
            runCatching { if (tempJsonFile.exists()) tempJsonFile.delete() }
        }
    }

    fun importProjectFromFile(backupFile: File): RemappedProjectBackup =
        importProjectBackup(backupFile)

    fun importProjectBackup(backupFile: File): RemappedProjectBackup {
        if (!backupFile.exists() || !backupFile.isFile) {
            throw IllegalArgumentException("备份文件不存在: ${backupFile.absolutePath}")
        }
        val raw = backupFile.readText(Charsets.UTF_8).trim()
        if (raw.isEmpty()) {
            throw IllegalArgumentException("备份文件内容为空")
        }

        val payload = try {
            backupJson.decodeFromString<ProjectBackupPayload>(raw)
        } catch (t: Throwable) {
            throw IllegalArgumentException("备份文件 JSON 格式损坏或字段缺失: ${t.message}", t)
        }

        if (payload.schemaVersion !in 1..SCHEMA_VERSION) {
            throw IllegalArgumentException("不支持的备份 schemaVersion: ${payload.schemaVersion}")
        }

        return remapIdentifiers(payload)
    }

    fun remapIdentifiers(payload: ProjectBackupPayload): RemappedProjectBackup {
        val now = System.currentTimeMillis()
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
        val remappedShots = payload.shots.mapNotNull { shot ->
            val mappedEpisodeId = episodeIdMap[shot.episodeId] ?: return@mapNotNull null
            val mappedShotId = shotIdMap.getOrPut(shot.id) { newId("shot") }
            val mappedCharacterIds = shot.characterIds
                .mapNotNull { oldCharId -> characterIdMap[oldCharId] }
                .distinct()
            val mappedSceneId = if (shot.sceneId.isBlank()) {
                ""
            } else {
                sceneIdMap[shot.sceneId].orEmpty()
            }
            shot.copy(
                id = mappedShotId,
                projectId = newProjectId,
                episodeId = mappedEpisodeId,
                characterIds = mappedCharacterIds,
                sceneId = mappedSceneId,
                narration = shot.narration,
                updatedAt = now
            )
        }

        val remappedTakes = payload.takes.mapNotNull { take ->
            val mappedShotId = shotIdMap[take.shotId] ?: return@mapNotNull null
            take.copy(
                id = newId("take"),
                shotId = mappedShotId,
                projectId = newProjectId
            )
        }

        val remappedProject = payload.project.copy(
            id = newProjectId,
            title = payload.project.title.ifBlank { "导入短剧" },
            aspectRatio = payload.project.aspectRatio.ifBlank { VideoAspectRatio.LANDSCAPE_16_9.ratio },
            narratorVoiceId = payload.project.narratorVoiceId,
            storyBibleNotes = payload.project.storyBibleNotes,
            isPublishedToTheater = false,
            updatedAt = now
        )

        return RemappedProjectBackup(
            project = remappedProject,
            characters = remappedCharacters,
            scenes = remappedScenes,
            episodes = remappedEpisodes,
            shots = remappedShots,
            takes = remappedTakes
        )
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
        val cleanedPath = if (trimmed.startsWith("file://", ignoreCase = true)) {
            trimmed.removePrefix("file://")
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
