package com.huangguo.drama.data

import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.SeedDataFactory
import com.huangguo.drama.data.local.WatchHistoryEntity
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.AutoEpisodeDirector
import com.huangguo.drama.data.remote.AutoProductionProgress
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.ImageHostUploader
import com.huangguo.drama.data.remote.LipSyncService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.DramaPacingDoctor
import com.huangguo.drama.domain.PacingDiagnosticReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DanmakuComment
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TheaterEpisodeItem
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.BuiltInBgmSynthesizer
import com.huangguo.drama.media.BuiltInSfxSynthesizer
import com.huangguo.drama.media.DramaCoverPosterGenerator
import com.huangguo.drama.media.EpisodeMediaComposer
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.FrameExtractorHelper
import com.huangguo.drama.media.JianyingDraftExporter
import android.media.MediaMetadataRetriever
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import com.huangguo.drama.media.ShotRenderSegment
import com.huangguo.drama.media.SrtSubtitleExporter
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.VideoQualityInspector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import java.util.concurrent.ConcurrentHashMap

class DramaRepository(
    private val dao: DramaDao,
    private val configStore: SecureConfigStore,
    private val adapterRegistry: VideoModelAdapterRegistry,
    private val coordinator: VideoGenerationCoordinator,
    private val scriptGenerator: LlmScriptGenerator,
    private val synthesizer: LocalDramaVideoSynthesizer,
    private val episodeAssembler: EpisodeVideoAssembler,
    private val theaterCacheDir: File,
    private val exportsDir: File,
    private val imageService: ImageGenerationService? = null,
    private val imageHostUploader: ImageHostUploader? = null,
    private val cloudTtsService: CloudTtsService? = null,
    private val lipSyncService: LipSyncService? = null,
    private val mediaComposer: EpisodeMediaComposer? = null,
    private val jianyingExporter: JianyingDraftExporter = JianyingDraftExporter(),
    private val keyframesDir: File = File(exportsDir.parentFile ?: exportsDir, "keyframes"),
    private val audioDir: File = File(exportsDir.parentFile ?: exportsDir, "audio")
) {
    private val _readyVideoUris = MutableStateFlow<Set<String>>(emptySet())
    val readyVideoUris: StateFlow<Set<String>> = _readyVideoUris
    private val synthesisLocks = ConcurrentHashMap<String, Mutex>()
    private val theaterEpisodeLocks = ConcurrentHashMap<String, Mutex>()
    private val seedMutex = Mutex()

    val projectsFlow: Flow<List<DramaProject>> =
        dao.observeProjects().map { list -> list.map { it.toDomain() } }

    fun observeProject(projectId: String): Flow<DramaProject?> =
        dao.observeProject(projectId).map { it?.toDomain() }

    fun observeCharacters(projectId: String): Flow<List<CharacterAsset>> =
        dao.observeCharacters(projectId).map { list -> list.map { it.toDomain() } }

    fun observeScenes(projectId: String): Flow<List<SceneAsset>> =
        dao.observeScenes(projectId).map { list -> list.map { it.toDomain() } }

    fun observeProjectTakes(projectId: String): Flow<List<ShotTake>> =
        dao.observeProjectTakes(projectId).map { list -> list.map { it.toDomain() } }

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
    val imageConfigFlow: Flow<ImageModelConfig> = configStore.imageConfigFlow
    val ttsConfigFlow: Flow<TtsModelConfig> = configStore.ttsConfigFlow
    val lipSyncConfigFlow: Flow<LipSyncModelConfig> = configStore.lipSyncConfigFlow
    val imageHostConfigFlow: Flow<ImageHostConfig> = configStore.imageHostConfigFlow
    val activeProviderIdFlow: Flow<String> = configStore.activeProviderIdFlow

    val taskLogsFlow: Flow<List<TaskLogEntry>> =
        dao.observeTaskLogs().map { list -> list.map { it.toDomain() } }

    suspend fun initializeSeedAndMedia() {
        val episodes = seedMutex.withLock {
            withContext(Dispatchers.IO) {
                if (!theaterCacheDir.exists()) theaterCacheDir.mkdirs()
            }
            SeedDataFactory.seedIfEmpty(dao, theaterCacheDir.absolutePath)
            dao.getAllTheaterEpisodes().map { it.toDomain() }
        }

        val existingReady = withContext(Dispatchers.IO) {
            episodes
                .map { it.videoUri }
                .filter { uri ->
                    !uri.startsWith("/") || File(uri).let { it.exists() && it.length() >= 1024L }
                }
                .toSet()
        }
        if (existingReady.isNotEmpty()) {
            _readyVideoUris.update { it + existingReady }
        }

        val firstEp = episodes.firstOrNull { it.dramaId == "drama_cyber_1" && it.episodeNumber == 1 }
            ?: episodes.minByOrNull { it.episodeNumber }
        firstEp?.let { ensureTheaterEpisodeReady(it) }
    }

    suspend fun ensureTheaterEpisodeReady(ep: TheaterEpisodeItem) {
        val uri = ep.videoUri
        if (uri.isBlank()) return
        if (!uri.startsWith("/")) {
            _readyVideoUris.update { it + uri }
            return
        }
        val file = File(uri)
        val alreadyReady = withContext(Dispatchers.IO) { file.exists() && file.length() >= 1024L }
        if (alreadyReady) {
            _readyVideoUris.update { it + uri }
            return
        }
        val mutex = synthesisLocks.computeIfAbsent(uri) { Mutex() }
        mutex.withLock {
            val readyInLock = withContext(Dispatchers.IO) { file.exists() && file.length() >= 1024L }
            if (readyInLock) {
                _readyVideoUris.update { it + uri }
                return
            }
            val drama = dao.getTheaterDrama(ep.dramaId)?.toDomain()
            runSuspendCatching {
                withContext(Dispatchers.IO) {
                    file.parentFile?.let { parent ->
                        if (!parent.exists()) parent.mkdirs()
                    }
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
            }
            val synthesizedOk = withContext(Dispatchers.IO) { file.exists() && file.length() > 0L }
            if (synthesizedOk) {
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
            defaultProviderId = providerId.trim().ifBlank { VideoProviderType.LOCAL_DEMO.id },
            coverColorStart = palette.first,
            coverColorEnd = palette.second
        )
        dao.upsertProject(project.toEntity())
        return project
    }

    suspend fun updateProject(project: DramaProject) {
        dao.upsertProject(project.copy(updatedAt = System.currentTimeMillis()).toEntity())
    }

    suspend fun applyLiveActionStylePreset(projectId: String): DramaProject? {
        val existing = dao.getProject(projectId)?.toDomain() ?: return null
        val updated = existing.copy(
            visualStyle = LIVE_ACTION_VISUAL_STYLE,
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertProject(updated.toEntity())
        return updated
    }

    suspend fun deleteProject(projectId: String) {
        if (projectId.isBlank()) return
        val projectEpisodes = dao.getProjectEpisodes(projectId)
        val projectShots = dao.getProjectShots(projectId)
        val projectTakes = dao.getProjectTakes(projectId)
        val projectScenes = dao.getScenes(projectId)
        val projectCharacters = dao.getCharacters(projectId)
        val linkedDramaIds = buildList {
            add("user_drama_$projectId")
            dao.getTheaterDramasBySourceProject(projectId).forEach { add(it.id) }
        }.distinct()
        val publishedEpisodes = linkedDramaIds.flatMap { dramaId ->
            dao.getTheaterEpisodesByDrama(dramaId)
        }

        val pathsToDelete = buildSet {
            projectShots.forEach { shot ->
                listOf(shot.localVideoPath, shot.keyframeLocalPath, shot.localAudioPath, shot.lipSyncedVideoPath)
                    .filter { it.isNotBlank() }
                    .forEach { add(it) }
            }
            projectTakes.forEach { take ->
                if (take.localVideoPath.isNotBlank()) add(take.localVideoPath)
            }
            projectScenes.forEach { scene ->
                if (scene.localImagePath.isNotBlank()) add(scene.localImagePath)
            }
            projectCharacters.forEach { character ->
                if (character.voiceReferencePath.startsWith("/")) add(character.voiceReferencePath)
                if (character.referenceImageUrl.startsWith("/")) add(character.referenceImageUrl)
            }
            projectEpisodes.forEach { ep ->
                if (ep.exportedVideoPath.isNotBlank()) add(ep.exportedVideoPath)
            }
            publishedEpisodes.forEach { te ->
                if (te.videoUri.startsWith("/")) add(te.videoUri)
            }
        }

        dao.deleteProjectCascadeAll(projectId, linkedDramaIds)

        if (pathsToDelete.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                pathsToDelete.forEach { path -> runCatching { File(path).delete() } }
            }
            _readyVideoUris.update { it - pathsToDelete }
        }
    }

    suspend fun deleteEpisode(episodeId: String) {
        if (episodeId.isBlank()) return
        val episode = dao.getEpisode(episodeId) ?: return
        val episodeShots = dao.getEpisodeShots(episodeId)
        val episodeTakes = episodeShots.flatMap { dao.getShotTakes(it.id) }
        val publishedTheaterEpId = "te_user_$episodeId"
        val publishedTheaterEp = dao.getTheaterEpisode(publishedTheaterEpId)

        val pathsToDelete = buildSet {
            if (episode.exportedVideoPath.isNotBlank()) add(episode.exportedVideoPath)
            episodeShots.forEach { shot ->
                listOf(shot.localVideoPath, shot.keyframeLocalPath, shot.localAudioPath, shot.lipSyncedVideoPath)
                    .filter { it.isNotBlank() }
                    .forEach { add(it) }
            }
            episodeTakes.forEach { take ->
                if (take.localVideoPath.isNotBlank()) add(take.localVideoPath)
            }
            if (publishedTheaterEp != null && publishedTheaterEp.videoUri.startsWith("/")) {
                add(publishedTheaterEp.videoUri)
            }
        }

        dao.deleteEpisodeCascade(episodeId, publishedTheaterEpId)

        if (pathsToDelete.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                pathsToDelete.forEach { path -> runCatching { File(path).delete() } }
            }
            _readyVideoUris.update { it - pathsToDelete }
        }
    }

    suspend fun saveCharacter(character: CharacterAsset) {
        dao.upsertCharacter(character.toEntity())
    }

    suspend fun deleteCharacter(characterId: String) {
        if (characterId.isBlank()) return
        val character = dao.getCharacter(characterId)
        dao.deleteCharacter(characterId)
        val pathsToDelete = buildSet {
            if (character != null) {
                if (character.voiceReferencePath.startsWith("/")) add(character.voiceReferencePath)
                if (character.referenceImageUrl.startsWith("/")) add(character.referenceImageUrl)
            }
        }
        if (pathsToDelete.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                pathsToDelete.forEach { path -> runCatching { File(path).delete() } }
            }
        }
    }

    suspend fun updateCharacterOutfitState(
        projectId: String,
        characterId: String,
        outfitState: String
    ): CharacterAsset? {
        val character = dao.getCharacters(projectId)
            .firstOrNull { it.id == characterId }
            ?.toDomain()
            ?: return null
        val updated = character.copy(outfitState = outfitState.trim())
        dao.upsertCharacter(updated.toEntity())
        return updated
    }

    suspend fun bindCharacterVoiceReference(
        projectId: String,
        characterId: String,
        localAudioFile: File
    ): Result<CharacterAsset> = runSuspendCatching {
        val sourceValid = withContext(Dispatchers.IO) {
            localAudioFile.exists() && localAudioFile.isFile && localAudioFile.length() > 0L
        }
        require(sourceValid) { "参考干声音频文件不存在或为空" }

        val character = dao.getCharacters(projectId)
            .firstOrNull { it.id == characterId }
            ?.toDomain()
            ?: error("未找到角色")

        val ext = localAudioFile.extension.lowercase().ifBlank { "wav" }
        val destFile = withContext(Dispatchers.IO) {
            if (!audioDir.exists()) audioDir.mkdirs()
            val target = File(audioDir, "voice_ref_${characterId}.$ext")
            if (localAudioFile.canonicalFile != target.canonicalFile) {
                localAudioFile.copyTo(target, overwrite = true)
            }
            target
        }

        val mime = when (ext) {
            "wav" -> "audio/wav"
            "mp3" -> "audio/mpeg"
            "m4a", "mp4", "aac" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "flac" -> "audio/flac"
            else -> "audio/wav"
        }

        var voiceReferenceUrl = ""
        val hostCfg = configStore.getImageHostConfig()
        val uploader = imageHostUploader
        if (isImageHostReady(hostCfg) && uploader != null) {
            voiceReferenceUrl = runSuspendCatching {
                uploader.uploadFile(hostCfg, destFile, mime)
            }.getOrDefault("")
        }

        val latestCharacter = dao.getCharacters(projectId)
            .firstOrNull { it.id == characterId }
            ?.toDomain()
            ?: character
        val updated = latestCharacter.copy(
            voiceReferencePath = destFile.absolutePath,
            voiceReferenceUrl = voiceReferenceUrl
        )
        dao.upsertCharacter(updated.toEntity())
        updated
    }

    suspend fun saveScene(scene: SceneAsset) {
        dao.upsertScene(scene.toEntity())
    }

    suspend fun deleteScene(sceneId: String) {
        if (sceneId.isBlank()) return
        val scene = dao.getScene(sceneId)
        dao.deleteSceneCascade(sceneId)
        val localPath = scene?.localImagePath.orEmpty()
        if (localPath.isNotBlank()) {
            withContext(Dispatchers.IO) {
                runCatching { File(localPath).delete() }
            }
        }
    }

    suspend fun saveShot(shot: StoryboardShot) {
        dao.upsertShot(shot.copy(updatedAt = System.currentTimeMillis()).toEntity())
    }

    suspend fun updateShotSfxAndTransition(
        shotId: String,
        sfxCue: String,
        transitionType: String
    ): StoryboardShot? {
        val shot = dao.getShot(shotId)?.toDomain() ?: return null
        val updated = shot.copy(
            sfxCue = sfxCue.trim(),
            transitionType = transitionType.trim().ifBlank { "cut" },
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(updated.toEntity())
        return updated
    }

    suspend fun updateShotTimeline(
        shotId: String,
        trimStartMs: Long,
        trimEndMs: Long,
        audioOffsetMs: Long
    ): StoryboardShot? {
        val shot = dao.getShot(shotId)?.toDomain() ?: return null
        val safeStart = trimStartMs.coerceAtLeast(0L)
        val safeEnd = if (trimEndMs > 0L) trimEndMs.coerceAtLeast(safeStart + 200L) else 0L
        val safeOffset = audioOffsetMs.coerceIn(-1000L, 1000L)
        val updated = shot.copy(
            trimStartMs = safeStart,
            trimEndMs = safeEnd,
            audioOffsetMs = safeOffset,
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(updated.toEntity())
        return updated
    }

    suspend fun updateShotLastFrame(
        shotId: String,
        lastFrameUrl: String
    ): StoryboardShot? {
        val shot = dao.getShot(shotId)?.toDomain() ?: return null
        val updated = shot.copy(
            lastFrameUrl = lastFrameUrl.trim(),
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(updated.toEntity())
        return updated
    }

    suspend fun updateEpisodeSubtitleStyle(
        episodeId: String,
        subtitleStyleId: String
    ): Episode? {
        val ep = dao.getEpisode(episodeId)?.toDomain() ?: return null
        val preset = SubtitleStylePreset.fromId(subtitleStyleId)
        val updated = ep.copy(subtitleStyleId = preset.id)
        dao.upsertEpisode(updated.toEntity())
        return updated
    }

    suspend fun reorderShot(episodeId: String, shotId: String, moveUp: Boolean): Boolean {
        val shots = dao.getEpisodeShots(episodeId).sortedBy { it.shotIndex }
        val idx = shots.indexOfFirst { it.id == shotId }
        if (idx < 0) return false
        val targetIdx = if (moveUp) idx - 1 else idx + 1
        if (targetIdx !in shots.indices) return false
        val current = shots[idx]
        val target = shots[targetIdx]
        val now = System.currentTimeMillis()
        val updatedCurrent = current.copy(shotIndex = target.shotIndex, updatedAt = now)
        val updatedTarget = target.copy(shotIndex = current.shotIndex, updatedAt = now)
        dao.upsertShots(listOf(updatedCurrent, updatedTarget))
        return true
    }

    suspend fun deleteShot(shotId: String) {
        if (shotId.isBlank()) return
        val shot = dao.getShot(shotId)
        val takes = dao.getShotTakes(shotId)
        val pathsToDelete = buildSet {
            if (shot != null) {
                listOf(shot.localVideoPath, shot.keyframeLocalPath, shot.localAudioPath, shot.lipSyncedVideoPath)
                    .filter { it.isNotBlank() }
                    .forEach { add(it) }
            }
            takes.forEach { take ->
                if (take.localVideoPath.isNotBlank()) add(take.localVideoPath)
            }
        }

        dao.deleteShotCascade(shotId)

        if (pathsToDelete.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                pathsToDelete.forEach { path -> runCatching { File(path).delete() } }
            }
            _readyVideoUris.update { it - pathsToDelete }
        }
    }

    suspend fun selectShotTake(shotId: String, take: ShotTake) {
        val shot = dao.getShot(shotId)?.toDomain() ?: return
        val updatedShot = shot.copy(
            localVideoPath = take.localVideoPath,
            remoteVideoUrl = take.remoteVideoUrl,
            providerId = take.providerId,
            modelName = take.modelName,
            status = ShotStatus.COMPLETED,
            progressPercent = 100,
            updatedAt = System.currentTimeMillis()
        )
        dao.selectShotTakeAtomic(shotId, take.id, updatedShot.toEntity())
    }

    suspend fun generateScriptAndStoryboard(
        projectId: String,
        premise: String,
        episodeCount: Int,
        shotsPerEpisode: Int
    ): ScriptGenerationOutput {
        val project = dao.getProject(projectId)?.toDomain()
            ?: error("项目不存在")
        val safeEpCount = episodeCount.coerceAtLeast(1)
        val safeShotsPerEp = shotsPerEpisode.coerceAtLeast(1)
        val chars = dao.getCharacters(projectId).map { it.toDomain() }
        val existingScenes = dao.getScenes(projectId).map { it.toDomain() }
        val existingEpisodes = dao.getProjectEpisodes(projectId).map { it.toDomain() }
        val memorySummary = PromptCompiler.buildStoryMemorySummary(existingEpisodes)
        val llmCfg = configStore.getLlmConfig()
        val rawResult = scriptGenerator.generateEpisodesAndShots(
            projectId = projectId,
            title = project.title,
            genre = project.genre,
            premise = premise.ifBlank { project.logline },
            characters = chars,
            episodeCount = safeEpCount,
            shotsPerEpisode = safeShotsPerEp,
            defaultProviderId = project.defaultProviderId,
            llmConfig = llmCfg,
            storyMemorySummary = memorySummary
        )

        val charNameToId = mutableMapOf<String, String>()
        chars.forEach { existing ->
            val key = existing.name.trim().lowercase()
            if (key.isNotBlank()) {
                charNameToId.putIfAbsent(key, existing.id)
            }
        }
        val charIdRemap = mutableMapOf<String, String>()
        val newCharactersToInsert = mutableListOf<CharacterAsset>()
        rawResult.characters.forEach { genChar ->
            val key = genChar.name.trim().lowercase()
            if (key.isBlank()) return@forEach
            val existingId = charNameToId[key]
            if (existingId != null) {
                if (genChar.id != existingId) {
                    charIdRemap[genChar.id] = existingId
                }
            } else {
                val normalizedChar = if (genChar.projectId == projectId) genChar else genChar.copy(projectId = projectId)
                charNameToId[key] = normalizedChar.id
                newCharactersToInsert.add(normalizedChar)
            }
        }

        val sceneNameToId = mutableMapOf<String, String>()
        existingScenes.forEach { existing ->
            val key = existing.name.trim().lowercase()
            if (key.isNotBlank()) {
                sceneNameToId.putIfAbsent(key, existing.id)
            }
        }
        val sceneIdRemap = mutableMapOf<String, String>()
        val newScenesToInsert = mutableListOf<SceneAsset>()
        rawResult.scenes.forEach { genScene ->
            val key = genScene.name.trim().lowercase()
            if (key.isBlank()) return@forEach
            val existingId = sceneNameToId[key]
            if (existingId != null) {
                if (genScene.id != existingId) {
                    sceneIdRemap[genScene.id] = existingId
                }
            } else {
                val normalizedScene = if (genScene.projectId == projectId) genScene else genScene.copy(projectId = projectId)
                sceneNameToId[key] = normalizedScene.id
                newScenesToInsert.add(normalizedScene)
            }
        }

        val normalizedShots = if (charIdRemap.isEmpty() && sceneIdRemap.isEmpty()) {
            rawResult.shots
        } else {
            rawResult.shots.map { shot ->
                val remappedCharIds = shot.characterIds
                    .map { cid -> charIdRemap[cid] ?: cid }
                    .distinct()
                val remappedSceneId = if (shot.sceneId.isNotBlank()) {
                    sceneIdRemap[shot.sceneId] ?: shot.sceneId
                } else {
                    shot.sceneId
                }
                shot.copy(
                    characterIds = remappedCharIds,
                    sceneId = remappedSceneId
                )
            }
        }

        val maxExistingNumber = existingEpisodes.maxOfOrNull { it.episodeNumber } ?: 0
        val normalizedEpisodes = if (maxExistingNumber > 0 && rawResult.episodes.any { it.episodeNumber <= maxExistingNumber }) {
            rawResult.episodes.sortedBy { it.episodeNumber }.mapIndexed { idx, ep ->
                ep.copy(
                    episodeNumber = maxExistingNumber + idx + 1,
                    storyMemorySummary = memorySummary
                )
            }
        } else {
            rawResult.episodes.map { it.copy(storyMemorySummary = memorySummary) }
        }

        if (newCharactersToInsert.isNotEmpty()) {
            dao.upsertCharacters(newCharactersToInsert.map { it.toEntity() })
        }
        if (newScenesToInsert.isNotEmpty()) {
            newScenesToInsert.forEach { dao.upsertScene(it.toEntity()) }
        }
        dao.saveGeneratedScriptAtomic(
            episodes = normalizedEpisodes.map { it.toEntity() },
            shots = normalizedShots.map { it.toEntity() },
            project = project.copy(updatedAt = System.currentTimeMillis()).toEntity()
        )
        return rawResult.copy(episodes = normalizedEpisodes, shots = normalizedShots)
    }

    suspend fun generateNextEpisode(projectId: String): Result<Episode> = runSuspendCatching {
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val previousEpisodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        val characters = dao.getCharacters(projectId).map { it.toDomain() }
        val scenes = dao.getScenes(projectId).map { it.toDomain() }
        val previousLastShot = previousEpisodes.lastOrNull()?.let { lastEp ->
            dao.getEpisodeShots(lastEp.id)
                .map { it.toDomain() }
                .maxByOrNull { it.shotIndex }
        }
        val llmCfg = configStore.getLlmConfig()
        val continuation = scriptGenerator.generateNextEpisodeContinuation(
            config = llmCfg,
            project = project,
            previousEpisodes = previousEpisodes,
            characters = characters,
            scenes = scenes,
            previousLastShot = previousLastShot
        )
        val maxExistingNumber = previousEpisodes.maxOfOrNull { it.episodeNumber } ?: 0
        val rawEpisodes = listOf(continuation.episode)
        require(rawEpisodes.isNotEmpty()) { "续写失败：未生成新剧集" }
        val normalizedEpisodes = rawEpisodes.mapIndexed { idx, ep ->
            val epNumber = if (ep.episodeNumber <= maxExistingNumber) {
                maxExistingNumber + idx + 1
            } else {
                ep.episodeNumber
            }
            ep.copy(
                projectId = projectId,
                episodeNumber = epNumber
            )
        }
        val primaryNewEpisode = normalizedEpisodes.first()
        val validEpisodeIds = normalizedEpisodes.map { it.id }.toSet()
        val normalizedShots = continuation.shots.mapIndexed { idx, shot ->
            shot.copy(
                projectId = projectId,
                episodeId = if (shot.episodeId in validEpisodeIds) shot.episodeId else primaryNewEpisode.id,
                shotIndex = if (shot.shotIndex > 0) shot.shotIndex else idx + 1
            )
        }
        dao.saveGeneratedScriptAtomic(
            episodes = normalizedEpisodes.map { it.toEntity() },
            shots = normalizedShots.map { it.toEntity() },
            project = project.copy(updatedAt = System.currentTimeMillis()).toEntity()
        )
        primaryNewEpisode
    }

    suspend fun importNovelAndSplitEpisodes(
        projectId: String,
        novelText: String,
        targetEpisodeCount: Int = 3
    ): Result<List<Episode>> = runSuspendCatching {
        val cleanNovel = novelText.trim()
        require(cleanNovel.isNotEmpty()) { "小说文本不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val existingEpisodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        val existingChars = dao.getCharacters(projectId).map { it.toDomain() }
        val existingScenes = dao.getScenes(projectId).map { it.toDomain() }
        val startEpisodeNumber = (existingEpisodes.maxOfOrNull { it.episodeNumber } ?: 0) + 1
        val safeTargetCount = targetEpisodeCount.coerceAtLeast(1)

        val llmCfg = configStore.getLlmConfig()
        val generatedResults = scriptGenerator.splitNovelIntoEpisodes(
            config = llmCfg,
            project = project,
            novelText = cleanNovel,
            targetEpisodeCount = safeTargetCount,
            characters = existingChars,
            scenes = existingScenes
        )
        require(generatedResults.isNotEmpty()) { "小说拆解失败：未生成任何剧集" }

        val charNameToId = mutableMapOf<String, String>()
        existingChars.forEach { existing ->
            val key = existing.name.trim().lowercase()
            if (key.isNotBlank()) {
                charNameToId.putIfAbsent(key, existing.id)
            }
        }
        val charIdRemap = mutableMapOf<String, String>()
        val newCharactersToInsert = mutableListOf<CharacterAsset>()
        generatedResults.flatMap { it.characters }.forEach { genChar ->
            val key = genChar.name.trim().lowercase()
            if (key.isBlank()) return@forEach
            val existingId = charNameToId[key]
            if (existingId != null) {
                if (genChar.id != existingId) {
                    charIdRemap[genChar.id] = existingId
                }
            } else {
                val normalizedChar = if (genChar.projectId == projectId) genChar else genChar.copy(projectId = projectId)
                charNameToId[key] = normalizedChar.id
                newCharactersToInsert.add(normalizedChar)
            }
        }

        val sceneNameToId = mutableMapOf<String, String>()
        existingScenes.forEach { existing ->
            val key = existing.name.trim().lowercase()
            if (key.isNotBlank()) {
                sceneNameToId.putIfAbsent(key, existing.id)
            }
        }
        val sceneIdRemap = mutableMapOf<String, String>()
        val newScenesToInsert = mutableListOf<SceneAsset>()
        generatedResults.flatMap { it.scenes }.forEach { genScene ->
            val key = genScene.name.trim().lowercase()
            if (key.isBlank()) return@forEach
            val existingId = sceneNameToId[key]
            if (existingId != null) {
                if (genScene.id != existingId) {
                    sceneIdRemap[genScene.id] = existingId
                }
            } else {
                val normalizedScene = if (genScene.projectId == projectId) genScene else genScene.copy(projectId = projectId)
                sceneNameToId[key] = normalizedScene.id
                newScenesToInsert.add(normalizedScene)
            }
        }

        val normalizedEpisodes = mutableListOf<Episode>()
        val normalizedShots = mutableListOf<StoryboardShot>()
        generatedResults.forEachIndexed { idx, res ->
            val epNumber = startEpisodeNumber + idx
            val normalizedEp = res.episode.copy(
                projectId = projectId,
                episodeNumber = epNumber,
                storyMemorySummary = res.storyMemorySummary.ifBlank { res.episode.storyMemorySummary }
            )
            normalizedEpisodes.add(normalizedEp)
            res.shots.forEachIndexed { shotIdx, shot ->
                val remappedCharIds = shot.characterIds
                    .map { cid -> charIdRemap[cid] ?: cid }
                    .distinct()
                val remappedSceneId = if (shot.sceneId.isNotBlank()) {
                    sceneIdRemap[shot.sceneId] ?: shot.sceneId
                } else {
                    shot.sceneId
                }
                normalizedShots.add(
                    shot.copy(
                        projectId = projectId,
                        episodeId = normalizedEp.id,
                        shotIndex = if (shot.shotIndex > 0) shot.shotIndex else shotIdx + 1,
                        characterIds = remappedCharIds,
                        sceneId = remappedSceneId
                    )
                )
            }
        }

        if (newCharactersToInsert.isNotEmpty()) {
            dao.upsertCharacters(newCharactersToInsert.map { it.toEntity() })
        }
        if (newScenesToInsert.isNotEmpty()) {
            newScenesToInsert.forEach { dao.upsertScene(it.toEntity()) }
        }
        dao.saveGeneratedScriptAtomic(
            episodes = normalizedEpisodes.map { it.toEntity() },
            shots = normalizedShots.map { it.toEntity() },
            project = project.copy(updatedAt = System.currentTimeMillis()).toEntity()
        )
        normalizedEpisodes
    }

    suspend fun generateCharacterPortrait(characterId: String): Result<CharacterAsset> = runSuspendCatching {
        require(characterId.isNotBlank()) { "角色 ID 不能为空" }
        withContext(Dispatchers.IO) {
            val svc = imageService ?: error("文生图服务未初始化")
            val character = dao.getCharacter(characterId)?.toDomain() ?: error("未找到角色")
            val project = dao.getProject(character.projectId)?.toDomain() ?: error("项目不存在")
            val imgCfg = configStore.getImageConfig()
            val res = svc.generateCharacterPortrait(
                config = imgCfg,
                character = character,
                project = project,
                outputFileName = "char_${character.id}_${System.currentTimeMillis()}"
            )
            var publicUrl = res.remoteUrl
            if (publicUrl.isBlank()) {
                val hostCfg = configStore.getImageHostConfig()
                val uploader = imageHostUploader
                if (isImageHostReady(hostCfg) && uploader != null) {
                    publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, res.localFile) }.getOrDefault("")
                }
            }
            val resolvedRefUrl = publicUrl.ifBlank { res.localFile.absolutePath }
            val latestCharacter = dao.getCharacters(project.id)
                .firstOrNull { it.id == characterId }
                ?.toDomain()
                ?: character
            val updated = latestCharacter.copy(referenceImageUrl = resolvedRefUrl)
            dao.upsertCharacter(updated.toEntity())
            updated
        }
    }

    suspend fun generateSceneConceptArt(sceneId: String): Result<SceneAsset> = runSuspendCatching {
        withContext(Dispatchers.IO) {
            val svc = imageService ?: error("文生图服务未初始化")
            val scene = dao.getScene(sceneId)?.toDomain() ?: error("未找到场景")
            val project = dao.getProject(scene.projectId)?.toDomain() ?: error("项目不存在")
            val imgCfg = configStore.getImageConfig()
            val res = svc.generateSceneConceptArt(
                config = imgCfg,
                scene = scene,
                project = project,
                outputFileName = "scene_${scene.id}_${System.currentTimeMillis()}"
            )
            var publicUrl = res.remoteUrl
            if (publicUrl.isBlank()) {
                val hostCfg = configStore.getImageHostConfig()
                val uploader = imageHostUploader
                if (isImageHostReady(hostCfg) && uploader != null) {
                    publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, res.localFile) }.getOrDefault("")
                }
            }
            val latestScene = dao.getScene(sceneId)?.toDomain() ?: scene
            val updated = latestScene.copy(
                localImagePath = res.localFile.absolutePath,
                referenceImageUrl = publicUrl.ifBlank { latestScene.referenceImageUrl }
            )
            dao.upsertScene(updated.toEntity())
            updated
        }
    }

    suspend fun generateAllProjectCharacterPortraitsAndScenes(
        projectId: String,
        onProgress: (String) -> Unit = {}
    ): Result<Pair<Int, Int>> = runSuspendCatching {
        dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val missingCharacters = dao.getCharacters(projectId)
            .map { it.toDomain() }
            .filter { it.referenceImageUrl.isBlank() }
        val missingScenes = dao.getScenes(projectId)
            .map { it.toDomain() }
            .filter { it.referenceImageUrl.isBlank() && it.localImagePath.isBlank() }

        val total = missingCharacters.size + missingScenes.size
        if (total == 0) {
            onProgress("所有角色定妆与场景概念图已就绪")
            return@runSuspendCatching 0 to 0
        }

        var completedSteps = 0
        var charSuccessCount = 0
        var sceneSuccessCount = 0

        for (character in missingCharacters) {
            currentCoroutineContext().ensureActive()
            completedSteps++
            val label = character.name.trim().ifBlank { character.id }
            onProgress("正在生成角色定妆（$completedSteps/$total）：$label")
            val res = generateCharacterPortrait(character.id)
            if (res.isSuccess) {
                charSuccessCount++
            }
        }

        for (scene in missingScenes) {
            currentCoroutineContext().ensureActive()
            completedSteps++
            val label = scene.name.trim().ifBlank { scene.id }
            onProgress("正在生成场景概念（$completedSteps/$total）：$label")
            val res = generateSceneConceptArt(scene.id)
            if (res.isSuccess) {
                sceneSuccessCount++
            }
        }

        charSuccessCount to sceneSuccessCount
    }

    suspend fun auditionCharacterVoice(
        characterId: String,
        sampleLine: String = ""
    ): Result<File> = runSuspendCatching {
        require(characterId.isNotBlank()) { "角色 ID 不能为空" }
        val character = dao.getCharacter(characterId)?.toDomain() ?: error("未找到角色")
        val line = sampleLine.trim().ifBlank {
            "我是${character.name.ifBlank { "主角" }}，这一局，该由我来改写规则了。"
        }
        val ttsCfg = configStore.getTtsConfig()
        val voiceId = character.voiceId.takeIf { it.isNotBlank() } ?: ttsCfg.defaultVoiceId
        val outputBaseName = "audition_${character.id}_${System.currentTimeMillis()}"

        val audioFile = if (cloudTtsService != null) {
            cloudTtsService.synthesizeDialogue(
                config = ttsCfg,
                text = line,
                voiceId = voiceId,
                outputBaseName = outputBaseName,
                referenceAudioPath = character.voiceReferencePath,
                referenceAudioUrl = character.voiceReferenceUrl
            ).audioFile
        } else {
            synthesizeLocalAuditionWav(line, outputBaseName)
        }

        val valid = withContext(Dispatchers.IO) {
            audioFile.exists() && audioFile.isFile && audioFile.length() > 0L
        }
        require(valid) { "角色声纹试听音频生成失败：文件不存在或为空" }
        audioFile
    }

    suspend fun generateShotKeyframe(shotId: String): Result<StoryboardShot> = runSuspendCatching {
        val svc = imageService ?: error("文生图服务未初始化")
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
        val project = dao.getProject(shot.projectId)?.toDomain() ?: error("项目不存在")
        val chars = dao.getCharacters(project.id).map { it.toDomain() }
        val scene = shot.sceneId.takeIf { it.isNotBlank() }?.let { dao.getScene(it)?.toDomain() }
        val imgCfg = configStore.getImageConfig()
        val prompt = PromptCompiler.compileKeyframePrompt(project, shot, chars, scene)
        val refUrls = buildList {
            chars.filter { it.id in shot.characterIds && it.referenceImageUrl.isNotBlank() }
                .forEach { add(it.referenceImageUrl) }
            scene?.referenceImageUrl?.takeIf { it.isNotBlank() }?.let { add(it) }
        }.distinct()
        val generated = svc.generateKeyframe(
            config = imgCfg,
            prompt = prompt,
            shotLabel = "镜#${shot.shotIndex} · ${shot.scale.label}",
            outputName = "kf_${shot.id}_${System.currentTimeMillis()}",
            accentColor = project.coverColorStart,
            secondaryColor = project.coverColorEnd,
            referenceImageUrls = refUrls
        )
        var publicUrl = generated.remoteUrl
        if (publicUrl.isBlank()) {
            val hostCfg = configStore.getImageHostConfig()
            val uploader = imageHostUploader
            if (isImageHostReady(hostCfg) && uploader != null) {
                publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, generated.localFile) }.getOrDefault("")
            }
        }
        val latestShot = dao.getShot(shotId)?.toDomain() ?: shot
        val updated = latestShot.copy(
            keyframeLocalPath = generated.localFile.absolutePath,
            firstFrameUrl = publicUrl.ifBlank { latestShot.firstFrameUrl },
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(updated.toEntity())
        updated
    }

    suspend fun extractPreviousTailFrameToShot(shotId: String): Result<StoryboardShot> = runSuspendCatching {
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
        val episodeShots = dao.getEpisodeShots(shot.episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        val (prevShot, prevVideoFile) = withContext(Dispatchers.IO) {
            episodeShots
                .filter { it.shotIndex < shot.shotIndex }
                .mapNotNull { candidate ->
                    resolveShotVideoFile(candidate)?.let { candidate to it }
                }
                .lastOrNull()
        } ?: error("前序分镜尚未生成可用视频，无法抽取尾帧")

        val extracted = withContext(Dispatchers.IO) {
            if (!keyframesDir.exists()) keyframesDir.mkdirs()
            val tailFile = File(keyframesDir, "tail_${prevShot.id}_to_${shot.id}_${System.currentTimeMillis()}.jpg")
            FrameExtractorHelper.extractLastFrame(prevVideoFile, tailFile)
        } ?: error("尾帧提取失败")

        var publicUrl = ""
        val hostCfg = configStore.getImageHostConfig()
        val uploader = imageHostUploader
        if (isImageHostReady(hostCfg) && uploader != null) {
            publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, extracted) }.getOrDefault("")
        }
        val latestShot = dao.getShot(shotId)?.toDomain() ?: shot
        val updated = latestShot.copy(
            keyframeLocalPath = extracted.absolutePath,
            firstFrameUrl = publicUrl.ifBlank { latestShot.firstFrameUrl },
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(updated.toEntity())
        updated
    }

    suspend fun generateShotAudio(shotId: String): Result<StoryboardShot> = runSuspendCatching {
        val tts = cloudTtsService ?: error("配音服务未初始化")
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
        require(shot.dialogue.isNotBlank()) { "当前分镜没有台词，无法生成配音" }
        val chars = dao.getCharacters(shot.projectId).map { it.toDomain() }
        val speaker = shot.characterIds
            .firstNotNullOfOrNull { cid -> chars.firstOrNull { it.id == cid } }
            ?: chars.firstOrNull()
        val ttsCfg = configStore.getTtsConfig()
        val voiceId = speaker?.voiceId?.takeIf { it.isNotBlank() } ?: ttsCfg.defaultVoiceId
        val result = tts.synthesizeDialogue(
            config = ttsCfg,
            text = shot.dialogue,
            voiceId = voiceId,
            outputBaseName = "tts_${shot.id}_${System.currentTimeMillis()}",
            referenceAudioPath = speaker?.voiceReferencePath.orEmpty(),
            referenceAudioUrl = speaker?.voiceReferenceUrl.orEmpty()
        )
        val latestShot = dao.getShot(shotId)?.toDomain() ?: shot
        val updated = latestShot.copy(
            localAudioPath = result.audioFile.absolutePath,
            audioDurationMs = result.durationMs,
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(updated.toEntity())
        updated
    }

    suspend fun uploadLocalImageToHost(imageFile: File): Result<String> = runSuspendCatching {
        val uploader = imageHostUploader ?: error("图床上传服务未初始化")
        val fileValid = withContext(Dispatchers.IO) {
            imageFile.exists() && imageFile.isFile && imageFile.length() > 0L
        }
        require(fileValid) { "本地图片文件不存在或为空" }
        val hostCfg = configStore.getImageHostConfig()
        require(isImageHostReady(hostCfg)) { "请先在「模型与我」中配置图床上传 URL 或切换至免配置免费图床" }
        uploader.uploadImage(hostCfg, imageFile)
    }

    suspend fun applyLipSyncToShot(shotId: String, audioPublicUrl: String = ""): Result<StoryboardShot> = runSuspendCatching {
        val svc = lipSyncService ?: error("对口型服务未初始化")
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
        require(shot.remoteVideoUrl.isNotBlank()) { "请先使用云端视频模型生成带公网地址的视频" }
        var resolvedAudioUrl = audioPublicUrl.trim()
        if (resolvedAudioUrl.isBlank() && shot.localAudioPath.isNotBlank()) {
            val audioFile = File(shot.localAudioPath)
            val hasAudio = withContext(Dispatchers.IO) { audioFile.exists() && audioFile.length() > 0L }
            val uploader = imageHostUploader
            if (hasAudio && uploader != null) {
                val hostCfg = configStore.getImageHostConfig()
                if (isImageHostReady(hostCfg)) {
                    resolvedAudioUrl = uploader.uploadFile(
                        config = hostCfg,
                        file = audioFile,
                        mimeType = if (shot.localAudioPath.endsWith(".wav", true)) "audio/wav" else "audio/mpeg"
                    )
                }
            }
        }
        require(resolvedAudioUrl.isNotBlank()) { "请先配置图床/文件上传网关，将本地配音上传为公网音频 URL" }
        val cfg = configStore.getLipSyncConfig()
        val syncedFile = svc.applyLipSync(
            config = cfg,
            videoUrl = shot.remoteVideoUrl,
            audioUrl = resolvedAudioUrl,
            shotId = shot.id
        )
        val syncedValid = withContext(Dispatchers.IO) { syncedFile.exists() && syncedFile.length() > 0L }
        require(syncedValid) { "对口型生成的视频文件无效" }
        val latestShot = dao.getShot(shotId)?.toDomain() ?: shot
        val updated = latestShot.copy(
            lipSyncedVideoPath = syncedFile.absolutePath,
            localVideoPath = syncedFile.absolutePath,
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(updated.toEntity())
        updated
    }

    suspend fun generateBuiltInBgm(episodeId: String, preset: BgmMoodPreset): Result<File> =
        runSuspendCatching {
            withContext(Dispatchers.IO) {
                val shots = dao.getEpisodeShots(episodeId)
                val totalDurationMs = shots.sumOf { shot ->
                    shot.audioDurationMs.takeIf { it > 0L }
                        ?: (shot.durationSeconds.coerceAtLeast(1) * 1000L)
                }
                val targetDurationMs = totalDurationMs.coerceAtLeast(10_000L)
                if (!exportsDir.exists()) exportsDir.mkdirs()
                val outFile = File(exportsDir, "bgm_${episodeId}_${preset.id}.wav")
                BuiltInBgmSynthesizer.generatePresetWav(preset, targetDurationMs, outFile)
            }
        }

    suspend fun estimateEpisodeProductionCost(
        episodeId: String,
        enableAutoLipSync: Boolean = true
    ): ProductionCostEstimate {
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        val activeProviderId = configStore.activeProviderIdFlow.first()
        val resolvedProviderId = if (activeProviderId != VideoProviderType.LOCAL_DEMO.id) {
            activeProviderId
        } else {
            shots.firstOrNull { it.providerId.isNotBlank() }?.providerId ?: activeProviderId
        }
        val videoProvider = VideoProviderType.entries.firstOrNull { it.id == resolvedProviderId }
            ?: VideoProviderType.LOCAL_DEMO
        val imgCfg = configStore.getImageConfig()
        val ttsCfg = configStore.getTtsConfig()
        val lipSyncCfg = configStore.getLipSyncConfig()
        return ProductionCostEstimator.estimateEpisode(
            shots = shots,
            videoProvider = videoProvider,
            imageProvider = imgCfg.providerType,
            ttsProvider = ttsCfg.providerType,
            lipSyncProvider = lipSyncCfg.providerType,
            includeLipSync = enableAutoLipSync
        )
    }

    suspend fun exportProjectBackupJson(
        projectId: String,
        outputDir: File? = null
    ): Result<ProjectBackupSummary> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val characters = dao.getCharacters(projectId).map { it.toDomain() }
        val scenes = dao.getScenes(projectId).map { it.toDomain() }
        val episodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        val shots = dao.getProjectShots(projectId)
            .map { it.toDomain() }
            .sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex })
        val takes = dao.getProjectTakes(projectId).map { it.toDomain() }
        val targetDir = outputDir ?: File(exportsDir, "backups")
        withContext(Dispatchers.IO) {
            ProjectBackupManager.exportProjectBackup(
                project = project,
                characters = characters,
                scenes = scenes,
                episodes = episodes,
                shots = shots,
                takes = takes,
                outputDir = targetDir
            )
        }
    }

    suspend fun importProjectBackupJson(backupFile: File): Result<DramaProject> = runSuspendCatching {
        val remapped = withContext(Dispatchers.IO) {
            ProjectBackupManager.importProjectBackup(backupFile)
        }
        try {
            dao.upsertProject(remapped.project.toEntity())
            if (remapped.characters.isNotEmpty()) {
                dao.upsertCharacters(remapped.characters.map { it.toEntity() })
            }
            remapped.scenes.forEach { dao.upsertScene(it.toEntity()) }
            if (remapped.episodes.isNotEmpty()) {
                dao.upsertEpisodes(remapped.episodes.map { it.toEntity() })
            }
            if (remapped.shots.isNotEmpty()) {
                dao.upsertShots(remapped.shots.map { it.toEntity() })
            }
            remapped.takes.forEach { dao.upsertShotTake(it.toEntity()) }
            remapped.project
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                runCatching { dao.deleteProjectCascadeAll(remapped.project.id, emptyList()) }
            }
            throw t
        }
    }

    suspend fun produceEpisodeAuto(
        episodeId: String,
        burnSubtitles: Boolean = true,
        bgmFile: File? = null,
        enableAutoLipSync: Boolean = false,
        onProgress: (AutoProductionProgress) -> Unit = {}
    ): Result<AutoProductionSummary> = runSuspendCatching {
        dao.getEpisode(episodeId) ?: error("剧集不存在")
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        require(shots.isNotEmpty()) { "当前剧集暂无分镜，请先拆解剧本" }
        AutoEpisodeDirector().produceEpisodeEndToEnd(
            shots = shots,
            generateAudio = { id -> generateShotAudio(id) },
            generateKeyframe = { id -> generateShotKeyframe(id) },
            extractPrevTailFrame = { id -> extractPreviousTailFrameToShot(id) },
            generateVideo = { id, force -> generateShotVideo(id, forceNewSubmit = force) },
            assembleEpisode = {
                assembleEpisodeVideo(
                    episodeId = episodeId,
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile
                )
            },
            enableAutoLipSync = enableAutoLipSync,
            applyLipSync = { shotId -> applyLipSyncToShot(shotId) },
            updateShotDuration = { shotId, sec ->
                dao.getShot(shotId)?.let {
                    dao.upsertShot(it.copy(durationSeconds = sec, updatedAt = System.currentTimeMillis()))
                }
            },
            videoQualityChecker = { file ->
                val report = VideoQualityInspector.inspect(file)
                report.passed to report.reason
            },
            onProgress = onProgress
        )
    }

    suspend fun autoProduceAllEpisodes(
        projectId: String,
        burnSubtitles: Boolean = true,
        enableAutoLipSync: Boolean = false,
        onProgress: (AutoProductionProgress) -> Unit = {}
    ): Result<MultiEpisodeProductionReport> = runSuspendCatching {
        dao.getProject(projectId) ?: error("项目不存在")
        val episodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        require(episodes.isNotEmpty()) { "当前项目暂无剧集，请先生成剧本" }
        val episodeById = episodes.associateBy { it.id }

        AutoEpisodeDirector().produceMultipleEpisodesEndToEnd(
            episodeIds = episodes.map { it.id },
            burnSubtitles = burnSubtitles,
            bgmFile = null,
            enableAutoLipSync = enableAutoLipSync,
            loadShots = { epId ->
                dao.getEpisodeShots(epId).map { it.toDomain() }.sortedBy { it.shotIndex }
            },
            generateAudio = { id -> generateShotAudio(id) },
            generateKeyframe = { id -> generateShotKeyframe(id) },
            extractPrevTailFrame = { id -> extractPreviousTailFrameToShot(id) },
            generateVideo = { id -> generateShotVideo(id) },
            applyLipSync = { shotId -> applyLipSyncToShot(shotId) },
            updateShotDuration = { shotId, sec ->
                dao.getShot(shotId)?.let {
                    dao.upsertShot(it.copy(durationSeconds = sec, updatedAt = System.currentTimeMillis()))
                }
            },
            assembleEpisode = { epId, burnSub, bgm, progressCb ->
                assembleEpisodeVideo(
                    episodeId = epId,
                    exportToGallery = true,
                    burnSubtitles = burnSub,
                    bgmFile = bgm,
                    onProgress = progressCb
                )
            },
            videoQualityChecker = { file ->
                val report = VideoQualityInspector.inspect(file)
                report.passed to report.reason
            },
            onProgress = { episodeId, progress ->
                val epLabel = episodeById[episodeId]?.let { "第${it.episodeNumber}集" } ?: episodeId
                onProgress(
                    AutoProductionProgress(
                        stage = "$epLabel · ${progress.stage}",
                        currentStep = progress.currentStep,
                        totalSteps = progress.totalSteps
                    )
                )
            }
        )
    }

    suspend fun generateShotVideo(shotId: String, forceNewSubmit: Boolean = false): Result<StoryboardShot> {
        if (shotId.isBlank()) {
            return Result.failure(IllegalArgumentException("分镜 ID 不能为空"))
        }
        return coordinator.generateShot(shotId, forceNewSubmit)
    }

    suspend fun generateAllShotsInEpisode(episodeId: String): Pair<Int, Int> {
        if (episodeId.isBlank()) return 0 to 0
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }
        var ok = 0
        var fail = 0
        for (shot in shots) {
            currentCoroutineContext().ensureActive()
            val alreadyCompleted = shot.status == ShotStatus.COMPLETED &&
                withContext(Dispatchers.IO) { resolveShotVideoFile(shot) != null }
            if (alreadyCompleted) {
                ok++
                continue
            }
            val res = coordinator.generateShot(shot.id)
            val err = res.exceptionOrNull()
            if (err is CancellationException) throw err
            if (res.isSuccess) ok++ else fail++
        }
        return ok to fail
    }

    suspend fun retryFailedShotsInEpisode(episodeId: String): Result<Int> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        dao.getEpisode(episodeId) ?: error("剧集不存在")
        val failedShots = dao.getEpisodeShots(episodeId)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
            .filter { it.status == ShotStatus.FAILED }
        if (failedShots.isEmpty()) {
            return@runSuspendCatching 0
        }
        var recoveredCount = 0
        for (shot in failedShots) {
            currentCoroutineContext().ensureActive()
            val res = generateShotVideo(shot.id, forceNewSubmit = true)
            val err = res.exceptionOrNull()
            if (err is CancellationException) throw err
            if (res.isSuccess) {
                recoveredCount++
            }
        }
        recoveredCount
    }

    suspend fun assembleEpisodeVideo(
        episodeId: String,
        exportToGallery: Boolean = true,
        burnSubtitles: Boolean = true,
        bgmFile: File? = null,
        bgmVolume: Float = 0.25f,
        includeCliffhangerEndCard: Boolean = false,
        filmColorGrade: FilmColorGrade = FilmColorGrade.NATURAL,
        onProgress: (Int) -> Unit = {}
    ): Result<String> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        val safeBgmVolume = if (bgmVolume.isNaN()) 0.25f else bgmVolume.coerceIn(0f, 1f)
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val project = dao.getProject(episode.projectId)?.toDomain()
        val episodeBadgeText = "${project?.title.orEmpty().ifBlank { "黄果短剧" }} · 第${episode.episodeNumber}集"
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }
            .sortedBy { it.shotIndex }
        val charactersById = dao.getCharacters(episode.projectId)
            .map { it.toDomain() }
            .associateBy { it.id }
        val readyPairs = withContext(Dispatchers.IO) {
            shots.mapNotNull { shot ->
                if (shot.status != ShotStatus.COMPLETED) return@mapNotNull null
                resolveShotVideoFile(shot)?.let { videoFile -> shot to videoFile }
            }
        }
        require(readyPairs.isNotEmpty()) { "当前剧集尚未生成任何可用分镜视频" }

        val outFile = withContext(Dispatchers.IO) {
            if (!exportsDir.exists()) exportsDir.mkdirs()
            File(exportsDir, "episode_${episode.id}_${System.currentTimeMillis()}.mp4")
        }

        try {
            val composer = mediaComposer
            if (composer != null) {
                val segments = withContext(Dispatchers.IO) {
                    readyPairs.map { (shot, videoFile) ->
                        val audioFile = shot.localAudioPath.takeIf { it.isNotBlank() }
                            ?.let(::File)
                            ?.takeIf { it.exists() && it.length() > 0L }
                        val leadChar = shot.characterIds.firstOrNull()?.let { charactersById[it] }
                        ShotRenderSegment(
                            videoFile = videoFile,
                            audioFile = audioFile,
                            dialogue = shot.dialogue,
                            durationMs = shot.audioDurationMs.takeIf { it > 0L }
                                ?: (shot.durationSeconds.coerceAtLeast(1) * 1000L),
                            sfxCue = shot.sfxCue.ifBlank {
                                BuiltInSfxSynthesizer.inferSfxCue(shot.visualPrompt, shot.dialogue).id
                            },
                            transitionType = shot.transitionType.ifBlank { "cut" },
                            trimStartMs = shot.trimStartMs,
                            trimEndMs = shot.trimEndMs,
                            audioOffsetMs = shot.audioOffsetMs,
                            speakerName = leadChar?.name.orEmpty(),
                            speakerColorHex = leadChar?.accentColor ?: 0L
                        )
                    }
                }
                composer.composeEpisode(
                    segments = segments,
                    outputFile = outFile,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = safeBgmVolume,
                    episodeBadgeText = episodeBadgeText,
                    normalizeResolution = true,
                    hookBannerText = episode.hookEnding.trim(),
                    subtitleStyle = SubtitleStylePreset.fromId(episode.subtitleStyleId),
                    respectVerticalSafeArea = true,
                    coldOpenTitleText = if (episode.episodeNumber == 1) project?.title?.trim().orEmpty() else "",
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade,
                    onProgress = onProgress
                )
            } else {
                val clipFiles = readyPairs.map { it.second }
                episodeAssembler.mergeShotsToEpisodeMp4(clipFiles, outFile, onProgress)
            }

            val outputValid = withContext(Dispatchers.IO) { outFile.exists() && outFile.length() > 0L }
            if (!outputValid) {
                error("成片导出失败：输出视频文件为空")
            }
        } catch (t: Throwable) {
            withContext(Dispatchers.IO + NonCancellable) {
                runCatching { if (outFile.exists()) outFile.delete() }
            }
            throw t
        }

        val updatedEp = episode.copy(
            exportedVideoPath = outFile.absolutePath,
            exportedAt = System.currentTimeMillis(),
            burnSubtitles = burnSubtitles
        )
        dao.upsertEpisode(updatedEp.toEntity())
        _readyVideoUris.update { it + outFile.absolutePath }

        if (exportToGallery) {
            runSuspendCatching {
                episodeAssembler.saveToPublicMovies(outFile, "Huangguo_${episode.id}")
            }
        }
        outFile.absolutePath
    }

    suspend fun inspectExportedEpisode(episodeId: String): Result<EpisodeQaReport> =
        runSuspendCatching {
            val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
            val exportedPath = episode.exportedVideoPath.trim()
            require(exportedPath.isNotBlank()) { "当前剧集尚未合成导出成片 MP4" }
            withContext(Dispatchers.IO) {
                VideoQualityInspector.inspectExportedEpisode(File(exportedPath))
            }
        }

    suspend fun diagnoseEpisodePacing(episodeId: String): PacingDiagnosticReport? {
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: return null
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        return DramaPacingDoctor.diagnose(episode, shots)
    }

    suspend fun autoOptimizeEpisodePacing(episodeId: String): Result<PacingDiagnosticReport> =
        runSuspendCatching {
            val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
            val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
            require(shots.isNotEmpty()) { "当前剧集暂无分镜，无法优化节奏" }
            val optimized = DramaPacingDoctor.autoOptimizePacing(episode, shots)
            if (optimized.isNotEmpty()) {
                val now = System.currentTimeMillis()
                dao.upsertShots(optimized.map { it.copy(updatedAt = now).toEntity() })
            }
            DramaPacingDoctor.diagnose(episode, optimized)
        }

    suspend fun generateEpisodeCoverPoster(episodeId: String): Result<File> = runSuspendCatching {
        withContext(Dispatchers.IO) {
            val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
            val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
            val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
            val characters = dao.getCharacters(project.id).map { it.toDomain() }
            val scenes = dao.getScenes(project.id).map { it.toDomain() }
            val backdrop = resolveBestCoverBackdrop(shots, characters, scenes)
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val outputFile = File(exportsDir, "cover_${project.id}_ep${episode.episodeNumber}.png")
            DramaCoverPosterGenerator.generateCoverPoster(
                project = project,
                episode = episode,
                outputFile = outputFile,
                backdropImageFile = backdrop
            )
        }
    }

    suspend fun exportJianyingDraft(episodeId: String, bgmFile: File? = null): Result<String> = runSuspendCatching {
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        val draftDir = withContext(Dispatchers.IO) {
            jianyingExporter.exportDraftBundle(
                project = project,
                episode = episode,
                shots = shots,
                outputDir = File(exportsDir, "jianying"),
                bgmFile = bgmFile
            )
        }
        draftDir.absolutePath
    }

    suspend fun exportJianyingDraftZip(episodeId: String, bgmFile: File? = null): Result<File> =
        runSuspendCatching {
            val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
            val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
            val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
            withContext(Dispatchers.IO) {
                if (!exportsDir.exists()) exportsDir.mkdirs()
                jianyingExporter.exportDraftZip(
                    project = project,
                    episode = episode,
                    shots = shots,
                    outputDir = exportsDir,
                    bgmFile = bgmFile
                )
            }
        }

    suspend fun exportEpisodeSrt(episodeId: String): Result<File> = runSuspendCatching {
        withContext(Dispatchers.IO) {
            val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
            require(shots.isNotEmpty()) { "当前剧集暂无分镜，无法导出字幕" }
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val outFile = File(exportsDir, "Huangguo_${episodeId}.srt")
            SrtSubtitleExporter.exportSrt(
                shots = shots,
                durationResolverMs = { shot ->
                    val fallbackMs = shot.durationSeconds.coerceAtLeast(1) * 1000L
                    val videoFile = resolveShotVideoFile(shot) ?: return@exportSrt fallbackMs
                    runCatching {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(videoFile.absolutePath)
                            retriever
                                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                ?.toLongOrNull()
                                ?.takeIf { it > 0L }
                                ?: fallbackMs
                        } finally {
                            runCatching { retriever.release() }
                        }
                    }.getOrDefault(fallbackMs)
                },
                outputFile = outFile
            )
        }
    }

    suspend fun publishEpisodeToTheater(projectId: String, episodeId: String): Result<TheaterDramaItem> =
        runSuspendCatching {
            val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
            val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
            require(episode.projectId == projectId) { "剧集不属于当前项目" }
            val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }

            val hasExportedVideo = episode.exportedVideoPath.isNotBlank() &&
                withContext(Dispatchers.IO) {
                    File(episode.exportedVideoPath).let { it.exists() && it.length() > 0L }
                }
            val videoPath = if (hasExportedVideo) {
                episode.exportedVideoPath
            } else {
                assembleEpisodeVideo(episodeId, exportToGallery = false, burnSubtitles = episode.burnSubtitles).getOrThrow()
            }

            val providerBadge = VideoProviderType.entries
                .firstOrNull { it.id == project.defaultProviderId }?.shortBadge ?: "AI工作台"
            val dramaId = "user_drama_${project.id}"
            val theaterEpId = "te_user_${episode.id}"
            val existingDrama = dao.getTheaterDrama(dramaId)?.toDomain()
            val existingTheaterEps = dao.getTheaterEpisodesByDrama(dramaId)
            val allProjectEpisodes = dao.getProjectEpisodes(projectId)
            val publishedDistinctCount = (existingTheaterEps.map { it.id } + theaterEpId).distinct().size
            val updatedEpCount = maxOf(
                existingDrama?.updatedEpisodes ?: 0,
                publishedDistinctCount,
                episode.episodeNumber
            )
            val totalEpCount = maxOf(
                existingDrama?.totalEpisodes ?: 0,
                allProjectEpisodes.size,
                updatedEpCount
            )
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

            val existingEp = dao.getTheaterEpisode(theaterEpId)?.toDomain()
            val totalSec = shots.sumOf { it.durationSeconds.coerceAtLeast(1) }.coerceAtLeast(5)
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

            dao.publishEpisodeToTheaterAtomic(
                drama = drama.toEntity(),
                project = project.copy(isPublishedToTheater = true, updatedAt = System.currentTimeMillis()).toEntity(),
                theaterEpisode = theaterEp.toEntity()
            )
            _readyVideoUris.update { it + videoPath }
            drama
        }

    suspend fun toggleFollowDrama(dramaId: String, currentlyFollowed: Boolean) {
        if (dramaId.isBlank()) return
        dao.updateDramaFollow(dramaId, !currentlyFollowed)
    }

    suspend fun toggleLikeEpisode(episode: TheaterEpisodeItem) {
        val lock = theaterEpisodeLocks.computeIfAbsent(episode.id) { Mutex() }
        lock.withLock {
            val latest = dao.getTheaterEpisode(episode.id)?.toDomain() ?: episode
            val nextLiked = !latest.isLiked
            val nextCount = if (nextLiked) latest.likesCount + 1 else (latest.likesCount - 1).coerceAtLeast(0)
            dao.updateEpisodeLike(latest.id, nextLiked, nextCount)
        }
    }

    suspend fun appendDanmaku(episode: TheaterEpisodeItem, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val lock = theaterEpisodeLocks.computeIfAbsent(episode.id) { Mutex() }
        lock.withLock {
            val latest = dao.getTheaterEpisode(episode.id)?.toDomain() ?: episode
            val next = latest.danmakuList + DanmakuComment(
                id = "dm_${UUID.randomUUID().toString().take(6)}",
                text = trimmed,
                timeOffsetMs = 500L,
                colorHex = 0xFFFFB800,
                isHighlight = true
            )
            dao.upsertTheaterEpisode(latest.copy(danmakuList = next).toEntity())
        }
    }

    suspend fun recordWatchHistory(dramaId: String, episodeNumber: Int) {
        if (dramaId.isBlank()) return
        dao.upsertWatchHistory(
            WatchHistoryEntity(dramaId, episodeNumber.coerceAtLeast(1), System.currentTimeMillis())
        )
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

    suspend fun saveImageConfig(config: ImageModelConfig) {
        configStore.saveImageConfig(config)
    }

    suspend fun saveTtsConfig(config: TtsModelConfig) {
        configStore.saveTtsConfig(config)
    }

    suspend fun saveLipSyncConfig(config: LipSyncModelConfig) {
        configStore.saveLipSyncConfig(config)
    }

    suspend fun saveImageHostConfig(config: ImageHostConfig) {
        configStore.saveImageHostConfig(config)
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

    private fun isImageHostReady(hostCfg: ImageHostConfig): Boolean =
        hostCfg.mode == ImageHostMode.LITTERBOX_FREE || hostCfg.uploadUrl.isNotBlank()

    private fun resolveBestCoverBackdrop(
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

    private fun resolveExistingLocalFile(path: String): File? {
        val trimmed = path.trim()
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return null
        }
        val normalized = trimmed.removePrefix("file://")
        return File(normalized).takeIf { it.exists() && it.isFile && it.length() > 0L }
    }

    private fun resolveShotVideoFile(shot: StoryboardShot): File? {
        val lipFile = shot.lipSyncedVideoPath.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.exists() && it.length() > 0L }
        if (lipFile != null) return lipFile
        return shot.localVideoPath.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.exists() && it.length() > 0L }
    }

    private suspend fun synthesizeLocalAuditionWav(
        cleanedText: String,
        outputBaseName: String
    ): File = withContext(Dispatchers.IO) {
        if (!audioDir.exists()) {
            audioDir.mkdirs()
        }
        val safeBaseName = outputBaseName.trim()
            .replace(Regex("[/\\:*?\"<>|]"), "_")
            .ifBlank { "audition_${System.currentTimeMillis()}" }
        val outFile = File(audioDir, "$safeBaseName.wav")
        val durationMs = (cleanedText.length * 260L).coerceIn(1800L, 9000L)
        val sampleRate = 16_000
        val channels = 1
        val bitsPerSample = 16
        val bytesPerSample = bitsPerSample / 8
        val numSamples = ((sampleRate * durationMs) / 1000L).toInt().coerceAtLeast(1)
        val dataSize = numSamples * channels * bytesPerSample
        val byteRate = sampleRate * channels * bytesPerSample
        val blockAlign = channels * bytesPerSample

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        val pcmBytes = ByteArray(dataSize)
        val pcmBuffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        val fadeSamples = min(numSamples / 10, 800).coerceAtLeast(1)
        val baseAmplitude = 180.0
        val freqHz = 220.0

        for (i in 0 until numSamples) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > numSamples - fadeSamples -> (numSamples - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val sample = (sin(2.0 * PI * freqHz * i / sampleRate) * baseAmplitude * env)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            pcmBuffer.putShort(sample)
        }

        FileOutputStream(outFile).use { fos ->
            fos.write(header)
            fos.write(pcmBytes)
        }
        outFile
    }

    private inline fun <T> runSuspendCatching(block: () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    companion object {
        const val LIVE_ACTION_VISUAL_STYLE =
            "真人影视级写实，ARRI 35mm/85mm浅景深，真实皮肤纹理与自然毛孔，高对比戏剧光影，竖屏9:16微短剧构图"
    }
}
