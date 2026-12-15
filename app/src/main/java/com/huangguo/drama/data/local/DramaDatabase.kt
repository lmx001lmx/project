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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DanmakuComment
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TheaterEpisodeItem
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
    val isPublishedToTheater: Boolean,
    val updatedAt: Long,
    val narratorVoiceId: String = "zh_male_calm",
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
    val voiceStyle: String,
    val accentColor: Long,
    val voiceId: String = "zh_male_calm",
    val voiceReferencePath: String = "",
    val voiceReferenceUrl: String = "",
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

@Entity(tableName = "shot_takes")
data class ShotTakeEntity(
    @PrimaryKey val id: String,
    val shotId: String,
    val projectId: String,
    val providerId: String,
    val modelName: String,
    val remoteVideoUrl: String,
    val localVideoPath: String,
    val isSelected: Boolean,
    val createdAt: Long,
    val note: String
)

@Entity(tableName = "episodes")
data class EpisodeEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val episodeNumber: Int,
    val title: String,
    val synopsis: String,
    val hookEnding: String,
    val exportedVideoPath: String,
    val exportedAt: Long,
    val bgmStyle: String = "悬疑燃向",
    val burnSubtitles: Boolean = true,
    val storyMemorySummary: String = "",
    val subtitleStyleId: String = "hongguo_gold",
    val sourceNovelText: String = ""
)

@Entity(tableName = "storyboard_shots")
data class StoryboardShotEntity(
    @PrimaryKey val id: String,
    val episodeId: String,
    val projectId: String,
    val shotIndex: Int,
    val scaleName: String,
    val cameraMovementName: String,
    val characterIdsJson: String,
    val visualPrompt: String,
    val dialogue: String,
    val emotionMood: String,
    val durationSeconds: Int,
    val firstFrameUrl: String,
    val lastFrameUrl: String,
    val providerId: String,
    val modelName: String,
    val statusName: String,
    val progressPercent: Int,
    val remoteTaskId: String,
    val remoteVideoUrl: String,
    val localVideoPath: String,
    val errorMessage: String,
    val updatedAt: Long,
    val sceneId: String = "",
    val keyframeLocalPath: String = "",
    val localAudioPath: String = "",
    val audioDurationMs: Long = 0L,
    val lipSyncedVideoPath: String = "",
    val remotePollEndpoint: String = "",
    val sfxCue: String = "",
    val transitionType: String = "cut",
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val audioOffsetMs: Long = 0L,
    val narration: String = ""
)

@Entity(tableName = "theater_dramas")
data class TheaterDramaEntity(
    @PrimaryKey val id: String,
    val title: String,
    val subtitle: String,
    val genreName: String,
    val totalEpisodes: Int,
    val updatedEpisodes: Int,
    val rating: Float,
    val hotScoreLabel: String,
    val modelBadge: String,
    val rankNumber: Int?,
    val isFollowed: Boolean,
    val isUserCreated: Boolean,
    val sourceProjectId: String?,
    val coverPaletteStart: Long,
    val coverPaletteEnd: Long,
    val tagsJson: String
)

@Entity(tableName = "theater_episodes")
data class TheaterEpisodeEntity(
    @PrimaryKey val id: String,
    val dramaId: String,
    val episodeNumber: Int,
    val title: String,
    val synopsis: String,
    val videoUri: String,
    val durationMs: Long,
    val likesCount: Int,
    val isLiked: Boolean,
    val modelLabel: String,
    val danmakuJson: String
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

@Entity(tableName = "watch_history")
data class WatchHistoryEntity(
    @PrimaryKey val dramaId: String,
    val lastEpisodeNumber: Int,
    val watchedAt: Long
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
    val exportedVideoPath: String = "",
    val exportedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val bgmStyle: String = "悬疑燃向",
    val burnSubtitles: Boolean = true,
    val subtitleStyleId: String = "hongguo_gold"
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
    "exportedVideoPath, exportedAt, bgmStyle, burnSubtitles, storyMemorySummary, subtitleStyleId, " +
    "length(CAST(sourceNovelText AS BLOB)) AS sourceBytes, " +
    "CASE WHEN length(CAST(sourceNovelText AS BLOB)) <= $SOURCE_CHUNK_BYTES THEN sourceNovelText ELSE '' END AS sourceNovelText"

data class EpisodeReadRow(@Embedded val episode: EpisodeEntity, val sourceBytes: Int)

data class EpisodeIndexRow(
    val id: String, val episodeNumber: Int, val title: String, val sourceCodePoints: Int,
    val exportedAt: Long, val exportedVideoPath: String, val totalShots: Int, val completedShots: Int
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

    @Query("SELECT * FROM drama_projects WHERE id = :projectId")
    suspend fun getProject(projectId: String): DramaProjectEntity?

    @Query("UPDATE drama_projects SET isPublishedToTheater = 1, updatedAt = :now WHERE id = :projectId")
    suspend fun markProjectPublished(projectId: String, now: Long): Int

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

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertImportedTake(take: ShotTakeEntity)

    /** Insert only: a collision in any table must roll the entire import back. */
    @Transaction
    suspend fun importPortableRows(
        project: DramaProjectEntity,
        characters: List<CharacterAssetEntity>,
        scenes: List<SceneAssetEntity>,
        episodes: List<EpisodeEntity>,
        shots: List<StoryboardShotEntity>,
        takes: List<ShotTakeEntity>
    ) {
        insertImportedProject(project)
        if (characters.isNotEmpty()) insertImportedCharacters(characters)
        scenes.forEach { insertImportedScene(it) }
        if (episodes.isNotEmpty()) insertImportedEpisodes(episodes)
        if (shots.isNotEmpty()) insertImportedShots(shots)
        takes.forEach { insertImportedTake(it) }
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

    // Shot Takes (Multi-version Gacha Pool)
    @Query("SELECT * FROM shot_takes WHERE shotId = :shotId ORDER BY createdAt DESC")
    fun observeShotTakes(shotId: String): Flow<List<ShotTakeEntity>>

    @Query("SELECT * FROM shot_takes WHERE projectId = :projectId ORDER BY createdAt DESC")
    fun observeProjectTakes(projectId: String): Flow<List<ShotTakeEntity>>

    @Query(
        "SELECT * FROM shot_takes " +
            "WHERE shotId IN (SELECT id FROM storyboard_shots WHERE episodeId = :episodeId) " +
            "ORDER BY createdAt DESC"
    )
    fun observeEpisodeTakes(episodeId: String): Flow<List<ShotTakeEntity>>

    @Query("SELECT * FROM shot_takes WHERE shotId = :shotId ORDER BY createdAt DESC")
    suspend fun getShotTakes(shotId: String): List<ShotTakeEntity>

    @Query("SELECT * FROM shot_takes WHERE projectId = :projectId")
    suspend fun getProjectTakes(projectId: String): List<ShotTakeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShotTake(take: ShotTakeEntity)

    @Query("UPDATE shot_takes SET isSelected = 0 WHERE shotId = :shotId")
    suspend fun clearSelectedTakes(shotId: String)

    @Query("UPDATE shot_takes SET isSelected = 1 WHERE id = :takeId")
    suspend fun markTakeSelected(takeId: String)

    @Query("DELETE FROM shot_takes WHERE shotId = :shotId")
    suspend fun deleteTakesByShot(shotId: String)

    @Query("DELETE FROM shot_takes WHERE shotId IN (SELECT id FROM storyboard_shots WHERE episodeId = :episodeId)")
    suspend fun deleteTakesByEpisode(episodeId: String)

    @Query("DELETE FROM shot_takes WHERE projectId = :projectId")
    suspend fun deleteTakesByProject(projectId: String)

    @Query("DELETE FROM shot_takes WHERE shotId = :shotId AND id != :keepTakeId AND id != :rollbackTakeId")
    suspend fun deleteObsoleteShotTakes(shotId: String, keepTakeId: String, rollbackTakeId: String = "")

    // Episodes
    @Query("SELECT COUNT(*) FROM episodes WHERE projectId = :projectId")
    fun observeEpisodeInvalidations(projectId: String): Flow<Int>

    fun observeEpisodes(projectId: String): Flow<List<EpisodeEntity>> =
        observeEpisodeInvalidations(projectId).map { getProjectEpisodes(projectId) }

    @Query(
        "SELECT id, projectId, episodeNumber, title, synopsis, hookEnding, " +
            "CASE WHEN TRIM(exportedVideoPath) != '' THEN 'EXPORTED' ELSE 'DRAFT' END AS status, " +
            "exportedVideoPath, exportedAt, exportedAt AS updatedAt, " +
            "bgmStyle, burnSubtitles, subtitleStyleId " +
            "FROM episodes WHERE projectId = :projectId ORDER BY episodeNumber ASC"
    )
    fun observeEpisodeSummaries(projectId: String): Flow<List<EpisodeSummaryRow>>

    @Query("SELECT id, episodeNumber, title FROM episodes")
    fun observeQueueEpisodeTitles(): Flow<List<QueueEpisodeTitleRow>>

    @Query(
        "SELECT id, projectId, episodeNumber, title, synopsis, hookEnding, " +
            "CASE WHEN TRIM(exportedVideoPath) != '' THEN 'EXPORTED' ELSE 'DRAFT' END AS status, " +
            "exportedVideoPath, exportedAt, exportedAt AS updatedAt, " +
            "bgmStyle, burnSubtitles, subtitleStyleId " +
            "FROM episodes WHERE projectId = :projectId ORDER BY episodeNumber ASC"
    )
    suspend fun getEpisodeSummaries(projectId: String): List<EpisodeSummaryRow>

    // Aggregate the shots first: neither the grouping nor the cursor should carry novel text.
    @Query("""
        SELECT e.id, e.episodeNumber, e.title, length(e.sourceNovelText) AS sourceCodePoints,
               e.exportedAt, CASE WHEN p.stale = 1 THEN '' ELSE e.exportedVideoPath END AS exportedVideoPath,
               COALESCE(p.total, 0) AS totalShots, COALESCE(p.completed, 0) AS completedShots
        FROM episodes e LEFT JOIN (
            SELECT s.episodeId, COUNT(*) AS total,
                   SUM(CASE WHEN s.statusName = 'COMPLETED' AND TRIM(s.localVideoPath) != '' THEN 1 ELSE 0 END) AS completed,
                   MAX(CASE WHEN s.updatedAt > b.exportedAt OR s.localVideoPath = b.exportedVideoPath
                       OR s.lipSyncedVideoPath = b.exportedVideoPath THEN 1 ELSE 0 END) AS stale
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

    @Query("UPDATE episodes SET exportedVideoPath = '', exportedAt = 0 WHERE id = :episodeId AND (exportedAt != 0 OR exportedVideoPath != '')")
    suspend fun invalidateEpisodeExport(episodeId: String)

    @Query("""
        UPDATE episodes SET exportedVideoPath = '', exportedAt = 0
        WHERE projectId = :projectId AND (exportedAt != 0 OR exportedVideoPath != '')
        AND EXISTS (SELECT 1 FROM storyboard_shots WHERE episodeId = episodes.id)
    """)
    suspend fun invalidateProjectExports(projectId: String)

    @Query("""
        UPDATE episodes SET episodeNumber = :number,
            exportedVideoPath = CASE WHEN episodeNumber != :number THEN '' ELSE exportedVideoPath END,
            exportedAt = CASE WHEN episodeNumber != :number THEN 0 ELSE exportedAt END
        WHERE id = :episodeId AND projectId = :projectId
    """)
    suspend fun renumberEpisode(projectId: String, episodeId: String, number: Int): Int

    @Query("""
        UPDATE episodes SET exportedVideoPath = :path, exportedAt = :exportedAt, burnSubtitles = :burnSubtitles
        WHERE id = :episodeId AND projectId = :projectId
    """)
    suspend fun updateEpisodeExport(
        episodeId: String,
        projectId: String,
        path: String,
        exportedAt: Long,
        burnSubtitles: Boolean
    ): Int

    @Transaction
    suspend fun commitEpisodeExportIfUnchanged(
        episodeId: String,
        projectId: String,
        expectedEpisode: EpisodeEntity,
        expectedShots: List<StoryboardShotEntity>,
        path: String,
        exportedAt: Long,
        burnSubtitles: Boolean,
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
            burnSubtitles = burnSubtitles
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
            "COALESCE(SUM(CASE WHEN TRIM(exportedVideoPath) != '' THEN 1 ELSE 0 END), 0) AS completedEpisodes " +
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
            "COALESCE(SUM(CASE WHEN statusName = 'COMPLETED' AND TRIM(localVideoPath) != '' THEN 1 ELSE 0 END), 0) AS completedShots, " +
            "COALESCE(SUM(CASE WHEN statusName = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedShots " +
            "FROM storyboard_shots " +
            "WHERE projectId = :projectId " +
            "GROUP BY episodeId"
    )
    fun observeProjectEpisodeProgress(projectId: String): Flow<List<EpisodeShotProgressRow>>

    @Query(
        "SELECT episodeId AS episodeId, " +
            "COUNT(*) AS totalShots, " +
            "COALESCE(SUM(CASE WHEN statusName = 'COMPLETED' AND TRIM(localVideoPath) != '' THEN 1 ELSE 0 END), 0) AS completedShots, " +
            "COALESCE(SUM(CASE WHEN statusName = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedShots " +
            "FROM storyboard_shots " +
            "WHERE projectId = :projectId " +
            "GROUP BY episodeId"
    )
    suspend fun getProjectEpisodeProgress(projectId: String): List<EpisodeShotProgressRow>

    @Query(
        "SELECT projectId AS projectId, " +
            "COUNT(*) AS totalShots, " +
            "COALESCE(SUM(CASE WHEN statusName = 'COMPLETED' AND TRIM(localVideoPath) != '' THEN 1 ELSE 0 END), 0) AS completedShots, " +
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

    @Query("UPDATE storyboard_shots SET durationSeconds = :durationSeconds, updatedAt = :updatedAt WHERE id = :shotId")
    suspend fun updateShotDuration(shotId: String, durationSeconds: Int, updatedAt: Long): Int

    @Query("UPDATE storyboard_shots SET transitionType = :transition, updatedAt = :now WHERE episodeId = :episodeId AND transitionType != :transition")
    suspend fun setEpisodeTransitions(episodeId: String, transition: String, now: Long): Int

    @Transaction
    suspend fun updateShotSfxAndTransitionAtomic(shotId: String, sfxCue: String, transitionType: String, updatedAt: Long) {
        val current = getShot(shotId) ?: return
        upsertShot(current.copy(sfxCue = sfxCue, transitionType = transitionType, updatedAt = updatedAt))
    }

    @Transaction
    suspend fun updateShotSfxAtomic(shotId: String, sfxCue: String, updatedAt: Long) {
        val current = getShot(shotId) ?: return
        upsertShot(current.copy(sfxCue = sfxCue, updatedAt = updatedAt))
    }

    @Transaction
    suspend fun updateShotTimelineAtomic(
        shotId: String,
        trimStartMs: Long,
        trimEndMs: Long,
        audioOffsetMs: Long,
        updatedAt: Long
    ) {
        val current = getShot(shotId) ?: return
        upsertShot(current.copy(trimStartMs = trimStartMs, trimEndMs = trimEndMs, audioOffsetMs = audioOffsetMs, updatedAt = updatedAt))
    }

    @Transaction
    suspend fun updateShotLastFrameAtomic(shotId: String, lastFrameUrl: String, updatedAt: Long) {
        val current = getShot(shotId) ?: return
        upsertShot(current.copy(lastFrameUrl = lastFrameUrl, updatedAt = updatedAt))
    }

    @Transaction
    suspend fun updateShotAudioAtomic(
        shotId: String,
        localAudioPath: String,
        audioDurationMs: Long,
        updatedAt: Long
    ) {
        val current = getShot(shotId) ?: return
        val preLipSyncVideoPath = getShotTakes(shotId)
            .firstOrNull { it.id.startsWith("take_pre_lipsync_") }
            ?.localVideoPath.orEmpty()
        val restoredVideoPath = if (current.lipSyncedVideoPath.isNotBlank() && preLipSyncVideoPath.isNotBlank()) {
            preLipSyncVideoPath
        } else {
            current.localVideoPath
        }
        upsertShot(current.copy(
            localAudioPath = localAudioPath,
            audioDurationMs = audioDurationMs,
            localVideoPath = restoredVideoPath,
            lipSyncedVideoPath = "",
            updatedAt = updatedAt
        ))
    }

    // Theater
    @Query("SELECT * FROM theater_dramas ORDER BY isUserCreated DESC, COALESCE(rankNumber, 999) ASC")
    fun observeTheaterDramas(): Flow<List<TheaterDramaEntity>>

    @Query("SELECT * FROM theater_dramas WHERE isFollowed = 1")
    fun observeFollowedDramas(): Flow<List<TheaterDramaEntity>>

    @Query("SELECT COUNT(*) FROM theater_dramas")
    suspend fun countTheaterDramas(): Int

    @Query("SELECT COUNT(*) FROM theater_episodes")
    suspend fun countTheaterEpisodes(): Int

    @Query("SELECT * FROM theater_dramas WHERE id = :dramaId")
    suspend fun getTheaterDrama(dramaId: String): TheaterDramaEntity?

    @Query("SELECT * FROM theater_dramas WHERE sourceProjectId = :projectId")
    suspend fun getTheaterDramasBySourceProject(projectId: String): List<TheaterDramaEntity>

    @Query("SELECT * FROM theater_episodes WHERE id = :episodeId")
    suspend fun getTheaterEpisode(episodeId: String): TheaterEpisodeEntity?

    @Query("SELECT * FROM theater_episodes WHERE dramaId = :dramaId ORDER BY episodeNumber ASC")
    suspend fun getTheaterEpisodesByDrama(dramaId: String): List<TheaterEpisodeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTheaterDrama(drama: TheaterDramaEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTheaterDramas(dramas: List<TheaterDramaEntity>)

    @Query("DELETE FROM theater_dramas WHERE id = :dramaId")
    suspend fun deleteTheaterDrama(dramaId: String)

    @Query("UPDATE theater_dramas SET isFollowed = :followed WHERE id = :dramaId")
    suspend fun updateDramaFollow(dramaId: String, followed: Boolean)

    @Query("SELECT * FROM theater_episodes ORDER BY dramaId, episodeNumber ASC")
    fun observeAllTheaterEpisodes(): Flow<List<TheaterEpisodeEntity>>

    @Query("SELECT * FROM theater_episodes WHERE dramaId = :dramaId ORDER BY episodeNumber ASC")
    fun observeDramaEpisodes(dramaId: String): Flow<List<TheaterEpisodeEntity>>

    @Query("SELECT * FROM theater_episodes ORDER BY dramaId, episodeNumber ASC")
    suspend fun getAllTheaterEpisodes(): List<TheaterEpisodeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTheaterEpisode(ep: TheaterEpisodeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTheaterEpisodes(eps: List<TheaterEpisodeEntity>)

    @Query("DELETE FROM theater_episodes WHERE id = :episodeId")
    suspend fun deleteTheaterEpisode(episodeId: String)

    @Query("DELETE FROM theater_episodes WHERE dramaId = :dramaId")
    suspend fun deleteTheaterEpisodesByDrama(dramaId: String)

    @Query("UPDATE theater_episodes SET danmakuJson = :danmaku WHERE id = :episodeId")
    suspend fun updateEpisodeDanmaku(episodeId: String, danmaku: String)

    @Query("UPDATE theater_episodes SET isLiked = :liked, likesCount = :likesCount WHERE id = :episodeId")
    suspend fun updateEpisodeLike(episodeId: String, liked: Boolean, likesCount: Int)

    // Logs
    @Query("SELECT * FROM task_logs ORDER BY timestamp DESC LIMIT 120")
    fun observeTaskLogs(): Flow<List<TaskLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTaskLog(log: TaskLogEntity)

    @Query("DELETE FROM task_logs")
    suspend fun clearTaskLogs()

    // Watch History
    @Query("SELECT * FROM watch_history ORDER BY watchedAt DESC")
    fun observeWatchHistory(): Flow<List<WatchHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWatchHistory(history: WatchHistoryEntity)

    @Query("DELETE FROM watch_history WHERE dramaId = :dramaId")
    suspend fun deleteWatchHistory(dramaId: String)

    // Atomic transactional helpers
    @Transaction
    suspend fun deleteProjectCascade(projectId: String, publishedDramaId: String?) {
        deleteProjectCascadeAll(
            projectId = projectId,
            publishedDramaIds = listOfNotNull(publishedDramaId?.takeIf { it.isNotBlank() })
        )
    }

    @Transaction
    suspend fun deleteProjectCascadeAll(projectId: String, publishedDramaIds: List<String>) {
        deleteTakesByProject(projectId)
        deleteShotsByProject(projectId)
        deleteEpisodesByProject(projectId)
        deleteScenesByProject(projectId)
        deleteCharactersByProject(projectId)
        deleteProject(projectId)
        publishedDramaIds
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .forEach { dramaId ->
                deleteTheaterEpisodesByDrama(dramaId)
                deleteTheaterDrama(dramaId)
                deleteWatchHistory(dramaId)
            }
    }

    @Transaction
    suspend fun deleteEpisodeCascade(episodeId: String, publishedTheaterEpisodeId: String? = null) {
        deleteTakesByEpisode(episodeId)
        deleteShotsByEpisode(episodeId)
        deleteEpisode(episodeId)
        if (!publishedTheaterEpisodeId.isNullOrBlank()) {
            deleteTheaterEpisode(publishedTheaterEpisodeId)
        }
    }

    @Transaction
    suspend fun deleteShotCascade(shotId: String) {
        deleteTakesByShot(shotId)
        deleteShot(shotId)
    }

    @Transaction
    suspend fun deleteSceneCascade(sceneId: String) {
        clearSceneReferences(sceneId)
        deleteScene(sceneId)
    }

    @Transaction
    suspend fun selectShotTakeAtomic(
        shotId: String,
        takeId: String,
        updatedShot: StoryboardShotEntity
    ) {
        clearSelectedTakes(shotId)
        markTakeSelected(takeId)
        upsertShot(updatedShot)
    }

    @Transaction
    suspend fun replaceSelectedShotTake(
        shotId: String,
        take: ShotTakeEntity,
        updatedShot: StoryboardShotEntity
    ) {
        clearSelectedTakes(shotId)
        upsertShotTake(take)
        upsertShot(updatedShot)
    }

    @Transaction
    suspend fun updateShotGeneration(
        state: StoryboardShotEntity,
        take: ShotTakeEntity? = null,
        expected: StoryboardShotEntity? = null
    ): StoryboardShotEntity? {
        val latest = getShot(state.id) ?: return null
        if (expected != null && (latest.statusName != expected.statusName ||
            latest.remoteTaskId != expected.remoteTaskId || latest.providerId != expected.providerId ||
            latest.remotePollEndpoint != expected.remotePollEndpoint || latest.modelName != expected.modelName ||
            latest.localAudioPath != expected.localAudioPath || latest.localVideoPath != expected.localVideoPath ||
            latest.lipSyncedVideoPath != expected.lipSyncedVideoPath || latest.remoteVideoUrl != expected.remoteVideoUrl)
        ) return null
        // A late progress or completion callback must not reactivate an invalidated render.
        if (latest.projectId != state.projectId || latest.episodeId != state.episodeId ||
            latest.visualPrompt != state.visualPrompt || latest.characterIdsJson != state.characterIdsJson ||
            latest.sceneId != state.sceneId || latest.scaleName != state.scaleName ||
            latest.cameraMovementName != state.cameraMovementName || latest.emotionMood != state.emotionMood ||
            latest.durationSeconds != state.durationSeconds || latest.dialogue != state.dialogue ||
            latest.narration != state.narration || latest.keyframeLocalPath != state.keyframeLocalPath ||
            latest.firstFrameUrl != state.firstFrameUrl || latest.lastFrameUrl != state.lastFrameUrl
        ) return null
        val updated = latest.copy(
            statusName = state.statusName,
            progressPercent = state.progressPercent,
            providerId = state.providerId,
            modelName = state.modelName,
            remoteTaskId = state.remoteTaskId,
            remotePollEndpoint = state.remotePollEndpoint,
            remoteVideoUrl = state.remoteVideoUrl,
            localVideoPath = if (take != null) state.localVideoPath else latest.localVideoPath,
            lipSyncedVideoPath = if (take != null && take.id.startsWith("take_lipsync_")) {
                state.localVideoPath
            } else if (take != null) {
                ""
            } else {
                latest.lipSyncedVideoPath
            },
            errorMessage = state.errorMessage,
            updatedAt = state.updatedAt
        )
        if (take == null) upsertShot(updated) else {
            replaceSelectedShotTake(state.id, take, updated)
            invalidateEpisodeExport(updated.episodeId)
        }
        return updated
    }

    @Transaction
    suspend fun updateUploadedShotFrames(expected: StoryboardShotEntity, first: String, last: String, now: Long): Boolean {
        if (getShot(expected.id) != expected) return false
        upsertShot(expected.copy(firstFrameUrl = first, lastFrameUrl = last, updatedAt = now))
        return true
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
    suspend fun publishEpisodeToTheaterAtomic(
        drama: TheaterDramaEntity,
        project: DramaProjectEntity,
        theaterEpisode: TheaterEpisodeEntity,
        expectedEpisode: EpisodeEntity,
        expectedShots: List<StoryboardShotEntity>
    ) {
        check(getProject(project.id) == project && expectedEpisode.projectId == project.id &&
            expectedEpisode.exportedVideoPath == theaterEpisode.videoUri &&
            getEpisode(expectedEpisode.id) == expectedEpisode && getEpisodeShots(expectedEpisode.id) == expectedShots) {
            "发布期间项目、章节或分镜已变更，请重新发布"
        }
        val previous = getTheaterDrama(drama.id)
        val published = getTheaterEpisode(theaterEpisode.id)
        upsertTheaterDrama(drama.copy(isFollowed = previous?.isFollowed ?: drama.isFollowed))
        check(markProjectPublished(project.id, System.currentTimeMillis()) == 1)
        upsertTheaterEpisode(if (published == null) theaterEpisode else theaterEpisode.copy(
            isLiked = published.isLiked, likesCount = published.likesCount, danmakuJson = published.danmakuJson
        ))
    }

    @Transaction
    suspend fun seedInitialDataAtomic(
        project: DramaProjectEntity,
        characters: List<CharacterAssetEntity>,
        episodes: List<EpisodeEntity>,
        shots: List<StoryboardShotEntity>,
        dramas: List<TheaterDramaEntity>,
        theaterEpisodes: List<TheaterEpisodeEntity>
    ) {
        if (countTheaterDramas() > 0 && countTheaterEpisodes() > 0) return
        upsertProject(project)
        upsertCharacters(characters)
        upsertEpisodes(episodes)
        upsertShots(shots)
        upsertTheaterDramas(dramas)
        upsertTheaterEpisodes(theaterEpisodes)
    }
}

@Database(
    entities = [
        DramaProjectEntity::class,
        CharacterAssetEntity::class,
        SceneAssetEntity::class,
        ShotTakeEntity::class,
        EpisodeEntity::class,
        StoryboardShotEntity::class,
        TheaterDramaEntity::class,
        TheaterEpisodeEntity::class,
        TaskLogEntity::class,
        WatchHistoryEntity::class
    ],
    version = 5,
    exportSchema = true
)
abstract class DramaDatabase : RoomDatabase() {
    abstract fun dramaDao(): DramaDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `character_assets` ADD COLUMN `voiceId` TEXT NOT NULL DEFAULT 'zh_male_calm'"
                )
                db.execSQL(
                    "ALTER TABLE `episodes` ADD COLUMN `bgmStyle` TEXT NOT NULL DEFAULT '悬疑燃向'"
                )
                db.execSQL(
                    "ALTER TABLE `episodes` ADD COLUMN `burnSubtitles` INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL(
                    "ALTER TABLE `episodes` ADD COLUMN `storyMemorySummary` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `sceneId` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `keyframeLocalPath` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `localAudioPath` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `audioDurationMs` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `lipSyncedVideoPath` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `remotePollEndpoint` TEXT NOT NULL DEFAULT ''"
                )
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
                db.execSQL(
                    "ALTER TABLE `character_assets` ADD COLUMN `voiceReferencePath` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `character_assets` ADD COLUMN `voiceReferenceUrl` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `character_assets` ADD COLUMN `outfitState` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `sfxCue` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `transitionType` TEXT NOT NULL DEFAULT 'cut'"
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `episodes` ADD COLUMN `subtitleStyleId` TEXT NOT NULL DEFAULT 'hongguo_gold'"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `trimStartMs` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `trimEndMs` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `audioOffsetMs` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `drama_projects` ADD COLUMN `narratorVoiceId` TEXT NOT NULL DEFAULT 'zh_male_calm'"
                )
                db.execSQL(
                    "ALTER TABLE `drama_projects` ADD COLUMN `storyBibleNotes` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `episodes` ADD COLUMN `sourceNovelText` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `storyboard_shots` ADD COLUMN `narration` TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        fun build(context: Context): DramaDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                DramaDatabase::class.java,
                "huangguo_drama.db"
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .fallbackToDestructiveMigrationOnDowngrade()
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
    isPublishedToTheater = isPublishedToTheater,
    updatedAt = updatedAt,
    narratorVoiceId = narratorVoiceId,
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
    isPublishedToTheater = isPublishedToTheater,
    updatedAt = updatedAt,
    narratorVoiceId = narratorVoiceId,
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
    voiceStyle = voiceStyle,
    accentColor = accentColor,
    voiceId = voiceId,
    voiceReferencePath = voiceReferencePath,
    voiceReferenceUrl = voiceReferenceUrl,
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
    voiceStyle = voiceStyle,
    accentColor = accentColor,
    voiceId = voiceId,
    voiceReferencePath = voiceReferencePath,
    voiceReferenceUrl = voiceReferenceUrl,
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

fun ShotTakeEntity.toDomain() = ShotTake(
    id = id,
    shotId = shotId,
    projectId = projectId,
    providerId = providerId,
    modelName = modelName,
    remoteVideoUrl = remoteVideoUrl,
    localVideoPath = localVideoPath,
    isSelected = isSelected,
    createdAt = createdAt,
    note = note
)

fun ShotTake.toEntity() = ShotTakeEntity(
    id = id,
    shotId = shotId,
    projectId = projectId,
    providerId = providerId,
    modelName = modelName,
    remoteVideoUrl = remoteVideoUrl,
    localVideoPath = localVideoPath,
    isSelected = isSelected,
    createdAt = createdAt,
    note = note
)

fun EpisodeEntity.toDomain() = Episode(
    id = id,
    projectId = projectId,
    episodeNumber = episodeNumber,
    title = title,
    synopsis = synopsis,
    hookEnding = hookEnding,
    exportedVideoPath = exportedVideoPath,
    exportedAt = exportedAt,
    bgmStyle = bgmStyle,
    burnSubtitles = burnSubtitles,
    storyMemorySummary = storyMemorySummary,
    subtitleStyleId = subtitleStyleId,
    sourceNovelText = sourceNovelText
)

fun Episode.toEntity() = EpisodeEntity(
    id = id,
    projectId = projectId,
    episodeNumber = episodeNumber,
    title = title,
    synopsis = synopsis,
    hookEnding = hookEnding,
    exportedVideoPath = exportedVideoPath,
    exportedAt = exportedAt,
    bgmStyle = bgmStyle,
    burnSubtitles = burnSubtitles,
    storyMemorySummary = storyMemorySummary,
    subtitleStyleId = subtitleStyleId,
    sourceNovelText = sourceNovelText
)

fun StoryboardShotEntity.toDomain() = StoryboardShot(
    id = id,
    episodeId = episodeId,
    projectId = projectId,
    shotIndex = shotIndex,
    scale = runCatching { ShotScale.valueOf(scaleName) }.getOrDefault(ShotScale.MS),
    cameraMovement = runCatching { CameraMovement.valueOf(cameraMovementName) }.getOrDefault(CameraMovement.PUSH_IN),
    characterIds = decodeListSafe(characterIdsJson),
    visualPrompt = visualPrompt,
    dialogue = dialogue,
    emotionMood = emotionMood,
    durationSeconds = durationSeconds,
    firstFrameUrl = firstFrameUrl,
    lastFrameUrl = lastFrameUrl,
    providerId = providerId,
    modelName = modelName,
    status = runCatching { ShotStatus.valueOf(statusName) }.getOrDefault(ShotStatus.DRAFT),
    progressPercent = progressPercent,
    remoteTaskId = remoteTaskId,
    remoteVideoUrl = remoteVideoUrl,
    localVideoPath = localVideoPath,
    errorMessage = errorMessage,
    updatedAt = updatedAt,
    sceneId = sceneId,
    keyframeLocalPath = keyframeLocalPath,
    localAudioPath = localAudioPath,
    audioDurationMs = audioDurationMs,
    lipSyncedVideoPath = lipSyncedVideoPath,
    remotePollEndpoint = remotePollEndpoint,
    sfxCue = sfxCue,
    transitionType = transitionType,
    trimStartMs = trimStartMs,
    trimEndMs = trimEndMs,
    audioOffsetMs = audioOffsetMs,
    narration = narration
)

fun StoryboardShot.toEntity() = StoryboardShotEntity(
    id = id,
    episodeId = episodeId,
    projectId = projectId,
    shotIndex = shotIndex,
    scaleName = scale.name,
    cameraMovementName = cameraMovement.name,
    characterIdsJson = dbJson.encodeToString(characterIds),
    visualPrompt = visualPrompt,
    dialogue = dialogue,
    emotionMood = emotionMood,
    durationSeconds = durationSeconds,
    firstFrameUrl = firstFrameUrl,
    lastFrameUrl = lastFrameUrl,
    providerId = providerId,
    modelName = modelName,
    statusName = status.name,
    progressPercent = progressPercent,
    remoteTaskId = remoteTaskId,
    remoteVideoUrl = remoteVideoUrl,
    localVideoPath = localVideoPath,
    errorMessage = errorMessage,
    updatedAt = updatedAt,
    sceneId = sceneId,
    keyframeLocalPath = keyframeLocalPath,
    localAudioPath = localAudioPath,
    audioDurationMs = audioDurationMs,
    lipSyncedVideoPath = lipSyncedVideoPath,
    remotePollEndpoint = remotePollEndpoint,
    sfxCue = sfxCue,
    transitionType = transitionType,
    trimStartMs = trimStartMs,
    trimEndMs = trimEndMs,
    audioOffsetMs = audioOffsetMs,
    narration = narration
)

fun TheaterDramaEntity.toDomain() = TheaterDramaItem(
    id = id,
    title = title,
    subtitle = subtitle,
    genre = runCatching { DramaGenre.valueOf(genreName) }.getOrDefault(DramaGenre.AI_COMIC),
    totalEpisodes = totalEpisodes,
    updatedEpisodes = updatedEpisodes,
    rating = rating,
    hotScoreLabel = hotScoreLabel,
    modelBadge = modelBadge,
    rankNumber = rankNumber,
    isFollowed = isFollowed,
    isUserCreated = isUserCreated,
    sourceProjectId = sourceProjectId,
    coverPaletteStart = coverPaletteStart,
    coverPaletteEnd = coverPaletteEnd,
    tags = decodeListSafe(tagsJson)
)

fun TheaterDramaItem.toEntity() = TheaterDramaEntity(
    id = id,
    title = title,
    subtitle = subtitle,
    genreName = genre.name,
    totalEpisodes = totalEpisodes,
    updatedEpisodes = updatedEpisodes,
    rating = rating,
    hotScoreLabel = hotScoreLabel,
    modelBadge = modelBadge,
    rankNumber = rankNumber,
    isFollowed = isFollowed,
    isUserCreated = isUserCreated,
    sourceProjectId = sourceProjectId,
    coverPaletteStart = coverPaletteStart,
    coverPaletteEnd = coverPaletteEnd,
    tagsJson = dbJson.encodeToString(tags)
)

fun TheaterEpisodeEntity.toDomain() = TheaterEpisodeItem(
    id = id,
    dramaId = dramaId,
    episodeNumber = episodeNumber,
    title = title,
    synopsis = synopsis,
    videoUri = videoUri,
    durationMs = durationMs,
    likesCount = likesCount,
    isLiked = isLiked,
    modelLabel = modelLabel,
    danmakuList = decodeListSafe(danmakuJson)
)

fun TheaterEpisodeItem.toEntity() = TheaterEpisodeEntity(
    id = id,
    dramaId = dramaId,
    episodeNumber = episodeNumber,
    title = title,
    synopsis = synopsis,
    videoUri = videoUri,
    durationMs = durationMs,
    likesCount = likesCount,
    isLiked = isLiked,
    modelLabel = modelLabel,
    danmakuJson = dbJson.encodeToString(danmakuList)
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
