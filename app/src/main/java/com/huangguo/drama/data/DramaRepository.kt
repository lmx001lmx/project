package com.huangguo.drama.data

import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.SeedDataFactory
import com.huangguo.drama.data.local.WatchHistoryEntity
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DanmakuComment
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TheaterEpisodeItem
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

class DramaRepository(
    private val dao: DramaDao,
    private val configStore: SecureConfigStore,
    private val adapterRegistry: VideoModelAdapterRegistry,
    private val coordinator: VideoGenerationCoordinator,
    private val scriptGenerator: LlmScriptGenerator,
    private val synthesizer: LocalDramaVideoSynthesizer,
    private val episodeAssembler: EpisodeVideoAssembler,
    private val theaterCacheDir: File,
    private val exportsDir: File
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val _readyVideoUris = MutableStateFlow<Set<String>>(emptySet())
    val readyVideoUris: StateFlow<Set<String>> = _readyVideoUris
    private val synthesisLocks = ConcurrentHashMap<String, Mutex>()

    val projectsFlow: Flow<List<DramaProject>> =
        dao.observeProjects().map { list -> list.map { it.toDomain() } }

    fun observeProject(projectId: String): Flow<DramaProject?> =
        dao.observeProject(projectId).map { it?.toDomain() }

    fun observeCharacters(projectId: String): Flow<List<CharacterAsset>> =
        dao.observeCharacters(projectId).map { list -> list.map { it.toDomain() } }

    fun observeEpisodes(projectId: String): Flow<List<Episode>> =
        dao.observeEpisodes(projectId).map { list -> list.map { it.toDomain() } }

    fun observeProjectShots(projectId: String): Flow<List<StoryboardShot>> =
        dao.observeProjectShots(projectId).map { list -> list.map { it.toDomain() } }

    fun observeEpisodeShots(episodeId: String): Flow<List<StoryboardShot>> =
        dao.observeEpisodeShots(episodeId).map { list -> list.map { it.toDomain() } }

    val theaterDramasFlow: Flow<List<TheaterDramaItem>> =
        dao.observeTheaterDramas().map { list -> list.map { it.toDomain() } }

    val allTheaterEpisodesFlow: Flow<List<TheaterEpisodeItem>> =
        dao.observeAllTheaterEpisodes().map { list -> list.map { it.toDomain() } }

    val followedDramasFlow: Flow<List<TheaterDramaItem>> =
        dao.observeFollowedDramas().map { list -> list.map { it.toDomain() } }

    val watchHistoryFlow: Flow<List<WatchHistoryEntity>> = dao.observeWatchHistory()

    val videoConfigsFlow: Flow<List<VideoModelConfig>> = configStore.videoConfigsFlow
    val llmConfigFlow: Flow<LlmModelConfig> = configStore.llmConfigFlow
    val activeProviderIdFlow: Flow<String> = configStore.activeProviderIdFlow

    val taskLogsFlow: Flow<List<TaskLogEntry>> =
        dao.observeTaskLogs().map { list -> list.map { it.toDomain() } }

    suspend fun initializeSeedAndMedia() {
        if (!theaterCacheDir.exists()) theaterCacheDir.mkdirs()
        SeedDataFactory.seedIfEmpty(dao, theaterCacheDir.absolutePath)

        val episodes = dao.getAllTheaterEpisodes().map { it.toDomain() }
        // Register already-cached local clips immediately
        val existingReady = episodes
            .map { it.videoUri }
            .filter { uri ->
                !uri.startsWith("/") || File(uri).let { it.exists() && it.length() >= 1024L }
            }
            .toSet()
        if (existingReady.isNotEmpty()) {
            _readyVideoUris.update { it + existingReady }
        }

        // Only pre-warm the very first episode on launch; remaining episodes synthesize lazily on demand
        episodes.minByOrNull { it.episodeNumber }?.let { firstEp ->
            ensureTheaterEpisodeReady(firstEp)
        }
    }

    suspend fun ensureTheaterEpisodeReady(ep: TheaterEpisodeItem) {
        val uri = ep.videoUri
        if (!uri.startsWith("/")) {
            _readyVideoUris.update { it + uri }
            return
        }
        val file = File(uri)
        if (file.exists() && file.length() >= 1024L) {
            _readyVideoUris.update { it + uri }
            return
        }
        val mutex = synthesisLocks.computeIfAbsent(uri) { Mutex() }
        mutex.withLock {
            if (file.exists() && file.length() >= 1024L) {
                _readyVideoUris.update { it + uri }
                return
            }
            val drama = dao.getTheaterDrama(ep.dramaId)?.toDomain()
            runCatching {
                synthesizer.synthesizeVerticalClip(
                    outputFile = file,
                    titleLabel = ep.title,
                    scenePrompt = ep.synopsis,
                    dialogue = ep.danmakuList.firstOrNull()?.text ?: ep.synopsis.take(28),
                    durationSeconds = 5,
                    accentColor = drama?.coverPaletteStart ?: 0xFFFFB800,
                    secondaryColor = drama?.coverPaletteEnd ?: 0xFFEA580C
                )
            }
            if (file.exists() && file.length() > 0L) {
                _readyVideoUris.update { it + uri }
            }
        }
    }

    suspend fun createProject(
        title: String,
        genre: DramaGenre,
        logline: String,
        visualStyle: String,
        providerId: String
    ): DramaProject {
        val palettes = listOf(
            0xFFFFB800L to 0xFFEA580CL,
            0xFFFF4D6DL to 0xFF9333EAL,
            0xFF06B6D4L to 0xFF1D4ED8L,
            0xFF10B981L to 0xFF0F172AL
        )
        val palette = palettes[(title.hashCode().ushr(1)) % palettes.size]
        val project = DramaProject(
            id = "proj_${UUID.randomUUID().toString().take(8)}",
            title = title.ifBlank { "未命名短剧" },
            genre = genre,
            logline = logline.ifBlank { "高能反转竖屏微短剧" },
            visualStyle = visualStyle.ifBlank { "电影级写实质感，高对比暖金冷青布光，竖屏9:16" },
            defaultProviderId = providerId,
            coverColorStart = palette.first,
            coverColorEnd = palette.second
        )
        dao.upsertProject(project.toEntity())
        return project
    }

    suspend fun updateProject(project: DramaProject) {
        dao.upsertProject(project.copy(updatedAt = System.currentTimeMillis()).toEntity())
    }

    suspend fun deleteProject(projectId: String) {
        val projectEpisodes = dao.getProjectEpisodes(projectId)
        val projectShots = dao.getProjectShots(projectId)
        withContext(Dispatchers.IO) {
            projectShots.forEach { shot ->
                if (shot.localVideoPath.isNotBlank()) {
                    runCatching { File(shot.localVideoPath).delete() }
                }
            }
            projectEpisodes.forEach { ep ->
                if (ep.exportedVideoPath.isNotBlank()) {
                    runCatching { File(ep.exportedVideoPath).delete() }
                }
            }
        }
        dao.deleteShotsByProject(projectId)
        dao.deleteEpisodesByProject(projectId)
        dao.deleteCharactersByProject(projectId)
        dao.deleteProject(projectId)
    }

    suspend fun saveCharacter(character: CharacterAsset) {
        dao.upsertCharacter(character.toEntity())
    }

    suspend fun deleteCharacter(characterId: String) {
        dao.deleteCharacter(characterId)
    }

    suspend fun saveShot(shot: StoryboardShot) {
        dao.upsertShot(shot.copy(updatedAt = System.currentTimeMillis()).toEntity())
    }

    suspend fun deleteShot(shotId: String) {
        dao.deleteShot(shotId)
    }

    suspend fun generateScriptAndStoryboard(
        projectId: String,
        premise: String,
        episodeCount: Int,
        shotsPerEpisode: Int
    ): ScriptGenerationOutput {
        val project = dao.getProject(projectId)?.toDomain()
            ?: error("项目不存在")
        val chars = dao.getCharacters(projectId).map { it.toDomain() }
        val llmCfg = configStore.getLlmConfig()
        val result = scriptGenerator.generateEpisodesAndShots(
            projectId = projectId,
            title = project.title,
            genre = project.genre,
            premise = premise.ifBlank { project.logline },
            characters = chars,
            episodeCount = episodeCount,
            shotsPerEpisode = shotsPerEpisode,
            defaultProviderId = project.defaultProviderId,
            llmConfig = llmCfg
        )
        dao.upsertEpisodes(result.episodes.map { it.toEntity() })
        dao.upsertShots(result.shots.map { it.toEntity() })
        dao.upsertProject(project.copy(updatedAt = System.currentTimeMillis()).toEntity())
        return result
    }

    suspend fun generateShotVideo(shotId: String): Result<StoryboardShot> =
        coordinator.generateShot(shotId)

    suspend fun generateAllShotsInEpisode(episodeId: String): Pair<Int, Int> {
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }
        var ok = 0
        var fail = 0
        for (shot in shots) {
            if (shot.status == ShotStatus.COMPLETED && File(shot.localVideoPath).exists()) {
                ok++
                continue
            }
            val res = coordinator.generateShot(shot.id)
            if (res.isSuccess) ok++ else fail++
        }
        return ok to fail
    }

    suspend fun assembleEpisodeVideo(
        episodeId: String,
        exportToGallery: Boolean = true,
        onProgress: (Int) -> Unit = {}
    ): Result<String> = runCatching {
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }
            .sortedBy { it.shotIndex }
        val clipFiles = shots
            .filter { it.status == ShotStatus.COMPLETED && it.localVideoPath.isNotBlank() }
            .map { File(it.localVideoPath) }
        require(clipFiles.isNotEmpty()) { "当前剧集尚未生成任何可用分镜视频" }

        if (!exportsDir.exists()) exportsDir.mkdirs()
        val outFile = File(exportsDir, "episode_${episode.id}_${System.currentTimeMillis()}.mp4")
        episodeAssembler.mergeShotsToEpisodeMp4(clipFiles, outFile, onProgress)

        val updatedEp = episode.copy(
            exportedVideoPath = outFile.absolutePath,
            exportedAt = System.currentTimeMillis()
        )
        dao.upsertEpisode(updatedEp.toEntity())
        _readyVideoUris.update { it + outFile.absolutePath }

        if (exportToGallery) {
            episodeAssembler.saveToPublicMovies(outFile, "Huangguo_${episode.id}")
        }
        outFile.absolutePath
    }

    suspend fun publishEpisodeToTheater(projectId: String, episodeId: String): Result<TheaterDramaItem> =
        runCatching {
            val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
            val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
            val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }

            val videoPath = when {
                episode.exportedVideoPath.isNotBlank() && File(episode.exportedVideoPath).exists() ->
                    episode.exportedVideoPath
                else -> {
                    val merged = assembleEpisodeVideo(episodeId, exportToGallery = false).getOrThrow()
                    merged
                }
            }

            val providerBadge = VideoProviderType.entries
                .firstOrNull { it.id == project.defaultProviderId }?.shortBadge ?: "AI工作台"
            val dramaId = "user_drama_${project.id}"
            val existingDrama = dao.getTheaterDrama(dramaId)?.toDomain()
            val allProjectEpisodes = dao.getProjectEpisodes(projectId)
            val updatedEpCount = maxOf(existingDrama?.updatedEpisodes ?: 0, episode.episodeNumber)
            val totalEpCount = maxOf(existingDrama?.totalEpisodes ?: 0, allProjectEpisodes.size, updatedEpCount)
            val drama = TheaterDramaItem(
                id = dramaId,
                title = project.title,
                subtitle = project.logline,
                genre = project.genre,
                totalEpisodes = totalEpCount,
                updatedEpisodes = updatedEpCount,
                rating = existingDrama?.rating ?: 9.9f,
                hotScoreLabel = existingDrama?.hotScoreLabel ?: "工作台新作",
                modelBadge = providerBadge,
                rankNumber = existingDrama?.rankNumber,
                isFollowed = existingDrama?.isFollowed ?: true,
                isUserCreated = true,
                sourceProjectId = project.id,
                coverPaletteStart = project.coverColorStart,
                coverPaletteEnd = project.coverColorEnd,
                tags = listOf(project.genre.label, "我的作品", providerBadge)
            )
            dao.upsertTheaterDrama(drama.toEntity())
            dao.upsertProject(project.copy(isPublishedToTheater = true, updatedAt = System.currentTimeMillis()).toEntity())

            val theaterEpId = "te_user_${episode.id}"
            val existingEp = dao.getTheaterEpisode(theaterEpId)?.toDomain()
            val totalSec = shots.sumOf { it.durationSeconds }.coerceAtLeast(5)
            val theaterEp = TheaterEpisodeItem(
                id = theaterEpId,
                dramaId = dramaId,
                episodeNumber = episode.episodeNumber,
                title = episode.title,
                synopsis = episode.synopsis,
                videoUri = videoPath,
                durationMs = totalSec * 1000L,
                likesCount = existingEp?.likesCount ?: 1024,
                isLiked = existingEp?.isLiked ?: false,
                modelLabel = "$providerBadge · 9:16",
                danmakuList = existingEp?.danmakuList ?: listOf(
                    DanmakuComment("ud1", "导演亲自下场拍的短剧太有排面了！", 400L, 0xFFFFB800, true),
                    DanmakuComment("ud2", "前排围观工作台自制大片", 1800L, 0xFFFFFFFF)
                )
            )
            dao.upsertTheaterEpisode(theaterEp.toEntity())
            _readyVideoUris.update { it + videoPath }
            drama
        }

    suspend fun toggleFollowDrama(dramaId: String, currentlyFollowed: Boolean) {
        dao.updateDramaFollow(dramaId, !currentlyFollowed)
    }

    suspend fun toggleLikeEpisode(episode: TheaterEpisodeItem) {
        val nextLiked = !episode.isLiked
        val nextCount = if (nextLiked) episode.likesCount + 1 else (episode.likesCount - 1).coerceAtLeast(0)
        dao.updateEpisodeLike(episode.id, nextLiked, nextCount)
    }

    suspend fun appendDanmaku(episode: TheaterEpisodeItem, text: String) {
        if (text.isBlank()) return
        val next = episode.danmakuList + DanmakuComment(
            id = "dm_${UUID.randomUUID().toString().take(6)}",
            text = text.trim(),
            timeOffsetMs = 500L,
            colorHex = 0xFFFFB800,
            isHighlight = true
        )
        dao.upsertTheaterEpisode(episode.copy(danmakuList = next).toEntity())
    }

    suspend fun recordWatchHistory(dramaId: String, episodeNumber: Int) {
        dao.upsertWatchHistory(WatchHistoryEntity(dramaId, episodeNumber, System.currentTimeMillis()))
    }

    suspend fun forkDramaIntoWorkbench(drama: TheaterDramaItem, episodes: List<TheaterEpisodeItem>): DramaProject {
        val project = createProject(
            title = "${drama.title}·二创魔改版",
            genre = drama.genre,
            logline = "基于《${drama.title}》二创：${drama.subtitle}",
            visualStyle = "黄果AI二创魔改风格，高饱和暖金氛围，9:16竖屏节奏",
            providerId = configStore.getVideoConfigs().firstOrNull { it.isReadyForRemote() }?.providerType?.id
                ?: VideoProviderType.LOCAL_DEMO.id
        )
        val lead = CharacterAsset(
            id = "char_${UUID.randomUUID().toString().take(8)}",
            projectId = project.id,
            name = "主角一号",
            roleTag = "二创主视角",
            appearancePrompt = "高颜值东亚青年，轮廓立体，戏剧张力眼神",
            wardrobePrompt = "暗黑高定西装或赛博风衣",
            accentColor = drama.coverPaletteStart
        )
        dao.upsertCharacter(lead.toEntity())
        val ep = Episode(
            id = "ep_${UUID.randomUUID().toString().take(8)}",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集：平行时空二创开篇",
            synopsis = episodes.firstOrNull()?.synopsis ?: drama.subtitle
        )
        dao.upsertEpisode(ep.toEntity())
        val shots = listOf(
            StoryboardShot(
                id = "shot_${UUID.randomUUID().toString().take(8)}",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                characterIds = listOf(lead.id),
                visualPrompt = "魔改反转开场：${drama.subtitle}，电影级暖金光影冲破屏幕",
                dialogue = "「这一次，剧本由我重写！」",
                emotionMood = "强反转二创",
                providerId = project.defaultProviderId
            ),
            StoryboardShot(
                id = "shot_${UUID.randomUUID().toString().take(8)}",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 2,
                characterIds = listOf(lead.id),
                visualPrompt = "高能对峙特写，镜头急剧推进，背景全息光粒子炸裂",
                dialogue = "「所有人都以为我输了，其实游戏才刚开始。」",
                emotionMood = "爽感爆发",
                providerId = project.defaultProviderId
            )
        )
        dao.upsertShots(shots.map { it.toEntity() })
        return project
    }

    suspend fun saveVideoModelConfig(config: VideoModelConfig) {
        configStore.saveProviderConfig(config)
    }

    suspend fun setActiveDefaultProvider(providerId: String) {
        configStore.setActiveDefaultProvider(providerId)
    }

    suspend fun saveLlmConfig(config: LlmModelConfig) {
        configStore.saveLlmConfig(config)
    }

    suspend fun testProviderConnection(config: VideoModelConfig): ConnectionTestResult {
        val adapter = adapterRegistry.get(config.providerType)
        val res = adapter.testConnection(config)
        dao.insertTaskLog(
            TaskLogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                providerName = config.providerType.displayName,
                shotId = "health_check",
                action = "TEST",
                httpCode = res.httpCode,
                success = res.success,
                message = res.message
            ).toEntity()
        )
        return res
    }

    suspend fun clearTaskLogs() {
        dao.clearTaskLogs()
    }
}
