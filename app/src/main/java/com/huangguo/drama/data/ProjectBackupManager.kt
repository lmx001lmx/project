package com.huangguo.drama.data

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID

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

object ProjectBackupManager {

    const val SCHEMA_VERSION = 1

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
        val payload = ProjectBackupPayload(
            schemaVersion = SCHEMA_VERSION,
            exportedAt = now,
            project = project,
            characters = characters,
            scenes = scenes,
            episodes = episodes.sortedBy { it.episodeNumber },
            shots = shots.sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex }),
            takes = takes
        )

        val safeTitle = sanitizeFileSegment(project.title).ifBlank { "drama_project" }
        val safeId = sanitizeFileSegment(project.id).ifBlank { "proj" }
        val fileName = "huangguo_backup_${safeTitle}_${safeId}_$now.json"
        val targetFile = File(outputDir, fileName)
        val tempFile = File(outputDir, "$fileName.tmp")

        val encoded = backupJson.encodeToString(payload)
        try {
            tempFile.writeText(encoded, Charsets.UTF_8)
            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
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
            filePath = targetFile.absolutePath
        )
    }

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
                projectId = newProjectId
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

    private fun newId(prefix: String): String =
        "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(12)}"

    private fun sanitizeFileSegment(raw: String): String =
        raw.trim()
            .replace(Regex("[^\\p{L}\\p{N}_-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
            .take(32)
}
