package com.huangguo.drama.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DanmakuComment
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TheaterEpisodeItem
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val dbJson = Json { ignoreUnknownKeys = true }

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
    val updatedAt: Long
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
    val accentColor: Long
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
    val exportedAt: Long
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
    val updatedAt: Long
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

@Dao
interface DramaDao {
    // Projects
    @Query("SELECT * FROM drama_projects ORDER BY updatedAt DESC")
    fun observeProjects(): Flow<List<DramaProjectEntity>>

    @Query("SELECT * FROM drama_projects WHERE id = :projectId")
    fun observeProject(projectId: String): Flow<DramaProjectEntity?>

    @Query("SELECT * FROM drama_projects WHERE id = :projectId")
    suspend fun getProject(projectId: String): DramaProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(project: DramaProjectEntity)

    @Query("DELETE FROM drama_projects WHERE id = :projectId")
    suspend fun deleteProject(projectId: String)

    // Characters
    @Query("SELECT * FROM character_assets WHERE projectId = :projectId")
    fun observeCharacters(projectId: String): Flow<List<CharacterAssetEntity>>

    @Query("SELECT * FROM character_assets WHERE projectId = :projectId")
    suspend fun getCharacters(projectId: String): List<CharacterAssetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCharacter(character: CharacterAssetEntity)

    @Query("DELETE FROM character_assets WHERE id = :characterId")
    suspend fun deleteCharacter(characterId: String)

    @Query("DELETE FROM character_assets WHERE projectId = :projectId")
    suspend fun deleteCharactersByProject(projectId: String)

    // Episodes
    @Query("SELECT * FROM episodes WHERE projectId = :projectId ORDER BY episodeNumber ASC")
    fun observeEpisodes(projectId: String): Flow<List<EpisodeEntity>>

    @Query("SELECT * FROM episodes WHERE projectId = :projectId ORDER BY episodeNumber ASC")
    suspend fun getProjectEpisodes(projectId: String): List<EpisodeEntity>

    @Query("SELECT * FROM episodes WHERE id = :episodeId")
    suspend fun getEpisode(episodeId: String): EpisodeEntity?

    @Query("DELETE FROM episodes WHERE projectId = :projectId")
    suspend fun deleteEpisodesByProject(projectId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEpisode(episode: EpisodeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEpisodes(episodes: List<EpisodeEntity>)

    // Shots
    @Query("SELECT * FROM storyboard_shots WHERE projectId = :projectId ORDER BY shotIndex ASC")
    fun observeProjectShots(projectId: String): Flow<List<StoryboardShotEntity>>

    @Query("SELECT * FROM storyboard_shots WHERE episodeId = :episodeId ORDER BY shotIndex ASC")
    fun observeEpisodeShots(episodeId: String): Flow<List<StoryboardShotEntity>>

    @Query("SELECT * FROM storyboard_shots WHERE episodeId = :episodeId ORDER BY shotIndex ASC")
    suspend fun getEpisodeShots(episodeId: String): List<StoryboardShotEntity>

    @Query("SELECT * FROM storyboard_shots WHERE id = :shotId")
    suspend fun getShot(shotId: String): StoryboardShotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShot(shot: StoryboardShotEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShots(shots: List<StoryboardShotEntity>)

    @Query("SELECT * FROM storyboard_shots WHERE projectId = :projectId")
    suspend fun getProjectShots(projectId: String): List<StoryboardShotEntity>

    @Query("DELETE FROM storyboard_shots WHERE id = :shotId")
    suspend fun deleteShot(shotId: String)

    @Query("DELETE FROM storyboard_shots WHERE projectId = :projectId")
    suspend fun deleteShotsByProject(projectId: String)

    // Theater
    @Query("SELECT * FROM theater_dramas ORDER BY isUserCreated DESC, COALESCE(rankNumber, 999) ASC")
    fun observeTheaterDramas(): Flow<List<TheaterDramaEntity>>

    @Query("SELECT * FROM theater_dramas WHERE isFollowed = 1")
    fun observeFollowedDramas(): Flow<List<TheaterDramaEntity>>

    @Query("SELECT COUNT(*) FROM theater_dramas")
    suspend fun countTheaterDramas(): Int

    @Query("SELECT * FROM theater_dramas WHERE id = :dramaId")
    suspend fun getTheaterDrama(dramaId: String): TheaterDramaEntity?

    @Query("SELECT * FROM theater_episodes WHERE id = :episodeId")
    suspend fun getTheaterEpisode(episodeId: String): TheaterEpisodeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTheaterDrama(drama: TheaterDramaEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTheaterDramas(dramas: List<TheaterDramaEntity>)

    @Query("UPDATE theater_dramas SET isFollowed = :followed WHERE id = :dramaId")
    suspend fun updateDramaFollow(dramaId: String, followed: Boolean)

    @Query("SELECT * FROM theater_episodes ORDER BY dramaId, episodeNumber ASC")
    fun observeAllTheaterEpisodes(): Flow<List<TheaterEpisodeEntity>>

    @Query("SELECT * FROM theater_episodes WHERE dramaId = :dramaId ORDER BY episodeNumber ASC")
    fun observeDramaEpisodes(dramaId: String): Flow<List<TheaterEpisodeEntity>>

    @Query("SELECT * FROM theater_episodes")
    suspend fun getAllTheaterEpisodes(): List<TheaterEpisodeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTheaterEpisode(ep: TheaterEpisodeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTheaterEpisodes(eps: List<TheaterEpisodeEntity>)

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
}

@Database(
    entities = [
        DramaProjectEntity::class,
        CharacterAssetEntity::class,
        EpisodeEntity::class,
        StoryboardShotEntity::class,
        TheaterDramaEntity::class,
        TheaterEpisodeEntity::class,
        TaskLogEntity::class,
        WatchHistoryEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class DramaDatabase : RoomDatabase() {
    abstract fun dramaDao(): DramaDao

    companion object {
        fun build(context: Context): DramaDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                DramaDatabase::class.java,
                "huangguo_drama.db"
            ).fallbackToDestructiveMigration().build()
    }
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
    updatedAt = updatedAt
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
    updatedAt = updatedAt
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
    accentColor = accentColor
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
    accentColor = accentColor
)

fun EpisodeEntity.toDomain() = Episode(
    id = id,
    projectId = projectId,
    episodeNumber = episodeNumber,
    title = title,
    synopsis = synopsis,
    hookEnding = hookEnding,
    exportedVideoPath = exportedVideoPath,
    exportedAt = exportedAt
)

fun Episode.toEntity() = EpisodeEntity(
    id = id,
    projectId = projectId,
    episodeNumber = episodeNumber,
    title = title,
    synopsis = synopsis,
    hookEnding = hookEnding,
    exportedVideoPath = exportedVideoPath,
    exportedAt = exportedAt
)

fun StoryboardShotEntity.toDomain() = StoryboardShot(
    id = id,
    episodeId = episodeId,
    projectId = projectId,
    shotIndex = shotIndex,
    scale = runCatching { ShotScale.valueOf(scaleName) }.getOrDefault(ShotScale.MS),
    cameraMovement = runCatching { CameraMovement.valueOf(cameraMovementName) }.getOrDefault(CameraMovement.PUSH_IN),
    characterIds = runCatching { dbJson.decodeFromString<List<String>>(characterIdsJson) }.getOrDefault(emptyList()),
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
    updatedAt = updatedAt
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
    updatedAt = updatedAt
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
    tags = runCatching { dbJson.decodeFromString<List<String>>(tagsJson) }.getOrDefault(emptyList())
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
    danmakuList = runCatching { dbJson.decodeFromString<List<DanmakuComment>>(danmakuJson) }.getOrDefault(emptyList())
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
