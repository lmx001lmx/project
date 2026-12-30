package com.huangguo.drama.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Index
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterRoleTier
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

@Entity(tableName = "drama_projects", indices = [Index(value = ["updatedAt"])])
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

@Entity(tableName = "character_assets", indices = [Index(value = ["projectId"])])
data class CharacterAssetEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val name: String,
    val roleTag: String,
    val appearancePrompt: String,
    val wardrobePrompt: String,
    val referenceImageUrl: String,
    val accentColor: Long,
    val outfitState: String = "",
    val aliasesJson: String = "[]",
    val roleTier: String = "SUPPORTING"
)

@Entity(tableName = "scene_assets", indices = [Index(value = ["projectId"])])
data class SceneAssetEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val name: String,
    val environmentPrompt: String,
    val lightingStyle: String,
    val referenceImageUrl: String,
    val localImagePath: String
)

@Entity(tableName = "episodes", indices = [Index(value = ["projectId", "episodeNumber"])])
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

@Entity(
    tableName = "storyboard_shots",
    indices = [Index(value = ["projectId", "shotIndex"]), Index(value = ["episodeId", "shotIndex"]), Index(value = ["sceneId"])]
)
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

@Entity(tableName = "task_logs", indices = [Index(value = ["timestamp"]), Index(value = ["shotId"])])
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
    suspend fun insertImportedScenes(scenes: List<SceneAssetEntity>)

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
        if (scenes.isNotEmpty()) insertImportedScenes(scenes)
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
                   MAX(CASE WHEN s.updatedAt > b.exportedAt OR TRIM(s.keyframeLocalPath) = TRIM(b.exportedComicPath)
                            THEN 1 ELSE 0 END) AS stale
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

    @Query("""SELECT DISTINCT s.episodeId FROM storyboard_shots s
        JOIN episodes e ON e.id = s.episodeId AND e.projectId = s.projectId
        WHERE e.projectId = :projectId""")
    suspend fun getAdaptedEpisodeIds(projectId: String): List<String>

    @Query("""SELECT EXISTS(SELECT 1 FROM storyboard_shots s
        JOIN episodes e ON e.id = s.episodeId AND e.projectId = s.projectId
        WHERE e.projectId = :projectId AND e.id = :episodeId)""")
    suspend fun hasAdaptedEpisode(projectId: String, episodeId: String): Boolean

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

    @Query("DELETE FROM task_logs WHERE shotId IN (SELECT id FROM storyboard_shots WHERE projectId = :projectId)")
    suspend fun deleteTaskLogsByProject(projectId: String)

    @Query("DELETE FROM task_logs WHERE shotId IN (SELECT id FROM storyboard_shots WHERE episodeId = :episodeId)")
    suspend fun deleteTaskLogsByEpisode(episodeId: String)

    @Query("DELETE FROM task_logs WHERE shotId = :shotId")
    suspend fun deleteTaskLogsByShot(shotId: String)

    // Atomic transactional helpers
    @Transaction
    suspend fun deleteProjectCascade(projectId: String) {
        deleteTaskLogsByProject(projectId)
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
        deleteTaskLogsByEpisode(episodeId)
        deleteShotsByEpisode(episodeId)
        deleteEpisode(episodeId)
    }

    @Transaction
    suspend fun deleteShotCascade(shotId: String) {
        deleteTaskLogsByShot(shotId)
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
        scenes: List<SceneAssetEntity>,
        episodes: List<EpisodeEntity>,
        shots: List<StoryboardShotEntity>
    ) {
        if (countProjects() > 0) return
        projects.forEach { upsertProject(it) }
        characters.forEach { upsertCharacter(it) }
        scenes.forEach { upsertScene(it) }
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
    version = 9,
    exportSchema = true
)
abstract class DramaDatabase : RoomDatabase() {
    abstract fun dramaDao(): DramaDao

    companion object {
        private fun hasColumn(db: SupportSQLiteDatabase, table: String, column: String): Boolean {
            db.query("PRAGMA table_info(`$table`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0 && cursor.getString(nameIdx) == column) return true
                }
            }
            return false
        }

        private fun addColumnIfMissing(
            db: SupportSQLiteDatabase,
            table: String,
            column: String,
            definition: String
        ) {
            if (!hasColumn(db, table, column)) {
                db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $definition")
            }
        }

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "character_assets", "voiceId", "TEXT NOT NULL DEFAULT 'zh_male_calm'")
                addColumnIfMissing(db, "episodes", "bgmStyle", "TEXT NOT NULL DEFAULT '悬疑燃向'")
                addColumnIfMissing(db, "episodes", "burnSubtitles", "INTEGER NOT NULL DEFAULT 1")
                addColumnIfMissing(db, "episodes", "storyMemorySummary", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "storyboard_shots", "sceneId", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "storyboard_shots", "keyframeLocalPath", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "storyboard_shots", "localAudioPath", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "storyboard_shots", "audioDurationMs", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "storyboard_shots", "lipSyncedVideoPath", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "storyboard_shots", "remotePollEndpoint", "TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scene_assets` (
                        `id` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `environmentPrompt` TEXT NOT NULL,
                        `lightingStyle` TEXT NOT NULL,
                        `referenceImageUrl` TEXT NOT NULL,
                        `localImagePath` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `shot_takes` (
                        `id` TEXT NOT NULL,
                        `shotId` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `providerId` TEXT NOT NULL,
                        `modelName` TEXT NOT NULL,
                        `remoteVideoUrl` TEXT NOT NULL,
                        `localVideoPath` TEXT NOT NULL,
                        `isSelected` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `note` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "character_assets", "voiceReferencePath", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "character_assets", "voiceReferenceUrl", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "character_assets", "outfitState", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "storyboard_shots", "sfxCue", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "storyboard_shots", "transitionType", "TEXT NOT NULL DEFAULT 'cut'")
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "episodes", "subtitleStyleId", "TEXT NOT NULL DEFAULT 'hongguo_gold'")
                addColumnIfMissing(db, "storyboard_shots", "trimStartMs", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "storyboard_shots", "trimEndMs", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "storyboard_shots", "audioOffsetMs", "INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "drama_projects", "narratorVoiceId", "TEXT NOT NULL DEFAULT 'zh_male_calm'")
                addColumnIfMissing(db, "drama_projects", "storyBibleNotes", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "episodes", "sourceNovelText", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "storyboard_shots", "narration", "TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `shot_takes`")
                db.execSQL("DROP TABLE IF EXISTS `theater_dramas`")
                db.execSQL("DROP TABLE IF EXISTS `theater_episodes`")
                db.execSQL("DROP TABLE IF EXISTS `watch_history`")

                // Rebuild drama_projects without removed video/TTS/theater columns
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `drama_projects_new` (
                        `id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `genreName` TEXT NOT NULL,
                        `logline` TEXT NOT NULL,
                        `visualStyle` TEXT NOT NULL,
                        `aspectRatio` TEXT NOT NULL,
                        `defaultProviderId` TEXT NOT NULL,
                        `coverColorStart` INTEGER NOT NULL,
                        `coverColorEnd` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `storyBibleNotes` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                val storyBibleExpr = if (hasColumn(db, "drama_projects", "storyBibleNotes")) "`storyBibleNotes`" else "''"
                db.execSQL(
                    """
                    INSERT INTO `drama_projects_new` (
                        `id`, `title`, `genreName`, `logline`, `visualStyle`, `aspectRatio`,
                        `defaultProviderId`, `coverColorStart`, `coverColorEnd`, `updatedAt`, `storyBibleNotes`
                    )
                    SELECT `id`, `title`, `genreName`, `logline`, `visualStyle`, `aspectRatio`,
                        `defaultProviderId`, `coverColorStart`, `coverColorEnd`, `updatedAt`, $storyBibleExpr
                    FROM `drama_projects`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `drama_projects`")
                db.execSQL("ALTER TABLE `drama_projects_new` RENAME TO `drama_projects`")

                // Rebuild character_assets without removed voice columns
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `character_assets_new` (
                        `id` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `roleTag` TEXT NOT NULL,
                        `appearancePrompt` TEXT NOT NULL,
                        `wardrobePrompt` TEXT NOT NULL,
                        `referenceImageUrl` TEXT NOT NULL,
                        `accentColor` INTEGER NOT NULL,
                        `outfitState` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                val outfitExpr = if (hasColumn(db, "character_assets", "outfitState")) "`outfitState`" else "''"
                db.execSQL(
                    """
                    INSERT INTO `character_assets_new` (
                        `id`, `projectId`, `name`, `roleTag`, `appearancePrompt`, `wardrobePrompt`,
                        `referenceImageUrl`, `accentColor`, `outfitState`
                    )
                    SELECT `id`, `projectId`, `name`, `roleTag`, `appearancePrompt`, `wardrobePrompt`,
                        `referenceImageUrl`, `accentColor`, $outfitExpr
                    FROM `character_assets`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `character_assets`")
                db.execSQL("ALTER TABLE `character_assets_new` RENAME TO `character_assets`")

                // Ensure scene_assets exists
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scene_assets` (
                        `id` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `environmentPrompt` TEXT NOT NULL,
                        `lightingStyle` TEXT NOT NULL,
                        `referenceImageUrl` TEXT NOT NULL,
                        `localImagePath` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `episodes_new` (
                        `id` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `episodeNumber` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `synopsis` TEXT NOT NULL,
                        `hookEnding` TEXT NOT NULL,
                        `exportedComicPath` TEXT NOT NULL,
                        `exportedAt` INTEGER NOT NULL,
                        `storyMemorySummary` TEXT NOT NULL,
                        `sourceNovelText` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                val exportedPathExpr = when {
                    hasColumn(db, "episodes", "exportedComicPath") -> "`exportedComicPath`"
                    else -> "''"
                }
                val memoryExpr = if (hasColumn(db, "episodes", "storyMemorySummary")) "`storyMemorySummary`" else "''"
                val novelExpr = if (hasColumn(db, "episodes", "sourceNovelText")) "`sourceNovelText`" else "''"
                db.execSQL(
                    """
                    INSERT INTO `episodes_new` (
                        `id`, `projectId`, `episodeNumber`, `title`, `synopsis`, `hookEnding`,
                        `exportedComicPath`, `exportedAt`, `storyMemorySummary`, `sourceNovelText`
                    )
                    SELECT `id`, `projectId`, `episodeNumber`, `title`, `synopsis`, `hookEnding`,
                        $exportedPathExpr, CASE WHEN $exportedPathExpr = '' THEN 0 ELSE `exportedAt` END, $memoryExpr, $novelExpr
                    FROM `episodes`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `episodes`")
                db.execSQL("ALTER TABLE `episodes_new` RENAME TO `episodes`")

                // Rebuild storyboard_shots without removed video/audio/timeline columns
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `storyboard_shots_new` (
                        `id` TEXT NOT NULL,
                        `episodeId` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `shotIndex` INTEGER NOT NULL,
                        `scaleName` TEXT NOT NULL,
                        `characterIdsJson` TEXT NOT NULL,
                        `visualPrompt` TEXT NOT NULL,
                        `dialogue` TEXT NOT NULL,
                        `emotionMood` TEXT NOT NULL,
                        `providerId` TEXT NOT NULL,
                        `modelName` TEXT NOT NULL,
                        `statusName` TEXT NOT NULL,
                        `progressPercent` INTEGER NOT NULL,
                        `remoteTaskId` TEXT NOT NULL,
                        `errorMessage` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `sceneId` TEXT NOT NULL,
                        `keyframeLocalPath` TEXT NOT NULL,
                        `remotePollEndpoint` TEXT NOT NULL,
                        `narration` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                val sceneExpr = if (hasColumn(db, "storyboard_shots", "sceneId")) "`sceneId`" else "''"
                val keyframeExpr = if (hasColumn(db, "storyboard_shots", "keyframeLocalPath")) "`keyframeLocalPath`" else "''"
                val pollExpr = if (hasColumn(db, "storyboard_shots", "remotePollEndpoint")) "`remotePollEndpoint`" else "''"
                val narrationExpr = if (hasColumn(db, "storyboard_shots", "narration")) "`narration`" else "''"
                db.execSQL(
                    """
                    INSERT INTO `storyboard_shots_new` (
                        `id`, `episodeId`, `projectId`, `shotIndex`, `scaleName`, `characterIdsJson`,
                        `visualPrompt`, `dialogue`, `emotionMood`, `providerId`, `modelName`,
                        `statusName`, `progressPercent`, `remoteTaskId`, `errorMessage`, `updatedAt`,
                        `sceneId`, `keyframeLocalPath`, `remotePollEndpoint`, `narration`
                    )
                    SELECT `id`, `episodeId`, `projectId`, `shotIndex`, `scaleName`, `characterIdsJson`,
                        `visualPrompt`, `dialogue`, `emotionMood`, `providerId`, `modelName`,
                        `statusName`, `progressPercent`, `remoteTaskId`, `errorMessage`, `updatedAt`,
                        $sceneExpr, $keyframeExpr, $pollExpr, $narrationExpr
                    FROM `storyboard_shots`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `storyboard_shots`")
                db.execSQL("ALTER TABLE `storyboard_shots_new` RENAME TO `storyboard_shots`")

                // Ensure task_logs exists
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `task_logs` (
                        `id` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `providerName` TEXT NOT NULL,
                        `shotId` TEXT NOT NULL,
                        `action` TEXT NOT NULL,
                        `httpCode` INTEGER NOT NULL,
                        `success` INTEGER NOT NULL,
                        `message` TEXT NOT NULL,
                        `rawSnippet` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """UPDATE `episodes` SET `exportedComicPath` = '', `exportedAt` = 0
                       WHERE lower(trim(`exportedComicPath`)) LIKE '%.mp4'
                          OR lower(trim(`exportedComicPath`)) LIKE '%.mov'
                          OR lower(trim(`exportedComicPath`)) LIKE '%.webm'
                          OR lower(trim(`exportedComicPath`)) LIKE '%.mkv'"""
                )
            }
        }

        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_drama_projects_updatedAt` ON `drama_projects` (`updatedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_assets_projectId` ON `character_assets` (`projectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_scene_assets_projectId` ON `scene_assets` (`projectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_episodes_projectId_episodeNumber` ON `episodes` (`projectId`, `episodeNumber`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_storyboard_shots_projectId_shotIndex` ON `storyboard_shots` (`projectId`, `shotIndex`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_storyboard_shots_episodeId_shotIndex` ON `storyboard_shots` (`episodeId`, `shotIndex`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_storyboard_shots_sceneId` ON `storyboard_shots` (`sceneId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_task_logs_timestamp` ON `task_logs` (`timestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_task_logs_shotId` ON `task_logs` (`shotId`)")
            }
        }

        val MIGRATION_8_9: Migration = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "character_assets", "aliasesJson", "TEXT NOT NULL DEFAULT '[]'")
                addColumnIfMissing(db, "character_assets", "roleTier", "TEXT NOT NULL DEFAULT 'SUPPORTING'")
            }
        }

        fun build(context: Context): DramaDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                DramaDatabase::class.java,
                "huangguo_comic.db"
            )
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9
                )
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
    outfitState = outfitState,
    aliases = decodeListSafe(aliasesJson),
    roleTier = CharacterRoleTier.fromRaw(roleTier)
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
    outfitState = outfitState,
    aliasesJson = dbJson.encodeToString(aliases),
    roleTier = roleTier.name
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
