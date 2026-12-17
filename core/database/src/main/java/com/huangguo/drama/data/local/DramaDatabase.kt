package com.huangguo.drama.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val dbJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
}

@Entity(tableName = "drama_projects")
data class DramaProjectEntity(
    @PrimaryKey val id: String,
    val title: String,
    val genreName: String,
    val logline: String,
    val visualStyle: String,
    val aspectRatio: String,
    val defaultProviderId: String,
    val coverColorStart: Long,
    val coverColorEnd: Long,
    val updatedAt: Long,
    val storyBibleNotes: String = ""
)

@Entity(tableName = "character_assets")
data class CharacterAssetEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val name: String,
    val roleTag: String,
    val appearancePrompt: String,
    val wardrobePrompt: String,
    val referenceImageUrl: String,
    val accentColor: Long,
    val outfitState: String = ""
)

@Entity(tableName = "scene_assets")
data class SceneAssetEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val name: String,
    val environmentPrompt: String,
    val lightingStyle: String,
    val referenceImageUrl: String,
    val localImagePath: String
)

@Entity(tableName = "episodes")
data class EpisodeEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val episodeNumber: Int,
    val title: String,
    val synopsis: String,
    val hookEnding: String,
    val exportedComicPath: String,
    val exportedAt: Long,
    val storyMemorySummary: String = "",
    val sourceNovelText: String = ""
)

@Entity(tableName = "storyboard_shots")
data class StoryboardShotEntity(
    @PrimaryKey val id: String,
    val episodeId: String,
    val projectId: String,
    val shotIndex: Int,
    val scaleName: String,
    val characterIdsJson: String,
    val visualPrompt: String,
    val dialogue: String,
    val emotionMood: String,
    val providerId: String,
    val modelName: String,
    val statusName: String,
    val progressPercent: Int,
    val remoteTaskId: String,
    val errorMessage: String,
    val updatedAt: Long,
    val sceneId: String = "",
    val keyframeLocalPath: String = "",
    val remotePollEndpoint: String = "",
    val narration: String = ""
)

@Entity(tableName = "task_logs")
data class TaskLogEntity(
    @PrimaryKey val id: String,
    val timestamp: Long,
    val providerName: String,
    val shotId: String,
    val action: String,
    val httpCode: Int,
    val success: Boolean,
    val message: String,
    val rawSnippet: String
)

data class QueueEpisodeTitleRow(val id: String, val episodeNumber: Int, val title: String)

data class EpisodeShotProgressRow(
    val episodeId: String,
    val totalShots: Int,
    val completedShots: Int,
    val failedShots: Int
)

data class ProjectShotProgressRow(
    val projectId: String,
    val totalShots: Int,
    val completedShots: Int,
    val failedShots: Int
)

data class ProjectEpisodeProgressRow(
    val projectId: String,
    val totalEpisodes: Int,
    val completedEpisodes: Int
)

data class EpisodeSummaryRow(
    val id: String,
    val projectId: String,
    val episodeNumber: Int,
    val title: String,
    val synopsis: String,
    val hookEnding: String = "",
    val status: String = "DRAFT",
    val exportedComicPath: String = "",
    val exportedAt: Long = 0L,
    val updatedAt: Long = 0L,
)

data class ShotProjectRefRow(
    val id: String,
    val projectId: String,
    val episodeId: String
)

// Keep ordinary chapters in one query. A single large source text can exceed CursorWindow
// even with LIMIT 1, so fetch those bytes separately in the same read transaction.
private const val SOURCE_CHUNK_BYTES = 262144
private const val BOUNDED_EPISODE_COLUMNS = "id, projectId, episodeNumber, title, synopsis, hookEnding, " +
    "exportedComicPath, exportedAt, storyMemorySummary, " +
    "length(CAST(sourceNovelText AS BLOB)) AS sourceBytes, " +
    "CASE WHEN length(CAST(sourceNovelText AS BLOB)) <= $SOURCE_CHUNK_BYTES THEN sourceNovelText ELSE '' END AS sourceNovelText"

data class EpisodeReadRow(@Embedded val episode: EpisodeEntity, val sourceBytes: Int)

data class EpisodeIndexRow(
    val id: String, val episodeNumber: Int, val title: String, val sourceCodePoints: Int,
    val exportedAt: Long, val exportedComicPath: String, val totalShots: Int, val completedShots: Int
)

private suspend fun DramaDao.readCompleteEpisode(row: EpisodeReadRow): EpisodeEntity {
    if (row.sourceBytes <= SOURCE_CHUNK_BYTES) return row.episode
    val bytes = ByteArray(row.sourceBytes)
    for (offset in bytes.indices step SOURCE_CHUNK_BYTES) {
        val chunk = getEpisodeSourceChunk(row.episode.id, offset + 1)
        check(chunk.size == minOf(SOURCE_CHUNK_BYTES, bytes.size - offset)) { "章节原文读取不完整" }
        chunk.copyInto(bytes, offset)
    }
    // Room creates UTF-8 SQLite databases. Decode only after joining split multibyte characters.
    return row.episode.copy(sourceNovelText = bytes.decodeToString(throwOnInvalidSequence = true))
}

@Dao
interface DramaDao {
    // Projects
    @Query("SELECT * FROM drama_projects ORDER BY updatedAt DESC")
    fun observeProjects(): Flow<List<DramaProjectEntity>>

    @Query("SELECT * FROM drama_projects WHERE id = :projectId")
    fun observeProject(projectId: String): Flow<DramaProjectEntity?>

    @Query("SELECT COUNT(*) FROM drama_projects")
    suspend fun countProjects(): Int

    @Query("SELECT * FROM drama_projects WHERE id = :projectId")
    suspend fun getProject(projectId: String): DramaProjectEntity?

    @Query("UPDATE drama_projects SET visualStyle = :style, updatedAt = :now WHERE id = :projectId")
    suspend fun updateProjectVisualStyle(projectId: String, style: String, now: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(project: DramaProjectEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertImportedProject(project: DramaProjectEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertImportedCharacters(characters: List<CharacterAssetEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertImportedScene(scene: SceneAssetEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertImportedEpisodes(episodes: List<EpisodeEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertImportedShots(shots: List<StoryboardShotEntity>)

    /** Insert only: a collision in any table must roll the entire import back. */
    @Transaction
    suspend fun importPortableRows(
        project: DramaProjectEntity,
        characters: List<CharacterAssetEntity>,
        scenes: List<SceneAssetEntity>,
        episodes: List<EpisodeEntity>,
        shots: List<StoryboardShotEntity>
    ) {
        insertImportedProject(project)
        if (characters.isNotEmpty()) insertImportedCharacters(characters)
        scenes.forEach { insertImportedScene(it) }
        if (episodes.isNotEmpty()) insertImportedEpisodes(episodes)
        if (shots.isNotEmpty()) insertImportedShots(shots)
    }

    @Query("DELETE FROM drama_projects WHERE id = :projectId")
    suspend fun deleteProject(projectId: String)

    // Characters
    @Query("SELECT * FROM character_assets WHERE projectId = :projectId")
    fun observeCharacters(projectId: String): Flow<List<CharacterAssetEntity>>

    @Query("SELECT * FROM character_assets WHERE projectId = :projectId")
    suspend fun getCharacters(projectId: String): List<CharacterAssetEntity>

    @Query("SELECT * FROM character_assets WHERE id = :characterId")
    suspend fun getCharacter(characterId: String): CharacterAssetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCharacter(character: CharacterAssetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCharacters(characters: List<CharacterAssetEntity>)

    @Query("DELETE FROM character_assets WHERE id = :characterId")
    suspend fun deleteCharacter(characterId: String)

    @Query("DELETE FROM character_assets WHERE projectId = :projectId")
    suspend fun deleteCharactersByProject(projectId: String)

    // Scenes
    @Query("SELECT * FROM scene_assets WHERE projectId = :projectId")
    fun observeScenes(projectId: String): Flow<List<SceneAssetEntity>>

    @Query("SELECT * FROM scene_assets WHERE projectId = :projectId")
    suspend fun getScenes(projectId: String): List<SceneAssetEntity>

    @Query("SELECT * FROM scene_assets WHERE id = :sceneId")
    suspend fun getScene(sceneId: String): SceneAssetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertScene(scene: SceneAssetEntity)

    @Query("DELETE FROM scene_assets WHERE id = :sceneId")
    suspend fun deleteScene(sceneId: String)

    @Query("DELETE FROM scene_assets WHERE projectId = :projectId")
    suspend fun deleteScenesByProject(projectId: String)

    @Query("UPDATE storyboard_shots SET sceneId = '' WHERE sceneId = :sceneId")
    suspend fun clearSceneReferences(sceneId: String)

    // Episodes
    @Query("SELECT COUNT(*) FROM episodes WHERE projectId = :projectId")
    fun observeEpisodeInvalidations(projectId: String): Flow<Int>

    fun observeEpisodes(projectId: String): Flow<List<EpisodeEntity>> =
        observeEpisodeInvalidations(projectId).map { getProjectEpisodes(projectId) }

    @Query(
        "SELECT id, projectId, episodeNumber, title, synopsis, hookEnding, " +
            "CASE WHEN TRIM(exportedComicPath) != '' THEN 'EXPORTED' ELSE 'DRAFT' END AS status, " +
            "exportedComicPath, exportedAt, exportedAt AS updatedAt " +
            "FROM episodes WHERE projectId = :projectId ORDER BY episodeNumber ASC"
    )
    fun observeEpisodeSummaries(projectId: String): Flow<List<EpisodeSummaryRow>>

    @Query("SELECT id, episodeNumber, title FROM episodes")
    fun observeQueueEpisodeTitles(): Flow<List<QueueEpisodeTitleRow>>

    @Query(
        "SELECT id, projectId, episodeNumber, title, synopsis, hookEnding, " +
            "CASE WHEN TRIM(exportedComicPath) != '' THEN 'EXPORTED' ELSE 'DRAFT' END AS status, " +
            "exportedComicPath, exportedAt, exportedAt AS updatedAt " +
            "FROM episodes WHERE projectId = :projectId ORDER BY episodeNumber ASC"
    )
    suspend fun getEpisodeSummaries(projectId: String): List<EpisodeSummaryRow>

    // Aggregate the shots first: neither the grouping nor the cursor should carry novel text.
    @Query("""
        SELECT e.id, e.episodeNumber, e.title, length(e.sourceNovelText) AS sourceCodePoints,
               e.exportedAt, CASE WHEN p.stale = 1 OR (e.exportedAt > 0 AND COALESCE(p.total, 0) = 0) THEN '' ELSE e.exportedComicPath END AS exportedComicPath,
               COALESCE(p.total, 0) AS totalShots, COALESCE(p.completed, 0) AS completedShots
        FROM episodes e LEFT JOIN (
            SELECT s.episodeId, COUNT(*) AS total,
                   SUM(CASE WHEN s.statusName = 'COMPLETED' AND TRIM(s.keyframeLocalPath) != '' THEN 1 ELSE 0 END) AS completed,
                   MAX(CASE WHEN s.updatedAt > b.exportedAt  THEN 1 ELSE 0 END) AS stale
            FROM storyboard_shots s JOIN episodes b ON b.id = s.episodeId
            WHERE s.projectId = :projectId GROUP BY s.episodeId
        ) p ON p.episodeId = e.id
        WHERE e.projectId = :projectId ORDER BY e.episodeNumber, e.id
    """)
    suspend fun getEpisodeIndex(projectId: String): List<EpisodeIndexRow>

    @Query("SELECT $BOUNDED_EPISODE_COLUMNS FROM episodes WHERE projectId = :projectId ORDER BY episodeNumber ASC")
    suspend fun getEpisodeReadRows(projectId: String): List<EpisodeReadRow>

    @Query("SELECT $BOUNDED_EPISODE_COLUMNS FROM episodes WHERE id = :episodeId")
    suspend fun getEpisodeReadRow(episodeId: String): EpisodeReadRow?

    @Query("SELECT id FROM episodes WHERE projectId = :projectId AND episodeNumber = :number LIMIT 2")
    suspend fun episodeIdsAtNumber(projectId: String, number: Int): List<String>

    @Query("SELECT COUNT(*) FROM storyboard_shots WHERE episodeId = :episodeId")
    suspend fun episodeShotCount(episodeId: String): Int

    @Query("""SELECT EXISTS(SELECT 1 FROM episodes WHERE id = :id AND projectId = :projectId
        AND episodeNumber = :number AND title = :title AND sourceNovelText = :source)""")
    suspend fun matchesImportedChapter(id: String, projectId: String, number: Int, title: String, source: String): Boolean

    @Query("SELECT COUNT(*) FROM episodes WHERE projectId = :projectId AND episodeNumber < :number")
    suspend fun countEarlierEpisodes(projectId: String, number: Int): Int

    @Query("SELECT substr(CAST(sourceNovelText AS BLOB), :startByte, $SOURCE_CHUNK_BYTES) FROM episodes WHERE id = :episodeId")
    suspend fun getEpisodeSourceChunk(episodeId: String, startByte: Int): ByteArray

    @Transaction
    suspend fun getProjectEpisodes(projectId: String): List<EpisodeEntity> =
        getEpisodeReadRows(projectId).map { readCompleteEpisode(it) }

    @Transaction
    suspend fun getEpisode(episodeId: String): EpisodeEntity? =
        getEpisodeReadRow(episodeId)?.let { readCompleteEpisode(it) }

    @Query("UPDATE episodes SET storyMemorySummary = :summary WHERE id = :episodeId")
    suspend fun updateEpisodeMemory(episodeId: String, summary: String): Int

    @Query("UPDATE episodes SET exportedComicPath = '', exportedAt = 0 WHERE id = :episodeId AND (exportedAt != 0 OR exportedComicPath != '')")
    suspend fun invalidateEpisodeExport(episodeId: String)

    @Query("""
        UPDATE episodes SET exportedComicPath = '', exportedAt = 0
        WHERE projectId = :projectId AND (exportedAt != 0 OR exportedComicPath != '')
        AND EXISTS (SELECT 1 FROM storyboard_shots WHERE episodeId = episodes.id)
    """)
    suspend fun invalidateProjectExports(projectId: String)

    @Query("""
        UPDATE episodes SET episodeNumber = :number,
            exportedComicPath = CASE WHEN episodeNumber != :number THEN '' ELSE exportedComicPath END,
            exportedAt = CASE WHEN episodeNumber != :number THEN 0 ELSE exportedAt END
        WHERE id = :episodeId AND projectId = :projectId
    """)
    suspend fun renumberEpisode(projectId: String, episodeId: String, number: Int): Int

    @Query("""
        UPDATE episodes SET exportedComicPath = :path, exportedAt = :exportedAt
        WHERE id = :episodeId AND projectId = :projectId
    """)
    suspend fun updateEpisodeExport(
        episodeId: String,
        projectId: String,
        path: String,
        exportedAt: Long,
    ): Int

    @Transaction
    suspend fun commitEpisodeExportIfUnchanged(
        episodeId: String,
        projectId: String,
        expectedEpisode: EpisodeEntity,
        expectedShots: List<StoryboardShotEntity>,
        path: String,
        exportedAt: Long,
        expectedProject: DramaProjectEntity? = null
    ): Boolean {
        if (expectedProject != null && getProject(projectId) != expectedProject) return false
        if (expectedEpisode.id != episodeId || expectedEpisode.projectId != projectId) return false
        if (getEpisode(episodeId) != expectedEpisode) return false
        val currentShots = getEpisodeShots(episodeId).sortedBy { it.shotIndex }
        if (currentShots != expectedShots) return false
        return updateEpisodeExport(
            episodeId = episodeId,
            projectId = projectId,
            path = path,
            exportedAt = exportedAt,
        ) > 0
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEpisode(episode: EpisodeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEpisodes(episodes: List<EpisodeEntity>)

    @Query("DELETE FROM episodes WHERE id = :episodeId")
    suspend fun deleteEpisode(episodeId: String)

    @Query("DELETE FROM episodes WHERE projectId = :projectId")
    suspend fun deleteEpisodesByProject(projectId: String)

    @Query(
        "SELECT projectId, COUNT(*) AS totalEpisodes, " +
            "COALESCE(SUM(CASE WHEN TRIM(exportedComicPath) != '' THEN 1 ELSE 0 END), 0) AS completedEpisodes " +
            "FROM episodes GROUP BY projectId"
    )
    fun observeAllProjectEpisodeProgress(): Flow<List<ProjectEpisodeProgressRow>>

    // Shots
    @Query("SELECT * FROM storyboard_shots WHERE projectId = :projectId ORDER BY shotIndex ASC")
    fun observeProjectShots(projectId: String): Flow<List<StoryboardShotEntity>>

    @Query("SELECT * FROM storyboard_shots WHERE episodeId = :episodeId ORDER BY shotIndex ASC")
    fun observeEpisodeShots(episodeId: String): Flow<List<StoryboardShotEntity>>

    @Query(
        "SELECT episodeId AS episodeId, " +
            "COUNT(*) AS totalShots, " +
            "COALESCE(SUM(CASE WHEN statusName = 'COMPLETED' AND TRIM(keyframeLocalPath) != '' THEN 1 ELSE 0 END), 0) AS completedShots, " +
            "COALESCE(SUM(CASE WHEN statusName = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedShots " +
            "FROM storyboard_shots " +
            "WHERE projectId = :projectId " +
            "GROUP BY episodeId"
    )
    fun observeProjectEpisodeProgress(projectId: String): Flow<List<EpisodeShotProgressRow>>

    @Query(
        "SELECT episodeId AS episodeId, " +
            "COUNT(*) AS totalShots, " +
            "COALESCE(SUM(CASE WHEN statusName = 'COMPLETED' AND TRIM(keyframeLocalPath) != '' THEN 1 ELSE 0 END), 0) AS completedShots, " +
            "COALESCE(SUM(CASE WHEN statusName = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedShots " +
            "FROM storyboard_shots " +
            "WHERE projectId = :projectId " +
            "GROUP BY episodeId"
    )
    suspend fun getProjectEpisodeProgress(projectId: String): List<EpisodeShotProgressRow>

    @Query(
        "SELECT projectId AS projectId, " +
            "COUNT(*) AS totalShots, " +
            "COALESCE(SUM(CASE WHEN statusName = 'COMPLETED' AND TRIM(keyframeLocalPath) != '' THEN 1 ELSE 0 END), 0) AS completedShots, " +
            "COALESCE(SUM(CASE WHEN statusName = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedShots " +
            "FROM storyboard_shots " +
            "GROUP BY projectId"
    )
    fun observeAllProjectShotProgress(): Flow<List<ProjectShotProgressRow>>

    @Query("SELECT * FROM storyboard_shots WHERE episodeId = :episodeId ORDER BY shotIndex ASC")
    suspend fun getEpisodeShots(episodeId: String): List<StoryboardShotEntity>

    @Query("SELECT * FROM storyboard_shots WHERE projectId = :projectId")
    suspend fun getProjectShots(projectId: String): List<StoryboardShotEntity>

    @Query("SELECT * FROM storyboard_shots WHERE id = :shotId")
    suspend fun getShot(shotId: String): StoryboardShotEntity?

    @Query("SELECT id, projectId, episodeId FROM storyboard_shots")
    suspend fun getAllShotProjectRefs(): List<ShotProjectRefRow>

    @Query("SELECT id, projectId, episodeId FROM storyboard_shots WHERE projectId = :projectId")
    suspend fun getShotProjectRefsByProject(projectId: String): List<ShotProjectRefRow>

    @Query("SELECT id, projectId, episodeId FROM storyboard_shots WHERE id = :shotId")
    suspend fun getShotProjectRef(shotId: String): ShotProjectRefRow?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShot(shot: StoryboardShotEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShots(shots: List<StoryboardShotEntity>)

    @Query("DELETE FROM storyboard_shots WHERE id = :shotId")
    suspend fun deleteShot(shotId: String)

    @Query("DELETE FROM storyboard_shots WHERE episodeId = :episodeId")
    suspend fun deleteShotsByEpisode(episodeId: String)

    @Query("DELETE FROM storyboard_shots WHERE projectId = :projectId")
    suspend fun deleteShotsByProject(projectId: String)

    // Logs
    @Query("SELECT * FROM task_logs ORDER BY timestamp DESC LIMIT 120")
    fun observeTaskLogs(): Flow<List<TaskLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTaskLog(log: TaskLogEntity)

    @Query("DELETE FROM task_logs")
    suspend fun clearTaskLogs()

    // Atomic transactional helpers
    @Transaction
    suspend fun deleteProjectCascade(projectId: String) {
        deleteShotsByProject(projectId)
        deleteEpisodesByProject(projectId)
        deleteScenesByProject(projectId)
        deleteCharactersByProject(projectId)
        deleteProject(projectId)
    }

    @Transaction
    suspend fun saveGeneratedScriptAtomic(
        episodes: List<EpisodeEntity>,
        shots: List<StoryboardShotEntity>,
        project: DramaProjectEntity
    ) {
        upsertEpisodes(episodes)
        upsertShots(shots)
        upsertProject(project)
    }

    @Transaction
    suspend fun deleteEpisodeCascade(episodeId: String) {
        deleteShotsByEpisode(episodeId)
        deleteEpisode(episodeId)
    }

    @Transaction
    suspend fun deleteShotCascade(shotId: String) {
        deleteShot(shotId)
    }

    @Transaction
    suspend fun deleteSceneCascade(sceneId: String) {
        clearSceneReferences(sceneId)
        deleteScene(sceneId)
    }
    @Transaction
    suspend fun seedInitialDataAtomic(
        projects: List<DramaProjectEntity>,
        characters: List<CharacterAssetEntity>,
        episodes: List<EpisodeEntity>,
        shots: List<StoryboardShotEntity>
    ) {
        if (countProjects() > 0) return
        projects.forEach { upsertProject(it) }
        characters.forEach { upsertCharacter(it) }
        episodes.forEach { upsertEpisode(it) }
        if (shots.isNotEmpty()) upsertShots(shots)
    }
}

@Database(
    entities = [
        DramaProjectEntity::class,
        CharacterAssetEntity::class,
        SceneAssetEntity::class,
        EpisodeEntity::class,
        StoryboardShotEntity::class,
        TaskLogEntity::class
    ],
    version = 6,
    exportSchema = true
)
abstract class DramaDatabase : RoomDatabase() {
    abstract fun dramaDao(): DramaDao

    companion object {
        fun build(context: Context): DramaDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                DramaDatabase::class.java,
                "huangguo_comic.db"
            )
                .fallbackToDestructiveMigration()
                .build()
    }
}

private inline fun <reified T> decodeListSafe(rawJson: String): List<T> {
    if (rawJson.isBlank()) return emptyList()
    return runCatching { dbJson.decodeFromString<List<T>>(rawJson) }.getOrDefault(emptyList())
}

// Mapping helpers
fun DramaProjectEntity.toDomain() = DramaProject(
    id = id,
    title = title,
    genre = runCatching { DramaGenre.valueOf(genreName) }.getOrDefault(DramaGenre.AI_COMIC),
    logline = logline,
    visualStyle = visualStyle,
    aspectRatio = aspectRatio,
    defaultProviderId = defaultProviderId,
    coverColorStart = coverColorStart,
    coverColorEnd = coverColorEnd,
    updatedAt = updatedAt,
    storyBibleNotes = storyBibleNotes
)

fun DramaProject.toEntity() = DramaProjectEntity(
    id = id,
    title = title,
    genreName = genre.name,
    logline = logline,
    visualStyle = visualStyle,
    aspectRatio = aspectRatio,
    defaultProviderId = defaultProviderId,
    coverColorStart = coverColorStart,
    coverColorEnd = coverColorEnd,
    updatedAt = updatedAt,
    storyBibleNotes = storyBibleNotes
)

fun CharacterAssetEntity.toDomain() = CharacterAsset(
    id = id,
    projectId = projectId,
    name = name,
    roleTag = roleTag,
    appearancePrompt = appearancePrompt,
    wardrobePrompt = wardrobePrompt,
    referenceImageUrl = referenceImageUrl,
    accentColor = accentColor,
    outfitState = outfitState
)

fun CharacterAsset.toEntity() = CharacterAssetEntity(
    id = id,
    projectId = projectId,
    name = name,
    roleTag = roleTag,
    appearancePrompt = appearancePrompt,
    wardrobePrompt = wardrobePrompt,
    referenceImageUrl = referenceImageUrl,
    accentColor = accentColor,
    outfitState = outfitState
)

fun SceneAssetEntity.toDomain() = SceneAsset(
    id = id,
    projectId = projectId,
    name = name,
    environmentPrompt = environmentPrompt,
    lightingStyle = lightingStyle,
    referenceImageUrl = referenceImageUrl,
    localImagePath = localImagePath
)

fun SceneAsset.toEntity() = SceneAssetEntity(
    id = id,
    projectId = projectId,
    name = name,
    environmentPrompt = environmentPrompt,
    lightingStyle = lightingStyle,
    referenceImageUrl = referenceImageUrl,
    localImagePath = localImagePath
)

fun EpisodeEntity.toDomain() = Episode(
    id = id,
    projectId = projectId,
    episodeNumber = episodeNumber,
    title = title,
    synopsis = synopsis,
    hookEnding = hookEnding,
    exportedComicPath = exportedComicPath,
    exportedAt = exportedAt,
    storyMemorySummary = storyMemorySummary,
    sourceNovelText = sourceNovelText
)

fun Episode.toEntity() = EpisodeEntity(
    id = id,
    projectId = projectId,
    episodeNumber = episodeNumber,
    title = title,
    synopsis = synopsis,
    hookEnding = hookEnding,
    exportedComicPath = exportedComicPath,
    exportedAt = exportedAt,
    storyMemorySummary = storyMemorySummary,
    sourceNovelText = sourceNovelText
)

fun StoryboardShotEntity.toDomain() = StoryboardShot(
    id = id,
    episodeId = episodeId,
    projectId = projectId,
    shotIndex = shotIndex,
    scale = runCatching { ShotScale.valueOf(scaleName) }.getOrDefault(ShotScale.MS),
    characterIds = decodeListSafe(characterIdsJson),
    visualPrompt = visualPrompt,
    dialogue = dialogue,
    emotionMood = emotionMood,
    providerId = providerId,
    modelName = modelName,
    status = runCatching { ShotStatus.valueOf(statusName) }.getOrDefault(ShotStatus.DRAFT),
    progressPercent = progressPercent,
    remoteTaskId = remoteTaskId,
    errorMessage = errorMessage,
    updatedAt = updatedAt,
    sceneId = sceneId,
    keyframeLocalPath = keyframeLocalPath,
    remotePollEndpoint = remotePollEndpoint,
    narration = narration
)

fun StoryboardShot.toEntity() = StoryboardShotEntity(
    id = id,
    episodeId = episodeId,
    projectId = projectId,
    shotIndex = shotIndex,
    scaleName = scale.name,
    characterIdsJson = dbJson.encodeToString(characterIds),
    visualPrompt = visualPrompt,
    dialogue = dialogue,
    emotionMood = emotionMood,
    providerId = providerId,
    modelName = modelName,
    statusName = status.name,
    progressPercent = progressPercent,
    remoteTaskId = remoteTaskId,
    errorMessage = errorMessage,
    updatedAt = updatedAt,
    sceneId = sceneId,
    keyframeLocalPath = keyframeLocalPath,
    remotePollEndpoint = remotePollEndpoint,
    narration = narration
)

fun TaskLogEntity.toDomain() = TaskLogEntry(
    id = id,
    timestamp = timestamp,
    providerName = providerName,
    shotId = shotId,
    action = action,
    httpCode = httpCode,
    success = success,
    message = message,
    rawSnippet = rawSnippet
)

fun TaskLogEntry.toEntity() = TaskLogEntity(
    id = id,
    timestamp = timestamp,
    providerName = providerName,
    shotId = shotId,
    action = action,
    httpCode = httpCode,
    success = success,
    message = message,
    rawSnippet = rawSnippet
)
