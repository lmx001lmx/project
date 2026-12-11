package com.huangguo.drama.data

import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.CostGovernanceConfig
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
import android.content.Context
import com.huangguo.drama.HuangguoApp
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.ImageHostUploader
import com.huangguo.drama.data.remote.LipSyncService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.ProviderHealthStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.ShotPromptContext
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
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
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.AudioFirstChapterSplitter
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.BuiltInBgmSynthesizer
import com.huangguo.drama.media.BuiltInSfxSynthesizer
import com.huangguo.drama.media.DramaCoverPosterGenerator
import com.huangguo.drama.media.EpisodeMediaComposer
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.FilmColorGrade
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.huangguo.drama.media.FrameExtractorHelper
import com.huangguo.drama.media.GainAndFadeAudioProcessor
import com.huangguo.drama.media.JianyingDraftExporter
import android.media.MediaMetadataRetriever
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import com.huangguo.drama.media.RenderFingerprintCache
import com.huangguo.drama.media.ShotRenderSegment
import com.huangguo.drama.media.StorageSpaceGuard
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
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import android.os.StatFs
import android.util.Base64
import com.huangguo.drama.data.local.ProductionProfilePreset
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.work.BackgroundWorkPolicy
import com.huangguo.drama.work.BatchGenerationScheduler
import kotlinx.serialization.Serializable
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

data class StorageUsageReport(
    val exportedVideosBytes: Long,
    val shotClipsBytes: Long,
    val visualAssetsBytes: Long,
    val audioBytes: Long,
    val tempFilesBytes: Long,
    val totalBytes: Long,
    val fileCount: Int
)

data class ShotTakeRecord(
    val filePath: String,
    val createdAtEpochMs: Long,
    val label: String
)

@Serializable
data class ProjectGlossaryConfig(
    val pronunciationMap: Map<String, String> = emptyMap(),
    val customNegativePrompt: String = "",
    val introVideoPath: String = "",
    val outroVideoPath: String = ""
)

data class ModelCallStats(
    val totalCalls: Int,
    val successCount: Int,
    val failureCount: Int,
    val successRatePercent: Int,
    val avgDurationMs: Long,
    val byCategory: Map<String, Int>
)

data class AudioVideoSyncIssue(
    val shotId: String,
    val shotIndex: Int,
    val videoDurationSec: Int,
    val audioDurationSec: Double,
    val deltaSec: Double
)

data class UnusedProjectAssets(
    val unusedCharacterIds: List<String>,
    val unusedSceneIds: List<String>
)

data class CompiledPromptPreview(
    val positivePrompt: String,
    val negativePrompt: String,
    val estimatedTokens: Int
)

enum class BatchReplaceFieldScope(val label: String) {
    VISUAL_PROMPT("画面提示词"),
    DIALOGUE("对白"),
    NARRATION("旁白"),
    ALL("全部字段")
}

data class BatchReplacePreview(
    val matchedShotCount: Int,
    val skippedLockedShotCount: Int,
    val totalOccurrences: Int,
    val samplePreviews: List<String> = emptyList()
)

@Serializable
data class ProjectStyleControls(
    val moodboardLocalPath: String = "",
    val moodboardUrl: String = "",
    val globalSeed: Long? = null
)

data class DialogueTurn(
    val speakerName: String,
    val speaker: CharacterAsset?,
    val text: String
)

internal class ActualCostLedgerWriter(
    private val ledgerFile: File,
    private val mutex: Mutex,
    private val json: Json
) {
    suspend fun append(entry: ActualCostLedgerEntry) {
        try {
            mutex.withLock {
                withContext(Dispatchers.IO) {
                    ledgerFile.parentFile?.mkdirs()
                    ledgerFile.appendText(
                        json.encodeToString(ActualCostLedgerEntry.serializer(), entry) + "\n",
                        Charsets.UTF_8
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // 账本写入失败不阻断主流程
        }
    }
}

class DramaRepository(
    internal val dao: DramaDao,
    internal val configStore: SecureConfigStore,
    private val adapterRegistry: VideoModelAdapterRegistry,
    private val coordinator: VideoGenerationCoordinator,
    internal val scriptGenerator: LlmScriptGenerator,
    private val synthesizer: LocalDramaVideoSynthesizer,
    private val episodeAssembler: EpisodeVideoAssembler,
    private val theaterCacheDir: File,
    internal val exportsDir: File,
    internal val imageService: ImageGenerationService? = null,
    private val imageHostUploader: ImageHostUploader? = null,
    internal val cloudTtsService: CloudTtsService? = null,
    internal val lipSyncService: LipSyncService? = null,
    internal val mediaComposer: EpisodeMediaComposer? = null,
    private val jianyingExporter: JianyingDraftExporter = JianyingDraftExporter(),
    private val keyframesDir: File = File(exportsDir.parentFile ?: exportsDir, "keyframes"),
    internal val audioDir: File = File(exportsDir.parentFile ?: exportsDir, "audio"),
    private val httpSupport: HttpAdapterSupport = HttpAdapterSupport(
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    ),
    internal val appContext: Context? = null
) {
    internal val shotsDir: File = File(exportsDir.parentFile ?: exportsDir, "shots")
    private val _readyVideoUris = MutableStateFlow<Set<String>>(emptySet())
    val readyVideoUris: StateFlow<Set<String>> = _readyVideoUris
    private val synthesisLocks = ConcurrentHashMap<String, Mutex>()
    private val theaterEpisodeLocks = ConcurrentHashMap<String, Mutex>()
    private val seedMutex = Mutex()
    private val lockedShotsFile: File = File(exportsDir.parentFile ?: exportsDir, "locked_shots.json")
    private val lockedShotsMutex = Mutex()
    private val shotTakesRootDir: File = File(exportsDir.parentFile ?: exportsDir, "shot_takes")
    private val glossaryMutex = Mutex()
    private val costLedgerMutex = Mutex()
    private val lastActiveEpisodesFile: File = File(exportsDir.parentFile ?: exportsDir, "last_active_episodes.json")
    private val lastActiveEpisodesLock = Any()
    internal val sidecarRootDir: File = exportsDir.parentFile ?: exportsDir
    private val projectModelRoutingStore = ProjectModelRoutingStore(sidecarRootDir)
    private val episodeBgmDir: File = File(sidecarRootDir, "episode_bgm")
    internal val llmScriptGenerator: LlmScriptGenerator
        get() = scriptGenerator
    internal val imageGenerationService: ImageGenerationService?
        get() = imageService
    internal val shotReviewNoteStore = ShotReviewNoteStore(File(sidecarRootDir, "shot_review_notes.json"))
    private val characterTurnaroundsDir: File = File(sidecarRootDir, "character_turnarounds")
    internal val episodeSnapshotStore = EpisodeSnapshotStore(File(sidecarRootDir, "episode_snapshots"))
    internal val continuityStateStore = ContinuityStateStore(
        File(appContext?.filesDir ?: sidecarRootDir, ContinuityStateStore.DEFAULT_SUBDIR)
    )
    private val projectStyleControlsFile: File = File(sidecarRootDir, "project_style_controls.json")
    private val projectStyleControlsMutex = Mutex()
    private val characterVoiceSpeedsFile: File = File(sidecarRootDir, "character_voice_speeds.json")
    private val characterVoiceSpeedsMutex = Mutex()
    private val repoJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    internal val costLedgerFile: File = File(shotsDir.parentFile ?: shotsDir, "actual_cost_ledger.jsonl")
    internal val actualCostLedger: ActualCostLedgerWriter = ActualCostLedgerWriter(
        ledgerFile = costLedgerFile,
        mutex = costLedgerMutex,
        json = repoJson
    )

    init {
        coordinator.shotPromptContextProvider = { projectId, shot, characters, scene ->
            val project = dao.getProject(projectId)?.toDomain()
            val styleControls = getProjectStyleControls(projectId)
            val effectiveProject = project?.let { applyStyleControlsToProject(it, styleControls) }
            val continuityDirectives = resolveContinuityDirectivesForShot(
                projectId = projectId,
                shot = shot,
                characters = characters,
                scene = scene
            )
            val turnaroundCharacterIds = getTurnaroundCharacterIds(projectId)
            val glossary = getProjectGlossary(projectId)
            ShotPromptContext(
                effectiveProject = effectiveProject,
                continuityDirectives = continuityDirectives,
                turnaroundCharacterIds = turnaroundCharacterIds,
                customNegativePrompt = glossary.customNegativePrompt,
                moodboardUrl = styleControls.moodboardUrl.trim(),
                globalSeed = styleControls.globalSeed
            )
        }
        coordinator.projectVideoRoutingProvider = { pid ->
            withContext(Dispatchers.IO) {
                projectModelRoutingStore.getRouting(pid)
            }
        }
        coordinator.shotBudgetGuard = { projectId, providerType, durationSeconds ->
            val estimatedCost = estimateVideoShotCostCny(providerType, durationSeconds)
            if (estimatedCost > 0.0) {
                assertWithinBudget(
                    projectId = projectId,
                    estimatedNextCostCny = estimatedCost,
                    stageLabel = "视频生成(${providerType.shortBadge})"
                )
            }
        }
    }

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

    fun observeProjectEpisodeProgress(projectId: String): Flow<Map<String, EpisodeShotProgressRow>> =
        dao.observeProjectEpisodeProgress(projectId).map { rows -> rows.associateBy { it.episodeId } }

    suspend fun getProjectEpisodeProgress(projectId: String): Map<String, EpisodeShotProgressRow> =
        dao.getProjectEpisodeProgress(projectId).associateBy { it.episodeId }

    fun observeAllProjectShotProgress(): Flow<Map<String, ProjectShotProgressRow>> =
        dao.observeAllProjectShotProgress().map { rows -> rows.associateBy { it.projectId } }

    fun observeAllProjectEpisodeProgress(): Flow<Map<String, Pair<Int, Int>>> =
        dao.observeAllProjectEpisodeProgress().map { rows ->
            rows.associate { row -> row.projectId to (row.completedEpisodes to row.totalEpisodes) }
        }

    suspend fun replaceEpisodeShotsAtomically(
        episodeId: String,
        targetShots: List<StoryboardShot>
    ) {
        val cleanEpisodeId = episodeId.trim()
        if (cleanEpisodeId.isEmpty()) return
        val existingShots = dao.getEpisodeShots(cleanEpisodeId)
        val normalizedTargets = targetShots.map { shot ->
            if (shot.episodeId == cleanEpisodeId) shot else shot.copy(episodeId = cleanEpisodeId)
        }
        val targetIds = normalizedTargets.map { it.id }.toSet()
        existingShots
            .filter { it.id !in targetIds }
            .forEach { obsolete -> dao.deleteShot(obsolete.id) }
        if (normalizedTargets.isNotEmpty()) {
            dao.upsertShots(normalizedTargets.map { it.toEntity() })
        }
    }

    fun findLatestProjectCoverFile(projectId: String, episodeNumber: Int? = null): File? {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty() || !exportsDir.exists() || !exportsDir.isDirectory) return null
        val safeId = sanitizeToken(cleanId, "proj")
        val imageExts = setOf("png", "jpg", "jpeg", "webp")
        val candidates = exportsDir.listFiles()
            ?.filter { file ->
                if (!file.isFile || file.length() <= 0L) return@filter false
                if (file.extension.lowercase(Locale.ROOT) !in imageExts) return@filter false
                val name = file.name
                name.startsWith("cover_${cleanId}_") ||
                    name.startsWith("cover_${safeId}_") ||
                    name.startsWith("cover_custom_${cleanId}_") ||
                    name.startsWith("cover_custom_${safeId}_")
            }
            .orEmpty()
        if (candidates.isEmpty()) return null
        val comparator = compareByDescending<File> { it.lastModified() }.thenByDescending { it.name }
        if (episodeNumber != null) {
            val epCandidates = candidates.filter { file ->
                val name = file.name
                name.startsWith("cover_${cleanId}_ep${episodeNumber}.") ||
                    name.startsWith("cover_${safeId}_ep${episodeNumber}.") ||
                    name.contains("_ep${episodeNumber}.")
            }
            if (epCandidates.isNotEmpty()) {
                return epCandidates.sortedWith(comparator).firstOrNull()
            }
        }
        return candidates.sortedWith(comparator).firstOrNull()
    }

    fun findEpisodeSubtitleFiles(projectId: String, episodeId: String): List<File> {
        val cleanProjectId = projectId.trim()
        val cleanEpisodeId = episodeId.trim()
        if (cleanProjectId.isEmpty() && cleanEpisodeId.isEmpty()) return emptyList()
        if (!exportsDir.exists() || !exportsDir.isDirectory) return emptyList()
        val safeProjectId = if (cleanProjectId.isNotEmpty()) sanitizeToken(cleanProjectId, "proj") else ""
        val safeEpisodeId = if (cleanEpisodeId.isNotEmpty()) sanitizeToken(cleanEpisodeId, "episode") else ""
        val subExts = setOf("srt", "ass", "vtt")
        val searchDirs = buildList {
            add(exportsDir)
            val subDir = File(exportsDir, "subtitles")
            if (subDir.exists() && subDir.isDirectory) add(subDir)
        }
        return searchDirs
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .filter { file ->
                if (!file.isFile || file.length() <= 0L) return@filter false
                if (file.extension.lowercase(Locale.ROOT) !in subExts) return@filter false
                val name = file.name
                val matchesEpisode = cleanEpisodeId.isNotEmpty() && (
                    name.contains(cleanEpisodeId) ||
                        (safeEpisodeId.isNotEmpty() && name.contains(safeEpisodeId))
                    )
                val matchesProjectLongFilm = cleanProjectId.isNotEmpty() && (
                    name.startsWith("longfilm_${cleanProjectId}_") ||
                        (safeProjectId.isNotEmpty() && name.startsWith("longfilm_${safeProjectId}_"))
                    )
                matchesEpisode || matchesProjectLongFilm
            }
            .distinctBy { it.absolutePath }
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name })
    }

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
    val audioHostConfigFlow: Flow<AudioHostConfig> = configStore.audioHostConfigFlow
    val costGovernanceConfigFlow: Flow<CostGovernanceConfig> = configStore.costGovernanceConfigFlow
    val activeProviderIdFlow: Flow<String> = configStore.activeProviderIdFlow
    val backgroundWorkPolicyFlow: Flow<BackgroundWorkPolicy> = configStore.backgroundWorkPolicyFlow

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

    suspend fun updateProjectProductionSettings(
        projectId: String,
        aspectRatio: String,
        narratorVoiceId: String,
        storyBibleNotes: String
    ) {
        val existing = dao.getProject(projectId)?.toDomain() ?: return
        val resolvedAspectRatio = if (aspectRatio.isNotBlank()) {
            VideoAspectRatio.fromRatio(aspectRatio).ratio
        } else {
            existing.aspectRatio
        }
        val resolvedNarratorVoiceId = narratorVoiceId.trim()
            .ifBlank { existing.narratorVoiceId.ifBlank { "zh_male_calm" } }
        val updated = existing.copy(
            aspectRatio = resolvedAspectRatio,
            narratorVoiceId = resolvedNarratorVoiceId,
            storyBibleNotes = storyBibleNotes.trim(),
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertProject(updated.toEntity())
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
        cleanupEpisodeBgmAssets(projectEpisodes.map { it.id })
        shotReviewNoteStore.deleteNotesForProject(projectId)
        episodeSnapshotStore.deleteSnapshotsForProject(projectId)
        deleteProjectStyleControls(projectId)
        projectCharacters.forEach { character ->
            deleteCharacterTurnaroundFileQuietly(character.id)
            deleteCharacterVoiceSpeed(character.id)
        }
        removeLockedShotIds(projectShots.map { it.id }.toSet())
        removeLastActiveEpisodeForProject(projectId)
        glossaryMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching { glossaryFile(projectId).delete() }
                runCatching {
                    File(sidecarRootDir, "glossary_${sanitizeToken(projectId, "proj")}.json").delete()
                }
            }
        }

        val deletedPaths = withContext(Dispatchers.IO) {
            val removed = mutableSetOf<String>()
            pathsToDelete.forEach { path ->
                runCatching { File(path).delete() }
                removed.add(path)
            }
            projectShots.forEach { shot ->
                val takesDir = shotTakesDir(shot.id)
                if (takesDir.exists()) {
                    runCatching { takesDir.deleteRecursively() }
                    removed.add(takesDir.absolutePath)
                }
            }
            val safeContId = ContinuityStateStore.toSafeProjectId(projectId)
            val fallbackContId = sanitizeToken(projectId, "proj")
            continuityCandidateDirs().forEach { dir ->
                listOf("continuity_${safeContId}.json", "continuity_${fallbackContId}.json")
                    .distinct()
                    .forEach { fileName ->
                        val contFile = File(dir, fileName)
                        if (contFile.exists()) {
                            runCatching { contFile.delete() }
                            removed.add(contFile.absolutePath)
                        }
                    }
            }
            val longFilmPrefix = "longfilm_${projectId}_"
            if (exportsDir.exists() && exportsDir.isDirectory) {
                exportsDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.name.startsWith(longFilmPrefix)) {
                        runCatching { file.delete() }
                        removed.add(file.absolutePath)
                    }
                }
            }
            removed
        }
        if (deletedPaths.isNotEmpty()) {
            _readyVideoUris.update { it - deletedPaths }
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
        cleanupEpisodeBgmAssets(listOf(episodeId))
        shotReviewNoteStore.deleteNotesForEpisode(episodeId)
        episodeSnapshotStore.deleteSnapshotsForEpisode(episodeId)
        removeLockedShotIds(episodeShots.map { it.id }.toSet())
        removeLastActiveEpisodeIfMatches(episode.projectId, episodeId)

        val deletedPaths = withContext(Dispatchers.IO) {
            val removed = mutableSetOf<String>()
            pathsToDelete.forEach { path ->
                runCatching { File(path).delete() }
                removed.add(path)
            }
            episodeShots.forEach { shot ->
                val takesDir = shotTakesDir(shot.id)
                if (takesDir.exists()) {
                    runCatching { takesDir.deleteRecursively() }
                    removed.add(takesDir.absolutePath)
                }
            }
            removed
        }
        if (deletedPaths.isNotEmpty()) {
            _readyVideoUris.update { it - deletedPaths }
        }
    }

    suspend fun saveCharacter(character: CharacterAsset) {
        dao.upsertCharacter(character.toEntity())
    }

    suspend fun deleteCharacter(characterId: String) {
        if (characterId.isBlank()) return
        val character = dao.getCharacter(characterId)
        dao.deleteCharacter(characterId)
        deleteCharacterTurnaroundFileQuietly(characterId)
        deleteCharacterVoiceSpeed(characterId)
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

    suspend fun bindCharacterReferenceImage(
        projectId: String,
        characterId: String,
        localImageFile: File
    ): Result<CharacterAsset> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        require(characterId.isNotBlank()) { "角色 ID 不能为空" }
        val sourceValid = withContext(Dispatchers.IO) {
            localImageFile.exists() && localImageFile.isFile && localImageFile.length() > 0L
        }
        require(sourceValid) { "参考图片文件不存在或为空" }

        val character = dao.getCharacters(projectId)
            .firstOrNull { it.id == characterId }
            ?.toDomain()
            ?: error("未找到角色")

        val ext = localImageFile.extension.lowercase()
            .takeIf { it in setOf("png", "jpg", "jpeg", "webp") }
            ?: "png"
        val destFile = withContext(Dispatchers.IO) {
            if (!keyframesDir.exists()) keyframesDir.mkdirs()
            val target = File(keyframesDir, "char_ref_${projectId}_${characterId}_${System.currentTimeMillis()}.$ext")
            atomicCopyFile(localImageFile, target)
        }

        val latestCharacter = dao.getCharacters(projectId)
            .firstOrNull { it.id == characterId }
            ?.toDomain()
            ?: character
        val updated = latestCharacter.copy(
            referenceImageUrl = destFile.absolutePath
        )
        dao.upsertCharacter(updated.toEntity())
        updated
    }

    suspend fun bindSceneReferenceImage(
        projectId: String,
        sceneId: String,
        localImageFile: File
    ): Result<SceneAsset> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        require(sceneId.isNotBlank()) { "场景 ID 不能为空" }
        val sourceValid = withContext(Dispatchers.IO) {
            localImageFile.exists() && localImageFile.isFile && localImageFile.length() > 0L
        }
        require(sourceValid) { "参考图片文件不存在或为空" }

        val scene = dao.getScenes(projectId)
            .firstOrNull { it.id == sceneId }
            ?.toDomain()
            ?: error("未找到场景")

        val ext = localImageFile.extension.lowercase()
            .takeIf { it in setOf("png", "jpg", "jpeg", "webp") }
            ?: "png"
        val destFile = withContext(Dispatchers.IO) {
            if (!keyframesDir.exists()) keyframesDir.mkdirs()
            val target = File(keyframesDir, "scene_ref_${projectId}_${sceneId}_${System.currentTimeMillis()}.$ext")
            atomicCopyFile(localImageFile, target)
        }

        val latestScene = dao.getScenes(projectId)
            .firstOrNull { it.id == sceneId }
            ?.toDomain()
            ?: scene
        val updated = latestScene.copy(
            localImagePath = destFile.absolutePath,
            referenceImageUrl = ""
        )
        dao.upsertScene(updated.toEntity())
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

    suspend fun updateEpisodeBgmPath(episodeId: String, bgmPath: String): Episode? {
        if (episodeId.isBlank()) return null
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: return null
        withContext(Dispatchers.IO) {
            if (!episodeBgmDir.exists()) episodeBgmDir.mkdirs()
            val safeId = sanitizeEpisodeBgmId(episodeId)
            File(episodeBgmDir, "$safeId.path").writeText(bgmPath.trim())
        }
        return episode
    }

    suspend fun getEpisodeBgmPath(episodeId: String): String = withContext(Dispatchers.IO) {
        if (episodeId.isBlank()) return@withContext ""
        try {
            val safeId = sanitizeEpisodeBgmId(episodeId)
            val path = File(episodeBgmDir, "$safeId.path").takeIf { it.isFile }?.readText()?.trim().orEmpty()
            path.takeIf { candidate ->
                val file = File(candidate)
                file.isFile && file.length() > 0L
            }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * 级联清理章节级 BGM 资产：删除 `episode_bgm` sidecar、本地导入的 `bgm_<episodeId>_*`
     * 以及 `exports/bgm_<episodeId>_*` 内置情绪 BGM，避免删除章节后残留孤儿音频。
     */
    private suspend fun cleanupEpisodeBgmAssets(episodeIds: Collection<String>) {
        if (episodeIds.isEmpty()) return
        withContext(Dispatchers.IO) {
            val candidateDirs = listOf(episodeBgmDir, exportsDir)
            episodeIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { episodeId ->
                val safeId = sanitizeEpisodeBgmId(episodeId)
                val sidecar = File(episodeBgmDir, "$safeId.path")
                runCatching {
                    if (sidecar.isFile) {
                        val referenced = sidecar.readText().trim()
                        if (referenced.isNotBlank()) {
                            val file = File(referenced)
                            val parentName = file.parentFile?.name
                            val insideManagedDir = parentName == episodeBgmDir.name || parentName == exportsDir.name
                            if (insideManagedDir && file.isFile && isEpisodeOwnedBgmFile(file.name, episodeId, safeId)) {
                                file.delete()
                            }
                        }
                    }
                }
                runCatching { if (sidecar.exists()) sidecar.delete() }

                candidateDirs.forEach { dir ->
                    runCatching {
                        dir.listFiles()?.forEach { file ->
                            if (file.isFile && isEpisodeOwnedBgmFile(file.name, episodeId, safeId)) {
                                file.delete()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun isEpisodeOwnedBgmFile(fileName: String, episodeId: String, safeId: String): Boolean {
        if (!fileName.startsWith("bgm_")) return false
        val prefixes = listOf("bgm_${episodeId}_", "bgm_${safeId}_").distinct()
        return prefixes.any { prefix ->
            if (!fileName.startsWith(prefix)) return@any false
            val remainder = fileName.removePrefix(prefix)
            val stem = remainder.substringBeforeLast('.', remainder)
            // 仅删除归属明确的文件：章节 ID 后的后缀（时间戳 / 情绪预设 ID）不得再含下划线，
            // 避免 "ep_1" 误删 "ep_1_2" 的资产。
            stem.isNotEmpty() && !stem.contains('_')
        }
    }

    internal fun sanitizeEpisodeBgmId(episodeId: String): String =
        episodeId.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")

    suspend fun updateEpisodeNovelSource(
        episodeId: String,
        title: String,
        sourceNovelText: String
    ): Episode? {
        if (episodeId.isBlank()) return null
        val cleanTitle = title.trim()
        val cleanSource = sourceNovelText.trim()
        if (cleanTitle.isEmpty() || cleanSource.isEmpty()) return null
        val existing = dao.getEpisode(episodeId)?.toDomain() ?: return null
        val updated = existing.copy(
            title = cleanTitle,
            sourceNovelText = cleanSource
        )
        dao.upsertEpisode(updated.toEntity())
        return updated
    }

    suspend fun splitEpisodeInHalf(episodeId: String): Result<Pair<Episode, Episode>> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val rawText = episode.sourceNovelText.trim().ifBlank { episode.synopsis.trim() }
        require(rawText.isNotBlank()) { "章节正文与梗概均为空，无法拆分" }

        val (firstHalf, secondHalf) = splitTextAtParagraphMidpoint(rawText)
        require(firstHalf.isNotBlank() && secondHalf.isNotBlank()) { "章节内容过短，无法对半拆分" }

        val baseTitle = episode.title.trim().ifBlank { "第${episode.episodeNumber}章" }
        val firstEpisode = episode.copy(
            title = "${baseTitle}(上)",
            synopsis = firstHalf.take(120),
            sourceNovelText = firstHalf,
            exportedVideoPath = "",
            exportedAt = 0L
        )
        val secondEpisode = Episode(
            id = "ep_${UUID.randomUUID().toString().take(8)}",
            projectId = episode.projectId,
            episodeNumber = episode.episodeNumber + 1,
            title = "${baseTitle}(下)",
            synopsis = secondHalf.take(120),
            hookEnding = episode.hookEnding,
            bgmStyle = episode.bgmStyle,
            burnSubtitles = episode.burnSubtitles,
            subtitleStyleId = episode.subtitleStyleId,
            sourceNovelText = secondHalf
        )

        val allEpisodes = dao.getProjectEpisodes(episode.projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        val shiftedEpisodes = allEpisodes
            .filter { it.id != episode.id && it.episodeNumber > episode.episodeNumber }
            .map { it.copy(episodeNumber = it.episodeNumber + 1) }

        val existingShots = dao.getEpisodeShots(episode.id)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        val now = System.currentTimeMillis()
        val migratedShots = if (existingShots.size >= 2) {
            val splitCount = (existingShots.size + 1) / 2
            val firstHalfShots = existingShots.take(splitCount).mapIndexed { index, shot ->
                shot.copy(
                    episodeId = firstEpisode.id,
                    shotIndex = index + 1,
                    updatedAt = now
                )
            }
            val secondHalfShots = existingShots.drop(splitCount).mapIndexed { index, shot ->
                shot.copy(
                    episodeId = secondEpisode.id,
                    shotIndex = index + 1,
                    updatedAt = now
                )
            }
            firstHalfShots + secondHalfShots
        } else {
            existingShots.mapIndexed { index, shot ->
                shot.copy(
                    episodeId = firstEpisode.id,
                    shotIndex = index + 1,
                    updatedAt = now
                )
            }
        }

        val toUpsert = buildList {
            add(firstEpisode)
            add(secondEpisode)
            addAll(shiftedEpisodes)
        }
        val project = dao.getProject(episode.projectId)?.toDomain()
        if (project != null) {
            dao.saveGeneratedScriptAtomic(
                episodes = toUpsert.map { it.toEntity() },
                shots = migratedShots.map { it.toEntity() },
                project = project.copy(updatedAt = now).toEntity()
            )
        } else {
            runInRoomTransaction {
                dao.upsertEpisodes(toUpsert.map { it.toEntity() })
                if (migratedShots.isNotEmpty()) {
                    dao.upsertShots(migratedShots.map { it.toEntity() })
                }
            }
        }
        firstEpisode to secondEpisode
    }

    suspend fun mergeEpisodeWithNext(episodeId: String): Result<Episode> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        val current = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val allEpisodes = dao.getProjectEpisodes(current.projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        val next = allEpisodes.firstOrNull { it.episodeNumber == current.episodeNumber + 1 }
            ?: error("未找到可合并的下一章")

        val mergedSource = listOf(current.sourceNovelText.trim(), next.sourceNovelText.trim())
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
        val mergedSynopsis = listOf(current.synopsis.trim(), next.synopsis.trim())
            .filter { it.isNotBlank() }
            .joinToString("\n")
        val mergedHook = next.hookEnding.trim().ifBlank { current.hookEnding.trim() }
        val mergedMemory = listOf(current.storyMemorySummary.trim(), next.storyMemorySummary.trim())
            .filter { it.isNotBlank() }
            .joinToString("\n")

        val currentShots = dao.getEpisodeShots(current.id)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        val nextShots = dao.getEpisodeShots(next.id)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        val now = System.currentTimeMillis()
        val combinedShots = (currentShots + nextShots).mapIndexed { index, shot ->
            shot.copy(
                episodeId = current.id,
                shotIndex = index + 1,
                updatedAt = now
            )
        }
        if (combinedShots.isNotEmpty()) {
            dao.upsertShots(combinedShots.map { it.toEntity() })
        }

        val mergedCurrent = current.copy(
            synopsis = mergedSynopsis,
            hookEnding = mergedHook,
            sourceNovelText = mergedSource,
            storyMemorySummary = mergedMemory,
            exportedVideoPath = "",
            exportedAt = 0L
        )

        dao.deleteEpisode(next.id)
        dao.deleteTheaterEpisode("te_user_${next.id}")

        val remainingEpisodes = allEpisodes
            .filter { it.id != next.id }
            .map { if (it.id == current.id) mergedCurrent else it }
            .sortedBy { it.episodeNumber }
            .mapIndexed { idx, ep -> ep.copy(episodeNumber = idx + 1) }

        dao.upsertEpisodes(remainingEpisodes.map { it.toEntity() })
        remainingEpisodes.first { it.id == current.id }
    }

    suspend fun mergeCharacters(
        projectId: String,
        sourceCharacterId: String,
        targetCharacterId: String
    ): Result<CharacterAsset> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        require(sourceCharacterId.isNotBlank()) { "源角色 ID 不能为空" }
        require(targetCharacterId.isNotBlank()) { "目标角色 ID 不能为空" }
        require(sourceCharacterId != targetCharacterId) { "源角色与目标角色不能相同" }

        val characters = dao.getCharacters(projectId).map { it.toDomain() }
        val source = characters.firstOrNull { it.id == sourceCharacterId }
            ?: error("源角色不存在或不属于当前项目")
        val target = characters.firstOrNull { it.id == targetCharacterId }
            ?: error("目标角色不存在或不属于当前项目")

        val projectShots = dao.getProjectShots(projectId).map { it.toDomain() }
        val now = System.currentTimeMillis()
        val updatedShots = projectShots.mapNotNull { shot ->
            if (sourceCharacterId !in shot.characterIds) {
                null
            } else {
                val remappedIds = shot.characterIds
                    .map { id -> if (id == sourceCharacterId) targetCharacterId else id }
                    .distinct()
                shot.copy(characterIds = remappedIds, updatedAt = now)
            }
        }
        if (updatedShots.isNotEmpty()) {
            dao.upsertShots(updatedShots.map { it.toEntity() })
        }

        val mergedTarget = target.copy(
            appearancePrompt = mergeNonBlankText(target.appearancePrompt, source.appearancePrompt),
            wardrobePrompt = mergeNonBlankText(target.wardrobePrompt, source.wardrobePrompt),
            outfitState = mergeNonBlankText(target.outfitState, source.outfitState),
            referenceImageUrl = target.referenceImageUrl.ifBlank { source.referenceImageUrl },
            voiceReferencePath = target.voiceReferencePath.ifBlank { source.voiceReferencePath },
            voiceReferenceUrl = target.voiceReferenceUrl.ifBlank { source.voiceReferenceUrl }
        )
        dao.upsertCharacter(mergedTarget.toEntity())
        dao.deleteCharacter(source.id)
        mergedTarget
    }

    suspend fun autoAssignCharacterVoices(projectId: String): Result<Int> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val characters = dao.getCharacters(projectId).map { it.toDomain() }
        if (characters.isEmpty()) return@runSuspendCatching 0

        val narratorVoice = project.narratorVoiceId.trim().ifBlank { "zh_male_calm" }
        val allVoices = listOf(
            "zh_male_boss",
            "zh_male_magnetic",
            "zh_male_calm",
            "zh_female_cold",
            "zh_female_sweet",
            "zh_female_warm",
            "zh_female_dramatic"
        ).filter { it != narratorVoice }
        val femaleVoices = listOf(
            "zh_female_cold",
            "zh_female_sweet",
            "zh_female_warm",
            "zh_female_dramatic"
        ).filter { it != narratorVoice }.ifEmpty { allVoices }
        val maleVoices = listOf(
            "zh_male_boss",
            "zh_male_magnetic",
            "zh_male_calm"
        ).filter { it != narratorVoice }.ifEmpty { allVoices }

        val usedVoices = mutableSetOf<String>()
        var femaleCursor = 0
        var maleCursor = 0
        var fallbackCursor = 0

        val updatedCharacters = mutableListOf<CharacterAsset>()
        for (character in characters) {
            val identityProfile = "${character.name} ${character.roleTag} ${character.appearancePrompt}"
            val profile = "$identityProfile ${character.voiceStyle}"
            val femaleKeywords = listOf("女", "少女", "御姐", "千金", "夫人", "小姐", "姑娘", "公主", "皇后", "姐", "妹", "母", "婆", "甜", "清亮", "温柔", "温润")
            val maleKeywords = listOf("男", "少年", "少爷", "公子", "老", "爷", "叔", "伯", "总", "王", "帝", "师", "兄", "弟", "父", "哥", "沉稳", "磁性", "威严", "低沉")
            val isFemale = femaleKeywords.any { identityProfile.contains(it) } ||
                (femaleKeywords.any { character.voiceStyle.contains(it) } && maleKeywords.none { identityProfile.contains(it) })
            val isMale = !isFemale && (
                maleKeywords.any { identityProfile.contains(it) } ||
                    maleKeywords.any { character.voiceStyle.contains(it) }
                )

            val preferredPool = when {
                isFemale && !isMale -> when {
                    listOf("甜", "少女", "清亮", "活泼", "妹").any { profile.contains(it) } ->
                        reorderPreferred(femaleVoices, "zh_female_sweet")
                    listOf("温", "母", "姐", "柔").any { profile.contains(it) } ->
                        reorderPreferred(femaleVoices, "zh_female_warm")
                    listOf("反派", "悬疑", "毒", "诡").any { profile.contains(it) } ->
                        reorderPreferred(femaleVoices, "zh_female_dramatic")
                    else -> reorderPreferred(femaleVoices, "zh_female_cold")
                }
                isMale -> when {
                    listOf("霸", "总", "王", "帝", "反派", "威严").any { profile.contains(it) } ->
                        reorderPreferred(maleVoices, "zh_male_boss")
                    listOf("老", "沉稳", "磁性", "低沉", "父", "师", "叔", "伯").any { profile.contains(it) } ->
                        reorderPreferred(maleVoices, "zh_male_magnetic")
                    else -> maleVoices
                }
                else -> allVoices
            }

            val chosenVoice = preferredPool.firstOrNull { it !in usedVoices }
                ?: when {
                    isFemale && !isMale -> preferredPool[femaleCursor++ % preferredPool.size]
                    isMale -> preferredPool[maleCursor++ % preferredPool.size]
                    else -> allVoices[fallbackCursor++ % allVoices.size]
                }

            usedVoices.add(chosenVoice)
            if (character.voiceId != chosenVoice) {
                updatedCharacters.add(character.copy(voiceId = chosenVoice))
            }
        }

        if (updatedCharacters.isNotEmpty()) {
            dao.upsertCharacters(updatedCharacters.map { it.toEntity() })
        }
        updatedCharacters.size
    }

    fun getLockedShotIds(): Set<String> {
        if (!lockedShotsFile.exists() || !lockedShotsFile.isFile) return emptySet()
        return runCatching {
            val raw = lockedShotsFile.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) {
                emptySet()
            } else {
                repoJson.decodeFromString<List<String>>(raw)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
            }
        }.getOrDefault(emptySet())
    }

    fun isShotLocked(shotId: String): Boolean {
        val cleanId = shotId.trim()
        if (cleanId.isEmpty()) return false
        return cleanId in getLockedShotIds()
    }

    suspend fun toggleShotLocked(shotId: String): Boolean {
        val cleanId = shotId.trim()
        require(cleanId.isNotEmpty()) { "分镜 ID 不能为空" }
        return lockedShotsMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = getLockedShotIds().toMutableSet()
                val nowLocked = if (cleanId in current) {
                    current.remove(cleanId)
                    false
                } else {
                    current.add(cleanId)
                    true
                }
                val encoded = repoJson.encodeToString(current.sorted())
                atomicWriteText(lockedShotsFile, encoded)
                nowLocked
            }
        }
    }

    suspend fun insertStoryboardShot(
        episodeId: String,
        afterShotNumber: Int? = null,
        narration: String = "",
        dialogue: String = "",
        visualPrompt: String = ""
    ): Result<StoryboardShot> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val project = dao.getProject(episode.projectId)?.toDomain()
        val existingShots = dao.getEpisodeShots(episodeId)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }

        val insertPos = when {
            afterShotNumber == null -> existingShots.size
            afterShotNumber <= 0 -> 0
            else -> {
                val lastIdx = existingShots.indexOfLast { it.shotIndex <= afterShotNumber }
                if (lastIdx >= 0) (lastIdx + 1).coerceAtMost(existingShots.size) else existingShots.size
            }
        }

        val now = System.currentTimeMillis()
        val newShotId = "shot_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val newShot = StoryboardShot(
            id = newShotId,
            episodeId = episode.id,
            projectId = episode.projectId,
            shotIndex = insertPos + 1,
            visualPrompt = visualPrompt.trim(),
            dialogue = dialogue.trim(),
            narration = narration.trim(),
            providerId = project?.defaultProviderId?.ifBlank { VideoProviderType.LOCAL_DEMO.id }
                ?: VideoProviderType.LOCAL_DEMO.id,
            status = ShotStatus.DRAFT,
            updatedAt = now
        )

        val merged = existingShots.toMutableList().apply {
            add(insertPos, newShot)
        }
        val renumbered = merged.mapIndexed { idx, shot ->
            val targetIndex = idx + 1
            if (shot.shotIndex == targetIndex && shot.id != newShotId) {
                shot
            } else {
                shot.copy(shotIndex = targetIndex, updatedAt = now)
            }
        }
        dao.upsertShots(renumbered.map { it.toEntity() })
        renumbered.first { it.id == newShotId }
    }

    suspend fun updateShotAssetBindings(
        shotId: String,
        characterIds: List<String>,
        sceneId: String
    ): StoryboardShot? {
        if (shotId.isBlank()) return null
        val shot = dao.getShot(shotId)?.toDomain() ?: return null
        val cleanCharIds = characterIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val updated = shot.copy(
            characterIds = cleanCharIds,
            sceneId = sceneId.trim(),
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(updated.toEntity())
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
        shotReviewNoteStore.deleteNotesForShot(shotId)

        if (pathsToDelete.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                pathsToDelete.forEach { path -> runCatching { File(path).delete() } }
            }
            _readyVideoUris.update { it - pathsToDelete }
        }
    }

    suspend fun selectShotTake(shotId: String, take: ShotTake) {
        val shot = dao.getShot(shotId)?.toDomain() ?: return
        val resolvedLipSyncedPath = if (isLipSyncTake(take, shot)) {
            take.localVideoPath.trim()
        } else {
            ""
        }
        val updatedShot = shot.copy(
            localVideoPath = take.localVideoPath,
            remoteVideoUrl = take.remoteVideoUrl,
            lipSyncedVideoPath = resolvedLipSyncedPath,
            providerId = take.providerId,
            modelName = take.modelName,
            status = ShotStatus.COMPLETED,
            progressPercent = 100,
            updatedAt = System.currentTimeMillis()
        )
        dao.selectShotTakeAtomic(shotId, take.id, updatedShot.toEntity())
    }

    private fun isLipSyncTake(take: ShotTake, currentShot: StoryboardShot): Boolean {
        val idLower = take.id.trim().lowercase(Locale.US)
        if (idLower.startsWith("take_pre_lipsync_")) return false
        if (idLower.startsWith("take_lipsync_")) return true
        val note = take.note.trim()
        if (note.contains("对口型前") || note.contains("原视频")) return false
        if (note.contains("对口型") || note.contains("口型同步") || note.contains("lipsync", ignoreCase = true)) {
            return true
        }
        val takePath = take.localVideoPath.trim()
        val currentLipPath = currentShot.lipSyncedVideoPath.trim()
        if (takePath.isNotEmpty() && currentLipPath.isNotEmpty() && takePath == currentLipPath) {
            return true
        }
        val fileName = File(takePath).name.lowercase(Locale.US)
        return fileName.startsWith("lipsync_") || fileName.contains("_lipsync")
    }

    suspend fun resolveLlmConfigForProject(projectId: String): LlmModelConfig {
        val globalCfg = configStore.getLlmConfig()
        val overrideModel = withContext(Dispatchers.IO) {
            projectModelRoutingStore.getRouting(projectId)?.llmModelName?.trim().orEmpty()
        }
        return if (overrideModel.isNotEmpty()) globalCfg.copy(modelName = overrideModel) else globalCfg
    }

    suspend fun resolveImageConfigForProject(projectId: String): ImageModelConfig {
        val globalCfg = configStore.getImageConfig()
        val overrideModel = withContext(Dispatchers.IO) {
            projectModelRoutingStore.getRouting(projectId)?.imageModelName?.trim().orEmpty()
        }
        return if (overrideModel.isNotEmpty()) globalCfg.copy(modelName = overrideModel) else globalCfg
    }

    suspend fun resolveTtsConfigForProject(projectId: String): TtsModelConfig {
        val globalCfg = configStore.getTtsConfig()
        val overrideRaw = withContext(Dispatchers.IO) {
            projectModelRoutingStore.getRouting(projectId)?.ttsProviderType?.trim().orEmpty()
        }
        if (overrideRaw.isEmpty()) return globalCfg
        val resolvedType = TtsProviderType.entries.firstOrNull {
            it.id.equals(overrideRaw, ignoreCase = true) || it.name.equals(overrideRaw, ignoreCase = true)
        } ?: return globalCfg
        return if (resolvedType != globalCfg.providerType) {
            globalCfg.copy(
                providerType = resolvedType,
                baseUrl = resolvedType.defaultBaseUrl,
                modelName = resolvedType.defaultModel
            )
        } else {
            globalCfg
        }
    }

    suspend fun resolveLipSyncConfigForProject(projectId: String): LipSyncModelConfig {
        val globalCfg = configStore.getLipSyncConfig()
        val overrideRaw = withContext(Dispatchers.IO) {
            projectModelRoutingStore.getRouting(projectId)?.lipSyncProviderType?.trim().orEmpty()
        }
        if (overrideRaw.isEmpty()) return globalCfg
        val resolvedType = LipSyncProviderType.entries.firstOrNull {
            it.id.equals(overrideRaw, ignoreCase = true) || it.name.equals(overrideRaw, ignoreCase = true)
        } ?: return globalCfg
        return if (resolvedType != globalCfg.providerType) {
            globalCfg.copy(
                providerType = resolvedType,
                baseUrl = resolvedType.defaultBaseUrl
            )
        } else {
            globalCfg
        }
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
        val llmCfg = resolveLlmConfigForProject(projectId)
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
        val llmCfg = resolveLlmConfigForProject(projectId)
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

        val llmCfg = resolveLlmConfigForProject(projectId)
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

    suspend fun importNovelBook(
        projectId: String,
        book: ParsedNovelBook
    ): Result<List<Episode>> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        require(book.chapters.isNotEmpty()) { "小说未解析出有效章节" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val existingEpisodes = dao.getProjectEpisodes(projectId)
        val startEpisodeNumber = (existingEpisodes.maxOfOrNull { it.episodeNumber } ?: 0) + 1

        val newEpisodes = book.chapters.mapIndexed { idx, chapter ->
            val episodeNumber = startEpisodeNumber + idx
            val chapterTitle = chapter.title.trim().ifBlank { "第${episodeNumber}章" }
            val previewSynopsis = chapter.content
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(120)
            Episode(
                id = "ep_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                projectId = projectId,
                episodeNumber = episodeNumber,
                title = chapterTitle,
                synopsis = previewSynopsis,
                sourceNovelText = chapter.content
            )
        }

        dao.saveGeneratedScriptAtomic(
            episodes = newEpisodes.map { it.toEntity() },
            shots = emptyList(),
            project = project.copy(updatedAt = System.currentTimeMillis()).toEntity()
        )
        newEpisodes
    }

    suspend fun importNovelFile(
        projectId: String,
        file: File
    ): Result<ParsedNovelBook> = runSuspendCatching {
        val book = withContext(Dispatchers.IO) {
            NovelChapterParser.parseFile(file)
        }
        importNovelBook(projectId, book).getOrThrow()
        book
    }

    suspend fun adaptImportedChapterFaithfully(
        episodeId: String,
        targetShotCount: Int = 8
    ): Result<List<StoryboardShot>> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
        val existingChars = dao.getCharacters(project.id).map { it.toDomain() }
        val existingScenes = dao.getScenes(project.id).map { it.toDomain() }
        val projectEpisodes = dao.getProjectEpisodes(project.id).map { it.toDomain() }
        val previousSummary = projectEpisodes
            .firstOrNull { it.episodeNumber == episode.episodeNumber - 1 }
            ?.storyMemorySummary
            ?.trim()
            .orEmpty()

        val chapterText = episode.sourceNovelText.trim().ifBlank { episode.synopsis.trim() }
        require(chapterText.isNotBlank()) { "当前章节缺少原著正文与剧情梗概，无法忠实拆解" }

        val llmConfig = resolveLlmConfigForProject(project.id)
        val bundle = scriptGenerator.adaptNovelChapterFaithfully(
            config = llmConfig,
            project = project,
            chapterNumber = episode.episodeNumber,
            chapterTitle = episode.title,
            chapterText = chapterText,
            existingCharacters = existingChars,
            existingScenes = existingScenes,
            previousChapterSummary = previousSummary,
            targetShotCount = targetShotCount.coerceIn(4, 30)
        )
        require(bundle.shots.isNotEmpty()) { "章节忠实拆解失败：未生成任何分镜" }

        val charNameToId = mutableMapOf<String, String>()
        existingChars.forEach { existing ->
            val key = existing.name.trim().lowercase()
            if (key.isNotBlank()) {
                charNameToId.putIfAbsent(key, existing.id)
            }
        }
        val charIdRemap = mutableMapOf<String, String>()
        val newCharactersToInsert = mutableListOf<CharacterAsset>()
        bundle.characters.forEach { genChar ->
            val key = genChar.name.trim().lowercase()
            if (key.isBlank()) return@forEach
            val existingId = charNameToId[key]
            if (existingId != null) {
                if (genChar.id != existingId) {
                    charIdRemap[genChar.id] = existingId
                }
            } else {
                val normalizedChar = if (genChar.projectId == project.id) genChar else genChar.copy(projectId = project.id)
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
        bundle.scenes.forEach { genScene ->
            val key = genScene.name.trim().lowercase()
            if (key.isBlank()) return@forEach
            val existingId = sceneNameToId[key]
            if (existingId != null) {
                if (genScene.id != existingId) {
                    sceneIdRemap[genScene.id] = existingId
                }
            } else {
                val normalizedScene = if (genScene.projectId == project.id) genScene else genScene.copy(projectId = project.id)
                sceneNameToId[key] = normalizedScene.id
                newScenesToInsert.add(normalizedScene)
            }
        }

        val now = System.currentTimeMillis()
        val normalizedShots = bundle.shots.mapIndexed { idx, shot ->
            val remappedCharIds = shot.characterIds
                .map { cid -> charIdRemap[cid] ?: cid }
                .distinct()
            val remappedSceneId = if (shot.sceneId.isNotBlank()) {
                sceneIdRemap[shot.sceneId] ?: shot.sceneId
            } else {
                shot.sceneId
            }
            shot.copy(
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = idx + 1,
                characterIds = remappedCharIds,
                sceneId = remappedSceneId,
                providerId = shot.providerId.ifBlank { project.defaultProviderId },
                updatedAt = now
            )
        }

        val resolvedSummary = bundle.storyMemorySummary.trim()
            .ifBlank { bundle.episode.storyMemorySummary.trim() }
            .ifBlank { chapterText.replace(Regex("\\s+"), " ").trim().takeLast(160) }
        val updatedEpisode = episode.copy(
            synopsis = bundle.episode.synopsis.trim().ifBlank { episode.synopsis },
            hookEnding = bundle.episode.hookEnding.trim().ifBlank { episode.hookEnding },
            storyMemorySummary = resolvedSummary
        )

        if (newCharactersToInsert.isNotEmpty()) {
            dao.upsertCharacters(newCharactersToInsert.map { it.toEntity() })
        }
        if (newScenesToInsert.isNotEmpty()) {
            newScenesToInsert.forEach { dao.upsertScene(it.toEntity()) }
        }
        val existingShotsBeforeAdapt = dao.getEpisodeShots(episode.id)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        if (existingShotsBeforeAdapt.isNotEmpty()) {
            try {
                episodeSnapshotStore.saveSnapshot(
                    projectId = project.id,
                    episodeId = episode.id,
                    label = "改写前自动备份",
                    shots = existingShotsBeforeAdapt
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        dao.deleteTakesByEpisode(episode.id)
        dao.deleteShotsByEpisode(episode.id)
        dao.saveGeneratedScriptAtomic(
            episodes = listOf(updatedEpisode.toEntity()),
            shots = normalizedShots.map { it.toEntity() },
            project = project.copy(updatedAt = now).toEntity()
        )
        normalizedShots
    }

    suspend fun batchAdaptChaptersFaithfully(
        projectId: String,
        episodeIds: List<String> = emptyList(),
        targetShotCount: Int = 8,
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
    ): Result<Int> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val allEpisodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        require(allEpisodes.isNotEmpty()) { "当前项目暂无章节，无法批量拆解" }

        val targetEpisodes = if (episodeIds.isNotEmpty()) {
            val episodeById = allEpisodes.associateBy { it.id }
            episodeIds.mapNotNull { episodeById[it] }
                .distinctBy { it.id }
                .sortedBy { it.episodeNumber }
        } else {
            val unadaptedWithText = allEpisodes.filter { ep ->
                val hasText = ep.sourceNovelText.isNotBlank() || ep.synopsis.isNotBlank()
                hasText && dao.getEpisodeShots(ep.id).isEmpty()
            }
            unadaptedWithText.ifEmpty { allEpisodes }
        }
        require(targetEpisodes.isNotEmpty()) { "未找到指定的可拆解章节" }

        val total = targetEpisodes.size
        var successCount = 0
        var lastError: Throwable? = null

        targetEpisodes.forEachIndexed { index, ep ->
            currentCoroutineContext().ensureActive()
            val label = ep.title.trim().ifBlank { "第${ep.episodeNumber}章" }
            onProgress(index + 1, total, "正在忠实拆解（${index + 1}/$total）：$label")
            val adaptResult = adaptImportedChapterFaithfully(ep.id, targetShotCount)
            val err = adaptResult.exceptionOrNull()
            if (err is CancellationException) {
                throw err
            }
            if (adaptResult.isSuccess) {
                successCount++
            } else {
                lastError = err
            }
        }

        if (successCount == 0) {
            throw (lastError ?: IllegalStateException("批量章节忠实拆解全部失败"))
        }
        successCount
    }

    suspend fun extractStoryBibleFromNovel(projectId: String): Result<Pair<Int, Int>> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val episodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }

        val combinedText = buildStratifiedNovelSample(
            episodes = episodes,
            fallbackLogline = project.logline,
            maxChars = 12_000
        )
        require(combinedText.isNotBlank()) { "当前项目暂无可供提取全书圣经的小说正文或剧情简介" }

        val existingChars = dao.getCharacters(projectId).map { it.toDomain() }
        val existingScenes = dao.getScenes(projectId).map { it.toDomain() }
        val llmConfig = resolveLlmConfigForProject(projectId)

        val bibleResult = scriptGenerator.extractStoryBible(
            config = llmConfig,
            title = project.title,
            genre = project.genre,
            sampledNovelText = combinedText
        )
        val bibleErr = bibleResult.exceptionOrNull()
        if (bibleErr is CancellationException) throw bibleErr
        val storyBibleText = bibleResult.getOrDefault("").trim()

        val candidateChars = extractOfflineCharactersFromNovel(projectId, combinedText)
        val candidateScenes = extractOfflineScenesFromNovel(projectId, project.aspectRatio, combinedText)

        val existingCharNames = existingChars
            .map { it.name.trim().lowercase() }
            .filter { it.isNotBlank() }
            .toMutableSet()
        val newCharacters = mutableListOf<CharacterAsset>()
        candidateChars.forEach { char ->
            val key = char.name.trim().lowercase()
            if (key.isNotBlank() && existingCharNames.add(key)) {
                newCharacters.add(if (char.projectId == projectId) char else char.copy(projectId = projectId))
            }
        }

        val existingSceneNames = existingScenes
            .map { it.name.trim().lowercase() }
            .filter { it.isNotBlank() }
            .toMutableSet()
        val newScenes = mutableListOf<SceneAsset>()
        candidateScenes.forEach { scene ->
            val key = scene.name.trim().lowercase()
            if (key.isNotBlank() && existingSceneNames.add(key)) {
                newScenes.add(if (scene.projectId == projectId) scene else scene.copy(projectId = projectId))
            }
        }

        if (newCharacters.isNotEmpty()) {
            dao.upsertCharacters(newCharacters.map { it.toEntity() })
        }
        if (newScenes.isNotEmpty()) {
            newScenes.forEach { dao.upsertScene(it.toEntity()) }
        }

        val extractedDigest = buildString {
            if (storyBibleText.isNotBlank()) {
                append(storyBibleText)
            }
            if (newCharacters.isNotEmpty()) {
                if (isNotEmpty()) append("\n")
                append("【提取人物】").append(newCharacters.joinToString("、") { it.name })
            }
            if (newScenes.isNotEmpty()) {
                if (isNotEmpty()) append("\n")
                append("【提取场景】").append(newScenes.joinToString("、") { it.name })
            }
        }.trim()

        if (extractedDigest.isNotBlank()) {
            val currentNotes = project.storyBibleNotes.trim()
            val mergedNotes = when {
                currentNotes.isBlank() -> extractedDigest
                currentNotes.contains(extractedDigest) -> currentNotes
                else -> "$currentNotes\n\n$extractedDigest"
            }
            dao.upsertProject(
                project.copy(
                    storyBibleNotes = mergedNotes,
                    updatedAt = System.currentTimeMillis()
                ).toEntity()
            )
        }

        newCharacters.size to newScenes.size
    }

    internal fun buildStratifiedNovelSample(
        episodes: List<Episode>,
        fallbackLogline: String,
        maxChars: Int = 12_000
    ): String {
        val chapters = episodes
            .sortedBy { it.episodeNumber }
            .map { it.sourceNovelText.trim() }
            .filter { it.isNotEmpty() }
        if (chapters.isEmpty()) {
            return buildList {
                episodes.sortedBy { it.episodeNumber }.forEach { ep ->
                    val syn = ep.synopsis.trim()
                    if (syn.isNotEmpty()) add(syn)
                }
                val logline = fallbackLogline.trim()
                if (logline.isNotEmpty()) add(logline)
            }.joinToString("\n\n").take(maxChars).trim()
        }
        val fullText = chapters.joinToString("\n\n")
        if (fullText.length <= maxChars) {
            return fullText
        }
        val segmentBudget = ((maxChars - 64).coerceAtLeast(3) / 3).coerceAtLeast(1)
        val headSlice = if (chapters.size >= 3) {
            chapters.first().take(segmentBudget)
        } else {
            fullText.take(segmentBudget)
        }
        val midSlice = if (chapters.size >= 3) {
            val midChapter = chapters[chapters.size / 2]
            if (midChapter.length <= segmentBudget) {
                midChapter
            } else {
                val start = ((midChapter.length - segmentBudget) / 2).coerceAtLeast(0)
                midChapter.substring(start, (start + segmentBudget).coerceAtMost(midChapter.length))
            }
        } else {
            val midStart = ((fullText.length - segmentBudget) / 2).coerceAtLeast(0)
            fullText.substring(midStart, (midStart + segmentBudget).coerceAtMost(fullText.length))
        }
        val tailSlice = if (chapters.size >= 3) {
            chapters.last().takeLast(segmentBudget)
        } else {
            fullText.takeLast(segmentBudget)
        }
        return listOf(
            "【开篇采样】\n$headSlice",
            "【中段采样】\n$midSlice",
            "【尾声采样】\n$tailSlice"
        ).joinToString("\n\n").take(maxChars).trim()
    }

    suspend fun generateCharacterPortrait(characterId: String): Result<CharacterAsset> = runSuspendCatching {
        require(characterId.isNotBlank()) { "角色 ID 不能为空" }
        withContext(Dispatchers.IO) {
            val svc = imageService ?: error("文生图服务未初始化")
            val character = dao.getCharacter(characterId)?.toDomain() ?: error("未找到角色")
            val project = dao.getProject(character.projectId)?.toDomain() ?: error("项目不存在")
            val imgCfg = resolveImageConfigForProject(project.id)
            val estImageCost = estimateImageCallCostCny(imgCfg)
            if (estImageCost > 0.0) {
                assertWithinBudget(
                    projectId = project.id,
                    estimatedNextCostCny = estImageCost,
                    stageLabel = "角色定妆生图(${imgCfg.providerType.displayName})"
                )
            }
            val styleControls = getProjectStyleControls(project.id)
            val res = svc.generateCharacterPortrait(
                config = imgCfg,
                character = character,
                project = project,
                outputFileName = "char_${character.id}_${System.currentTimeMillis()}",
                seed = styleControls.globalSeed
            )
            if (res.usedRemote && estImageCost > 0.0) {
                actualCostLedger.append(
                    ActualCostLedgerEntry(
                        id = UUID.randomUUID().toString(),
                        timestamp = System.currentTimeMillis(),
                        shotId = character.id,
                        providerId = imgCfg.providerType.id,
                        providerName = imgCfg.providerType.displayName,
                        modelName = imgCfg.modelName,
                        action = "IMAGE_PORTRAIT",
                        durationSeconds = 0,
                        amountCny = estImageCost,
                        outcome = "SUCCEEDED",
                        costBasis = "provider_rate_estimate",
                        stage = "IMAGE",
                        projectId = project.id,
                        episodeId = "",
                        quantity = 1.0,
                        unit = "image"
                    )
                )
            }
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
            val imgCfg = resolveImageConfigForProject(project.id)
            val estImageCost = estimateImageCallCostCny(imgCfg)
            if (estImageCost > 0.0) {
                assertWithinBudget(
                    projectId = project.id,
                    estimatedNextCostCny = estImageCost,
                    stageLabel = "场景概念生图(${imgCfg.providerType.displayName})"
                )
            }
            val styleControls = getProjectStyleControls(project.id)
            val res = svc.generateSceneConceptArt(
                config = imgCfg,
                scene = scene,
                project = project,
                outputFileName = "scene_${scene.id}_${System.currentTimeMillis()}",
                seed = styleControls.globalSeed
            )
            if (res.usedRemote && estImageCost > 0.0) {
                actualCostLedger.append(
                    ActualCostLedgerEntry(
                        id = UUID.randomUUID().toString(),
                        timestamp = System.currentTimeMillis(),
                        shotId = scene.id,
                        providerId = imgCfg.providerType.id,
                        providerName = imgCfg.providerType.displayName,
                        modelName = imgCfg.modelName,
                        action = "IMAGE_SCENE",
                        durationSeconds = 0,
                        amountCny = estImageCost,
                        outcome = "SUCCEEDED",
                        costBasis = "provider_rate_estimate",
                        stage = "IMAGE",
                        projectId = project.id,
                        episodeId = "",
                        quantity = 1.0,
                        unit = "image"
                    )
                )
            }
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

    suspend fun batchGenerateProjectVisualAssets(
        projectId: String,
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
    ): Result<Pair<Int, Int>> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val allCharacters = dao.getCharacters(projectId).map { it.toDomain() }
        val allScenes = dao.getScenes(projectId).map { it.toDomain() }

        val (missingCharacters, missingScenes) = withContext(Dispatchers.IO) {
            val chars = allCharacters.filter { resolveExistingLocalFile(it.referenceImageUrl) == null }
            val scenes = allScenes.filter {
                resolveExistingLocalFile(it.localImagePath) == null &&
                    resolveExistingLocalFile(it.referenceImageUrl) == null
            }
            chars to scenes
        }

        val total = missingCharacters.size + missingScenes.size
        if (total == 0) {
            onProgress(0, 0, "所有角色定妆与场景概念图已就绪")
            return@runSuspendCatching 0 to 0
        }

        var completedSteps = 0
        var charSuccessCount = 0
        var sceneSuccessCount = 0

        for (character in missingCharacters) {
            currentCoroutineContext().ensureActive()
            completedSteps++
            val label = character.name.trim().ifBlank { character.id }
            onProgress(completedSteps, total, "正在生成角色定妆（$completedSteps/$total）：$label")
            val res = generateCharacterPortrait(character.id)
            val err = res.exceptionOrNull()
            if (err is CancellationException) throw err
            if (res.isSuccess) {
                charSuccessCount++
            }
        }

        for (scene in missingScenes) {
            currentCoroutineContext().ensureActive()
            completedSteps++
            val label = scene.name.trim().ifBlank { scene.id }
            onProgress(completedSteps, total, "正在生成场景概念（$completedSteps/$total）：$label")
            val res = generateSceneConceptArt(scene.id)
            val err = res.exceptionOrNull()
            if (err is CancellationException) throw err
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
        val ttsCfg = resolveTtsConfigForProject(character.projectId)
        val charSpeed = getCharacterVoiceSpeed(character.id)
        val effectiveTtsCfg = ttsCfg.copy(speed = charSpeed)
        val voiceId = character.voiceId.takeIf { it.isNotBlank() } ?: effectiveTtsCfg.defaultVoiceId
        val outputBaseName = "audition_${character.id}_${System.currentTimeMillis()}"

        val audioFile = if (cloudTtsService != null) {
            val estTtsCost = estimateTtsCallCostCny(effectiveTtsCfg, line)
            if (estTtsCost > 0.0) {
                assertWithinBudget(
                    projectId = character.projectId,
                    estimatedNextCostCny = estTtsCost,
                    stageLabel = "角色试听配音(${effectiveTtsCfg.providerType.displayName})"
                )
            }
            val ttsResult = cloudTtsService.synthesizeDialogue(
                config = effectiveTtsCfg,
                text = line,
                voiceId = voiceId,
                outputBaseName = outputBaseName,
                referenceAudioPath = character.voiceReferencePath,
                referenceAudioUrl = character.voiceReferenceUrl
            )
            if (ttsResult.usedRemote && !ttsResult.cacheHit && estTtsCost > 0.0) {
                actualCostLedger.append(
                    ActualCostLedgerEntry(
                        id = UUID.randomUUID().toString(),
                        timestamp = System.currentTimeMillis(),
                        shotId = character.id,
                        providerId = effectiveTtsCfg.providerType.id,
                        providerName = effectiveTtsCfg.providerType.displayName,
                        modelName = effectiveTtsCfg.modelName,
                        action = "TTS_AUDITION",
                        durationSeconds = ((ttsResult.durationMs + 999L) / 1000L).toInt().coerceAtLeast(0),
                        amountCny = estTtsCost,
                        outcome = "SUCCEEDED",
                        costBasis = "provider_rate_estimate",
                        stage = "TTS",
                        projectId = character.projectId,
                        episodeId = "",
                        quantity = line.trim().length.toDouble(),
                        unit = "chars"
                    )
                )
            }
            ttsResult.audioFile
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
        val imgCfg = resolveImageConfigForProject(project.id)
        val turnaroundCharacterIds = getTurnaroundCharacterIds(project.id)
        val styleControls = getProjectStyleControls(project.id)
        val effectiveProject = applyStyleControlsToProject(project, styleControls)
        val continuityDirectives = resolveContinuityDirectivesForShot(
            projectId = project.id,
            shot = shot,
            characters = chars,
            scene = scene
        )
        val prompt = PromptCompiler.compileKeyframePrompt(
            project = effectiveProject,
            shot = shot,
            characters = chars,
            scene = scene,
            turnaroundCharacterIds = turnaroundCharacterIds,
            continuityDirectives = continuityDirectives
        )
        val refUrls = buildList {
            chars.filter { it.id in shot.characterIds && it.referenceImageUrl.isNotBlank() }
                .forEach { add(it.referenceImageUrl) }
            scene?.referenceImageUrl?.takeIf { it.isNotBlank() }?.let { add(it) }
            styleControls.moodboardUrl.trim().takeIf {
                it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
            }?.let { add(it) }
        }.distinct()
        val estImageCost = estimateImageCallCostCny(imgCfg)
        if (estImageCost > 0.0) {
            assertWithinBudget(
                projectId = project.id,
                estimatedNextCostCny = estImageCost,
                stageLabel = "分镜关键帧生图(${imgCfg.providerType.displayName})"
            )
        }
        val generated = svc.generateKeyframe(
            config = imgCfg,
            prompt = prompt,
            shotLabel = "镜#${shot.shotIndex} · ${shot.scale.label}",
            outputName = "kf_${shot.id}_${System.currentTimeMillis()}",
            accentColor = project.coverColorStart,
            secondaryColor = project.coverColorEnd,
            referenceImageUrls = refUrls,
            aspectRatio = effectiveProject.aspectRatio,
            seed = styleControls.globalSeed
        )
        if (generated.usedRemote && estImageCost > 0.0) {
            actualCostLedger.append(
                ActualCostLedgerEntry(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    shotId = shot.id,
                    providerId = imgCfg.providerType.id,
                    providerName = imgCfg.providerType.displayName,
                    modelName = imgCfg.modelName,
                    action = "IMAGE_KEYFRAME",
                    durationSeconds = 0,
                    amountCny = estImageCost,
                    outcome = "SUCCEEDED",
                    costBasis = "provider_rate_estimate",
                    stage = "IMAGE",
                    projectId = project.id,
                    episodeId = shot.episodeId,
                    quantity = 1.0,
                    unit = "image"
                )
            )
        }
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

    @OptIn(UnstableApi::class)
    suspend fun generateShotAudio(shotId: String): Result<StoryboardShot> = runSuspendCatching {
        val tts = cloudTtsService ?: error("配音服务未初始化")
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
        val hasNarration = shot.narration.isNotBlank()
        val hasDialogue = shot.dialogue.isNotBlank()
        require(hasNarration || hasDialogue) { "当前分镜没有台词或旁白，无法生成配音" }

        val ttsCfg = resolveTtsConfigForProject(shot.projectId)
        val glossary = getProjectGlossary(shot.projectId)
        val spokenNarration = applyPronunciationGlossary(shot.narration, glossary.pronunciationMap)
        val chars = if (hasDialogue) dao.getCharacters(shot.projectId).map { it.toDomain() } else emptyList()
        val dialogueTurns = if (hasDialogue) {
            parseDialogueTurns(shot.dialogue, chars, shot.characterIds)
                .map { turn ->
                    turn.copy(text = applyPronunciationGlossary(turn.text, glossary.pronunciationMap))
                }
                .filter { it.text.isNotBlank() }
        } else {
            emptyList()
        }
        val timestamp = System.currentTimeMillis()

        data class PlannedSpeechSegment(
            val config: TtsModelConfig,
            val text: String,
            val voiceId: String,
            val outputBaseName: String,
            val referenceAudioPath: String = "",
            val referenceAudioUrl: String = ""
        )

        val plannedSegments = buildList {
            if (hasNarration && spokenNarration.isNotBlank()) {
                val project = dao.getProject(shot.projectId)?.toDomain()
                val narratorVoiceId = project?.narratorVoiceId?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: ttsCfg.defaultVoiceId
                add(
                    PlannedSpeechSegment(
                        config = ttsCfg,
                        text = spokenNarration,
                        voiceId = narratorVoiceId,
                        outputBaseName = "tts_${shot.id}_narration_$timestamp"
                    )
                )
            }
            dialogueTurns.forEachIndexed { index, turn ->
                val speaker = turn.speaker
                val voiceId = speaker?.voiceId?.takeIf { it.isNotBlank() } ?: ttsCfg.defaultVoiceId
                val speakerSpeed = speaker?.id?.let { getCharacterVoiceSpeed(it) } ?: ttsCfg.speed
                val baseName = if (!hasNarration && dialogueTurns.size == 1) {
                    "tts_${shot.id}_$timestamp"
                } else {
                    "tts_${shot.id}_turn_${index}_$timestamp"
                }
                add(
                    PlannedSpeechSegment(
                        config = ttsCfg.copy(speed = speakerSpeed),
                        text = turn.text,
                        voiceId = voiceId,
                        outputBaseName = baseName,
                        referenceAudioPath = speaker?.voiceReferencePath.orEmpty(),
                        referenceAudioUrl = speaker?.voiceReferenceUrl.orEmpty()
                    )
                )
            }
        }
        require(plannedSegments.isNotEmpty()) { "当前分镜没有台词或旁白，无法生成配音" }

        val estTotalTtsCost = plannedSegments.sumOf { seg ->
            estimateTtsCallCostCny(seg.config, seg.text)
        }
        if (estTotalTtsCost > 0.0) {
            assertWithinBudget(
                projectId = shot.projectId,
                estimatedNextCostCny = estTotalTtsCost,
                stageLabel = "配音合成(${ttsCfg.providerType.displayName})"
            )
        }

        val (finalAudioFile, finalDurationMs) = if (plannedSegments.size == 1) {
            val seg = plannedSegments.first()
            val result = tts.synthesizeDialogue(
                config = seg.config,
                text = seg.text,
                voiceId = seg.voiceId,
                outputBaseName = seg.outputBaseName,
                emotion = shot.emotionMood,
                referenceAudioPath = seg.referenceAudioPath,
                referenceAudioUrl = seg.referenceAudioUrl
            )
            if (result.usedRemote && !result.cacheHit) {
                val segCost = estimateTtsCallCostCny(seg.config, seg.text)
                if (segCost > 0.0) {
                    actualCostLedger.append(
                        ActualCostLedgerEntry(
                            id = UUID.randomUUID().toString(),
                            timestamp = System.currentTimeMillis(),
                            shotId = shot.id,
                            providerId = seg.config.providerType.id,
                            providerName = seg.config.providerType.displayName,
                            modelName = seg.config.modelName,
                            action = "TTS_SYNTHESIS",
                            durationSeconds = ((result.durationMs + 999L) / 1000L).toInt().coerceAtLeast(0),
                            amountCny = segCost,
                            outcome = "SUCCEEDED",
                            costBasis = "provider_rate_estimate",
                            stage = "TTS",
                            projectId = shot.projectId,
                            episodeId = shot.episodeId,
                            quantity = seg.text.trim().length.toDouble(),
                            unit = "chars"
                        )
                    )
                }
            }
            val durationMs = result.durationMs.takeIf { it > 0L }
                ?: withContext(Dispatchers.IO) {
                    GainAndFadeAudioProcessor.readWavDurationMs(result.audioFile)
                }
            result.audioFile to durationMs
        } else {
            val tempTurnFiles = mutableListOf<File>()
            var mergedFile: File? = null
            var fallbackDurationSumMs = 0L
            try {
                for (seg in plannedSegments) {
                    val segResult = tts.synthesizeDialogue(
                        config = seg.config,
                        text = seg.text,
                        voiceId = seg.voiceId,
                        outputBaseName = seg.outputBaseName,
                        emotion = shot.emotionMood,
                        referenceAudioPath = seg.referenceAudioPath,
                        referenceAudioUrl = seg.referenceAudioUrl
                    )
                    tempTurnFiles.add(segResult.audioFile)
                    fallbackDurationSumMs += segResult.durationMs
                    if (segResult.usedRemote && !segResult.cacheHit) {
                        val segCost = estimateTtsCallCostCny(seg.config, seg.text)
                        if (segCost > 0.0) {
                            actualCostLedger.append(
                                ActualCostLedgerEntry(
                                    id = UUID.randomUUID().toString(),
                                    timestamp = System.currentTimeMillis(),
                                    shotId = shot.id,
                                    providerId = seg.config.providerType.id,
                                    providerName = seg.config.providerType.displayName,
                                    modelName = seg.config.modelName,
                                    action = "TTS_SYNTHESIS",
                                    durationSeconds = ((segResult.durationMs + 999L) / 1000L).toInt().coerceAtLeast(0),
                                    amountCny = segCost,
                                    outcome = "SUCCEEDED",
                                    costBasis = "provider_rate_estimate",
                                    stage = "TTS",
                                    projectId = shot.projectId,
                                    episodeId = shot.episodeId,
                                    quantity = seg.text.trim().length.toDouble(),
                                    unit = "chars"
                                )
                            )
                        }
                    }
                }
                val silenceGapMs = 280
                val targetFile = withContext(Dispatchers.IO) {
                    if (!audioDir.exists()) audioDir.mkdirs()
                    val out = File(audioDir, "tts_${shot.id}_multi_$timestamp.wav")
                    GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
                        wavFiles = tempTurnFiles,
                        silenceGapMs = silenceGapMs,
                        outputFile = out
                    )
                }
                mergedFile = targetFile
                val durationMs = withContext(Dispatchers.IO) {
                    GainAndFadeAudioProcessor.readWavDurationMs(targetFile)
                        .takeIf { it > 0L }
                        ?: (fallbackDurationSumMs + silenceGapMs.toLong() * (tempTurnFiles.size - 1).coerceAtLeast(0))
                }
                targetFile to durationMs
            } finally {
                withContext(Dispatchers.IO + NonCancellable) {
                    val protectedCanonical = runCatching { mergedFile?.canonicalFile }.getOrNull()
                    tempTurnFiles.forEach { tempFile ->
                        runCatching {
                            val tempCanonical = runCatching { tempFile.canonicalFile }.getOrNull()
                            if (tempFile.exists() && (protectedCanonical == null || tempCanonical != protectedCanonical)) {
                                tempFile.delete()
                            }
                        }
                    }
                }
            }
        }

        val latestShot = dao.getShot(shotId)?.toDomain() ?: shot
        val hadLipSync = latestShot.lipSyncedVideoPath.isNotBlank()
        var rolledBackVideoPath = latestShot.localVideoPath
        var restoredTakeId: String? = null
        if (hadLipSync) {
            val lipPath = latestShot.lipSyncedVideoPath.trim()
            if (latestShot.localVideoPath.trim() == lipPath) {
                val existingTakes = dao.getShotTakes(latestShot.id).map { it.toDomain() }
                val nonLipSyncTakes = existingTakes.filter { take ->
                    val path = take.localVideoPath.trim()
                    path.isNotEmpty() && path != lipPath && !isLipSyncTake(take, latestShot)
                }
                val bestOriginalTake = withContext(Dispatchers.IO) {
                    nonLipSyncTakes.firstOrNull { take ->
                        val f = File(take.localVideoPath.trim())
                        f.exists() && f.isFile && f.length() > 0L
                    }
                } ?: nonLipSyncTakes.firstOrNull()

                if (bestOriginalTake != null) {
                    rolledBackVideoPath = bestOriginalTake.localVideoPath
                    restoredTakeId = bestOriginalTake.id
                } else {
                    val diskFallback = withContext(Dispatchers.IO) {
                        listShotTakes(latestShot.id).firstOrNull { record ->
                            val path = record.filePath.trim()
                            path.isNotEmpty() && path != lipPath && File(path).let { it.exists() && it.length() > 0L }
                        }?.filePath
                    }
                    rolledBackVideoPath = diskFallback.orEmpty()
                }
            }
        }
        val updated = latestShot.copy(
            localAudioPath = finalAudioFile.absolutePath,
            audioDurationMs = finalDurationMs,
            localVideoPath = rolledBackVideoPath,
            lipSyncedVideoPath = if (hadLipSync) "" else latestShot.lipSyncedVideoPath,
            updatedAt = System.currentTimeMillis()
        )
        if (restoredTakeId != null) {
            dao.selectShotTakeAtomic(latestShot.id, restoredTakeId, updated.toEntity())
        } else {
            dao.upsertShot(updated.toEntity())
        }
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
        require(shot.dialogue.isNotBlank() || shot.narration.isBlank()) { "当前分镜为纯旁白镜头，无需进行人物对口型" }
        require(shot.remoteVideoUrl.isNotBlank()) { "请先使用云端视频模型生成带公网地址的视频" }
        var resolvedAudioUrl = audioPublicUrl.trim()
        if (resolvedAudioUrl.isBlank() && shot.localAudioPath.isNotBlank()) {
            val audioFile = File(shot.localAudioPath)
            withContext(Dispatchers.IO) {
                svc.validateAudioFile(audioFile).getOrThrow()
            }
            val uploader = imageHostUploader
            if (uploader != null) {
                val audioHostCfg = configStore.getAudioHostConfig().takeIf {
                    it.enabled && (it.uploadUrl.isNotBlank() || it.publicUrlOverride.isNotBlank())
                }
                val imageHostCfg = configStore.getImageHostConfig()
                if (audioHostCfg != null) {
                    resolvedAudioUrl = if (isImageHostReady(imageHostCfg)) {
                        runSuspendCatching { uploader.uploadAudio(audioHostCfg, audioFile) }.getOrDefault("")
                    } else {
                        uploader.uploadAudio(audioHostCfg, audioFile)
                    }
                }
                if (resolvedAudioUrl.isBlank() && isImageHostReady(imageHostCfg)) {
                    resolvedAudioUrl = uploader.uploadFile(
                        config = imageHostCfg,
                        file = audioFile,
                        mimeType = if (shot.localAudioPath.endsWith(".wav", true)) "audio/wav" else "audio/mpeg"
                    )
                }
            }
        }
        require(resolvedAudioUrl.isNotBlank()) { "请先配置音频托管或图床/文件上传网关，将本地配音上传为公网音频 URL" }
        val cfg = resolveLipSyncConfigForProject(shot.projectId)
        val estLipSyncCost = estimateLipSyncCallCostCny(cfg)
        if (estLipSyncCost > 0.0) {
            assertWithinBudget(
                projectId = shot.projectId,
                estimatedNextCostCny = estLipSyncCost,
                stageLabel = "对口型(${cfg.providerType.displayName})"
            )
        }
        val audioDurationSeconds = ((shot.audioDurationMs + 999L) / 1000L).toInt().coerceAtLeast(1)
        val syncedFile = svc.applyLipSync(
            config = cfg,
            videoUrl = shot.remoteVideoUrl,
            audioUrl = resolvedAudioUrl,
            shotId = shot.id,
            audioDurationSeconds = audioDurationSeconds
        )
        val syncedValid = withContext(Dispatchers.IO) { syncedFile.exists() && syncedFile.length() > 0L }
        require(syncedValid) { "对口型生成的视频文件无效" }
        if (estLipSyncCost > 0.0) {
            actualCostLedger.append(
                ActualCostLedgerEntry(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    shotId = shot.id,
                    providerId = cfg.providerType.id,
                    providerName = cfg.providerType.displayName,
                    modelName = cfg.providerType.id,
                    action = "LIP_SYNC",
                    durationSeconds = audioDurationSeconds,
                    amountCny = estLipSyncCost,
                    outcome = "SUCCEEDED",
                    costBasis = "provider_rate_estimate",
                    stage = "LIP_SYNC",
                    projectId = shot.projectId,
                    episodeId = shot.episodeId,
                    quantity = 1.0,
                    unit = "shot"
                )
            )
        }
        val latestShot = dao.getShot(shotId)?.toDomain() ?: shot
        val originalVideoPath = latestShot.localVideoPath.trim()
        if (originalVideoPath.isNotBlank() &&
            originalVideoPath != syncedFile.absolutePath &&
            originalVideoPath != latestShot.lipSyncedVideoPath.trim()
        ) {
            val existingTakes = dao.getShotTakes(latestShot.id)
            val alreadyBackedUp = existingTakes.any { it.localVideoPath.trim() == originalVideoPath }
            if (!alreadyBackedUp) {
                withContext(Dispatchers.IO) {
                    archiveCurrentShotVideoIfNeeded(latestShot)
                }
                dao.upsertShotTake(
                    ShotTake(
                        id = "take_pre_lipsync_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                        shotId = latestShot.id,
                        projectId = latestShot.projectId,
                        providerId = latestShot.providerId,
                        modelName = latestShot.modelName,
                        remoteVideoUrl = latestShot.remoteVideoUrl,
                        localVideoPath = originalVideoPath,
                        isSelected = false,
                        createdAt = System.currentTimeMillis(),
                        note = "对口型前原视频备份"
                    ).toEntity()
                )
            }
        }
        val now = System.currentTimeMillis()
        val lipSyncTake = ShotTake(
            id = "take_lipsync_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            shotId = latestShot.id,
            projectId = latestShot.projectId,
            providerId = latestShot.providerId,
            modelName = cfg.providerType.id.ifBlank { latestShot.modelName },
            remoteVideoUrl = latestShot.remoteVideoUrl,
            localVideoPath = syncedFile.absolutePath,
            isSelected = true,
            createdAt = now,
            note = "对口型成片"
        )
        val updated = latestShot.copy(
            lipSyncedVideoPath = syncedFile.absolutePath,
            localVideoPath = syncedFile.absolutePath,
            audioOffsetMs = 0L,
            updatedAt = now
        )
        dao.upsertShotTake(lipSyncTake.toEntity())
        dao.selectShotTakeAtomic(latestShot.id, lipSyncTake.id, updated.toEntity())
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
        val projectId = shots.firstOrNull { it.projectId.isNotBlank() }?.projectId
            ?: dao.getEpisode(episodeId)?.projectId.orEmpty()
        val routing = if (projectId.isNotBlank()) {
            withContext(Dispatchers.IO) { projectModelRoutingStore.getEffectiveRouting(projectId) }
        } else {
            null
        }
        val routedVideoProviderId = routing?.videoProviderId?.trim().orEmpty()
        val activeProviderId = configStore.activeProviderIdFlow.first()
        val resolvedProviderId = when {
            routedVideoProviderId.isNotBlank() -> routedVideoProviderId
            activeProviderId != VideoProviderType.LOCAL_DEMO.id -> activeProviderId
            else -> shots.firstOrNull { it.providerId.isNotBlank() }?.providerId ?: activeProviderId
        }
        val videoProvider = VideoProviderType.entries.firstOrNull { it.id == resolvedProviderId }
            ?: VideoProviderType.LOCAL_DEMO
        val imgCfg = if (projectId.isNotBlank()) resolveImageConfigForProject(projectId) else configStore.getImageConfig()
        val ttsCfg = if (projectId.isNotBlank()) resolveTtsConfigForProject(projectId) else configStore.getTtsConfig()
        val lipSyncCfg = if (projectId.isNotBlank()) resolveLipSyncConfigForProject(projectId) else configStore.getLipSyncConfig()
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

    suspend fun estimateBookRemainingCost(
        projectId: String,
        targetShotsPerUnadaptedChapter: Int = 8
    ): ProductionCostEstimate {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val episodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        val existingShots = dao.getProjectShots(projectId).map { it.toDomain() }
        val routing = withContext(Dispatchers.IO) { projectModelRoutingStore.getEffectiveRouting(projectId) }
        val routedVideoProviderId = routing.videoProviderId.trim()
        val activeProviderId = configStore.activeProviderIdFlow.first()
        val resolvedProviderId = when {
            routedVideoProviderId.isNotBlank() -> routedVideoProviderId
            activeProviderId != VideoProviderType.LOCAL_DEMO.id -> activeProviderId
            else -> project.defaultProviderId.ifBlank { activeProviderId }
        }
        val baseVideoConfig = configStore.getProviderConfig(resolvedProviderId)
        val videoConfig = baseVideoConfig.copy(
            modelName = routing.videoModelName.trim().ifBlank { baseVideoConfig.modelName },
            defaultResolution = routing.videoResolution.trim().ifBlank { baseVideoConfig.defaultResolution }
        )
        val imageConfig = resolveImageConfigForProject(projectId)
        val ttsConfig = resolveTtsConfigForProject(projectId)
        val lipSyncConfig = resolveLipSyncConfigForProject(projectId)
        return ProductionCostEstimator.estimateBookRemainingCost(
            project = project,
            episodes = episodes,
            existingShots = existingShots,
            targetShotsPerUnadaptedChapter = targetShotsPerUnadaptedChapter,
            videoConfig = videoConfig,
            imageConfig = imageConfig,
            ttsConfig = ttsConfig,
            lipSyncConfig = lipSyncConfig
        )
    }

    suspend fun checkProjectLongFormReadiness(projectId: String): List<PreflightCheckItem> {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val llmConfig = resolveLlmConfigForProject(projectId)
        val ttsConfig = resolveTtsConfigForProject(projectId)
        return ProductionPreflightChecker().checkLongFormReadiness(
            project = project,
            llmConfig = llmConfig,
            ttsConfig = ttsConfig
        )
    }

    suspend fun duplicateProject(projectId: String): Result<DramaProject> = runSuspendCatching {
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

        val remapped = withContext(Dispatchers.IO) {
            val backupDir = File(exportsDir, "backups").apply { if (!exists()) mkdirs() }
            val tempBackupFile = File(backupDir, ".tmp_clone_${UUID.randomUUID().toString().take(8)}.json")
            try {
                ProjectBackupManager.exportProjectToFile(
                    project = project,
                    characters = characters,
                    scenes = scenes,
                    episodes = episodes,
                    shots = shots,
                    takes = takes,
                    outputFile = tempBackupFile
                )
                ProjectBackupManager.importProjectBackup(tempBackupFile)
            } finally {
                runCatching { if (tempBackupFile.exists()) tempBackupFile.delete() }
            }
        }

        val clonedProject = remapped.project.copy(
            title = "${remapped.project.title} (副本)",
            isPublishedToTheater = false,
            updatedAt = System.currentTimeMillis()
        )
        val createdClonedFiles = mutableListOf<File>()
        val (clonedCharacters, clonedScenes, clonedEpisodes, clonedShots, clonedTakes) = withContext(Dispatchers.IO) {
            val copiedByCanonical = LinkedHashMap<String, String>()
            fun cloneLocalPath(rawPath: String, targetDir: File, prefix: String): String {
                val trimmed = rawPath.trim()
                if (trimmed.isEmpty() ||
                    trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true) ||
                    trimmed.startsWith("content://", ignoreCase = true) ||
                    trimmed.startsWith("android.resource://", ignoreCase = true)
                ) {
                    return rawPath
                }
                val srcFile = File(trimmed)
                if (!srcFile.exists() || !srcFile.isFile) return rawPath
                val canonicalKey = runCatching { srcFile.canonicalPath }.getOrDefault(srcFile.absolutePath)
                copiedByCanonical[canonicalKey]?.let { return it }
                if (!targetDir.exists()) targetDir.mkdirs()
                val ext = srcFile.extension
                    .trim()
                    .lowercase(Locale.US)
                    .replace(Regex("[^a-z0-9]"), "")
                    .ifBlank { "bin" }
                val dstFile = File(targetDir, "${prefix}_${UUID.randomUUID().toString().take(8)}.$ext")
                atomicCopyFile(srcFile, dstFile)
                createdClonedFiles.add(dstFile)
                copiedByCanonical[canonicalKey] = dstFile.absolutePath
                return dstFile.absolutePath
            }

            val charsCloned = remapped.characters.map { ch ->
                ch.copy(
                    voiceReferencePath = cloneLocalPath(ch.voiceReferencePath, audioDir, "clone_voice_${sanitizeToken(ch.id, "char")}"),
                    referenceImageUrl = cloneLocalPath(ch.referenceImageUrl, keyframesDir, "clone_char_${sanitizeToken(ch.id, "char")}")
                )
            }
            val scenesCloned = remapped.scenes.map { sc ->
                sc.copy(
                    localImagePath = cloneLocalPath(sc.localImagePath, keyframesDir, "clone_scene_${sanitizeToken(sc.id, "scene")}"),
                    referenceImageUrl = cloneLocalPath(sc.referenceImageUrl, keyframesDir, "clone_scene_ref_${sanitizeToken(sc.id, "scene")}")
                )
            }
            val epsCloned = remapped.episodes.map { ep ->
                ep.copy(
                    exportedVideoPath = cloneLocalPath(ep.exportedVideoPath, exportsDir, "clone_ep_${sanitizeToken(ep.id, "ep")}")
                )
            }
            val shotsCloned = remapped.shots.map { sh ->
                sh.copy(
                    localVideoPath = cloneLocalPath(sh.localVideoPath, shotsDir, "clone_shot_${sanitizeToken(sh.id, "shot")}"),
                    lipSyncedVideoPath = cloneLocalPath(sh.lipSyncedVideoPath, shotsDir, "clone_lipsync_${sanitizeToken(sh.id, "shot")}"),
                    keyframeLocalPath = cloneLocalPath(sh.keyframeLocalPath, keyframesDir, "clone_kf_${sanitizeToken(sh.id, "shot")}"),
                    firstFrameUrl = cloneLocalPath(sh.firstFrameUrl, keyframesDir, "clone_ff_${sanitizeToken(sh.id, "shot")}"),
                    lastFrameUrl = cloneLocalPath(sh.lastFrameUrl, keyframesDir, "clone_lf_${sanitizeToken(sh.id, "shot")}"),
                    localAudioPath = cloneLocalPath(sh.localAudioPath, audioDir, "clone_audio_${sanitizeToken(sh.id, "shot")}")
                )
            }
            val takesCloned = remapped.takes.map { tk ->
                tk.copy(
                    localVideoPath = cloneLocalPath(tk.localVideoPath, shotTakesDir(tk.shotId), "clone_take_${sanitizeToken(tk.id, "take")}")
                )
            }
            CloneAssetsBundle(charsCloned, scenesCloned, epsCloned, shotsCloned, takesCloned)
        }
        try {
            dao.upsertProject(clonedProject.toEntity())
            if (clonedCharacters.isNotEmpty()) {
                dao.upsertCharacters(clonedCharacters.map { it.toEntity() })
            }
            clonedScenes.forEach { dao.upsertScene(it.toEntity()) }
            if (clonedEpisodes.isNotEmpty()) {
                dao.upsertEpisodes(clonedEpisodes.map { it.toEntity() })
            }
            if (clonedShots.isNotEmpty()) {
                dao.upsertShots(clonedShots.map { it.toEntity() })
            }
            clonedTakes.forEach { dao.upsertShotTake(it.toEntity()) }
            clonedProject
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                runCatching { dao.deleteProjectCascadeAll(clonedProject.id, emptyList()) }
                withContext(Dispatchers.IO) {
                    createdClonedFiles.forEach { file -> runCatching { file.delete() } }
                }
            }
            throw t
        }
    }

    suspend fun exportPortableProjectZip(projectId: String): Result<File> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val safeId = projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "proj" }
        val outputZipFile = withContext(Dispatchers.IO) {
            val backupDir = File(exportsDir, "backups").apply { if (!exists()) mkdirs() }
            File(backupDir, "huangguo_portable_${safeId}_${System.currentTimeMillis()}.zip")
        }
        exportPortableProjectArchive(projectId, outputZipFile).getOrThrow()
    }

    suspend fun exportPortableProjectArchive(
        projectId: String,
        outputZipFile: File
    ): Result<File> = runSuspendCatching {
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

        val projectEpisodeIds = episodes.map { it.id }.toSet()
        val projectShotIds = shots.map { it.id }.toSet()

        val sidecarBundle = withContext(Dispatchers.IO) {
            val glossaryJson = try {
                glossaryFile(projectId)
                    .takeIf { it.exists() && it.isFile }
                    ?.readText(Charsets.UTF_8)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

            val lockedShotIds = getLockedShotIds()
                .filterTo(LinkedHashSet()) { it in projectShotIds }

            val episodeBgmFiles = LinkedHashMap<String, File>()
            for (episode in episodes) {
                val bgmPath = getEpisodeBgmPath(episode.id)
                if (bgmPath.isNotBlank()) {
                    val file = File(bgmPath)
                    if (file.exists() && file.isFile && file.length() > 0L) {
                        episodeBgmFiles[episode.id] = file
                    }
                }
            }

            val shotTakeFiles = LinkedHashMap<String, List<File>>()
            for (shot in shots) {
                val dir = shotTakesDir(shot.id)
                if (dir.exists() && dir.isDirectory) {
                    val files = dir.listFiles()
                        ?.filter { it.isFile && it.length() > 0L && !isOrphanedTempFile(it) }
                        ?.sortedBy { parseTakeTimestamp(it) }
                        .orEmpty()
                    if (files.isNotEmpty()) {
                        shotTakeFiles[shot.id] = files
                    }
                }
            }

            val costLedgerLines = collectProjectCostLedgerLines(
                projectId = projectId,
                projectEpisodeIds = projectEpisodeIds,
                projectShotIds = projectShotIds
            )

            val lastActiveEpisodeId = getLastActiveEpisodeId(projectId)
                ?.takeIf { projectEpisodeIds.isEmpty() || it in projectEpisodeIds }

            val reviewNotesJson = shotReviewNoteStore.exportProjectNotesJson(projectId)

            val characterTurnaroundFiles = LinkedHashMap<String, File>()
            for (character in characters) {
                val turnaroundFile = getCharacterTurnaroundFile(character.id)
                if (turnaroundFile != null) {
                    characterTurnaroundFiles[character.id] = turnaroundFile
                }
            }

            val mergedPresets = LinkedHashMap<String, PromptPreset>()
            listOf(primarySidecarStoreDir(), sidecarRootDir)
                .distinctBy { it.absolutePath }
                .forEach { dir ->
                    runCatching { PromptPresetStore(dir).listCustomPresets() }
                        .getOrDefault(emptyList())
                        .forEach { preset -> mergedPresets.putIfAbsent(preset.id, preset) }
                }
            val promptPresetsJson = mergedPresets.values.toList()
                .takeIf { it.isNotEmpty() }
                ?.let { PromptPresetStore.encodePresetsJson(it) }

            val mergedContinuity = LinkedHashMap<String, ContinuityEntry>()
            continuityCandidateDirs().forEach { dir ->
                runCatching { ContinuityStateStore(dir).listEntries(projectId) }
                    .getOrDefault(emptyList())
                    .forEach { entry -> mergedContinuity.putIfAbsent(entry.id, entry) }
            }
            val continuityLedgerJson = mergedContinuity.values.toList()
                .takeIf { it.isNotEmpty() }
                ?.let { ContinuityStateStore.encodePayloadJson(projectId, it) }

            val styleControls = getProjectStyleControls(projectId)
            val styleControlsJson = if (
                styleControls.moodboardLocalPath.isNotBlank() ||
                styleControls.moodboardUrl.isNotBlank() ||
                styleControls.globalSeed != null
            ) {
                runCatching { repoJson.encodeToString(styleControls) }.getOrNull()
            } else {
                null
            }

            val projectCharIds = characters.map { it.id }.toSet()
            val projectVoiceSpeeds = getCharacterVoiceSpeedMap()
                .filterKeys { it in projectCharIds }
            val characterVoiceSpeedsJson = projectVoiceSpeeds
                .takeIf { it.isNotEmpty() }
                ?.let { runCatching { repoJson.encodeToString(it) }.getOrNull() }

            SidecarExportBundle(
                glossaryJson = glossaryJson,
                lockedShotIds = lockedShotIds,
                episodeBgmFiles = episodeBgmFiles,
                shotTakeFiles = shotTakeFiles,
                costLedgerLines = costLedgerLines,
                lastActiveEpisodeId = lastActiveEpisodeId,
                reviewNotesJson = reviewNotesJson,
                characterTurnaroundFiles = characterTurnaroundFiles,
                promptPresetsJson = promptPresetsJson,
                continuityLedgerJson = continuityLedgerJson,
                styleControlsJson = styleControlsJson,
                characterVoiceSpeedsJson = characterVoiceSpeedsJson
            )
        }

        withContext(Dispatchers.IO) {
            ProjectBackupManager.exportPortableProjectArchive(
                project = project,
                characters = characters,
                scenes = scenes,
                episodes = episodes,
                shots = shots,
                outputZipFile = outputZipFile,
                sidecar = sidecarBundle
            )
        }
    }

    suspend fun importPortableProjectZip(zipFile: File): Result<DramaProject> =
        importPortableProjectArchive(zipFile)

    suspend fun importPortableProjectArchive(zipFile: File): Result<DramaProject> = runSuspendCatching {
        val valid = withContext(Dispatchers.IO) {
            zipFile.exists() && zipFile.isFile && zipFile.length() > 0L
        }
        require(valid) { "可迁移工程 ZIP 文件不存在或为空：${zipFile.absolutePath}" }
        val assetsTargetDir = File(
            exportsDir.parentFile ?: exportsDir,
            "portable_assets_${UUID.randomUUID().toString().take(8)}"
        )
        val imported = withContext(Dispatchers.IO) {
            ProjectBackupManager.importPortableProjectArchive(
                zipFile = zipFile,
                assetsTargetDir = assetsTargetDir
            )
        }
        try {
            dao.upsertProject(imported.project.toEntity())
            if (imported.characters.isNotEmpty()) {
                dao.upsertCharacters(imported.characters.map { it.toEntity() })
            }
            imported.scenes.forEach { dao.upsertScene(it.toEntity()) }
            if (imported.episodes.isNotEmpty()) {
                dao.upsertEpisodes(imported.episodes.map { it.toEntity() })
            }
            if (imported.shots.isNotEmpty()) {
                dao.upsertShots(imported.shots.map { it.toEntity() })
            }
            imported.takes.forEach { dao.upsertShotTake(it.toEntity()) }

            if (!imported.sidecar.isEmpty()) {
                restoreImportedSidecar(
                    newProjectId = imported.project.id,
                    sidecar = imported.sidecar
                )
            }
            imported.project
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                runCatching { dao.deleteProjectCascadeAll(imported.project.id, emptyList()) }
            }
            throw t
        }
    }

    private fun collectProjectCostLedgerLines(
        projectId: String,
        projectEpisodeIds: Set<String>,
        projectShotIds: Set<String>
    ): List<String> {
        if (!costLedgerFile.exists() || !costLedgerFile.isFile) return emptyList()
        return try {
            val matched = mutableListOf<String>()
            for (rawLine in costLedgerFile.readLines(Charsets.UTF_8)) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) continue
                val belongs = try {
                    val obj = repoJson.parseToJsonElement(trimmed) as? JsonObject
                    if (obj != null) {
                        val lineProjectId = (obj["projectId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                        val lineEpisodeId = (obj["episodeId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                        val lineShotId = (obj["shotId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                        lineProjectId == projectId ||
                            (lineEpisodeId != null && lineEpisodeId in projectEpisodeIds) ||
                            (lineShotId != null && lineShotId in projectShotIds)
                    } else {
                        false
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (belongs) {
                    matched.add(trimmed)
                }
            }
            matched
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun restoreImportedSidecar(
        newProjectId: String,
        sidecar: SidecarRestorePayload
    ) {
        // 1. Glossary JSON + intro/outro local video paths
        val rawGlossary = sidecar.glossaryJson?.trim()?.takeIf { it.isNotEmpty() }
        val restoredIntroPath = sidecar.introVideoFile
            ?.takeIf { it.exists() && it.isFile }
            ?.absolutePath
        val restoredOutroPath = sidecar.outroVideoFile
            ?.takeIf { it.exists() && it.isFile }
            ?.absolutePath
        if (rawGlossary != null || restoredIntroPath != null || restoredOutroPath != null) {
            val decoded = if (rawGlossary != null) {
                try {
                    repoJson.decodeFromString<ProjectGlossaryConfig>(rawGlossary)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } else {
                ProjectGlossaryConfig()
            }
            if (decoded != null) {
                val resolvedIntro = decoded.introVideoPath.trim().let { current ->
                    if (current.isNotEmpty() && File(current).isFile) current else restoredIntroPath.orEmpty()
                }
                val resolvedOutro = decoded.outroVideoPath.trim().let { current ->
                    if (current.isNotEmpty() && File(current).isFile) current else restoredOutroPath.orEmpty()
                }
                saveProjectGlossary(
                    projectId = newProjectId,
                    config = decoded.copy(
                        introVideoPath = resolvedIntro,
                        outroVideoPath = resolvedOutro
                    )
                )
            } else if (rawGlossary != null) {
                glossaryMutex.withLock {
                    withContext(Dispatchers.IO) {
                        atomicWriteText(glossaryFile(newProjectId), rawGlossary)
                    }
                }
            }
        }

        // 2. Merge locked shot IDs into locked_shots.json
        if (sidecar.lockedShotIds.isNotEmpty()) {
            lockedShotsMutex.withLock {
                withContext(Dispatchers.IO) {
                    val merged = getLockedShotIds().toMutableSet()
                    sidecar.lockedShotIds
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .forEach { merged.add(it) }
                    atomicWriteText(lockedShotsFile, repoJson.encodeToString(merged.sorted()))
                }
            }
        }

        // 3. Copy episode BGM files into standard episode_bgm/ directory and write .path pointer
        if (sidecar.episodeBgmFiles.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                if (!episodeBgmDir.exists()) episodeBgmDir.mkdirs()
                val baseTs = System.currentTimeMillis()
                var idx = 0
                for ((newEpisodeId, sourceBgmFile) in sidecar.episodeBgmFiles) {
                    val cleanEpId = newEpisodeId.trim()
                    if (cleanEpId.isEmpty() || !sourceBgmFile.exists() || !sourceBgmFile.isFile || sourceBgmFile.length() <= 0L) {
                        continue
                    }
                    val safeId = sanitizeEpisodeBgmId(cleanEpId)
                    val ext = sourceBgmFile.extension
                        .trim()
                        .lowercase(Locale.US)
                        .replace(Regex("[^a-z0-9]"), "")
                        .ifBlank { "wav" }
                    val targetBgmFile = File(episodeBgmDir, "bgm_${safeId}_${baseTs + idx}.$ext")
                    idx++
                    atomicCopyFile(sourceBgmFile, targetBgmFile)
                    atomicWriteText(File(episodeBgmDir, "$safeId.path"), targetBgmFile.absolutePath)
                }
            }
        }

        // 4. Copy shot take files into standard shot_takes/<shotId>/ directory
        if (sidecar.shotTakeFiles.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                val baseTs = System.currentTimeMillis()
                for ((newShotId, takeFiles) in sidecar.shotTakeFiles) {
                    val cleanShotId = newShotId.trim()
                    if (cleanShotId.isEmpty() || takeFiles.isEmpty()) continue
                    val targetDir = shotTakesDir(cleanShotId)
                    if (!targetDir.exists()) targetDir.mkdirs()
                    for ((index, sourceTakeFile) in takeFiles.withIndex()) {
                        if (!sourceTakeFile.exists() || !sourceTakeFile.isFile || sourceTakeFile.length() <= 0L) {
                            continue
                        }
                        val ext = sourceTakeFile.extension
                            .trim()
                            .lowercase(Locale.US)
                            .replace(Regex("[^a-z0-9]"), "")
                            .ifBlank { "mp4" }
                        val targetFile = File(
                            targetDir,
                            "take_${baseTs + index}_${UUID.randomUUID().toString().take(4)}.$ext"
                        )
                        atomicCopyFile(sourceTakeFile, targetFile)
                    }
                }
            }
        }

        // 5. Safely append cost ledger JSONL lines into actual_cost_ledger.jsonl
        val validLedgerLines = sidecar.costLedgerLines
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (validLedgerLines.isNotEmpty()) {
            costLedgerMutex.withLock {
                withContext(Dispatchers.IO) {
                    costLedgerFile.parentFile?.let { parent ->
                        if (!parent.exists()) parent.mkdirs()
                    }
                    val existingText = if (costLedgerFile.exists() && costLedgerFile.isFile) {
                        costLedgerFile.readText(Charsets.UTF_8)
                    } else {
                        ""
                    }
                    val builder = StringBuilder(existingText)
                    if (builder.isNotEmpty() && !builder.endsWith("\n")) {
                        builder.append('\n')
                    }
                    validLedgerLines.forEach { line ->
                        builder.append(line).append('\n')
                    }
                    atomicWriteText(costLedgerFile, builder.toString())
                }
            }
        }

        // 6. Restore last active episode ID for the imported project
        sidecar.lastActiveEpisodeId
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { activeEpisodeId ->
                saveLastActiveEpisodeId(newProjectId, activeEpisodeId)
            }

        // 7. Merge imported shot review notes
        sidecar.reviewNotesJson
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { notesJson ->
                shotReviewNoteStore.mergeImportedNotesJson(notesJson)
            }

        // 8. Copy imported character turnaround sheets into character_turnarounds/
        if (sidecar.characterTurnaroundFiles.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                if (!characterTurnaroundsDir.exists()) characterTurnaroundsDir.mkdirs()
                for ((newCharId, sourceFile) in sidecar.characterTurnaroundFiles) {
                    val cleanCharId = newCharId.trim()
                    if (cleanCharId.isEmpty() || !sourceFile.exists() || !sourceFile.isFile || sourceFile.length() <= 0L) {
                        continue
                    }
                    atomicCopyFile(sourceFile, turnaroundFileFor(cleanCharId))
                }
            }
        }

        // 9. Merge imported custom prompt presets
        sidecar.promptPresetsJson
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { rawPresets ->
                withContext(Dispatchers.IO) {
                    runCatching {
                        PromptPresetStore(primarySidecarStoreDir()).importCustomPresetsJson(rawPresets)
                    }
                }
            }

        // 10. Restore imported continuity ledger entries for the new project
        val rawContinuity = sidecar.continuityLedgerJson
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: sidecar.continuityStateJson?.trim()?.takeIf { it.isNotEmpty() }
        if (rawContinuity != null) {
            withContext(Dispatchers.IO) {
                runCatching {
                    ContinuityStateStore(primarySidecarStoreDir()).importJson(newProjectId, rawContinuity)
                }
            }
        }

        // 11. Restore imported project style controls
        sidecar.styleControlsJson
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { rawControls ->
                val decoded = try {
                    repoJson.decodeFromString<ProjectStyleControls>(rawControls)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (decoded != null) {
                    updateProjectStyleControls(
                        projectId = newProjectId,
                        moodboardLocalPath = decoded.moodboardLocalPath,
                        moodboardUrl = decoded.moodboardUrl,
                        globalSeed = decoded.globalSeed
                    )
                }
            }

        // 12. Restore imported character voice speeds
        sidecar.characterVoiceSpeedsJson
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { rawSpeeds ->
                val decoded = try {
                    repoJson.decodeFromString<Map<String, Float>>(rawSpeeds)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                decoded?.forEach { (charId, speed) ->
                    if (charId.isNotBlank()) {
                        updateCharacterVoiceSpeed(charId, speed)
                    }
                }
            }
    }

    suspend fun importAudioFirstChapter(
        projectId: String,
        title: String,
        audioFile: File?,
        subtitleText: String? = null,
        subtitleFormat: String? = null,
        targetShotMs: Long = AudioFirstChapterSplitter.DEFAULT_TARGET_SHOT_MS,
        enrichPromptsWithLlm: Boolean = false
    ): Result<Episode> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val existingEpisodes = dao.getProjectEpisodes(projectId).map { it.toDomain() }
        val nextEpisodeNumber = (existingEpisodes.maxOfOrNull { it.episodeNumber } ?: 0) + 1
        val episodeId = "ep_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val resolvedTitle = title.trim().ifBlank { "第${nextEpisodeNumber}章 · 有声书切镜" }
        val trimmedSubtitle = subtitleText?.trim().orEmpty()

        val chapterAudioDir = withContext(Dispatchers.IO) {
            if (!audioDir.exists()) audioDir.mkdirs()
            File(audioDir, "audio_first_${sanitizeToken(episodeId, "ep")}").apply {
                if (!exists()) mkdirs()
            }
        }

        val splitResult = withContext(Dispatchers.IO) {
            val tempDecodedWav = File(chapterAudioDir, ".decoded_${sanitizeToken(episodeId, "ep")}.wav")
            val preparedAudioFile = if (audioFile != null && audioFile.exists() && audioFile.isFile) {
                GainAndFadeAudioProcessor.ensurePcm16MonoWav(audioFile, tempDecodedWav)
            } else {
                audioFile
            }
            try {
                AudioFirstChapterSplitter.splitChapterAudio(
                    projectId = project.id,
                    episodeId = episodeId,
                    sourceAudioFile = preparedAudioFile,
                    outputDir = chapterAudioDir,
                    subtitleContent = subtitleText,
                    subtitleFormat = subtitleFormat,
                    targetShotMs = targetShotMs,
                    defaultProviderId = project.defaultProviderId.ifBlank { VideoProviderType.LOCAL_DEMO.id }
                )
            } finally {
                if (preparedAudioFile != audioFile && tempDecodedWav.exists()) {
                    runCatching { tempDecodedWav.delete() }
                }
            }
        }

        if (splitResult.shots.isEmpty()) {
            throw IllegalArgumentException(
                "未能从音频或字幕中切分出有效分镜，请确认音频为合法 16-bit PCM WAV 或提供有效 SRT/LRC 字幕"
            )
        }

        val finalShots = if (enrichPromptsWithLlm) {
            tryEnrichAudioFirstShotPrompts(
                project = project,
                episodeNumber = nextEpisodeNumber,
                episodeTitle = resolvedTitle,
                shots = splitResult.shots
            )
        } else {
            splitResult.shots
        }

        val now = System.currentTimeMillis()
        val episode = Episode(
            id = episodeId,
            projectId = project.id,
            episodeNumber = nextEpisodeNumber,
            title = resolvedTitle,
            synopsis = "Audio-First 自动切镜（${splitResult.mode}，共 ${finalShots.size} 镜）",
            hookEnding = "",
            exportedVideoPath = "",
            exportedAt = 0L,
            sourceNovelText = trimmedSubtitle
        )

        dao.saveGeneratedScriptAtomic(
            episodes = listOf(episode.toEntity()),
            shots = finalShots.map { it.toEntity() },
            project = project.copy(updatedAt = now).toEntity()
        )
        episode
    }

    private suspend fun tryEnrichAudioFirstShotPrompts(
        project: DramaProject,
        episodeNumber: Int,
        episodeTitle: String,
        shots: List<StoryboardShot>
    ): List<StoryboardShot> {
        return try {
            val llmConfig = configStore.llmConfigFlow.first()
            if (llmConfig.apiKey.isBlank() || llmConfig.baseUrl.isBlank()) {
                return shots
            }
            val scriptText = shots.mapNotNull { shot ->
                val text = shot.narration.ifBlank { shot.dialogue }.trim()
                text.takeIf { it.isNotEmpty() }
            }.joinToString("\n")
            if (scriptText.isBlank()) {
                return shots
            }
            val characters = dao.getCharacters(project.id).map { it.toDomain() }
            val scenes = dao.getScenes(project.id).map { it.toDomain() }
            val bundle = scriptGenerator.adaptNovelChapterFaithfully(
                config = llmConfig,
                project = project,
                chapterNumber = episodeNumber,
                chapterTitle = episodeTitle,
                chapterText = scriptText,
                existingCharacters = characters,
                existingScenes = scenes,
                targetShotCount = shots.size.coerceIn(1, 20)
            )
            val generatedPrompts = bundle.shots.map { it.visualPrompt.trim() }
            if (generatedPrompts.isEmpty()) {
                return shots
            }
            val now = System.currentTimeMillis()
            shots.mapIndexed { idx, shot ->
                val enrichedPrompt = generatedPrompts.getOrNull(idx)?.takeIf { it.isNotEmpty() }
                if (enrichedPrompt != null) {
                    shot.copy(visualPrompt = enrichedPrompt, updatedAt = now)
                } else {
                    shot
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            shots
        }
    }

    suspend fun produceEpisodeAuto(
        episodeId: String,
        burnSubtitles: Boolean = true,
        bgmFile: File? = null,
        enableAutoLipSync: Boolean = false,
        onProgress: (AutoProductionProgress) -> Unit = {}
    ): Result<AutoProductionSummary> = runSuspendCatching {
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val initialShots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        if (initialShots.isEmpty() && episode.sourceNovelText.isBlank() && episode.synopsis.isBlank()) {
            require(false) { "当前剧集暂无分镜，请先拆解剧本" }
        }
        val summary = AutoEpisodeDirector().produceEpisodeEndToEnd(
            episodeId = episodeId,
            burnSubtitles = burnSubtitles,
            bgmFile = bgmFile,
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
            onProgress = onProgress,
            adaptChapterFaithfully = { epId -> adaptImportedChapterFaithfully(epId) },
            episodeSourceNovelText = episode.sourceNovelText,
            lockedShotIds = getLockedShotIds()
        )
        require(summary.totalShots > 0) { "当前剧集暂无分镜，请先拆解剧本" }
        summary
    }

    suspend fun autoProduceAllEpisodes(
        projectId: String,
        burnSubtitles: Boolean = true,
        enableAutoLipSync: Boolean = false,
        maxBudgetCny: Double = 0.0,
        onProgress: (AutoProductionProgress) -> Unit = {}
    ): Result<MultiEpisodeProductionReport> = runSuspendCatching {
        dao.getProject(projectId) ?: error("项目不存在")
        val episodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        require(episodes.isNotEmpty()) { "当前项目暂无剧集，请先生成剧本" }
        val episodeById = episodes.associateBy { it.id }
        val lockedShotIds = getLockedShotIds()
        val estimatedCostPerEpisodeCny = if (maxBudgetCny > 0.0) {
            val remainingEstimate = estimateBookRemainingCost(projectId)
            if (remainingEstimate.episodeCount > 0) {
                remainingEstimate.estimatedCostCny / remainingEstimate.episodeCount
            } else {
                0.0
            }
        } else {
            0.0
        }

        AutoEpisodeDirector().produceMultipleEpisodesEndToEnd(
            episodeIds = episodes.map { it.id },
            burnSubtitles = burnSubtitles,
            bgmFile = null,
            enableAutoLipSync = enableAutoLipSync,
            loadShots = { epId ->
                dao.getEpisodeShots(epId).map { it.toDomain() }.sortedBy { it.shotIndex }
            },
            generateAudio = { id ->
                if (id in lockedShotIds) {
                    dao.getShot(id)?.toDomain()?.let { Result.success(it) } ?: generateShotAudio(id)
                } else {
                    generateShotAudio(id)
                }
            },
            generateKeyframe = { id ->
                if (id in lockedShotIds) {
                    dao.getShot(id)?.toDomain()?.let { Result.success(it) } ?: generateShotKeyframe(id)
                } else {
                    generateShotKeyframe(id)
                }
            },
            extractPrevTailFrame = { id ->
                if (id in lockedShotIds) {
                    dao.getShot(id)?.toDomain()?.let { Result.success(it) } ?: extractPreviousTailFrameToShot(id)
                } else {
                    extractPreviousTailFrameToShot(id)
                }
            },
            generateVideo = { id ->
                if (id in lockedShotIds) {
                    dao.getShot(id)?.toDomain()?.let { Result.success(it) } ?: generateShotVideo(id)
                } else {
                    generateShotVideo(id)
                }
            },
            applyLipSync = { shotId ->
                if (shotId in lockedShotIds) {
                    dao.getShot(shotId)?.toDomain()?.let { Result.success(it) } ?: applyLipSyncToShot(shotId)
                } else {
                    applyLipSyncToShot(shotId)
                }
            },
            updateShotDuration = { shotId, sec ->
                if (shotId !in lockedShotIds) {
                    dao.getShot(shotId)?.let {
                        dao.upsertShot(it.copy(durationSeconds = sec, updatedAt = System.currentTimeMillis()))
                    }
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
            },
            adaptChapterFaithfully = { epId -> adaptImportedChapterFaithfully(epId) },
            maxBudgetCny = maxBudgetCny.coerceAtLeast(0.0),
            estimatedCostPerEpisodeCny = estimatedCostPerEpisodeCny,
            lockedShotIds = lockedShotIds
        )
    }

    suspend fun generateShotVideo(shotId: String, forceNewSubmit: Boolean = false): Result<StoryboardShot> {
        if (shotId.isBlank()) {
            return Result.failure(IllegalArgumentException("分镜 ID 不能为空"))
        }
        val existingShot = dao.getShot(shotId)?.toDomain()
        if (existingShot != null) {
            withContext(Dispatchers.IO) {
                archiveCurrentShotVideoIfNeeded(existingShot)
            }
        }
        return coordinator.generateShot(shotId, forceNewSubmit)
    }

    suspend fun generateAllShotsInEpisode(
        episodeId: String,
        enableTailFrameChaining: Boolean = true
    ): Pair<Int, Int> {
        if (episodeId.isBlank()) return 0 to 0
        val shots = dao.getEpisodeShots(episodeId)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        val lockedShotIds = getLockedShotIds()
        var ok = 0
        var fail = 0
        for ((index, shot) in shots.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (shot.id in lockedShotIds) {
                if (shot.status == ShotStatus.COMPLETED &&
                    withContext(Dispatchers.IO) { resolveShotVideoFile(shot) != null }
                ) {
                    ok++
                }
                continue
            }
            val alreadyCompleted = shot.status == ShotStatus.COMPLETED &&
                withContext(Dispatchers.IO) { resolveShotVideoFile(shot) != null }
            if (alreadyCompleted) {
                ok++
                continue
            }
            if (enableTailFrameChaining && index > 0 &&
                shot.keyframeLocalPath.isBlank() && shot.firstFrameUrl.isBlank()
            ) {
                val tailRes = extractPreviousTailFrameToShot(shot.id)
                val tailErr = tailRes.exceptionOrNull()
                if (tailErr is CancellationException) throw tailErr
            }
            val res = generateShotVideo(shot.id)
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
        bgmVolume: Float = 0.22f,
        includeCliffhangerEndCard: Boolean = false,
        filmColorGrade: FilmColorGrade = FilmColorGrade.NATURAL,
        includeChapterTitleCard: Boolean = false,
        watermarkText: String = "",
        qualityPreset: ExportQualityPreset = ExportQualityPreset.CINEMA_1080P,
        reuseCachedIfUnchanged: Boolean = false,
        onProgress: (Int) -> Unit = {}
    ): Result<String> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        val safeBgmVolume = if (bgmVolume.isNaN()) 0.22f else bgmVolume.coerceIn(0f, 1f)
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
                    speakerColorHex = leadChar?.accentColor ?: 0L,
                    narration = shot.narration,
                    audioDurationMs = shot.audioDurationMs
                )
            }
        }
        val glossary = getProjectGlossary(episode.projectId)
        val (introVideoFile, outroVideoFile) = withContext(Dispatchers.IO) {
            resolveExistingLocalFile(glossary.introVideoPath) to
                resolveExistingLocalFile(glossary.outroVideoPath)
        }
        val resolvedSubtitleStyle = SubtitleStylePreset.fromId(episode.subtitleStyleId)
        val resolvedHookBanner = episode.hookEnding.trim()
        val resolvedColdOpenTitle = when {
            includeChapterTitleCard -> {
                val epTitle = episode.title.trim().ifBlank { "第${episode.episodeNumber}章" }
                val projTitle = project?.title?.trim().orEmpty()
                if (projTitle.isNotBlank() && !epTitle.contains(projTitle)) {
                    "$projTitle · $epTitle"
                } else {
                    epTitle
                }
            }
            episode.episodeNumber == 1 -> project?.title?.trim().orEmpty()
            else -> ""
        }
        val resolvedAspectRatio = project?.aspectRatio?.ifBlank { VideoAspectRatio.LANDSCAPE_16_9.ratio }
            ?: VideoAspectRatio.LANDSCAPE_16_9.ratio
        val resolvedWatermark = watermarkText.trim()

        if (reuseCachedIfUnchanged) {
            val reusableFile = withContext(Dispatchers.IO) {
                val fingerprint = RenderFingerprintCache.computeFingerprint(
                    segments = segments,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = safeBgmVolume,
                    episodeBadgeText = episodeBadgeText,
                    normalizeResolution = true,
                    hookBannerText = resolvedHookBanner,
                    subtitleStyle = resolvedSubtitleStyle,
                    respectVerticalSafeArea = true,
                    coldOpenTitleText = resolvedColdOpenTitle,
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade,
                    aspectRatio = resolvedAspectRatio,
                    watermarkText = resolvedWatermark,
                    qualityPreset = qualityPreset,
                    introVideoFile = introVideoFile,
                    outroVideoFile = outroVideoFile
                )
                RenderFingerprintCache.findReusableOutputByFingerprint(exportsDir, fingerprint)
            }
            if (reusableFile != null && withContext(Dispatchers.IO) { reusableFile.exists() && reusableFile.length() > 0L }) {
                onProgress(100)
                val cachedEp = episode.copy(
                    exportedVideoPath = reusableFile.absolutePath,
                    exportedAt = System.currentTimeMillis(),
                    burnSubtitles = burnSubtitles
                )
                dao.upsertEpisode(cachedEp.toEntity())
                _readyVideoUris.update { it + reusableFile.absolutePath }
                if (exportToGallery) {
                    runSuspendCatching {
                        episodeAssembler.saveToPublicMovies(reusableFile, "Huangguo_${episode.id}")
                    }
                }
                return@runSuspendCatching reusableFile.absolutePath
            }
        }

        val outFile = withContext(Dispatchers.IO) {
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val inputFiles = buildList {
                readyPairs.forEach { add(it.second) }
                segments.mapNotNull { it.audioFile }.forEach { add(it) }
                bgmFile?.let { add(it) }
                introVideoFile?.let { add(it) }
                outroVideoFile?.let { add(it) }
            }
            val estimatedBytes = estimateRequiredExportBytes(inputFiles)
            StorageSpaceGuard.requireAvailableBytes(
                targetDir = exportsDir,
                requiredBytes = estimatedBytes
            ).getOrThrow()
            File(exportsDir, "episode_${episode.id}_${System.currentTimeMillis()}.mp4")
        }

        try {
            val composer = mediaComposer
            if (composer != null) {
                composer.composeEpisode(
                    segments = segments,
                    outputFile = outFile,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = safeBgmVolume,
                    episodeBadgeText = episodeBadgeText,
                    normalizeResolution = true,
                    hookBannerText = resolvedHookBanner,
                    subtitleStyle = resolvedSubtitleStyle,
                    respectVerticalSafeArea = true,
                    coldOpenTitleText = resolvedColdOpenTitle,
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade,
                    aspectRatio = resolvedAspectRatio,
                    watermarkText = resolvedWatermark,
                    qualityPreset = qualityPreset,
                    introVideoFile = introVideoFile,
                    outroVideoFile = outroVideoFile,
                    reuseCachedIfUnchanged = reuseCachedIfUnchanged,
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
                backdropImageFile = backdrop,
                aspectRatio = project.aspectRatio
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

    suspend fun mergeChaptersToLongFilm(
        projectId: String,
        episodeIds: List<String>,
        onProgress: (Int) -> Unit = {}
    ): Result<Pair<File, File>> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val allEpisodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        require(allEpisodes.isNotEmpty()) { "当前项目暂无章节，无法合片" }

        val episodeById = allEpisodes.associateBy { it.id }
        val candidateEpisodes = if (episodeIds.isNotEmpty()) {
            episodeIds.mapNotNull { id -> episodeById[id] }.distinctBy { it.id }
        } else {
            allEpisodes
        }
        require(candidateEpisodes.isNotEmpty()) { "未找到指定的可合片章节" }

        val readyChapters = withContext(Dispatchers.IO) {
            candidateEpisodes.mapNotNull { ep ->
                val path = ep.exportedVideoPath.trim()
                if (path.isBlank()) return@mapNotNull null
                val videoFile = File(path)
                if (videoFile.exists() && videoFile.isFile && videoFile.length() > 0L) {
                    ep to videoFile
                } else {
                    null
                }
            }
        }
        require(readyChapters.isNotEmpty()) { "当前没有可用于合片的已成片章节，请先导出章节成片" }

        val timestamp = System.currentTimeMillis()
        val baseName = "longfilm_${projectId}_$timestamp"
        val (outFilmFile, outSrtFile, outChaptersFile) = withContext(Dispatchers.IO) {
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val estimatedBytes = estimateRequiredExportBytes(readyChapters.map { it.second })
            StorageSpaceGuard.requireAvailableBytes(
                targetDir = exportsDir,
                requiredBytes = estimatedBytes
            ).getOrThrow()
            Triple(
                File(exportsDir, "$baseName.mp4"),
                File(exportsDir, "$baseName.srt"),
                File(exportsDir, "$baseName.chapters.txt")
            )
        }

        try {
            val clipFiles = readyChapters.map { it.second }
            episodeAssembler.mergeShotsToEpisodeMp4(clipFiles, outFilmFile, onProgress)

            val filmValid = withContext(Dispatchers.IO) {
                outFilmFile.exists() && outFilmFile.isFile && outFilmFile.length() > 0L
            }
            if (!filmValid) {
                error("多章合片失败：输出成片文件为空")
            }

            val characterNameById = dao.getCharacters(projectId)
                .map { it.toDomain() }
                .associate { it.id to it.name }

            val chapterItems = readyChapters.map { (ep, videoFile) ->
                currentCoroutineContext().ensureActive()
                val shots = dao.getEpisodeShots(ep.id)
                    .map { it.toDomain() }
                    .sortedBy { it.shotIndex }
                val durationMs = withContext(Dispatchers.IO) {
                    resolveVideoDurationMs(videoFile, shots)
                }
                Triple(ep, shots, durationMs)
            }

            withContext(Dispatchers.IO) {
                SrtSubtitleExporter.mergeChapterSrtFiles(
                    chapterItems = chapterItems,
                    outputFile = outSrtFile,
                    characterNameById = characterNameById
                )
                SrtSubtitleExporter.exportChapterTimestamps(
                    chapterItems = chapterItems,
                    outputFile = outChaptersFile
                )
            }
        } catch (t: Throwable) {
            withContext(Dispatchers.IO + NonCancellable) {
                runCatching { if (outFilmFile.exists()) outFilmFile.delete() }
                runCatching { if (outSrtFile.exists()) outSrtFile.delete() }
                runCatching { if (outChaptersFile.exists()) outChaptersFile.delete() }
            }
            throw t
        }

        outFilmFile to outSrtFile
    }

    suspend fun buildLongFilmChapterTimestamps(
        projectId: String,
        episodeIds: List<String> = emptyList()
    ): Result<String> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val allEpisodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        require(allEpisodes.isNotEmpty()) { "当前项目暂无章节，无法生成章节时间码" }

        val episodeById = allEpisodes.associateBy { it.id }
        val candidateEpisodes = if (episodeIds.isNotEmpty()) {
            episodeIds.mapNotNull { id -> episodeById[id] }.distinctBy { it.id }
        } else {
            val exportedEpisodes = withContext(Dispatchers.IO) {
                allEpisodes.filter { ep ->
                    val path = ep.exportedVideoPath.trim()
                    path.isNotBlank() && File(path).let { it.exists() && it.isFile && it.length() > 0L }
                }
            }
            exportedEpisodes.ifEmpty { allEpisodes }
        }
        require(candidateEpisodes.isNotEmpty()) { "未找到可用于生成时间码目录的章节" }

        val chapterItems = candidateEpisodes.map { ep ->
            currentCoroutineContext().ensureActive()
            val shots = dao.getEpisodeShots(ep.id)
                .map { it.toDomain() }
                .sortedBy { it.shotIndex }
            val durationMs = withContext(Dispatchers.IO) {
                val exportedFile = ep.exportedVideoPath.trim()
                    .takeIf { it.isNotBlank() }
                    ?.let(::File)
                    ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
                if (exportedFile != null) {
                    resolveVideoDurationMs(exportedFile, shots)
                } else {
                    shots.sumOf { shot ->
                        shot.audioDurationMs.takeIf { it > 0L }
                            ?: (shot.durationSeconds.coerceAtLeast(1) * 1000L)
                    }.coerceAtLeast(1000L)
                }
            }
            Triple(ep, shots, durationMs)
        }

        withContext(Dispatchers.IO) {
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val outputFile = File(exportsDir, "longfilm_${projectId}_chapters.txt")
            SrtSubtitleExporter.exportChapterTimestamps(
                chapterItems = chapterItems,
                outputFile = outputFile
            )
        }
    }

    suspend fun exportStoryboardScriptMarkdown(
        projectId: String,
        episodeId: String? = null
    ): Result<File> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val characters = dao.getCharacters(projectId).map { it.toDomain() }
        val scenes = dao.getScenes(projectId).map { it.toDomain() }
        val allEpisodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        val cleanEpisodeId = episodeId?.trim().orEmpty()
        val targetEpisodes = if (cleanEpisodeId.isNotEmpty()) {
            allEpisodes.filter { it.id == cleanEpisodeId }
        } else {
            allEpisodes
        }
        require(targetEpisodes.isNotEmpty()) {
            if (cleanEpisodeId.isNotEmpty()) "未找到指定章节，无法导出分镜脚本" else "当前项目暂无章节，无法导出分镜脚本"
        }

        val episodeShotsMap = linkedMapOf<String, List<StoryboardShot>>()
        for (ep in targetEpisodes) {
            currentCoroutineContext().ensureActive()
            episodeShotsMap[ep.id] = dao.getEpisodeShots(ep.id)
                .map { it.toDomain() }
                .sortedBy { it.shotIndex }
        }

        val markdown = buildString {
            appendLine("# ${project.title} — 分镜脚本文档")
            appendLine()
            appendLine("## 项目元信息")
            appendLine("- **项目 ID**：`${project.id}`")
            appendLine("- **题材类型**：${project.genre.label}")
            appendLine("- **画幅比例**：${project.aspectRatio}")
            appendLine("- **视觉风格**：${project.visualStyle}")
            appendLine("- **旁白音色**：${project.narratorVoiceId}")
            appendLine("- **核心梗概**：${project.logline}")
            appendLine()
            appendLine("## Story Bible 摘要")
            if (project.storyBibleNotes.isNotBlank()) {
                appendLine(project.storyBibleNotes.trim())
                appendLine()
            } else {
                appendLine("（暂无全书圣经备注）")
                appendLine()
            }
            if (characters.isNotEmpty()) {
                appendLine("### 角色卡（${characters.size}）")
                characters.forEach { c ->
                    appendLine("- **${c.name}**（${c.roleTag}）：外貌「${c.appearancePrompt}」，服装「${c.wardrobePrompt}」")
                }
                appendLine()
            }
            if (scenes.isNotEmpty()) {
                appendLine("### 场景卡（${scenes.size}）")
                scenes.forEach { s ->
                    appendLine("- **${s.name}**：环境「${s.environmentPrompt}」，光影「${s.lightingStyle}」")
                }
                appendLine()
            }

            targetEpisodes.forEach { ep ->
                val epTitle = ep.title.trim().ifBlank { "第${ep.episodeNumber}章" }
                appendLine("## 第${ep.episodeNumber}章：$epTitle")
                if (ep.synopsis.isNotBlank()) {
                    appendLine("> 剧情梗概：${ep.synopsis.trim()}")
                    appendLine()
                }
                if (ep.hookEnding.isNotBlank()) {
                    appendLine("> 尾钩悬念：${ep.hookEnding.trim()}")
                    appendLine()
                }
                val shots = episodeShotsMap[ep.id].orEmpty()
                appendLine("| 镜号 | 景别 | 画面描述 | 旁白 | 对白 | 时长 |")
                appendLine("| --- | --- | --- | --- | --- | --- |")
                if (shots.isEmpty()) {
                    appendLine("| - | - | （本章节暂无分镜） | - | - | 0s |")
                } else {
                    shots.forEach { shot ->
                        val scaleLabel = "${shot.scale.label}/${shot.cameraMovement.label}"
                        appendLine(
                            "| #${shot.shotIndex} | ${escapeMarkdownCell(scaleLabel)} | " +
                                "${escapeMarkdownCell(shot.visualPrompt)} | " +
                                "${escapeMarkdownCell(shot.narration)} | " +
                                "${escapeMarkdownCell(shot.dialogue)} | ${shot.durationSeconds}s |"
                        )
                    }
                }
                appendLine()
            }
        }

        withContext(Dispatchers.IO) {
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val outFile = File(exportsDir, "storyboard_${projectId}_${System.currentTimeMillis()}.md")
            atomicWriteText(outFile, markdown)
        }
    }

    suspend fun exportLongFilmToGallery(
        videoPath: String,
        displayTitle: String
    ): Result<String> = runSuspendCatching {
        val cleanPath = videoPath.trim()
        require(cleanPath.isNotBlank()) { "成片视频路径不能为空" }
        val videoFile = File(cleanPath)
        val valid = withContext(Dispatchers.IO) {
            videoFile.exists() && videoFile.isFile && videoFile.length() > 0L
        }
        require(valid) { "成片视频文件不存在或为空：$cleanPath" }
        val safeTitle = displayTitle.trim()
            .ifBlank { videoFile.nameWithoutExtension.ifBlank { "Huangguo_LongFilm" } }
        episodeAssembler.saveToPublicMovies(videoFile, safeTitle)
    }

    /**
     * 派发「全书后台多章连制」任务。
     *
     * 统一走 [BatchGenerationScheduler]，以便与单章后台任务共用同一套后台约束策略
     * （网络 / 充电 / 电量）以及「忽略充电限制立即运行」能力。
     *
     * @return WorkManager 唯一任务名。
     */
    fun enqueueAutoProduceProjectWork(
        projectId: String,
        episodeIds: List<String> = emptyList(),
        burnSubtitles: Boolean = true,
        enableLipSync: Boolean = false,
        maxBudgetCny: Double = 0.0,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
        ignorePowerLimits: Boolean = false
    ): String {
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
        val resolvedContext = appContext
            ?: runCatching { HuangguoApp.instance.applicationContext }.getOrNull()
            ?: error("Application Context 未初始化，无法派发后台整书自动生产任务")
        return BatchGenerationScheduler.enqueueAutoProduceProject(
            context = resolvedContext,
            projectId = cleanProjectId,
            episodeIds = episodeIds,
            burnSubtitles = burnSubtitles,
            enableAutoLipSync = enableLipSync,
            maxBudgetCny = maxBudgetCny,
            policy = policy,
            ignorePowerLimits = ignorePowerLimits
        )
    }

    fun enqueueBatchAdaptChaptersWork(
        projectId: String,
        episodeIds: List<String> = emptyList(),
        targetShotCount: Int = 8,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
    ): String {
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
        val resolvedContext = appContext
            ?: runCatching { HuangguoApp.instance.applicationContext }.getOrNull()
            ?: error("Application Context 未初始化，无法派发后台批量拆解任务")
        return BatchGenerationScheduler.enqueueBatchAdaptChapters(
            context = resolvedContext,
            projectId = cleanProjectId,
            episodeIds = episodeIds,
            targetShotCount = targetShotCount,
            policy = policy
        )
    }

    suspend fun cleanupCompletedEpisodeTempCache(projectId: String): Result<Long> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val episodes = dao.getProjectEpisodes(projectId).map { it.toDomain() }
        val characters = dao.getCharacters(projectId).map { it.toDomain() }
        val scenes = dao.getScenes(projectId).map { it.toDomain() }

        val protectedCanonicalPaths = withContext(Dispatchers.IO) {
            buildSet {
                episodes.forEach { ep ->
                    resolveExistingLocalFile(ep.exportedVideoPath)?.let { file ->
                        add(runCatching { file.canonicalPath }.getOrElse { file.absolutePath })
                    }
                }
                characters.forEach { char ->
                    resolveExistingLocalFile(char.referenceImageUrl)?.let { file ->
                        add(runCatching { file.canonicalPath }.getOrElse { file.absolutePath })
                    }
                    resolveExistingLocalFile(char.voiceReferencePath)?.let { file ->
                        add(runCatching { file.canonicalPath }.getOrElse { file.absolutePath })
                    }
                }
                scenes.forEach { scene ->
                    resolveExistingLocalFile(scene.localImagePath)?.let { file ->
                        add(runCatching { file.canonicalPath }.getOrElse { file.absolutePath })
                    }
                    resolveExistingLocalFile(scene.referenceImageUrl)?.let { file ->
                        add(runCatching { file.canonicalPath }.getOrElse { file.absolutePath })
                    }
                }
            }
        }

        val completedEpisodes = withContext(Dispatchers.IO) {
            episodes.filter { ep ->
                val path = ep.exportedVideoPath.trim()
                path.isNotBlank() && File(path).let { it.exists() && it.isFile && it.length() > 0L }
            }
        }

        val completedShots = completedEpisodes.flatMap { ep ->
            dao.getEpisodeShots(ep.id).map { it.toDomain() }
        }

        val deletedRawPaths = mutableSetOf<String>()
        val freedBytes = withContext(Dispatchers.IO) {
            var totalFreed = 0L
            val deletedCanonical = mutableSetOf<String>()

            for (shot in completedShots) {
                currentCoroutineContext().ensureActive()
                val rawPath = shot.localVideoPath.trim()
                if (rawPath.isBlank()) continue
                val clipFile = File(rawPath)
                if (!clipFile.exists() || !clipFile.isFile) continue
                if (clipFile.extension.equals("json", ignoreCase = true)) continue
                if (!isFileInsideDirectory(clipFile, shotsDir)) continue
                val canonical = runCatching { clipFile.canonicalPath }.getOrElse { clipFile.absolutePath }
                if (canonical in protectedCanonicalPaths || canonical in deletedCanonical) continue
                val size = clipFile.length()
                if (runCatching { clipFile.delete() }.getOrDefault(false)) {
                    totalFreed += size
                    deletedCanonical.add(canonical)
                    deletedRawPaths.add(rawPath)
                }
            }

            listOf(shotsDir, audioDir, keyframesDir).forEach { dir ->
                if (!dir.exists() || !dir.isDirectory) return@forEach
                dir.walkTopDown().forEach { file ->
                    currentCoroutineContext().ensureActive()
                    if (!file.isFile) return@forEach
                    val isTempFile = file.name.endsWith(".tmp", ignoreCase = true) ||
                        file.name.startsWith(".tmp_", ignoreCase = true)
                    if (!isTempFile) return@forEach
                    if (file.extension.equals("json", ignoreCase = true)) return@forEach
                    val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                    if (canonical in protectedCanonicalPaths || canonical in deletedCanonical) return@forEach
                    val size = file.length()
                    if (runCatching { file.delete() }.getOrDefault(false)) {
                        totalFreed += size
                        deletedCanonical.add(canonical)
                        deletedRawPaths.add(file.absolutePath)
                    }
                }
            }

            totalFreed
        }

        if (deletedRawPaths.isNotEmpty()) {
            _readyVideoUris.update { it - deletedRawPaths }
        }
        freedBytes
    }

    suspend fun inspectStorageUsage(): StorageUsageReport = withContext(Dispatchers.IO) {
        var exportedVideosBytes = 0L
        var shotClipsBytes = 0L
        var visualAssetsBytes = 0L
        var audioBytes = 0L
        var tempFilesBytes = 0L
        var fileCount = 0
        val visitedCanonical = mutableSetOf<String>()

        fun scanDir(dir: File, onRegularFile: (Long) -> Unit) {
            if (!dir.exists() || !dir.isDirectory) return
            dir.walkTopDown().forEach { file ->
                if (!file.isFile) return@forEach
                val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                if (!visitedCanonical.add(canonical)) return@forEach
                val size = file.length().coerceAtLeast(0L)
                fileCount++
                if (isOrphanedTempFile(file)) {
                    tempFilesBytes += size
                } else {
                    onRegularFile(size)
                }
            }
        }

        scanDir(exportsDir) { exportedVideosBytes += it }
        scanDir(shotsDir) { shotClipsBytes += it }
        scanDir(keyframesDir) { visualAssetsBytes += it }
        scanDir(audioDir) { audioBytes += it }

        exportsDir.parentFile?.takeIf { it.exists() && it.isDirectory }?.listFiles()?.forEach { file ->
            if (!file.isFile || !isOrphanedTempFile(file)) return@forEach
            val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            if (!visitedCanonical.add(canonical)) return@forEach
            val size = file.length().coerceAtLeast(0L)
            fileCount++
            tempFilesBytes += size
        }

        val totalBytes = exportedVideosBytes + shotClipsBytes + visualAssetsBytes + audioBytes + tempFilesBytes
        StorageUsageReport(
            exportedVideosBytes = exportedVideosBytes,
            shotClipsBytes = shotClipsBytes,
            visualAssetsBytes = visualAssetsBytes,
            audioBytes = audioBytes,
            tempFilesBytes = tempFilesBytes,
            totalBytes = totalBytes,
            fileCount = fileCount
        )
    }

    suspend fun cleanupOrphanedTempFiles(): Result<Long> = runSuspendCatching {
        withContext(Dispatchers.IO) {
            var freedBytes = 0L
            val deletedCanonical = mutableSetOf<String>()

            fun sweepTempFile(file: File) {
                if (!file.isFile || !isOrphanedTempFile(file)) return
                val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                if (canonical in deletedCanonical) return
                val size = file.length().coerceAtLeast(0L)
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deletedCanonical.add(canonical)
                    freedBytes += size
                }
            }

            listOf(exportsDir, shotsDir, keyframesDir, audioDir).forEach { dir ->
                if (!dir.exists() || !dir.isDirectory) return@forEach
                dir.walkTopDown().forEach { file ->
                    currentCoroutineContext().ensureActive()
                    sweepTempFile(file)
                }
            }

            exportsDir.parentFile?.takeIf { it.exists() && it.isDirectory }?.listFiles()?.forEach { file ->
                currentCoroutineContext().ensureActive()
                sweepTempFile(file)
            }

            freedBytes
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

    suspend fun saveAudioHostConfig(config: AudioHostConfig) {
        configStore.saveAudioHostConfig(config)
    }

    suspend fun saveCostGovernanceConfig(config: CostGovernanceConfig) {
        configStore.saveCostGovernanceConfig(config)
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

    suspend fun clearModelCallLogs(): Int {
        val currentCount = dao.observeTaskLogs().first().size
        dao.clearTaskLogs()
        return currentCount
    }

    suspend fun probeLlmConnectivity(): Result<String> = runSuspendCatching {
        val cfg = configStore.getLlmConfig()
        val rawBase = cfg.baseUrl.trim()
        val rawKey = cfg.apiKey.trim()
        if (rawBase.startsWith("local://", ignoreCase = true) || (rawKey.isBlank() && rawBase.isNotBlank())) {
            return@runSuspendCatching "当前处于本地编剧兜底模式（未配置远端 API Key），离线拆解可用"
        }
        require(rawBase.isNotBlank()) { "LLM Base URL 未配置，请填写远端接口地址" }
        require(rawKey.isNotBlank()) { "LLM API Key 未配置，请填写有效密钥" }
        require(
            rawBase.startsWith("http://", ignoreCase = true) ||
                rawBase.startsWith("https://", ignoreCase = true)
        ) { "LLM Base URL 格式无效，必须以 http:// 或 https:// 开头" }

        val normalizedBase = httpSupport.normalizeBaseUrl(rawBase)
        val probeUrl = if (normalizedBase.endsWith("/models", ignoreCase = true)) {
            normalizedBase
        } else {
            "$normalizedBase/models"
        }
        val res = httpSupport.probeEndpoint(
            url = probeUrl,
            headers = mapOf("Authorization" to "Bearer $rawKey")
        )
        if (!res.success) {
            error("LLM 连通探测失败：${res.message}")
        }
        val modelLabel = cfg.modelName.trim().ifBlank { "默认模型" }
        "LLM 连通正常（$modelLabel）：${res.message}"
    }

    suspend fun probeImageConnectivity(): Result<String> = runSuspendCatching {
        val cfg = configStore.getImageConfig()
        val rawBase = cfg.baseUrl.trim()
        val rawKey = cfg.apiKey.trim()
        if (cfg.providerType == ImageProviderType.LOCAL_KEYFRAME ||
            rawBase.startsWith("local://", ignoreCase = true)
        ) {
            return@runSuspendCatching "当前处于本地演练关键帧模式（免 Key），离线出图可用"
        }
        require(rawBase.isNotBlank()) { "文生图 Base URL 未配置，请填写远端接口地址" }
        require(rawKey.isNotBlank()) { "文生图 API Key 未配置，请填写有效密钥" }
        require(
            rawBase.startsWith("http://", ignoreCase = true) ||
                rawBase.startsWith("https://", ignoreCase = true)
        ) { "文生图 Base URL 格式无效，必须以 http:// 或 https:// 开头" }

        val normalizedBase = httpSupport.normalizeBaseUrl(rawBase)
        val probeUrl = when (cfg.providerType) {
            ImageProviderType.OPENAI_COMPAT -> {
                if (normalizedBase.endsWith("/models", ignoreCase = true)) {
                    normalizedBase
                } else {
                    "$normalizedBase/models"
                }
            }
            ImageProviderType.DASHSCOPE_WANX_IMG -> normalizedBase
            ImageProviderType.LOCAL_KEYFRAME -> normalizedBase
        }
        val res = httpSupport.probeEndpoint(
            url = probeUrl,
            headers = mapOf("Authorization" to "Bearer $rawKey")
        )
        if (!res.success) {
            error("文生图连通探测失败（${cfg.providerType.displayName}）：${res.message}")
        }
        "文生图连通正常（${cfg.providerType.displayName}）：${res.message}"
    }

    suspend fun probeTtsConnectivity(): Result<String> = runSuspendCatching {
        val cfg = configStore.getTtsConfig()
        val rawBase = cfg.baseUrl.trim()
        val rawKey = cfg.apiKey.trim()
        if (cfg.providerType == TtsProviderType.LOCAL_SYNTH_TTS ||
            rawBase.startsWith("local://", ignoreCase = true)
        ) {
            return@runSuspendCatching "当前处于本地 Android TTS 兜底模式（免 Key），离线配音可用"
        }
        require(rawBase.isNotBlank()) { "TTS Base URL 未配置，请填写远端接口地址" }
        require(rawKey.isNotBlank()) { "TTS API Key 未配置，请填写有效密钥" }
        require(
            rawBase.startsWith("http://", ignoreCase = true) ||
                rawBase.startsWith("https://", ignoreCase = true)
        ) { "TTS Base URL 格式无效，必须以 http:// 或 https:// 开头" }

        val normalizedBase = httpSupport.normalizeBaseUrl(rawBase)
        val probeUrl = when (cfg.providerType) {
            TtsProviderType.OPENAI_COMPAT_TTS -> {
                if (normalizedBase.endsWith("/models", ignoreCase = true)) {
                    normalizedBase
                } else {
                    "$normalizedBase/models"
                }
            }
            else -> normalizedBase
        }
        val res = httpSupport.probeEndpoint(
            url = probeUrl,
            headers = mapOf("Authorization" to "Bearer $rawKey")
        )
        if (!res.success) {
            error("TTS 连通探测失败（${cfg.providerType.displayName}）：${res.message}")
        }
        "TTS 连通正常（${cfg.providerType.displayName}）：${res.message}"
    }

    suspend fun probeImageHostConnectivity(): Result<String> = runSuspendCatching {
        val cfg = configStore.getImageHostConfig()
        if (cfg.mode == ImageHostMode.LITTERBOX_FREE) {
            return@runSuspendCatching "免费图床（Litterbox 24h）免配置就绪，可直接上传角色与关键帧外链"
        }
        val rawUrl = cfg.uploadUrl.trim()
        require(rawUrl.isNotBlank()) { "图床上传地址未配置，请填写有效的 Upload URL" }
        require(
            rawUrl.startsWith("http://", ignoreCase = true) ||
                rawUrl.startsWith("https://", ignoreCase = true)
        ) { "图床上传地址格式无效，必须以 http:// 或 https:// 开头" }

        val headers = if (
            cfg.mode == ImageHostMode.CUSTOM_MULTIPART &&
            cfg.apiKey.isNotBlank() &&
            cfg.authHeaderName.isNotBlank()
        ) {
            mapOf(cfg.authHeaderName.trim() to "${cfg.authValuePrefix}${cfg.apiKey.trim()}")
        } else {
            emptyMap()
        }
        val res = httpSupport.probeEndpoint(
            url = rawUrl,
            headers = headers
        )
        if (!res.success) {
            error("图床连通探测失败（${cfg.mode.displayName}）：${res.message}")
        }
        "图床连通正常（${cfg.mode.displayName}）：${res.message}"
    }

    // =========================================================================
    // 全量进阶能力大满贯收口：多格式导入、有声剧、字幕回导、图文导演表、高阶编辑、
    // Take 历史、读音词典/负向词、忠实度、音画校准、发布物料包与引擎运维
    // =========================================================================

    suspend fun importNovelDocxAsProject(
        inputStream: InputStream,
        defaultTitle: String,
        genre: DramaGenre = DramaGenre.GOD_OF_WAR,
        aspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio,
        narratorVoiceId: String = "zh_male_narrator_warm"
    ): Result<DramaProject> = runSuspendCatching {
        val safeTitle = defaultTitle.trim().ifBlank { "未命名小说" }
        val parsed = withContext(Dispatchers.IO) {
            NovelChapterParser.parseDocx(
                inputStream = inputStream,
                defaultTitle = safeTitle
            )
        }
        persistParsedNovelAsProject(
            parsed = parsed,
            fallbackTitle = safeTitle,
            genre = genre,
            aspectRatio = aspectRatio,
            narratorVoiceId = narratorVoiceId
        )
    }

    suspend fun importNovelMarkdownAsProject(
        rawText: String,
        defaultTitle: String,
        genre: DramaGenre = DramaGenre.GOD_OF_WAR,
        aspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio,
        narratorVoiceId: String = "zh_male_narrator_warm"
    ): Result<DramaProject> = runSuspendCatching {
        require(rawText.isNotBlank()) { "Markdown 小说正文不能为空" }
        val safeTitle = defaultTitle.trim().ifBlank { "未命名小说" }
        val parsed = withContext(Dispatchers.IO) {
            NovelChapterParser.parseMarkdown(
                rawText = rawText,
                defaultTitle = safeTitle
            )
        }
        persistParsedNovelAsProject(
            parsed = parsed,
            fallbackTitle = safeTitle,
            genre = genre,
            aspectRatio = aspectRatio,
            narratorVoiceId = narratorVoiceId
        )
    }

    private suspend fun persistParsedNovelAsProject(
        parsed: ParsedNovelBook,
        fallbackTitle: String,
        genre: DramaGenre,
        aspectRatio: String,
        narratorVoiceId: String
    ): DramaProject {
        require(parsed.chapters.isNotEmpty()) { "小说未解析出有效章节" }
        val resolvedTitle = parsed.bookTitle.trim().ifBlank { fallbackTitle }
        val resolvedRatio = VideoAspectRatio.fromRatio(aspectRatio).ratio
        val resolvedVoice = narratorVoiceId.trim().ifBlank { "zh_male_narrator_warm" }
        val previewLogline = parsed.chapters.firstOrNull()?.content
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(120)
            .orEmpty()
            .ifBlank { "基于《$resolvedTitle》原著章节改编（共${parsed.chapters.size}章）" }

        val activeProvider = runCatching { configStore.activeProviderIdFlow.first() }
            .getOrDefault(VideoProviderType.LOCAL_DEMO.id)
        val created = createProject(
            title = resolvedTitle,
            genre = genre,
            logline = previewLogline,
            visualStyle = "电影级真人写实质感，35mm自然光影，${resolvedRatio}长篇小说影视化构图",
            providerId = activeProvider
        )
        val configuredProject = created.copy(
            aspectRatio = resolvedRatio,
            narratorVoiceId = resolvedVoice,
            updatedAt = System.currentTimeMillis()
        )
        try {
            dao.upsertProject(configuredProject.toEntity())
            importNovelBook(configuredProject.id, parsed).getOrThrow()
            return configuredProject
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                runCatching { dao.deleteProjectCascadeAll(configuredProject.id, emptyList()) }
            }
            throw t
        }
    }

    @OptIn(UnstableApi::class)
    suspend fun exportEpisodeAudiobook(episodeId: String): Result<Pair<File, File>> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        require(shots.isNotEmpty()) { "当前章节暂无分镜，无法导出有声剧" }

        withContext(Dispatchers.IO) {
            val wavFiles = shots.mapNotNull { shot ->
                resolveExistingLocalFile(shot.localAudioPath)
            }
            require(wavFiles.isNotEmpty()) { "当前章节暂无可用的分镜配音 WAV 文件，请先生成配音" }
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val timestamp = System.currentTimeMillis()
            val safeEpId = sanitizeToken(episode.id, "episode")
            val wavFile = File(exportsDir, "audiobook_${safeEpId}_$timestamp.wav")
            val lrcFile = File(exportsDir, "audiobook_${safeEpId}_$timestamp.lrc")

            GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
                wavFiles = wavFiles,
                silenceGapMs = 350,
                outputFile = wavFile
            )
            SrtSubtitleExporter.exportLrc(shots, lrcFile) { shot ->
                resolveShotAudioOrFallbackDurationMs(shot)
            }
            wavFile to lrcFile
        }
    }

    suspend fun exportEpisodeWebVtt(episodeId: String): Result<File> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        require(shots.isNotEmpty()) { "当前剧集暂无分镜，无法导出 WebVTT 字幕" }
        withContext(Dispatchers.IO) {
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val outFile = File(exportsDir, "Huangguo_${sanitizeToken(episodeId, "episode")}.vtt")
            SrtSubtitleExporter.exportWebVtt(shots, outFile) { shot ->
                resolveShotSubtitleDurationMs(shot)
            }
        }
    }

    suspend fun importEditedSrtToEpisode(episodeId: String, srtContent: String): Result<Int> =
        runSuspendCatching {
            require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
            require(srtContent.isNotBlank()) { "SRT 字幕内容不能为空" }
            dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
            val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
            require(shots.isNotEmpty()) { "当前剧集暂无分镜，无法回导字幕" }

            val entries = SrtSubtitleExporter.parseSrtEntries(srtContent)
            require(entries.isNotEmpty()) { "未从 SRT 文本中解析出有效字幕条目" }

            val now = System.currentTimeMillis()
            val updatedShots = mutableListOf<StoryboardShot>()
            val count = min(entries.size, shots.size)
            for (i in 0 until count) {
                val shot = shots[i]
                val rawText = entries[i].text.trim()
                if (rawText.isEmpty()) continue

                val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val narrationLines = mutableListOf<String>()
                val dialogueLines = mutableListOf<String>()
                var hasExplicitNarrationTag = false

                for (line in lines) {
                    val stripped = stripNarrationPrefix(line)
                    if (stripped != null) {
                        hasExplicitNarrationTag = true
                        if (stripped.isNotEmpty()) narrationLines.add(stripped)
                    } else {
                        dialogueLines.add(line)
                    }
                }

                val updated = when {
                    hasExplicitNarrationTag -> shot.copy(
                        narration = narrationLines.joinToString(" "),
                        dialogue = if (dialogueLines.isNotEmpty()) dialogueLines.joinToString(" ") else shot.dialogue,
                        updatedAt = now
                    )
                    shot.narration.isNotBlank() && shot.dialogue.isBlank() -> shot.copy(
                        narration = rawText,
                        updatedAt = now
                    )
                    else -> shot.copy(
                        dialogue = rawText,
                        updatedAt = now
                    )
                }
                if (updated.narration != shot.narration || updated.dialogue != shot.dialogue) {
                    updatedShots.add(updated)
                }
            }

            if (updatedShots.isNotEmpty()) {
                dao.upsertShots(updatedShots.map { it.toEntity() })
            }
            updatedShots.size
        }

    suspend fun exportStoryboardHtml(episodeId: String): Result<File> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        val charactersById = dao.getCharacters(project.id).map { it.toDomain() }.associateBy { it.id }
        val scenesById = dao.getScenes(project.id).map { it.toDomain() }.associateBy { it.id }
        val reviewNotesByShotId = shotReviewNoteStore.getNotesForEpisode(episodeId).groupBy { it.shotId }
        val totalDurationSec = shots.sumOf { it.durationSeconds.coerceAtLeast(1) }

        val html = withContext(Dispatchers.IO) {
            buildString {
                appendLine("<!DOCTYPE html>")
                appendLine("<html lang=\"zh-CN\">")
                appendLine("<head>")
                appendLine("<meta charset=\"UTF-8\" />")
                appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\" />")
                appendLine("<title>${escapeHtml(project.title)} · 第${episode.episodeNumber}章 图文分镜导演表</title>")
                appendLine("<style>")
                appendLine("body{font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;margin:0;padding:24px;background:#0f172a;color:#e2e8f0;line-height:1.6;}")
                appendLine(".header{border-bottom:2px solid #f59e0b;padding-bottom:16px;margin-bottom:24px;}")
                appendLine(".header h1{margin:0 0 8px 0;font-size:24px;color:#fbbf24;}")
                appendLine(".meta{font-size:13px;color:#94a3b8;display:flex;flex-wrap:wrap;gap:14px;}")
                appendLine(".shot-card{display:flex;gap:16px;background:#1e293b;border:1px solid #334155;border-radius:10px;padding:14px;margin-bottom:16px;page-break-inside:avoid;}")
                appendLine(".thumb{width:220px;min-width:220px;height:132px;border-radius:8px;overflow:hidden;background:#020617;display:flex;align-items:center;justify-content:center;color:#64748b;font-size:12px;border:1px solid #334155;}")
                appendLine(".thumb img{width:100%;height:100%;object-fit:cover;}")
                appendLine(".body{flex:1;min-width:0;}")
                appendLine(".shot-title{font-weight:700;color:#f8fafc;margin-bottom:6px;font-size:15px;}")
                appendLine(".badges{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:8px;}")
                appendLine(".badge{background:#334155;color:#fcd34d;padding:2px 8px;border-radius:999px;font-size:11px;}")
                appendLine(".field{font-size:13px;margin:4px 0;}")
                appendLine(".label{color:#94a3b8;font-weight:600;}")
                appendLine("@media print{body{background:#ffffff;color:#111827;padding:12px;}.header{border-bottom-color:#111827;}.header h1{color:#111827;}.meta,.label{color:#4b5563;}.shot-card{background:#ffffff;border:1px solid #d1d5db;box-shadow:none;}.shot-title{color:#111827;}.badge{background:#f3f4f6;color:#111827;border:1px solid #d1d5db;}.thumb{background:#f9fafb;border-color:#d1d5db;}}")
                appendLine("</style>")
                appendLine("</head>")
                appendLine("<body>")
                appendLine("<div class=\"header\">")
                appendLine("<h1>${escapeHtml(project.title)} · 第${episode.episodeNumber}章 ${escapeHtml(episode.title)}</h1>")
                appendLine("<div class=\"meta\">")
                appendLine("<span>题材：${escapeHtml(project.genre.label)}</span>")
                appendLine("<span>画幅：${escapeHtml(project.aspectRatio)}</span>")
                appendLine("<span>总镜数：${shots.size} 镜</span>")
                appendLine("<span>预计时长：${totalDurationSec} 秒</span>")
                appendLine("</div>")
                if (episode.synopsis.isNotBlank()) {
                    appendLine("<p class=\"field\"><span class=\"label\">剧情梗概：</span>${escapeHtml(episode.synopsis)}</p>")
                }
                if (episode.hookEnding.isNotBlank()) {
                    appendLine("<p class=\"field\"><span class=\"label\">尾钩悬念：</span>${escapeHtml(episode.hookEnding)}</p>")
                }
                appendLine("</div>")

                if (shots.isEmpty()) {
                    appendLine("<p>当前章节暂无分镜。</p>")
                } else {
                    shots.forEach { shot ->
                        val kfDataUri = encodeImageFileAsDataUri(shot.keyframeLocalPath)
                        val sceneName = scenesById[shot.sceneId]?.name.orEmpty().ifBlank { "未绑定场景" }
                        val charNames = shot.characterIds.mapNotNull { charactersById[it]?.name }
                            .joinToString("、")
                            .ifBlank { "无绑定角色" }
                        appendLine("<div class=\"shot-card\">")
                        appendLine("<div class=\"thumb\">")
                        if (kfDataUri != null) {
                            appendLine("<img src=\"$kfDataUri\" alt=\"镜#${shot.shotIndex}\" />")
                        } else {
                            appendLine("<span>镜 #${shot.shotIndex} 暂无关键帧</span>")
                        }
                        appendLine("</div>")
                        appendLine("<div class=\"body\">")
                        appendLine("<div class=\"shot-title\">镜 #${shot.shotIndex} · ${escapeHtml(shot.scale.label)} / ${escapeHtml(shot.cameraMovement.label)}</div>")
                        appendLine("<div class=\"badges\">")
                        appendLine("<span class=\"badge\">${shot.durationSeconds}s</span>")
                        appendLine("<span class=\"badge\">情绪：${escapeHtml(shot.emotionMood.ifBlank { "常规" })}</span>")
                        appendLine("<span class=\"badge\">场景：${escapeHtml(sceneName)}</span>")
                        appendLine("<span class=\"badge\">角色：${escapeHtml(charNames)}</span>")
                        if (shot.transitionType.isNotBlank()) {
                            appendLine("<span class=\"badge\">转场：${escapeHtml(shot.transitionType)}</span>")
                        }
                        appendLine("</div>")
                        appendLine("<div class=\"field\"><span class=\"label\">画面描述：</span>${escapeHtml(shot.visualPrompt.ifBlank { "-" })}</div>")
                        if (shot.narration.isNotBlank()) {
                            appendLine("<div class=\"field\"><span class=\"label\">旁白：</span>${escapeHtml(shot.narration)}</div>")
                        }
                        if (shot.dialogue.isNotBlank()) {
                            appendLine("<div class=\"field\"><span class=\"label\">对白：</span>${escapeHtml(shot.dialogue)}</div>")
                        }
                        if (shot.sfxCue.isNotBlank()) {
                            appendLine("<div class=\"field\"><span class=\"label\">音效提示：</span>${escapeHtml(shot.sfxCue)}</div>")
                        }
                        val shotNotes = reviewNotesByShotId[shot.id].orEmpty()
                        if (shotNotes.isNotEmpty()) {
                            val notesSummary = shotNotes.joinToString("；") { note ->
                                val statusText = if (note.resolved) "已解决" else "待返修"
                                "[${note.tag.label}/$statusText] ${note.comment}"
                            }
                            appendLine("<div class=\"field\"><span class=\"label\">导演审片批注：</span>${escapeHtml(notesSummary)}</div>")
                        }
                        appendLine("</div>")
                        appendLine("</div>")
                    }
                }
                appendLine("</body>")
                appendLine("</html>")
            }
        }

        withContext(Dispatchers.IO) {
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val outFile = File(exportsDir, "storyboard_${sanitizeToken(episode.id, "ep")}_${System.currentTimeMillis()}.html")
            atomicWriteText(outFile, html)
        }
    }

    suspend fun exportMultiChapterJianyingDraft(
        projectId: String,
        episodeIds: List<String>
    ): Result<File> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val allEpisodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        require(allEpisodes.isNotEmpty()) { "当前项目暂无章节，无法导出多章剪映草稿" }

        val episodeById = allEpisodes.associateBy { it.id }
        val targetEpisodes = if (episodeIds.isNotEmpty()) {
            episodeIds.mapNotNull { episodeById[it.trim()] }.distinctBy { it.id }
        } else {
            allEpisodes
        }
        require(targetEpisodes.isNotEmpty()) { "未找到指定的可导出章节" }

        val characters = dao.getCharacters(projectId).map { it.toDomain() }
        val chapters = targetEpisodes.map { ep ->
            val shots = dao.getEpisodeShots(ep.id).map { it.toDomain() }.sortedBy { it.shotIndex }
            ep to shots
        }

        withContext(Dispatchers.IO) {
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val safeProjId = sanitizeToken(project.id, "proj")
            val outputZipFile = File(exportsDir, "jianying_multi_${safeProjId}_${System.currentTimeMillis()}.zip")
            jianyingExporter.exportMultiChapterJianyingDraft(project, chapters, outputZipFile, characters)
        }
    }

    suspend fun generateCustomLongFilmCover(
        projectId: String,
        customTitle: String,
        customSubtitle: String,
        badgeText: String
    ): Result<File> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val episodes = dao.getProjectEpisodes(projectId).map { it.toDomain() }.sortedBy { it.episodeNumber }
        val shots = dao.getProjectShots(projectId).map { it.toDomain() }.sortedBy { it.shotIndex }
        val characters = dao.getCharacters(projectId).map { it.toDomain() }
        val scenes = dao.getScenes(projectId).map { it.toDomain() }

        val coverEpisode = episodes.firstOrNull() ?: Episode(
            id = "ep_cover_${project.id}",
            projectId = project.id,
            episodeNumber = 1,
            title = customTitle.trim().ifBlank { project.title },
            synopsis = customSubtitle.trim().ifBlank { project.logline }
        )

        withContext(Dispatchers.IO) {
            val backdrop = resolveBestCoverBackdrop(shots, characters, scenes)
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val outputFile = File(exportsDir, "cover_custom_${sanitizeToken(project.id, "proj")}_${System.currentTimeMillis()}.png")
            DramaCoverPosterGenerator.generateCoverPoster(
                project = project,
                episode = coverEpisode,
                outputFile = outputFile,
                backdropImageFile = backdrop,
                aspectRatio = project.aspectRatio,
                customTitle = customTitle.trim(),
                customSubtitle = customSubtitle.trim(),
                badgeText = badgeText.trim()
            )
        }
    }

    suspend fun duplicateStoryboardShot(shotId: String): Result<StoryboardShot> = runSuspendCatching {
        require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
        val source = dao.getShot(shotId)?.toDomain() ?: error("未找到源分镜")
        val episodeShots = dao.getEpisodeShots(source.episodeId)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        val sourcePos = episodeShots.indexOfFirst { it.id == source.id }
        val insertPos = if (sourcePos >= 0) sourcePos + 1 else episodeShots.size
        val now = System.currentTimeMillis()
        val newShotId = "shot_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val cloned = source.copy(
            id = newShotId,
            shotIndex = insertPos + 1,
            status = ShotStatus.DRAFT,
            progressPercent = 0,
            remoteTaskId = "",
            remoteVideoUrl = "",
            localVideoPath = "",
            errorMessage = "",
            keyframeLocalPath = "",
            firstFrameUrl = "",
            lastFrameUrl = "",
            localAudioPath = "",
            audioDurationMs = 0L,
            lipSyncedVideoPath = "",
            remotePollEndpoint = "",
            updatedAt = now
        )
        val merged = episodeShots.toMutableList().apply {
            add(insertPos, cloned)
        }
        val renumbered = merged.mapIndexed { idx, shot ->
            val targetIdx = idx + 1
            if (shot.shotIndex == targetIdx && shot.id != newShotId) {
                shot
            } else {
                shot.copy(shotIndex = targetIdx, updatedAt = now)
            }
        }
        dao.upsertShots(renumbered.map { it.toEntity() })
        renumbered.first { it.id == newShotId }
    }

    suspend fun updateProjectMetadata(
        projectId: String,
        title: String,
        genre: DramaGenre,
        aspectRatio: String
    ): Result<DramaProject> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val cleanTitle = title.trim()
        require(cleanTitle.isNotEmpty()) { "项目标题不能为空" }
        val existing = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val resolvedRatio = if (aspectRatio.isNotBlank()) {
            VideoAspectRatio.fromRatio(aspectRatio).ratio
        } else {
            existing.aspectRatio
        }
        val updated = existing.copy(
            title = cleanTitle,
            genre = genre,
            aspectRatio = resolvedRatio,
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertProject(updated.toEntity())
        updated
    }

    suspend fun batchDeleteEpisodes(
        projectId: String,
        episodeIds: List<String>
    ): Result<Int> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val targetSet = episodeIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (targetSet.isEmpty()) return@runSuspendCatching 0

        val allEpisodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        val toDelete = allEpisodes.filter { it.id in targetSet }
        if (toDelete.isEmpty()) return@runSuspendCatching 0

        val shotIdsToCleanTakes = toDelete.flatMap { ep ->
            dao.getEpisodeShots(ep.id).map { it.id }
        }
        for (ep in toDelete) {
            deleteEpisode(ep.id)
        }
        if (shotIdsToCleanTakes.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                shotIdsToCleanTakes.forEach { sid ->
                    runCatching { shotTakesDir(sid).deleteRecursively() }
                }
            }
        }

        val remaining = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
            .mapIndexed { idx, ep -> ep.copy(episodeNumber = idx + 1) }
        if (remaining.isNotEmpty()) {
            dao.upsertEpisodes(remaining.map { it.toEntity() })
        }
        toDelete.size
    }

    suspend fun updateEpisodeStoryMemory(
        episodeId: String,
        storyMemorySummary: String
    ): Result<Episode> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        val existing = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val updated = existing.copy(storyMemorySummary = storyMemorySummary.trim())
        dao.upsertEpisode(updated.toEntity())
        updated
    }

    suspend fun deriveSceneVariant(
        projectId: String,
        sceneId: String,
        variantLabel: String
    ): Result<SceneAsset> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        require(sceneId.isNotBlank()) { "源场景 ID 不能为空" }
        val cleanLabel = variantLabel.trim()
        require(cleanLabel.isNotEmpty()) { "场景变体标签不能为空" }
        val source = dao.getScenes(projectId)
            .firstOrNull { it.id == sceneId }
            ?.toDomain()
            ?: error("未找到源场景")

        val newLighting = when {
            cleanLabel.contains("雨夜") -> "暴雨潮湿地面倒影、冷青霓虹与室内暖灯强对比雨夜布光"
            cleanLabel.contains("夜") -> "深蓝冷调夜空月光与局部暖色点光源交织的高对比夜景布光"
            cleanLabel.contains("黄昏") || cleanLabel.contains("夕阳") -> "落日琥珀暖橘侧逆光与拉长戏剧投影的黄昏光影"
            cleanLabel.contains("清晨") || cleanLabel.contains("黎明") -> "柔和淡金晨光、薄雾丁达尔通透自然晨光"
            cleanLabel.contains("雪") -> "清冷高调雪地漫反射与冷蓝氛围电影光影"
            else -> "${cleanLabel}戏剧氛围电影级布光"
        }
        val baseEnv = source.environmentPrompt.trim().ifBlank { source.name }
        val variantEnv = "$baseEnv，严格保留原建筑结构与空间布局锚点，切换为「$cleanLabel」时间与天气氛围"
        val variant = SceneAsset(
            id = "scene_${UUID.randomUUID().toString().take(8)}",
            projectId = projectId,
            name = "${source.name}（$cleanLabel）",
            environmentPrompt = variantEnv,
            lightingStyle = newLighting,
            referenceImageUrl = "",
            localImagePath = ""
        )
        dao.upsertScene(variant.toEntity())
        variant
    }

    suspend fun bindLocalShotVideo(
        shotId: String,
        localVideoFile: File
    ): Result<StoryboardShot> = runSuspendCatching {
        require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
        val sourceValid = withContext(Dispatchers.IO) {
            localVideoFile.exists() && localVideoFile.isFile && localVideoFile.length() > 0L
        }
        require(sourceValid) { "本地视频文件不存在或为空" }
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")

        val destFile = withContext(Dispatchers.IO) {
            archiveCurrentShotVideoIfNeeded(shot)
            if (!shotsDir.exists()) shotsDir.mkdirs()
            val ext = localVideoFile.extension.lowercase()
                .takeIf { it in setOf("mp4", "mov", "mkv", "webm") }
                ?: "mp4"
            val target = File(shotsDir, "shot_${sanitizeToken(shot.id, "shot")}_local_${System.currentTimeMillis()}.$ext")
            atomicCopyFile(localVideoFile, target)
        }

        val latestShot = dao.getShot(shotId)?.toDomain() ?: shot
        val updated = latestShot.copy(
            localVideoPath = destFile.absolutePath,
            lipSyncedVideoPath = "",
            status = ShotStatus.COMPLETED,
            progressPercent = 100,
            errorMessage = "",
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(updated.toEntity())
        _readyVideoUris.update { it + destFile.absolutePath }
        updated
    }

    suspend fun applyPreviousShotLastFrameAsStartFrame(shotId: String): Result<StoryboardShot> =
        extractPreviousTailFrameToShot(shotId)

    suspend fun buildCharacterAppearanceIndex(projectId: String): Map<String, Pair<List<Int>, Int>> {
        if (projectId.isBlank()) return emptyMap()
        val episodeNumberById = dao.getProjectEpisodes(projectId)
            .associate { it.id to it.episodeNumber }
        val shots = dao.getProjectShots(projectId).map { it.toDomain() }

        val chaptersByChar = linkedMapOf<String, MutableSet<Int>>()
        val shotCountByChar = linkedMapOf<String, Int>()
        for (shot in shots) {
            val epNum = episodeNumberById[shot.episodeId]
            shot.characterIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { charId ->
                shotCountByChar[charId] = (shotCountByChar[charId] ?: 0) + 1
                val set = chaptersByChar.getOrPut(charId) { mutableSetOf() }
                if (epNum != null) set.add(epNum)
            }
        }
        return shotCountByChar.mapValues { (charId, count) ->
            chaptersByChar[charId].orEmpty().sorted() to count
        }
    }

    suspend fun findUnusedProjectAssets(projectId: String): UnusedProjectAssets {
        if (projectId.isBlank()) return UnusedProjectAssets(emptyList(), emptyList())
        val characters = dao.getCharacters(projectId)
        val scenes = dao.getScenes(projectId)
        val shots = dao.getProjectShots(projectId).map { it.toDomain() }
        val usedCharIds = shots.flatMap { it.characterIds }.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val usedSceneIds = shots.map { it.sceneId.trim() }.filter { it.isNotEmpty() }.toSet()

        val unusedCharIds = characters.map { it.id }.filter { it !in usedCharIds }
        val unusedSceneIds = scenes.map { it.id }.filter { it !in usedSceneIds }
        return UnusedProjectAssets(
            unusedCharacterIds = unusedCharIds,
            unusedSceneIds = unusedSceneIds
        )
    }

    suspend fun cleanupUnusedProjectAssets(projectId: String): Result<Int> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val unused = findUnusedProjectAssets(projectId)
        unused.unusedCharacterIds.forEach { cid -> deleteCharacter(cid) }
        unused.unusedSceneIds.forEach { sid -> deleteScene(sid) }
        unused.unusedCharacterIds.size + unused.unusedSceneIds.size
    }

    fun listShotTakes(shotId: String): List<ShotTakeRecord> {
        val cleanId = shotId.trim()
        if (cleanId.isEmpty()) return emptyList()
        val dir = shotTakesDir(cleanId)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val files = dir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && !isOrphanedTempFile(it) }
            ?.sortedByDescending { parseTakeTimestamp(it) }
            .orEmpty()
        val total = files.size
        val formatter = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        return files.mapIndexed { idx, file ->
            val ts = parseTakeTimestamp(file)
            ShotTakeRecord(
                filePath = file.absolutePath,
                createdAtEpochMs = ts,
                label = "Take #${total - idx} · ${formatter.format(Date(ts))}"
            )
        }
    }

    suspend fun restoreShotTake(shotId: String, takeFilePath: String): Result<StoryboardShot> =
        runSuspendCatching {
            require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
            require(takeFilePath.isNotBlank()) { "Take 文件路径不能为空" }
            val takeFile = File(takeFilePath.trim())
            val valid = withContext(Dispatchers.IO) {
                takeFile.exists() && takeFile.isFile && takeFile.length() > 0L
            }
            require(valid) { "历史 Take 文件不存在或为空" }
            val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")

            val restoredFile = withContext(Dispatchers.IO) {
                archiveCurrentShotVideoIfNeeded(shot)
                if (!shotsDir.exists()) shotsDir.mkdirs()
                val ext = takeFile.extension.lowercase().ifBlank { "mp4" }
                val target = File(shotsDir, "shot_${sanitizeToken(shot.id, "shot")}_restored_${System.currentTimeMillis()}.$ext")
                atomicCopyFile(takeFile, target)
            }

            val latestShot = dao.getShot(shotId)?.toDomain() ?: shot
            val updated = latestShot.copy(
                localVideoPath = restoredFile.absolutePath,
                lipSyncedVideoPath = "",
                status = ShotStatus.COMPLETED,
                progressPercent = 100,
                errorMessage = "",
                updatedAt = System.currentTimeMillis()
            )
            dao.upsertShot(updated.toEntity())
            _readyVideoUris.update { it + restoredFile.absolutePath }
            updated
        }

    fun getProjectGlossary(projectId: String): ProjectGlossaryConfig {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return ProjectGlossaryConfig()
        val file = glossaryFile(cleanId)
        if (!file.exists() || !file.isFile) return ProjectGlossaryConfig()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) {
                ProjectGlossaryConfig()
            } else {
                repoJson.decodeFromString<ProjectGlossaryConfig>(raw)
            }
        }.getOrDefault(ProjectGlossaryConfig())
    }

    suspend fun saveProjectGlossary(projectId: String, config: ProjectGlossaryConfig) {
        val cleanId = projectId.trim()
        require(cleanId.isNotEmpty()) { "项目 ID 不能为空" }
        val sanitized = ProjectGlossaryConfig(
            pronunciationMap = config.pronunciationMap
                .entries
                .mapNotNull { (k, v) ->
                    val cleanKey = k.trim()
                    val cleanVal = v.trim()
                    if (cleanKey.isNotEmpty() && cleanVal.isNotEmpty()) cleanKey to cleanVal else null
                }
                .toMap(),
            customNegativePrompt = config.customNegativePrompt.trim(),
            introVideoPath = config.introVideoPath.trim(),
            outroVideoPath = config.outroVideoPath.trim()
        )
        glossaryMutex.withLock {
            withContext(Dispatchers.IO) {
                val encoded = repoJson.encodeToString(sanitized)
                atomicWriteText(glossaryFile(cleanId), encoded)
            }
        }
    }

    suspend fun analyzeEpisodeNovelFidelity(episodeId: String): Result<NovelFidelityReport> =
        runSuspendCatching {
            require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
            val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
            val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
            val characters = dao.getCharacters(episode.projectId).map { it.toDomain() }
            NovelFidelityChecker.analyze(episode, shots, characters)
        }

    @OptIn(UnstableApi::class)
    suspend fun inspectAudioVideoDurationSync(episodeId: String): List<AudioVideoSyncIssue> {
        if (episodeId.isBlank()) return emptyList()
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        return withContext(Dispatchers.IO) {
            shots.mapNotNull { shot ->
                val audioMs = resolveActualShotAudioDurationMs(shot)
                if (audioMs <= 0L) return@mapNotNull null
                val audioSec = audioMs / 1000.0
                val videoSec = shot.durationSeconds.coerceAtLeast(1)
                val deltaSec = audioSec - videoSec.toDouble()
                if (abs(deltaSec) > 0.5) {
                    AudioVideoSyncIssue(
                        shotId = shot.id,
                        shotIndex = shot.shotIndex,
                        videoDurationSec = videoSec,
                        audioDurationSec = audioSec,
                        deltaSec = deltaSec
                    )
                } else {
                    null
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
    suspend fun calibrateShotDurationsToAudio(episodeId: String): Result<Int> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        val now = System.currentTimeMillis()
        val updatedShots = withContext(Dispatchers.IO) {
            shots.mapNotNull { shot ->
                val audioMs = resolveActualShotAudioDurationMs(shot)
                if (audioMs <= 0L) return@mapNotNull null
                val targetSec = ceil(audioMs / 1000.0).toInt().coerceIn(1, 30)
                if (targetSec != shot.durationSeconds) {
                    shot.copy(durationSeconds = targetSec, updatedAt = now)
                } else {
                    null
                }
            }
        }
        if (updatedShots.isNotEmpty()) {
            dao.upsertShots(updatedShots.map { it.toEntity() })
        }
        updatedShots.size
    }

    suspend fun previewCompiledShotPrompt(
        projectId: String,
        shotId: String
    ): Result<CompiledPromptPreview> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
        val characters = dao.getCharacters(projectId).map { it.toDomain() }
        val scene = shot.sceneId.takeIf { it.isNotBlank() }?.let { dao.getScene(it)?.toDomain() }
        val glossary = getProjectGlossary(projectId)
        val providerType = VideoProviderType.entries.firstOrNull { it.id == shot.providerId }
            ?: VideoProviderType.entries.firstOrNull { it.id == project.defaultProviderId }
            ?: VideoProviderType.SEEDANCE

        val turnaroundCharacterIds = getTurnaroundCharacterIds(projectId)
        val styleControls = getProjectStyleControls(projectId)
        val effectiveProject = applyStyleControlsToProject(project, styleControls)
        val continuityDirectives = resolveContinuityDirectivesForShot(
            projectId = projectId,
            shot = shot,
            characters = characters,
            scene = scene
        )
        val compiled = PromptCompiler.compileShotPrompt(
            providerType = providerType,
            project = effectiveProject,
            shot = shot,
            characters = characters,
            scene = scene,
            customNegativePrompt = glossary.customNegativePrompt,
            turnaroundCharacterIds = turnaroundCharacterIds,
            continuityDirectives = continuityDirectives
        )
        val estimatedTokens = estimatePromptTokens(compiled.prompt, compiled.negativePrompt)
        CompiledPromptPreview(
            positivePrompt = compiled.prompt,
            negativePrompt = compiled.negativePrompt,
            estimatedTokens = estimatedTokens
        )
    }

    internal suspend fun resolveContinuityDirectivesForShot(
        projectId: String,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset? = null
    ): String {
        val baseDirs = continuityCandidateDirs()
        val episodeNumber = dao.getEpisode(shot.episodeId)?.episodeNumber ?: 1
        val resolvedScene = scene ?: shot.sceneId.trim().takeIf { it.isNotEmpty() }?.let {
            dao.getScene(it)?.toDomain()
        }
        val involvedSubjects = buildSet {
            val shotCharIds = shot.characterIds.toSet()
            characters.filter { it.id in shotCharIds }.forEach { ch ->
                ch.name.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
            }
            shot.dialogue.substringBefore("：", "").substringBefore(":", "").trim().takeIf { it.length in 1..12 && !it.contains(" ") }?.let { add(it) }
            resolvedScene?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { rawSceneName ->
                add(rawSceneName)
                val strippedSceneName = rawSceneName
                    .replace(Regex("[（(][^）)]*[）)]"), "")
                    .trim()
                if (strippedSceneName.isNotEmpty()) {
                    add(strippedSceneName)
                }
            }
        }

        val mergedEntries = LinkedHashMap<String, ContinuityEntry>()
        for (dir in baseDirs) {
            val store = ContinuityStateStore(dir)
            val resolved = runCatching {
                store.resolveActiveForEpisode(
                    projectId = projectId,
                    episodeIndex = episodeNumber,
                    involvedSubjects = involvedSubjects
                )
            }.getOrDefault(emptyList())
            for (entry in resolved) {
                mergedEntries.putIfAbsent(entry.id, entry)
            }
        }
        if (mergedEntries.isEmpty()) return ""
        return ContinuityStateStore(baseDirs.first()).formatPromptDirectives(mergedEntries.values.toList())
    }

    private fun continuityCandidateDirs(): List<File> = buildList {
        appContext?.filesDir?.let { filesDir ->
            add(filesDir)
            add(File(filesDir, ContinuityStateStore.DEFAULT_SUBDIR))
        }
        add(sidecarRootDir)
        add(File(sidecarRootDir, ContinuityStateStore.DEFAULT_SUBDIR))
    }.distinctBy { it.absolutePath }

    private fun primarySidecarStoreDir(): File = appContext?.filesDir ?: sidecarRootDir

    private suspend fun removeLockedShotIds(shotIds: Set<String>) {
        val cleanIds = shotIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (cleanIds.isEmpty()) return
        lockedShotsMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = getLockedShotIds().toMutableSet()
                if (current.removeAll(cleanIds)) {
                    runCatching {
                        atomicWriteText(lockedShotsFile, repoJson.encodeToString(current.sorted()))
                    }
                }
            }
        }
    }

    private fun removeLastActiveEpisodeForProject(projectId: String) {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return
        synchronized(lastActiveEpisodesLock) {
            val current = readLastActiveEpisodesMap().toMutableMap()
            if (current.remove(cleanId) != null) {
                runCatching {
                    atomicWriteText(lastActiveEpisodesFile, repoJson.encodeToString(current))
                }
            }
        }
    }

    private fun removeLastActiveEpisodeIfMatches(projectId: String, episodeId: String) {
        val cleanProj = projectId.trim()
        val cleanEp = episodeId.trim()
        if (cleanProj.isEmpty() || cleanEp.isEmpty()) return
        synchronized(lastActiveEpisodesLock) {
            val current = readLastActiveEpisodesMap().toMutableMap()
            if (current[cleanProj] == cleanEp) {
                current.remove(cleanProj)
                runCatching {
                    atomicWriteText(lastActiveEpisodesFile, repoJson.encodeToString(current))
                }
            }
        }
    }

    private data class CloneAssetsBundle(
        val characters: List<CharacterAsset>,
        val scenes: List<SceneAsset>,
        val episodes: List<Episode>,
        val shots: List<StoryboardShot>,
        val takes: List<ShotTake>
    )

    fun getLastActiveEpisodeId(projectId: String): String? {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return null
        return synchronized(lastActiveEpisodesLock) {
            readLastActiveEpisodesMap()[cleanId]?.takeIf { it.isNotBlank() }
        }
    }

    fun saveLastActiveEpisodeId(projectId: String, episodeId: String) {
        val cleanProj = projectId.trim()
        val cleanEp = episodeId.trim()
        if (cleanProj.isEmpty() || cleanEp.isEmpty()) return
        synchronized(lastActiveEpisodesLock) {
            val current = readLastActiveEpisodesMap().toMutableMap()
            current[cleanProj] = cleanEp
            runCatching {
                atomicWriteText(lastActiveEpisodesFile, repoJson.encodeToString(current))
            }
        }
    }

    suspend fun buildPublishMetadataKit(
        projectId: String,
        episodeIds: List<String> = emptyList()
    ): Result<String> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val allEpisodes = dao.getProjectEpisodes(projectId)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        require(allEpisodes.isNotEmpty()) { "当前项目暂无章节，无法生成发布物料包" }

        val episodeById = allEpisodes.associateBy { it.id }
        val targetEpisodes = if (episodeIds.isNotEmpty()) {
            episodeIds.mapNotNull { episodeById[it.trim()] }.distinctBy { it.id }
        } else {
            allEpisodes
        }
        require(targetEpisodes.isNotEmpty()) { "未找到指定的发布章节" }

        val characters = dao.getCharacters(projectId).map { it.toDomain() }
        val firstEp = targetEpisodes.first()
        val lastEp = targetEpisodes.last()
        val hookSnippet = targetEpisodes.firstNotNullOfOrNull { it.hookEnding.trim().takeIf { h -> h.isNotBlank() } }
            ?: project.logline.take(24)

        var cursorMs = 0L
        val timestampLines = mutableListOf<String>()
        for (ep in targetEpisodes) {
            val shots = dao.getEpisodeShots(ep.id).map { it.toDomain() }.sortedBy { it.shotIndex }
            val epLabel = ep.title.trim().ifBlank { "第${ep.episodeNumber}章" }
            timestampLines.add("${formatMediaTimestamp(cursorMs)} 第${ep.episodeNumber}章 $epLabel")
            val epDurationMs = withContext(Dispatchers.IO) {
                val exported = resolveExistingLocalFile(ep.exportedVideoPath)
                if (exported != null) {
                    resolveVideoDurationMs(exported, shots)
                } else {
                    shots.sumOf { s ->
                        s.audioDurationMs.takeIf { it > 0L } ?: (s.durationSeconds.coerceAtLeast(1) * 1000L)
                    }.coerceAtLeast(1000L)
                }
            }
            cursorMs += epDurationMs
        }

        val leadNames = characters.take(4).joinToString("、") { it.name }.ifBlank { "原著核心主角" }
        val rangeLabel = if (targetEpisodes.size == 1) {
            "第${firstEp.episodeNumber}章"
        } else {
            "第${firstEp.episodeNumber}-${lastEp.episodeNumber}章合集"
        }

        buildString {
            appendLine("【备选爆款标题（3个）】")
            appendLine("1. 《${project.title}》$rangeLabel｜$hookSnippet")
            appendLine("2. 一口气看完《${project.title}》(${targetEpisodes.size}章连播)：${project.genre.label}高能名场面全收录")
            appendLine("3. 【AI影视长片】《${project.title}》$rangeLabel · ${project.aspectRatio}电影级原著忠实改编")
            appendLine()
            appendLine("【作品简介】")
            appendLine("《${project.title}》改编自原著小说（${project.genre.label}），本片收录$rangeLabel，围绕${leadNames}展开：${project.logline.trim()}")
            appendLine()
            appendLine("【章节时间码】")
            timestampLines.forEach { appendLine(it) }
            appendLine()
            appendLine("【推荐发布标签】")
            val cleanTagTitle = project.title.replace(Regex("\\s+"), "")
            val cleanTagGenre = project.genre.label.replace(Regex("\\s+"), "")
            appendLine("#AI短剧 #$cleanTagGenre #$cleanTagTitle #小说影视化 #AI电影 #一口气看完")
            appendLine()
            appendLine("【AI 创作声明】")
            appendLine("本视频由 AI 辅助创作生成（包含 AI 分镜、画面合成与智能配音），剧情为虚构演绎，仅供娱乐欣赏。")
        }.trim()
    }

    fun checkAvailableDiskSpaceBytes(): Long {
        val targetDir = when {
            exportsDir.exists() -> exportsDir
            exportsDir.parentFile?.exists() == true -> exportsDir.parentFile!!
            appContext?.filesDir?.exists() == true -> appContext.filesDir
            else -> exportsDir.apply { runCatching { mkdirs() } }
        }
        return runCatching {
            StatFs(targetDir.absolutePath).availableBytes.coerceAtLeast(0L)
        }.getOrElse {
            runCatching {
                (appContext?.filesDir ?: targetDir).usableSpace.coerceAtLeast(0L)
            }.getOrDefault(0L)
        }
    }

    suspend fun probeVideoConnectivity(): Result<String> = runSuspendCatching {
        val activeId = configStore.activeProviderIdFlow.first()
        val cfg = configStore.getProviderConfig(activeId)
        if (cfg.providerType == VideoProviderType.LOCAL_DEMO) {
            return@runSuspendCatching "当前处于本地演练视频引擎模式（免 Key），离线渲染可用"
        }
        val res = testProviderConnection(cfg)
        if (!res.success) {
            error("视频引擎连通探测失败（${cfg.providerType.displayName}）：${res.message}")
        }
        "视频引擎连通正常（${cfg.providerType.displayName}）：${res.message}"
    }

    suspend fun probeLipSyncConnectivity(): Result<String> = runSuspendCatching {
        val cfg = configStore.getLipSyncConfig()
        if (cfg.providerType == LipSyncProviderType.DISABLED) {
            return@runSuspendCatching "对口型引擎当前已关闭（可在模型配置中按需开启）"
        }
        val rawBase = cfg.baseUrl.trim()
        val rawKey = cfg.apiKey.trim()
        require(rawBase.isNotBlank()) { "对口型 Base URL 未配置，请填写远端接口地址" }
        require(
            rawBase.startsWith("http://", ignoreCase = true) ||
                rawBase.startsWith("https://", ignoreCase = true)
        ) { "对口型 Base URL 格式无效，必须以 http:// 或 https:// 开头" }
        if (cfg.providerType != LipSyncProviderType.MUSETALK_COMPAT) {
            require(rawKey.isNotBlank()) { "对口型 API Key 未配置，请填写有效密钥" }
        }
        val headers = if (rawKey.isNotBlank()) {
            mapOf("Authorization" to "Bearer $rawKey")
        } else {
            emptyMap()
        }
        val res = httpSupport.probeEndpoint(
            url = httpSupport.normalizeBaseUrl(rawBase),
            headers = headers
        )
        if (!res.success) {
            error("对口型引擎连通探测失败（${cfg.providerType.displayName}）：${res.message}")
        }
        "对口型引擎连通正常（${cfg.providerType.displayName}）：${res.message}"
    }

    suspend fun summarizeModelCallLogs(): ModelCallStats {
        val logs = dao.observeTaskLogs().first().map { it.toDomain() }
        val total = logs.size
        val successCount = logs.count { it.success }
        val failureCount = total - successCount
        val rate = if (total > 0) ((successCount * 100.0) / total).toInt().coerceIn(0, 100) else 0
        val durations = logs.mapNotNull { extractDurationMsFromMessage(it.message) }
        val avgDurationMs = if (durations.isNotEmpty()) durations.sum() / durations.size else 0L
        val byCategory = linkedMapOf<String, Int>()
        logs.forEach { entry ->
            val cat = entry.action.trim().uppercase(Locale.US).ifBlank { "OTHER" }
            byCategory[cat] = (byCategory[cat] ?: 0) + 1
        }
        return ModelCallStats(
            totalCalls = total,
            successCount = successCount,
            failureCount = failureCount,
            successRatePercent = rate,
            avgDurationMs = avgDurationMs,
            byCategory = byCategory
        )
    }

    // region 后台约束策略

    suspend fun getBackgroundWorkPolicy(): BackgroundWorkPolicy =
        runCatching { configStore.getBackgroundWorkPolicy() }
            .getOrDefault(BackgroundWorkPolicy.SAFE_DEFAULT)

    suspend fun saveBackgroundWorkPolicy(policy: BackgroundWorkPolicy) {
        configStore.saveBackgroundWorkPolicy(policy)
    }

    // endregion

    // region 实际花费账本

    /** 读取账本原始条目；文件缺失或损坏行安全跳过。 */
    suspend fun readActualCostLedgerEntries(): List<ActualCostLedgerEntry> = withContext(Dispatchers.IO) {
        try {
            if (!costLedgerFile.exists() || !costLedgerFile.isFile) return@withContext emptyList()
            ActualCostLedgerAnalyzer.parseLines(costLedgerFile.readLines(Charsets.UTF_8))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun buildLedgerShotContext(): Map<String, LedgerShotContext> {
        val projects = runCatching { dao.observeProjects().first() }.getOrElse { emptyList() }
        val context = HashMap<String, LedgerShotContext>()
        for (project in projects) {
            val projectLabel = project.title.ifBlank { "未命名项目" }
            val episodes = runCatching { dao.getProjectEpisodes(project.id) }.getOrElse { emptyList() }
            val episodeLabels = episodes.associate { ep ->
                ep.id to "第${ep.episodeNumber}集 ${ep.title}".trim()
            }
            val shots = runCatching { dao.getProjectShots(project.id) }.getOrElse { emptyList() }
            for (shot in shots) {
                context[shot.id] = LedgerShotContext(
                    episodeId = shot.episodeId,
                    episodeLabel = episodeLabels[shot.episodeId].orEmpty(),
                    projectId = project.id,
                    projectLabel = projectLabel
                )
            }
        }
        return context
    }

    /** 聚合账本：总量 + 项目 / 章节 / 引擎维度 + 最近条目。 */
    suspend fun summarizeActualCostLedger(recentLimit: Int = 20): ActualCostLedgerSummary {
        val entries = readActualCostLedgerEntries()
        if (entries.isEmpty()) return ActualCostLedgerSummary.EMPTY
        val context = buildLedgerShotContext()
        return ActualCostLedgerAnalyzer.summarize(entries, context, recentLimit)
    }

    /** 指定项目的实际累计花费（CNY），用于项目预算展示。 */
    suspend fun getProjectActualCostCny(projectId: String): Double {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return 0.0
        val entries = readActualCostLedgerEntries()
        if (entries.isEmpty()) return 0.0
        val context = buildLedgerShotContext()
        return entries.sumOf { entry ->
            val belongs = entry.projectId.trim() == cleanId || context[entry.shotId]?.projectId == cleanId
            if (belongs && entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
        }
    }

    private fun estimateVideoShotCostCny(providerType: VideoProviderType, durationSeconds: Int): Double {
        val perSec = when (providerType) {
            VideoProviderType.LOCAL_DEMO -> 0.0
            VideoProviderType.WANX -> 0.24
            VideoProviderType.CUSTOM_REST -> 0.30
            VideoProviderType.SEEDANCE -> 0.36
            VideoProviderType.HAILUO -> 0.40
            VideoProviderType.KLING -> 0.48
            VideoProviderType.RUNWAY -> 0.56
        }
        return perSec * durationSeconds.coerceAtLeast(1)
    }

    private fun estimateImageCallCostCny(config: ImageModelConfig): Double {
        if (config.providerType == ImageProviderType.LOCAL_KEYFRAME || config.apiKey.isBlank()) return 0.0
        return when (config.providerType) {
            ImageProviderType.LOCAL_KEYFRAME -> 0.0
            ImageProviderType.DASHSCOPE_WANX_IMG -> 0.12
            ImageProviderType.OPENAI_COMPAT -> 0.15
        }
    }

    private fun estimateTtsCallCostCny(config: TtsModelConfig, text: String): Double {
        if (config.providerType == TtsProviderType.LOCAL_SYNTH_TTS || config.apiKey.isBlank()) return 0.0
        val charCount = text.trim().length
        if (charCount <= 0) return 0.0
        val perThousand = when (config.providerType) {
            TtsProviderType.LOCAL_SYNTH_TTS -> 0.0
            TtsProviderType.DASHSCOPE_COSYVOICE -> 0.10
            TtsProviderType.OPENAI_COMPAT_TTS -> 0.12
            TtsProviderType.FISH_SPEECH -> 0.15
            TtsProviderType.MINIMAX_TTS -> 0.18
        }
        return (charCount / 1000.0) * perThousand
    }

    private fun estimateLipSyncCallCostCny(config: LipSyncModelConfig): Double {
        if (config.providerType == LipSyncProviderType.DISABLED || config.apiKey.isBlank()) return 0.0
        return when (config.providerType) {
            LipSyncProviderType.DISABLED -> 0.0
            LipSyncProviderType.MUSETALK_COMPAT -> 0.15
            LipSyncProviderType.FAL_LATENTSYNC -> 0.65
            LipSyncProviderType.KLING_LIPSYNC -> 0.80
        }
    }

    /**
     * 成本治理硬熔断检查：当 [CostGovernanceConfig.hardStopEnabled] 开启时，
     * 实时核对 `actual_cost_ledger.jsonl` 中的本月累计花费与该项目累计花费，
     * 加上本次预计花费若超过预算上限则抛出 [BudgetExceededException]。
     */
    suspend fun assertWithinBudget(
        projectId: String,
        estimatedNextCostCny: Double,
        stageLabel: String
    ) {
        val governance = configStore.getCostGovernanceConfig().sanitized()
        if (!governance.hardStopEnabled) return
        val hasMonthlyCap = governance.monthlyBudgetCapCny > 0.0
        val hasProjectCap = governance.projectBudgetCapCny > 0.0
        if (!hasMonthlyCap && !hasProjectCap) return

        val nextCost = if (estimatedNextCostCny.isFinite() && estimatedNextCostCny > 0.0) {
            estimatedNextCostCny
        } else {
            0.0
        }
        val entries = readActualCostLedgerEntries()
        val nowMs = System.currentTimeMillis()
        val monthStartMs = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        if (hasMonthlyCap) {
            val monthlySpent = entries.sumOf { entry ->
                val amount = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
                if (entry.timestamp >= monthStartMs) amount else 0.0
            }
            if (monthlySpent + nextCost > governance.monthlyBudgetCapCny) {
                throw BudgetExceededException(
                    "已触发月度预算硬熔断（$stageLabel）：本月累计 ¥${String.format(Locale.US, "%.2f", monthlySpent)} + 预计 ¥${String.format(Locale.US, "%.2f", nextCost)} 超过月度上限 ¥${String.format(Locale.US, "%.2f", governance.monthlyBudgetCapCny)}"
                )
            }
        }

        val cleanProjectId = projectId.trim()
        if (hasProjectCap && cleanProjectId.isNotEmpty()) {
            val context = buildLedgerShotContext()
            val projectSpent = entries.sumOf { entry ->
                val amount = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
                val belongs = entry.projectId.trim() == cleanProjectId ||
                    context[entry.shotId]?.projectId == cleanProjectId
                if (belongs) amount else 0.0
            }
            if (projectSpent + nextCost > governance.projectBudgetCapCny) {
                throw BudgetExceededException(
                    "已触发项目预算硬熔断（$stageLabel）：该项目累计 ¥${String.format(Locale.US, "%.2f", projectSpent)} + 预计 ¥${String.format(Locale.US, "%.2f", nextCost)} 超过项目上限 ¥${String.format(Locale.US, "%.2f", governance.projectBudgetCapCny)}"
                )
            }
        }
    }

    /** 导出账本 CSV 到 exports 目录。 */
    suspend fun exportActualCostLedgerCsv(): Result<File> = runSuspendCatching {
        val entries = readActualCostLedgerEntries()
        require(entries.isNotEmpty()) { "账本暂无记录，无需导出" }
        val context = buildLedgerShotContext()
        val csv = ActualCostLedgerAnalyzer.toCsv(entries, context)
        withContext(Dispatchers.IO) {
            if (!exportsDir.exists()) exportsDir.mkdirs()
            val outFile = File(exportsDir, "actual_cost_ledger_${System.currentTimeMillis()}.csv")
            val tmp = File(exportsDir, ".${outFile.name}.tmp")
            tmp.writeText(csv, Charsets.UTF_8)
            if (!tmp.renameTo(outFile)) {
                tmp.copyTo(outFile, overwrite = true)
                runCatching { tmp.delete() }
            }
            outFile
        }
    }

    /** 清空账本，返回被清除的条目数。 */
    suspend fun clearActualCostLedger(): Int = withContext(Dispatchers.IO) {
        val entries = runCatching {
            if (costLedgerFile.exists() && costLedgerFile.isFile) {
                ActualCostLedgerAnalyzer.parseLines(costLedgerFile.readLines(Charsets.UTF_8))
            } else {
                emptyList()
            }
        }.getOrDefault(emptyList())
        val removed = entries.size
        runCatching { if (costLedgerFile.exists()) costLedgerFile.delete() }
        removed
    }

    // endregion

    suspend fun applyProductionProfilePreset(preset: ProductionProfilePreset): Result<String> =
        runSuspendCatching {
            val activeProviderId = configStore.activeProviderIdFlow.first()
            val videoCfg = configStore.getProviderConfig(activeProviderId)
            val lipCfg = configStore.getLipSyncConfig()
            when (preset) {
                ProductionProfilePreset.DRAFT_LOW_COST -> {
                    configStore.saveProviderConfig(
                        videoCfg.copy(
                            defaultResolution = "720p",
                            defaultDuration = 5
                        )
                    )
                    configStore.saveLipSyncConfig(
                        lipCfg.copy(providerType = LipSyncProviderType.DISABLED)
                    )
                    setMaxVideoConcurrency(1)
                    "已切换至「低成本草稿」生产档位（720p / 5s / 关闭对口型 / 并发=1）"
                }
                ProductionProfilePreset.CINEMA_PRODUCTION -> {
                    configStore.saveProviderConfig(
                        videoCfg.copy(
                            defaultResolution = "1080p",
                            defaultDuration = 8
                        )
                    )
                    setMaxVideoConcurrency(3)
                    "已切换至「电影精制」生产档位（1080p / 8s / 并发=3）"
                }
            }
        }

    suspend fun getMaxVideoConcurrency(): Int {
        val stored = configStore.getMaxVideoConcurrency().coerceIn(1, 8)
        coordinator.setMaxConcurrency(stored)
        return stored
    }

    suspend fun setMaxVideoConcurrency(limit: Int) {
        val safeLimit = limit.coerceIn(1, 8)
        configStore.saveMaxVideoConcurrency(safeLimit)
        coordinator.setMaxConcurrency(safeLimit)
    }

    suspend fun exportSanitizedEngineConfigJson(includeSecrets: Boolean = false): String =
        configStore.exportSanitizedConfigJson(includeSecrets)

    suspend fun importEngineConfigJson(jsonText: String): Result<Int> =
        configStore.importConfigJson(jsonText)

    fun pruneCompletedGenerationWork() {
        val ctx = appContext
            ?: runCatching { HuangguoApp.instance.applicationContext }.getOrNull()
            ?: return
        BatchGenerationScheduler.pruneCompletedWork(ctx)
    }

    fun cancelAllGenerationWork() {
        val ctx = appContext
            ?: runCatching { HuangguoApp.instance.applicationContext }.getOrNull()
            ?: return
        BatchGenerationScheduler.cancelAllGenerationWork(ctx)
    }

    private fun shotTakesDir(shotId: String): File =
        File(shotTakesRootDir, sanitizeToken(shotId, "shot"))

    private fun glossaryFile(projectId: String): File =
        File(exportsDir.parentFile ?: exportsDir, "project_glossary_${sanitizeToken(projectId, "proj")}.json")

    private fun archiveCurrentShotVideoIfNeeded(shot: StoryboardShot) {
        val currentFile = resolveShotVideoFile(shot) ?: return
        if (!currentFile.exists() || !currentFile.isFile || currentFile.length() <= 0L) return
        val dir = shotTakesDir(shot.id)
        if (!dir.exists()) dir.mkdirs()
        val ext = currentFile.extension.lowercase().ifBlank { "mp4" }
        val ts = System.currentTimeMillis()
        val takeFile = File(dir, "take_${ts}_${UUID.randomUUID().toString().take(4)}.$ext")
        runCatching { atomicCopyFile(currentFile, takeFile) }

        val allTakes = dir.listFiles()
            ?.filter { it.isFile && !isOrphanedTempFile(it) }
            ?.sortedByDescending { parseTakeTimestamp(it) }
            .orEmpty()
        if (allTakes.size > MAX_SHOT_TAKE_HISTORY) {
            allTakes.drop(MAX_SHOT_TAKE_HISTORY).forEach { stale ->
                runCatching { stale.delete() }
            }
        }
    }

    private fun parseTakeTimestamp(file: File): Long {
        val match = Regex("^take_(\\d+)_").find(file.name)
        return match?.groupValues?.getOrNull(1)?.toLongOrNull() ?: file.lastModified()
    }

    private fun applyPronunciationGlossary(text: String, pronunciationMap: Map<String, String>): String {
        if (text.isBlank() || pronunciationMap.isEmpty()) return text
        var result = text
        pronunciationMap.entries
            .filter { it.key.isNotBlank() && it.value.isNotBlank() }
            .sortedByDescending { it.key.length }
            .forEach { (term, replacement) ->
                result = result.replace(term, replacement)
            }
        return result
    }

    private fun estimatePromptTokens(positive: String, negative: String): Int {
        val combined = "$positive $negative".trim()
        if (combined.isEmpty()) return 0
        var cjkCount = 0
        var nonCjkChars = 0
        for (ch in combined) {
            if (ch.code in 0x4E00..0x9FFF || ch.code in 0x3000..0x303F || ch.code in 0xFF00..0xFFEF) {
                cjkCount++
            } else if (!ch.isWhitespace()) {
                nonCjkChars++
            }
        }
        return (cjkCount + ceil(nonCjkChars / 4.0).toInt()).coerceAtLeast(1)
    }

    private fun readLastActiveEpisodesMap(): Map<String, String> {
        if (!lastActiveEpisodesFile.exists() || !lastActiveEpisodesFile.isFile) return emptyMap()
        return runCatching {
            val raw = lastActiveEpisodesFile.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) emptyMap() else repoJson.decodeFromString<Map<String, String>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun stripNarrationPrefix(line: String): String? {
        val prefixes = listOf("【旁白】", "[旁白]", "（旁白）", "(旁白)", "旁白：", "旁白:")
        for (prefix in prefixes) {
            if (line.startsWith(prefix)) {
                return line.removePrefix(prefix).trim()
            }
        }
        return null
    }

    private fun encodeImageFileAsDataUri(path: String): String? {
        val file = resolveExistingLocalFile(path) ?: return null
        if (file.length() > MAX_HTML_INLINE_IMAGE_BYTES) return null
        return runCatching {
            val bytes = file.readBytes()
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val mime = when (file.extension.lowercase()) {
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                else -> "image/png"
            }
            "data:$mime;base64,$b64"
        }.getOrNull()
    }

    private fun escapeHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    @OptIn(UnstableApi::class)
    private fun resolveActualShotAudioDurationMs(shot: StoryboardShot): Long {
        if (shot.audioDurationMs > 0L) return shot.audioDurationMs
        val audioFile = resolveExistingLocalFile(shot.localAudioPath) ?: return 0L
        return runCatching { GainAndFadeAudioProcessor.readWavDurationMs(audioFile) }
            .getOrDefault(0L)
    }

    @OptIn(UnstableApi::class)
    private fun resolveShotAudioOrFallbackDurationMs(shot: StoryboardShot): Long {
        val actual = resolveActualShotAudioDurationMs(shot)
        return if (actual > 0L) actual else shot.durationSeconds.coerceAtLeast(1) * 1000L
    }

    private fun resolveShotSubtitleDurationMs(shot: StoryboardShot): Long {
        val fallbackMs = shot.audioDurationMs.takeIf { it > 0L }
            ?: (shot.durationSeconds.coerceAtLeast(1) * 1000L)
        val videoFile = resolveShotVideoFile(shot) ?: return fallbackMs
        return runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(videoFile.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?: fallbackMs
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrDefault(fallbackMs)
    }

    private fun formatMediaTimestamp(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
        val hours = totalSec / 3600
        val minutes = (totalSec % 3600) / 60
        val seconds = totalSec % 60
        return if (hours > 0) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    private fun extractDurationMsFromMessage(message: String): Long? {
        val msMatch = Regex("(\\d+)\\s*ms", RegexOption.IGNORE_CASE).find(message)
        if (msMatch != null) {
            return msMatch.groupValues[1].toLongOrNull()
        }
        val secMatch = Regex("(\\d+(?:\\.\\d+)?)\\s*s\\b", RegexOption.IGNORE_CASE).find(message)
        if (secMatch != null) {
            return secMatch.groupValues[1].toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        }
        return null
    }

    private fun sanitizeToken(raw: String, fallback: String): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { fallback }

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

    private fun resolveVideoDurationMs(videoFile: File, shots: List<StoryboardShot>): Long {
        val fallbackMs = shots.sumOf { shot ->
            shot.audioDurationMs.takeIf { it > 0L }
                ?: (shot.durationSeconds.coerceAtLeast(1) * 1000L)
        }.coerceAtLeast(1000L)
        return runCatching {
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
    }

    private fun isFileInsideDirectory(file: File, directory: File): Boolean {
        val canonicalFile = runCatching { file.canonicalFile }.getOrElse { file.absoluteFile }
        val canonicalDir = runCatching { directory.canonicalFile }.getOrElse { directory.absoluteFile }
        val dirPath = canonicalDir.path
        val prefix = if (dirPath.endsWith(File.separator)) dirPath else dirPath + File.separator
        return canonicalFile.path.startsWith(prefix)
    }

    private fun extractOfflineCharactersFromNovel(
        projectId: String,
        novelText: String
    ): List<CharacterAsset> {
        val stopWords = setOf(
            "自己", "他们", "她们", "我们", "你们", "众人", "有人", "无人", "对方", "声音",
            "目光", "时候", "突然", "忽然", "随后", "接着", "然而", "但是", "不过", "只是",
            "已经", "没有", "不是", "这个", "那个", "这里", "那里", "此时", "此刻", "片刻",
            "半晌", "良久", "终于", "竟然", "果然", "仿佛", "似乎", "开始", "继续", "连忙",
            "急忙", "缓缓", "轻轻", "深深", "静静", "默默", "心中", "心里", "眼前", "面前",
            "四周", "周围", "里面", "外面", "门口", "窗外", "屋里", "大厅", "房间", "一声",
            "一句", "一下", "一边", "一面", "一时", "众人", "大家", "所有", "一切", "什么",
            "怎么", "为何", "因为", "所以", "虽然", "如果", "若是", "只是", "却是", "倒是"
        )
        val pattern = Regex(
            "([\u4e00-\u9fa5]{2,4})(?=(?:说道|问道|冷笑|笑道|开口|叹道|低声|转身|抬头|皱眉|沉默|看着|望向|推开|走进|走出|起身|坐下|点头|摇头|喊道|喝道|轻声|沉声|道：|说：|问：|：\\s*[「“\"]))"
        )
        val counts = linkedMapOf<String, Int>()
        pattern.findAll(novelText).forEach { match ->
            val candidate = match.groupValues[1].trim()
            if (candidate.length in 2..4 && candidate !in stopWords) {
                counts[candidate] = (counts[candidate] ?: 0) + 1
            }
        }
        return counts.entries
            .sortedByDescending { it.value }
            .take(6)
            .mapIndexed { idx, (name, _) ->
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = name,
                    roleTag = if (idx == 0) "主角" else "原著人物",
                    appearancePrompt = "原著真人写实人物形象（$name），自然神态与真实肤质",
                    wardrobePrompt = "契合原著时代与身份的写实服装"
                )
            }
    }

    private fun extractOfflineScenesFromNovel(
        projectId: String,
        aspectRatio: String,
        novelText: String
    ): List<SceneAsset> {
        val pattern = Regex(
            "([\u4e00-\u9fa5]{2,8}(?:宴会厅|议事厅|会议室|办公室|大厅|书房|密室|天台|长廊|走廊|庭院|院落|花园|客栈|酒楼|茶馆|山洞|山谷|竹林|树林|大殿|宫殿|城门|街道|小巷|巷口|码头|车站|医院|病房|教室|宿舍|公寓|别墅|老宅|祠堂|茶室|咖啡馆|酒吧|餐厅|广场|江边|河畔|海边|荒野|营地|客厅|卧室|阳台|古镇|村口|山庄|阁楼|城楼|演武场|祭坛))"
        )
        val trimPrefixes = listOf("在", "来到", "走进", "踏入", "走出", "回到", "位于", "推开", "穿过", "从", "向", "往", "到", "的")
        val counts = linkedMapOf<String, Int>()
        pattern.findAll(novelText).forEach { match ->
            var name = match.groupValues[1].trim()
            var changed = true
            while (changed) {
                changed = false
                for (prefix in trimPrefixes) {
                    if (name.startsWith(prefix) && name.length > prefix.length + 1) {
                        name = name.removePrefix(prefix)
                        changed = true
                    }
                }
            }
            if (name.length >= 2) {
                counts[name] = (counts[name] ?: 0) + 1
            }
        }
        return counts.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { (name, _) ->
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = name,
                    environmentPrompt = "原著实景空间：$name，${aspectRatio.ifBlank { "16:9" }}电影级真人实拍美术陈设",
                    lightingStyle = "自然写实电影光影"
                )
            }
    }

    private fun atomicCopyFile(source: File, target: File): File {
        target.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        val sameFile = runCatching { source.canonicalFile == target.canonicalFile }.getOrDefault(false)
        if (sameFile) return target
        val tmpFile = File(target.parentFile ?: exportsDir, ".tmp_${System.nanoTime()}_${target.name}")
        try {
            source.inputStream().use { input ->
                FileOutputStream(tmpFile).use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            if (target.exists()) {
                target.delete()
            }
            if (!tmpFile.renameTo(target)) {
                tmpFile.copyTo(target, overwrite = true)
                tmpFile.delete()
            }
            return target
        } catch (t: Throwable) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw t
        }
    }

    private fun atomicWriteText(target: File, content: String): File {
        target.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        val tmpFile = File(target.parentFile ?: exportsDir, ".tmp_${System.nanoTime()}_${target.name}")
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.fd.sync()
            }
            if (target.exists()) {
                target.delete()
            }
            if (!tmpFile.renameTo(target)) {
                tmpFile.copyTo(target, overwrite = true)
                tmpFile.delete()
            }
            return target
        } catch (t: Throwable) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw t
        }
    }

    private fun escapeMarkdownCell(raw: String): String {
        val cleaned = raw.trim()
            .replace("\r\n", " ")
            .replace("\n", " ")
            .replace("\r", " ")
            .replace("|", "\\|")
        return cleaned.ifBlank { "-" }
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

    private fun splitTextAtParagraphMidpoint(rawText: String): Pair<String, String> {
        val paragraphs = rawText
            .split(Regex("\r?\n+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (paragraphs.size >= 2) {
            val totalChars = paragraphs.sumOf { it.length }
            val halfChars = totalChars / 2
            var acc = 0
            var splitIdx = 1
            for (i in paragraphs.indices) {
                acc += paragraphs[i].length
                if (acc >= halfChars) {
                    splitIdx = (i + 1).coerceIn(1, paragraphs.size - 1)
                    break
                }
            }
            val first = paragraphs.subList(0, splitIdx).joinToString("\n\n")
            val second = paragraphs.subList(splitIdx, paragraphs.size).joinToString("\n\n")
            return first to second
        }

        val sentences = rawText
            .split(Regex("(?<=[。！？!?；;])"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (sentences.size >= 2) {
            val mid = (sentences.size / 2).coerceIn(1, sentences.size - 1)
            return sentences.subList(0, mid).joinToString("") to
                sentences.subList(mid, sentences.size).joinToString("")
        }

        if (rawText.length < 2) return rawText to ""
        val mid = rawText.length / 2
        return rawText.substring(0, mid).trim() to rawText.substring(mid).trim()
    }

    private fun mergeNonBlankText(primary: String, secondary: String): String {
        val p = primary.trim()
        val s = secondary.trim()
        return when {
            s.isEmpty() -> p
            p.isEmpty() -> s
            p.contains(s) -> p
            else -> "$p；$s"
        }
    }

    private fun reorderPreferred(pool: List<String>, preferred: String): List<String> {
        if (preferred !in pool) return pool
        return listOf(preferred) + pool.filter { it != preferred }
    }

    private fun isOrphanedTempFile(file: File): Boolean =
        file.isFile && (
            file.name.endsWith(".tmp", ignoreCase = true) ||
                file.name.startsWith(".tmp_", ignoreCase = true)
            )


    // ==================== Wave-2 方案三：导演审片批注与返修清单 ====================

    suspend fun getShotReviewNotesForEpisode(episodeId: String): List<ShotReviewNote> =
        if (episodeId.isBlank()) emptyList() else shotReviewNoteStore.getNotesForEpisode(episodeId)

    suspend fun getShotReviewNotesForProject(projectId: String): List<ShotReviewNote> =
        if (projectId.isBlank()) emptyList() else shotReviewNoteStore.getNotesForProject(projectId)

    suspend fun getUnresolvedReviewShotIds(episodeId: String): Set<String> =
        if (episodeId.isBlank()) emptySet() else shotReviewNoteStore.getUnresolvedShotIds(episodeId)

    suspend fun addShotReviewNote(
        projectId: String,
        episodeId: String,
        shotId: String,
        tag: ReviewIssueTag,
        comment: String,
        timestampMs: Long = -1L
    ): ShotReviewNote = shotReviewNoteStore.addNote(
        projectId = projectId,
        episodeId = episodeId,
        shotId = shotId,
        tag = tag,
        comment = comment,
        timestampMs = timestampMs
    )

    suspend fun toggleShotReviewNoteResolved(noteId: String, resolved: Boolean): ShotReviewNote? =
        if (noteId.isBlank()) null else shotReviewNoteStore.toggleResolved(noteId, resolved)

    suspend fun deleteShotReviewNote(noteId: String): Boolean =
        if (noteId.isBlank()) false else shotReviewNoteStore.deleteNote(noteId)

    // ==================== Wave-2 方案四：角色三视图 / 多角度设定表 ====================

    suspend fun generateCharacterTurnaroundSheet(
        projectId: String,
        characterId: String
    ): Result<File> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        require(characterId.isNotBlank()) { "角色 ID 不能为空" }
        val svc = imageService ?: error("文生图服务未初始化")
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val character = dao.getCharacters(projectId)
            .firstOrNull { it.id == characterId }
            ?.toDomain()
            ?: dao.getCharacter(characterId)?.toDomain()
            ?: error("未找到角色")
        val imgCfg = resolveImageConfigForProject(projectId)
        val estImageCost = estimateImageCallCostCny(imgCfg)
        if (estImageCost > 0.0) {
            assertWithinBudget(
                projectId = projectId,
                estimatedNextCostCny = estImageCost,
                stageLabel = "角色三视图生图(${imgCfg.providerType.displayName})"
            )
        }
        val glossary = getProjectGlossary(projectId)
        val styleControls = getProjectStyleControls(projectId)
        val effectiveStyle = buildEffectiveVisualStyle(project.visualStyle, styleControls)
        val targetFile = withContext(Dispatchers.IO) {
            if (!characterTurnaroundsDir.exists()) characterTurnaroundsDir.mkdirs()
            turnaroundFileFor(character.id)
        }
        val turnaroundFile = svc.generateCharacterTurnaroundSheet(
            config = imgCfg,
            character = character,
            projectStyle = effectiveStyle,
            outputFile = targetFile,
            storyBibleNotes = project.storyBibleNotes,
            customNegativePrompt = glossary.customNegativePrompt,
            seed = styleControls.globalSeed
        ).getOrThrow()
        if (estImageCost > 0.0) {
            actualCostLedger.append(
                ActualCostLedgerEntry(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    shotId = character.id,
                    providerId = imgCfg.providerType.id,
                    providerName = imgCfg.providerType.displayName,
                    modelName = imgCfg.modelName,
                    action = "IMAGE_TURNAROUND",
                    durationSeconds = 0,
                    amountCny = estImageCost,
                    outcome = "SUCCEEDED",
                    costBasis = "provider_rate_estimate",
                    stage = "IMAGE",
                    projectId = projectId,
                    episodeId = "",
                    quantity = 1.0,
                    unit = "image"
                )
            )
        }
        turnaroundFile
    }

    fun getCharacterTurnaroundFile(characterId: String): File? {
        if (characterId.isBlank()) return null
        val file = turnaroundFileFor(characterId)
        return file.takeIf { it.exists() && it.isFile && it.length() > 0L }
    }

    suspend fun getTurnaroundCharacterIds(projectId: String): Set<String> {
        if (projectId.isBlank()) return emptySet()
        val characters = dao.getCharacters(projectId)
        return withContext(Dispatchers.IO) {
            characters.mapNotNull { char ->
                val file = turnaroundFileFor(char.id)
                char.id.takeIf { file.exists() && file.isFile && file.length() > 0L }
            }.toSet()
        }
    }

    private fun turnaroundFileFor(characterId: String): File {
        val safeCharId = characterId.trim()
            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .ifBlank { "character" }
        return File(characterTurnaroundsDir, "$safeCharId.png")
    }

    private suspend fun deleteCharacterTurnaroundFileQuietly(characterId: String) {
        if (characterId.isBlank()) return
        withContext(Dispatchers.IO) {
            try {
                val file = turnaroundFileFor(characterId)
                if (file.exists() && file.isFile) {
                    file.delete()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    // ==================== Wave-2 方案六：章节分镜版本快照与一键回滚 ====================

    suspend fun saveEpisodeSnapshot(
        projectId: String,
        episodeId: String,
        label: String
    ): Result<EpisodeSnapshot> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        val shots = dao.getEpisodeShots(episodeId)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        episodeSnapshotStore.saveSnapshot(
            projectId = projectId,
            episodeId = episodeId,
            label = label,
            shots = shots
        )
    }

    suspend fun listEpisodeSnapshots(episodeId: String): List<EpisodeSnapshot> =
        if (episodeId.isBlank()) emptyList() else episodeSnapshotStore.listSnapshots(episodeId)

    suspend fun restoreEpisodeSnapshot(
        episodeId: String,
        snapshotId: String
    ): Result<List<StoryboardShot>> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        require(snapshotId.isNotBlank()) { "快照 ID 不能为空" }
        val restoredShots = episodeSnapshotStore.restoreShots(episodeId, snapshotId)
            ?: error("未找到指定的分镜快照")
        val currentShots = dao.getEpisodeShots(episodeId)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        if (currentShots.isNotEmpty()) {
            val resolvedProjectId = currentShots.first().projectId
                .ifBlank { dao.getEpisode(episodeId)?.projectId.orEmpty() }
            try {
                episodeSnapshotStore.saveSnapshot(
                    projectId = resolvedProjectId,
                    episodeId = episodeId,
                    label = "回滚前自动备份",
                    shots = currentShots
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        val now = System.currentTimeMillis()
        val normalized = withContext(Dispatchers.IO) {
            restoredShots
                .sortedBy { it.shotIndex }
                .mapIndexed { idx, shot ->
                    val validLocalVideo = validateExistingMediaPath(shot.localVideoPath)
                    val validLipSynced = validateExistingMediaPath(shot.lipSyncedVideoPath)
                    val validKeyframe = validateExistingMediaPath(shot.keyframeLocalPath)
                    val validAudio = validateExistingMediaPath(shot.localAudioPath)
                    val missingVideo = validLocalVideo.isBlank() && validLipSynced.isBlank()
                    val nextStatus = if (shot.status == ShotStatus.COMPLETED && missingVideo) {
                        ShotStatus.DRAFT
                    } else {
                        shot.status
                    }
                    val nextProgress = if (shot.status == ShotStatus.COMPLETED && missingVideo) {
                        0
                    } else {
                        shot.progressPercent
                    }
                    shot.copy(
                        episodeId = episodeId,
                        shotIndex = idx + 1,
                        localVideoPath = validLocalVideo,
                        lipSyncedVideoPath = validLipSynced,
                        keyframeLocalPath = validKeyframe,
                        localAudioPath = validAudio,
                        audioDurationMs = if (validAudio.isBlank()) 0L else shot.audioDurationMs,
                        status = nextStatus,
                        progressPercent = nextProgress,
                        updatedAt = now
                    )
                }
        }
        runInRoomTransaction {
            dao.deleteShotsByEpisode(episodeId)
            if (normalized.isNotEmpty()) {
                dao.upsertShots(normalized.map { it.toEntity() })
            }
        }
        normalized
    }

    private fun validateExistingMediaPath(rawPath: String): String {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return ""
        val file = File(trimmed)
        return if (file.exists() && file.isFile && file.length() > 0L) trimmed else ""
    }

    private fun estimateRequiredExportBytes(
        inputFiles: Collection<File>,
        multiplier: Double = 1.5,
        minBytes: Long = 32L * 1024L * 1024L
    ): Long {
        val totalInputBytes = inputFiles.fold(0L) { acc, file ->
            val len = if (file.exists() && file.isFile) file.length().coerceAtLeast(0L) else 0L
            if (Long.MAX_VALUE - acc < len) Long.MAX_VALUE else acc + len
        }
        val scaled = (totalInputBytes.toDouble() * multiplier.coerceAtLeast(1.0)).toLong().coerceAtLeast(0L)
        return maxOf(scaled, minBytes)
    }

    private suspend fun runInRoomTransaction(block: suspend () -> Unit) {
        val db = resolveRoomDatabase()
        if (db != null) {
            db.withTransaction { block() }
        } else {
            block()
        }
    }

    private fun resolveRoomDatabase(): RoomDatabase? {
        val appDb = (appContext?.applicationContext as? HuangguoApp)?.let { app ->
            runCatching { app.database }.getOrNull()
        }
        if (appDb != null) return appDb
        return runCatching {
            val field = dao.javaClass.getDeclaredField("__db")
            field.isAccessible = true
            field.get(dao) as? RoomDatabase
        }.getOrNull()
    }

    suspend fun deleteEpisodeSnapshot(episodeId: String, snapshotId: String): Boolean =
        if (episodeId.isBlank() || snapshotId.isBlank()) false
        else episodeSnapshotStore.deleteSnapshot(episodeId, snapshotId)

    // ==================== Wave-2 方案七：跨集 / 全书分镜提示词批量查找替换 ====================

    suspend fun previewBatchReplaceShots(
        projectId: String,
        episodeId: String?,
        findText: String,
        replaceText: String,
        scope: BatchReplaceFieldScope = BatchReplaceFieldScope.ALL,
        ignoreCase: Boolean = false
    ): BatchReplacePreview {
        if (projectId.isBlank() || findText.isEmpty()) {
            return BatchReplacePreview(
                matchedShotCount = 0,
                skippedLockedShotCount = 0,
                totalOccurrences = 0,
                samplePreviews = emptyList()
            )
        }
        val targetShots = loadShotsForBatchReplace(projectId, episodeId)
        val lockedShotIds = getLockedShotIds()
        return evaluateBatchReplace(
            shots = targetShots,
            lockedShotIds = lockedShotIds,
            findText = findText,
            replaceText = replaceText,
            scope = scope,
            ignoreCase = ignoreCase
        ).first
    }

    suspend fun applyBatchReplaceShots(
        projectId: String,
        episodeId: String?,
        findText: String,
        replaceText: String,
        scope: BatchReplaceFieldScope = BatchReplaceFieldScope.ALL,
        ignoreCase: Boolean = false
    ): Result<BatchReplacePreview> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        require(findText.isNotEmpty()) { "查找内容不能为空" }
        val targetShots = loadShotsForBatchReplace(projectId, episodeId)
        val lockedShotIds = getLockedShotIds()
        val (preview, modifiedShots) = evaluateBatchReplace(
            shots = targetShots,
            lockedShotIds = lockedShotIds,
            findText = findText,
            replaceText = replaceText,
            scope = scope,
            ignoreCase = ignoreCase
        )
        if (modifiedShots.isNotEmpty()) {
            val affectedEpisodeIds = modifiedShots.map { it.episodeId }.distinct()
            for (epId in affectedEpisodeIds) {
                val epShots = dao.getEpisodeShots(epId)
                    .map { it.toDomain() }
                    .sortedBy { it.shotIndex }
                if (epShots.isNotEmpty()) {
                    try {
                        episodeSnapshotStore.saveSnapshot(
                            projectId = projectId,
                            episodeId = epId,
                            label = "批量替换前自动备份: $findText",
                            shots = epShots
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
            }
            dao.upsertShots(modifiedShots.map { it.toEntity() })
        }
        preview
    }

    private suspend fun loadShotsForBatchReplace(
        projectId: String,
        episodeId: String?
    ): List<StoryboardShot> {
        val cleanEpId = episodeId?.trim().orEmpty()
        return if (cleanEpId.isNotEmpty()) {
            dao.getEpisodeShots(cleanEpId)
                .map { it.toDomain() }
                .sortedBy { it.shotIndex }
        } else {
            dao.getProjectShots(projectId)
                .map { it.toDomain() }
                .sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex })
        }
    }

    private fun evaluateBatchReplace(
        shots: List<StoryboardShot>,
        lockedShotIds: Set<String>,
        findText: String,
        replaceText: String,
        scope: BatchReplaceFieldScope,
        ignoreCase: Boolean
    ): Pair<BatchReplacePreview, List<StoryboardShot>> {
        var matchedShotCount = 0
        var skippedLockedShotCount = 0
        var totalOccurrences = 0
        val samplePreviews = mutableListOf<String>()
        val modifiedShots = mutableListOf<StoryboardShot>()
        val now = System.currentTimeMillis()

        val replaceVisual = scope == BatchReplaceFieldScope.VISUAL_PROMPT || scope == BatchReplaceFieldScope.ALL
        val replaceDialogue = scope == BatchReplaceFieldScope.DIALOGUE || scope == BatchReplaceFieldScope.ALL
        val replaceNarration = scope == BatchReplaceFieldScope.NARRATION || scope == BatchReplaceFieldScope.ALL

        for (shot in shots) {
            val visualHits = if (replaceVisual) countLiteralOccurrences(shot.visualPrompt, findText, ignoreCase) else 0
            val dialogueHits = if (replaceDialogue) countLiteralOccurrences(shot.dialogue, findText, ignoreCase) else 0
            val narrationHits = if (replaceNarration) countLiteralOccurrences(shot.narration, findText, ignoreCase) else 0
            val shotHits = visualHits + dialogueHits + narrationHits
            if (shotHits <= 0) continue

            if (shot.id in lockedShotIds) {
                skippedLockedShotCount++
                continue
            }

            matchedShotCount++
            totalOccurrences += shotHits

            val nextVisual = if (visualHits > 0) shot.visualPrompt.replace(findText, replaceText, ignoreCase = ignoreCase) else shot.visualPrompt
            val nextDialogue = if (dialogueHits > 0) shot.dialogue.replace(findText, replaceText, ignoreCase = ignoreCase) else shot.dialogue
            val nextNarration = if (narrationHits > 0) shot.narration.replace(findText, replaceText, ignoreCase = ignoreCase) else shot.narration

            if (samplePreviews.size < 5) {
                val sampleText = when {
                    visualHits > 0 -> "镜#${shot.shotIndex}[画面]: ${nextVisual.take(40)}"
                    dialogueHits > 0 -> "镜#${shot.shotIndex}[对白]: ${nextDialogue.take(40)}"
                    else -> "镜#${shot.shotIndex}[旁白]: ${nextNarration.take(40)}"
                }
                samplePreviews.add(sampleText)
            }

            modifiedShots.add(
                shot.copy(
                    visualPrompt = nextVisual,
                    dialogue = nextDialogue,
                    narration = nextNarration,
                    updatedAt = now
                )
            )
        }

        val preview = BatchReplacePreview(
            matchedShotCount = matchedShotCount,
            skippedLockedShotCount = skippedLockedShotCount,
            totalOccurrences = totalOccurrences,
            samplePreviews = samplePreviews
        )
        return preview to modifiedShots
    }

    private fun countLiteralOccurrences(
        source: String,
        target: String,
        ignoreCase: Boolean
    ): Int {
        if (source.isEmpty() || target.isEmpty()) return 0
        var count = 0
        var startIndex = 0
        while (startIndex <= source.length - target.length) {
            val found = source.indexOf(target, startIndex = startIndex, ignoreCase = ignoreCase)
            if (found < 0) break
            count++
            startIndex = found + target.length
        }
        return count
    }

    // ==================== Wave-2 方案八：全书风格情绪板与全局随机种子 ====================

    suspend fun getProjectStyleControls(projectId: String): ProjectStyleControls {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return ProjectStyleControls()
        return projectStyleControlsMutex.withLock {
            withContext(Dispatchers.IO) {
                readProjectStyleControlsMapLocked()[cleanId] ?: ProjectStyleControls()
            }
        }
    }

    suspend fun updateProjectStyleControls(
        projectId: String,
        moodboardLocalPath: String = "",
        moodboardUrl: String = "",
        globalSeed: Long? = null
    ): ProjectStyleControls {
        val cleanId = projectId.trim()
        val updated = ProjectStyleControls(
            moodboardLocalPath = moodboardLocalPath.trim(),
            moodboardUrl = moodboardUrl.trim(),
            globalSeed = globalSeed
        )
        if (cleanId.isEmpty()) return updated
        return projectStyleControlsMutex.withLock {
            withContext(Dispatchers.IO) {
                val map = readProjectStyleControlsMapLocked().toMutableMap()
                map[cleanId] = updated
                atomicWriteText(projectStyleControlsFile, repoJson.encodeToString(map))
                updated
            }
        }
    }

    private suspend fun deleteProjectStyleControls(projectId: String) {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return
        projectStyleControlsMutex.withLock {
            withContext(Dispatchers.IO) {
                val map = readProjectStyleControlsMapLocked().toMutableMap()
                if (map.remove(cleanId) != null) {
                    try {
                        atomicWriteText(projectStyleControlsFile, repoJson.encodeToString(map))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun readProjectStyleControlsMapLocked(): Map<String, ProjectStyleControls> {
        if (!projectStyleControlsFile.exists() || !projectStyleControlsFile.isFile) return emptyMap()
        return try {
            val raw = projectStyleControlsFile.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) emptyMap()
            else repoJson.decodeFromString<Map<String, ProjectStyleControls>>(raw)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun buildEffectiveVisualStyle(
        baseVisualStyle: String,
        controls: ProjectStyleControls
    ): String {
        val extras = mutableListOf<String>()
        if (controls.moodboardUrl.isNotBlank() || controls.moodboardLocalPath.isNotBlank()) {
            extras.add("全书风格情绪板视觉锁定（统一色彩影调与材质基调）")
        }
        if (controls.globalSeed != null) {
            extras.add("[Style Anchor Seed: ${controls.globalSeed}]")
        }
        if (extras.isEmpty()) return baseVisualStyle
        val suffix = extras.joinToString("，")
        val trimmedBase = baseVisualStyle.trim()
        return if (trimmedBase.isEmpty()) suffix else "$trimmedBase；$suffix"
    }

    private fun applyStyleControlsToProject(
        project: DramaProject,
        controls: ProjectStyleControls
    ): DramaProject {
        val effectiveStyle = buildEffectiveVisualStyle(project.visualStyle, controls)
        return if (effectiveStyle == project.visualStyle) project else project.copy(visualStyle = effectiveStyle)
    }

    // ==================== Wave-2 方案九：视频 API 熔断器与实时健康度路由 ====================

    fun getVideoProviderHealthStatuses(): List<ProviderHealthStatus> {
        val providerIds = VideoProviderType.entries
            .filter { it != VideoProviderType.LOCAL_DEMO }
            .map { it.id }
        return ProviderCircuitBreaker.shared.snapshotAllStatuses(providerIds)
    }

    fun resetVideoProviderCircuit(providerId: String? = null) {
        if (providerId.isNullOrBlank()) {
            ProviderCircuitBreaker.shared.resetAll()
        } else {
            ProviderCircuitBreaker.shared.reset(providerId)
        }
    }

    // ==================== Wave-2 方案十：角色独立语速控制 & 任意时间戳精准抽帧 ====================

    suspend fun getCharacterVoiceSpeedMap(): Map<String, Float> =
        characterVoiceSpeedsMutex.withLock {
            withContext(Dispatchers.IO) {
                readCharacterVoiceSpeedsMapLocked()
            }
        }

    suspend fun getCharacterVoiceSpeed(characterId: String): Float {
        val cleanId = characterId.trim()
        if (cleanId.isEmpty()) return 1.0f
        return characterVoiceSpeedsMutex.withLock {
            withContext(Dispatchers.IO) {
                (readCharacterVoiceSpeedsMapLocked()[cleanId] ?: 1.0f).coerceIn(0.75f, 1.35f)
            }
        }
    }

    suspend fun updateCharacterVoiceSpeed(characterId: String, speed: Float): Float {
        val clamped = speed.coerceIn(0.75f, 1.35f)
        val cleanId = characterId.trim()
        if (cleanId.isEmpty()) return clamped
        return characterVoiceSpeedsMutex.withLock {
            withContext(Dispatchers.IO) {
                val map = readCharacterVoiceSpeedsMapLocked().toMutableMap()
                map[cleanId] = clamped
                atomicWriteText(characterVoiceSpeedsFile, repoJson.encodeToString(map))
                clamped
            }
        }
    }

    private suspend fun deleteCharacterVoiceSpeed(characterId: String) {
        val cleanId = characterId.trim()
        if (cleanId.isEmpty()) return
        characterVoiceSpeedsMutex.withLock {
            withContext(Dispatchers.IO) {
                val map = readCharacterVoiceSpeedsMapLocked().toMutableMap()
                if (map.remove(cleanId) != null) {
                    try {
                        atomicWriteText(characterVoiceSpeedsFile, repoJson.encodeToString(map))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun readCharacterVoiceSpeedsMapLocked(): Map<String, Float> {
        if (!characterVoiceSpeedsFile.exists() || !characterVoiceSpeedsFile.isFile) return emptyMap()
        return try {
            val raw = characterVoiceSpeedsFile.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) emptyMap()
            else repoJson.decodeFromString<Map<String, Float>>(raw)
                .mapValues { (_, v) -> v.coerceIn(0.75f, 1.35f) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
    }

    suspend fun extractShotFrameAtMs(
        shotId: String,
        timestampMs: Long,
        setAsNextShotFirstFrame: Boolean = true
    ): Result<File> = runSuspendCatching {
        require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
        val videoPath = shot.localVideoPath.trim()
        require(videoPath.isNotBlank()) { "当前分镜尚未生成本地视频，无法精准抽帧" }
        val videoFile = File(videoPath)
        val videoValid = withContext(Dispatchers.IO) {
            videoFile.exists() && videoFile.isFile && videoFile.length() > 0L
        }
        require(videoValid) { "分镜视频文件不存在或为空：${videoFile.absolutePath}" }

        val safeTimestampMs = timestampMs.coerceAtLeast(0L)
        val frameFile = withContext(Dispatchers.IO) {
            if (!keyframesDir.exists()) keyframesDir.mkdirs()
            val outFile = File(
                keyframesDir,
                "frame_${sanitizeToken(shot.id, "shot")}_${safeTimestampMs}_${System.currentTimeMillis()}.png"
            )
            FrameExtractorHelper.extractFrameAtMs(
                videoFile = videoFile,
                timestampMs = safeTimestampMs,
                outputFile = outFile
            )
        }.getOrThrow()

        var publicUrl = ""
        val hostCfg = configStore.getImageHostConfig()
        val uploader = imageHostUploader
        if (isImageHostReady(hostCfg) && uploader != null) {
            publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, frameFile) }.getOrDefault("")
        }
        val resolvedFrameRef = publicUrl.ifBlank { frameFile.absolutePath }
        val now = System.currentTimeMillis()
        val latestShot = dao.getShot(shotId)?.toDomain() ?: shot
        dao.upsertShot(
            latestShot.copy(
                lastFrameUrl = resolvedFrameRef,
                updatedAt = now
            ).toEntity()
        )

        if (setAsNextShotFirstFrame) {
            val episodeShots = dao.getEpisodeShots(latestShot.episodeId)
                .map { it.toDomain() }
                .sortedBy { it.shotIndex }
            val nextShot = episodeShots.firstOrNull { it.shotIndex > latestShot.shotIndex }
            if (nextShot != null) {
                dao.upsertShot(
                    nextShot.copy(
                        firstFrameUrl = resolvedFrameRef,
                        keyframeLocalPath = frameFile.absolutePath,
                        updatedAt = now
                    ).toEntity()
                )
            }
        }
        frameFile
    }

    companion object {
        const val LIVE_ACTION_VISUAL_STYLE =
            "真人影视级写实，ARRI 35mm/85mm浅景深，真实皮肤纹理与自然毛孔，高对比戏剧光影，竖屏9:16微短剧构图"
        private const val MAX_SHOT_TAKE_HISTORY = 5
        private const val MAX_HTML_INLINE_IMAGE_BYTES = 2L * 1024L * 1024L
        private val DIALOGUE_SPEAKER_LINE_REGEX = Regex("""^\s*([^：:\n]{1,16})[：:]\s*(.+)$""")

        internal fun parseDialogueTurns(
            dialogue: String,
            characters: List<CharacterAsset>,
            shotCharacterIds: List<String>
        ): List<DialogueTurn> {
            val trimmedAll = dialogue.trim()
            if (trimmedAll.isEmpty()) return emptyList()

            val primarySpeaker = shotCharacterIds
                .firstNotNullOfOrNull { cid -> characters.firstOrNull { it.id == cid } }
                ?: characters.firstOrNull()

            val rawLines = dialogue.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (rawLines.isEmpty()) return emptyList()

            fun resolveSpeakerByName(rawName: String): CharacterAsset? {
                val target = rawName.trim()
                if (target.isEmpty()) return primarySpeaker
                return characters.firstOrNull { it.name.trim().equals(target, ignoreCase = true) }
                    ?: characters.firstOrNull {
                        val charName = it.name.trim()
                        charName.isNotEmpty() && (charName.contains(target, ignoreCase = true) || target.contains(charName, ignoreCase = true))
                    }
                    ?: primarySpeaker
            }

            fun matchSpeakerLine(line: String): Pair<String, String>? {
                val match = DIALOGUE_SPEAKER_LINE_REGEX.matchEntire(line) ?: return null
                val rawSpeaker = match.groupValues[1].trim()
                val spoken = match.groupValues[2].trim()
                if (rawSpeaker.isEmpty() || spoken.isEmpty()) return null
                // 避免把 `[pause:500ms]`、`【停顿:1s】` 等停顿标签误判为说话人前缀
                if (rawSpeaker.contains('[') || rawSpeaker.contains(']') ||
                    rawSpeaker.contains('【') || rawSpeaker.contains('】')
                ) {
                    return null
                }
                return rawSpeaker to spoken
            }

            val parsedLines = rawLines.map { line -> line to matchSpeakerLine(line) }
            val hasAnySpeakerPrefix = parsedLines.any { it.second != null }
            if (!hasAnySpeakerPrefix) {
                return listOf(
                    DialogueTurn(
                        speakerName = primarySpeaker?.name.orEmpty(),
                        speaker = primarySpeaker,
                        text = trimmedAll
                    )
                )
            }

            val turns = mutableListOf<DialogueTurn>()
            for ((rawLine, matched) in parsedLines) {
                if (matched != null) {
                    val (speakerName, spokenText) = matched
                    turns.add(
                        DialogueTurn(
                            speakerName = speakerName,
                            speaker = resolveSpeakerByName(speakerName),
                            text = spokenText
                        )
                    )
                } else if (turns.isNotEmpty()) {
                    val prev = turns.removeAt(turns.lastIndex)
                    turns.add(prev.copy(text = "${prev.text}\n$rawLine"))
                } else {
                    turns.add(
                        DialogueTurn(
                            speakerName = primarySpeaker?.name.orEmpty(),
                            speaker = primarySpeaker,
                            text = rawLine
                        )
                    )
                }
            }
            return turns
        }
    }
}
