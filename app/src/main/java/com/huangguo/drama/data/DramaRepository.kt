package com.huangguo.drama.data

import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.LanOnlyCleartextInterceptor
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.local.ShotTakeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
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
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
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
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
    private val mutex: Mutex = BudgetLedgerCoordinator.ledgerMutex,
    private val json: Json
) {
    suspend fun append(entry: ActualCostLedgerEntry) {
        appendWithStatus(entry)
    }

    /**
     * @return 账本是否成功落账。
     * 写入失败时调用方必须保留预算预留，不能把已发生的远端消费当作零费用放行。
     */
    suspend fun appendWithStatus(entry: ActualCostLedgerEntry): Boolean {
        return try {
            val writeAndBump: suspend () -> Unit = {
                withContext(Dispatchers.IO) {
                    ledgerFile.parentFile?.mkdirs()
                    val line = json.encodeToString(ActualCostLedgerEntry.serializer(), entry) + "\n"
                    FileOutputStream(ledgerFile, true).use { stream ->
                        stream.write(line.toByteArray(Charsets.UTF_8))
                        stream.fd.sync()
                    }
                }
                BudgetLedgerCoordinator.bumpLedgerVersion(ledgerFile)
            }
            if (mutex === BudgetLedgerCoordinator.ledgerMutex) {
                BudgetLedgerCoordinator.withLedgerLock(writeAndBump)
            } else {
                mutex.withLock { writeAndBump() }
            }
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // 账本写入失败不阻断主流程，但必须把失败状态告诉调用方
            false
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
    internal val episodeAssembler: EpisodeVideoAssembler,
    private val theaterCacheDir: File,
    internal val exportsDir: File,
    internal val imageService: ImageGenerationService? = null,
    internal val imageHostUploader: ImageHostUploader? = null,
    internal val cloudTtsService: CloudTtsService? = null,
    internal val lipSyncService: LipSyncService? = null,
    internal val mediaComposer: EpisodeMediaComposer? = null,
    internal val jianyingExporter: JianyingDraftExporter = JianyingDraftExporter(),
    internal val keyframesDir: File = File(exportsDir.parentFile ?: exportsDir, "keyframes"),
    internal val audioDir: File = File(exportsDir.parentFile ?: exportsDir, "audio"),
    private val httpSupport: HttpAdapterSupport = HttpAdapterSupport(
        OkHttpClient.Builder()
            .addInterceptor(LanOnlyCleartextInterceptor())
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    ),
    internal val appContext: Context? = null
) {
    internal val shotsDir: File = File(exportsDir.parentFile ?: exportsDir, "shots")
    internal val _readyVideoUris = MutableStateFlow<Set<String>>(emptySet())
    val readyVideoUris: StateFlow<Set<String>> = _readyVideoUris
    private val synthesisLocks = ConcurrentHashMap<String, Mutex>()
    private val theaterEpisodeLocks = ConcurrentHashMap<String, Mutex>()
    private val episodeShotMutationLocks = ConcurrentHashMap<String, Mutex>()
    private val seedMutex = Mutex()
    internal val lockedShotsFile: File = File(exportsDir.parentFile ?: exportsDir, "locked_shots.json")
    internal val lockedShotsMutex = Mutex()
    @Volatile
    private var cachedLockedShotIds: Set<String>? = null
    private val lockedShotsReadLock = Any()
    internal val shotTakesRootDir: File = File(exportsDir.parentFile ?: exportsDir, "shot_takes")
    internal val glossaryMutex = Mutex()
    internal val costLedgerMutex: Mutex = BudgetLedgerCoordinator.ledgerMutex
    private val lastActiveEpisodesFile: File = File(exportsDir.parentFile ?: exportsDir, "last_active_episodes.json")
    private val lastActiveEpisodesLock = Any()
    internal val sidecarRootDir: File = exportsDir.parentFile ?: exportsDir
    internal val projectModelRoutingStore = ProjectModelRoutingStore(sidecarRootDir)
    internal val episodeBgmDir: File = File(sidecarRootDir, "episode_bgm")
    internal val llmScriptGenerator: LlmScriptGenerator
        get() = scriptGenerator
    internal val imageGenerationService: ImageGenerationService?
        get() = imageService
    internal val shotReviewNoteStore = ShotReviewNoteStore(File(sidecarRootDir, "shot_review_notes.json"))
    internal val characterTurnaroundsDir: File = File(sidecarRootDir, "character_turnarounds")
    internal val episodeSnapshotStore = EpisodeSnapshotStore(File(sidecarRootDir, "episode_snapshots"))
    internal val continuityStateStore = ContinuityStateStore(
        File(appContext?.filesDir ?: sidecarRootDir, ContinuityStateStore.DEFAULT_SUBDIR)
    )
    internal val projectStyleControlsFile: File = File(sidecarRootDir, "project_style_controls.json")
    internal val projectStyleControlsMutex = Mutex()
    internal val characterVoiceSpeedsFile: File = File(sidecarRootDir, "character_voice_speeds.json")
    internal val characterVoiceSpeedsMutex = Mutex()
    internal val repoJson = Json {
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
        scriptGenerator.defaultBudgetGate = { est, label ->
            assertWithinBudget(
                projectId = "",
                estimatedNextCostCny = est,
                stageLabel = label
            )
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

    internal fun episodeShotMutationLock(episodeId: String): Mutex =
        episodeShotMutationLocks.computeIfAbsent(episodeId.trim()) { Mutex() }

    suspend fun replaceEpisodeShotsAtomically(
        episodeId: String,
        targetShots: List<StoryboardShot>
    ) {
        val cleanEpisodeId = episodeId.trim()
        if (cleanEpisodeId.isEmpty()) return
        episodeShotMutationLock(cleanEpisodeId).withLock {
            replaceEpisodeShotsAtomicallyLocked(cleanEpisodeId, targetShots)
        }
    }

    /**
     * 在已持有 [episodeShotMutationLock] 的前提下整体替换章节分镜。
     * 供“读取-合并-写回”必须在同一把锁内完成的调用方使用（例如 Markdown 导入）。
     */
    internal suspend fun replaceEpisodeShotsAtomicallyLocked(
        cleanEpisodeId: String,
        targetShots: List<StoryboardShot>
    ) {
        runInRoomTransaction {
            val existingShots = dao.getEpisodeShots(cleanEpisodeId)
            val normalizedTargets = targetShots.map { shot ->
                if (shot.episodeId == cleanEpisodeId) shot else shot.copy(episodeId = cleanEpisodeId)
            }
            val targetIds = normalizedTargets.map { it.id }.toSet()
            existingShots
                .filter { it.id !in targetIds }
                .forEach { obsolete -> dao.deleteShotCascade(obsolete.id) }
            if (normalizedTargets.isNotEmpty()) {
                dao.upsertShots(normalizedTargets.map { it.toEntity() })
            }
        }
    }

    fun findLatestProjectCoverFile(projectId: String, episodeNumber: Int? = null): File? =
        findLatestProjectCoverFileImpl(projectId, episodeNumber)

    fun findEpisodeSubtitleFiles(projectId: String, episodeId: String): List<File> =
        findEpisodeSubtitleFilesImpl(projectId, episodeId)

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

    suspend fun recoverOrphanedInFlightShots(): Int {
        val projectIds = buildSet {
            dao.observeProjects().first().forEach { add(it.id) }
            dao.getAllShotProjectRefs().forEach { add(it.projectId) }
        }
        if (projectIds.isEmpty()) return 0

        val now = System.currentTimeMillis()
        val recoveredShots = mutableListOf<StoryboardShotEntity>()
        for (projectId in projectIds) {
            val shots = dao.getProjectShots(projectId)
            for (shot in shots) {
                val status = runCatching { ShotStatus.valueOf(shot.statusName) }.getOrNull()
                val nextStatus = when (status) {
                    ShotStatus.SUBMITTING -> ShotStatus.DRAFT
                    ShotStatus.DOWNLOADING -> if (shot.remoteTaskId.isNotBlank()) {
                        ShotStatus.POLLING
                    } else {
                        ShotStatus.DRAFT
                    }
                    else -> null
                }
                if (nextStatus != null) {
                    recoveredShots += shot.copy(
                        statusName = nextStatus.name,
                        progressPercent = if (nextStatus == ShotStatus.DRAFT) 0 else shot.progressPercent,
                        updatedAt = now
                    )
                }
            }
        }
        if (recoveredShots.isNotEmpty()) {
            runInRoomTransaction {
                dao.upsertShots(recoveredShots)
            }
        }
        return recoveredShots.size
    }

    suspend fun initializeSeedAndMedia() {
        val episodes = seedMutex.withLock {
            withContext(Dispatchers.IO) {
                if (!theaterCacheDir.exists()) theaterCacheDir.mkdirs()
            }
            SeedDataFactory.seedIfEmpty(dao, theaterCacheDir.absolutePath)
            recoverOrphanedInFlightShots()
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

        // 其他项目仍在引用的媒体路径一律跳过删除：导入的备份/副本可能与本项目共享同一批本地文件，
        // 直接删除会让另一个项目变成“文件丢失”。必须在删除本项目数据之前收集。
        val pathsReferencedElsewhere = buildSet {
            dao.observeProjects().first()
                .map { it.id }
                .filter { it != projectId }
                .forEach { otherProjectId ->
                    dao.getProjectShots(otherProjectId).forEach { shot ->
                        listOf(
                            shot.localVideoPath,
                            shot.keyframeLocalPath,
                            shot.localAudioPath,
                            shot.lipSyncedVideoPath,
                            shot.firstFrameUrl,
                            shot.lastFrameUrl
                        ).filter { it.isNotBlank() }.forEach { add(it) }
                    }
                    dao.getProjectTakes(otherProjectId).forEach { take ->
                        if (take.localVideoPath.isNotBlank()) add(take.localVideoPath)
                    }
                    dao.getScenes(otherProjectId).forEach { scene ->
                        if (scene.localImagePath.isNotBlank()) add(scene.localImagePath)
                        if (scene.referenceImageUrl.isNotBlank()) add(scene.referenceImageUrl)
                    }
                    dao.getCharacters(otherProjectId).forEach { character ->
                        if (character.voiceReferencePath.isNotBlank()) add(character.voiceReferencePath)
                        if (character.referenceImageUrl.isNotBlank()) add(character.referenceImageUrl)
                    }
                    dao.getProjectEpisodes(otherProjectId).forEach { ep ->
                        if (ep.exportedVideoPath.isNotBlank()) add(ep.exportedVideoPath)
                    }
                }
        }
        val deletablePaths = pathsToDelete.filterNot { it in pathsReferencedElsewhere }.toSet()
        val sharedTakesDirs = projectShots.map { shotTakesDir(it.id) }
            .filter { takesDir ->
                pathsReferencedElsewhere.any { ref -> ref.startsWith(takesDir.absolutePath) }
            }
            .map { it.absolutePath }
            .toSet()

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

        val projectShotIds = projectShots.map { it.id }
        val sidecarRoots = buildList {
            add(sidecarRootDir)
            appContext?.filesDir?.let { add(it) }
        }.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

        val deletedPaths = withContext(Dispatchers.IO) {
            val removed = mutableSetOf<String>()
            sidecarRoots.forEach { rootDir ->
                val purgeReport = ProjectSidecarRegistry.purgeProjectSidecars(
                    baseDir = rootDir,
                    projectId = projectId,
                    shotIds = projectShotIds
                )
                purgeReport.deletedPaths.forEach { relPath ->
                    removed.add(File(rootDir, relPath).absolutePath)
                }
            }
            deletablePaths.forEach { path ->
                runCatching { File(path).delete() }
                removed.add(path)
            }
            projectShots.forEach { shot ->
                val takesDir = shotTakesDir(shot.id)
                // 其他项目仍引用该 takes 目录下的文件时不得整目录删除
                if (takesDir.exists() && takesDir.absolutePath !in sharedTakesDirs) {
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
        projectEpisodes.forEach { ep ->
            episodeShotMutationLocks.remove(ep.id)
            theaterEpisodeLocks.remove(ep.id)
            theaterEpisodeLocks.remove("te_user_${ep.id}")
        }
        publishedEpisodes.forEach { te ->
            theaterEpisodeLocks.remove(te.id)
            if (te.videoUri.isNotBlank()) {
                synthesisLocks.remove(te.videoUri)
            }
        }
        if (deletedPaths.isNotEmpty()) {
            deletedPaths.forEach { path -> synthesisLocks.remove(path) }
            _readyVideoUris.update { it - deletedPaths }
        }
    }

    suspend fun deleteEpisode(episodeId: String) {
        if (episodeId.isBlank()) return
        val episode = dao.getEpisode(episodeId) ?: return
        val episodeShots = dao.getEpisodeShots(episodeId)
        val episodeShotIds = episodeShots.mapTo(HashSet(episodeShots.size)) { it.id }
        val episodeTakes = if (episodeShotIds.isEmpty()) {
            emptyList()
        } else {
            dao.getProjectTakes(episode.projectId).filter { it.shotId in episodeShotIds }
        }
        val publishedTheaterEpId = "te_user_$episodeId"
        val publishedTheaterEp = dao.getTheaterEpisode(publishedTheaterEpId)

        deleteEpisodeWithPrefetched(
            episodeId = episodeId,
            projectId = episode.projectId,
            exportedVideoPath = episode.exportedVideoPath,
            episodeShots = episodeShots,
            episodeTakes = episodeTakes,
            publishedTheaterEpId = publishedTheaterEpId,
            publishedTheaterVideoUri = publishedTheaterEp?.videoUri
        )
    }

    private suspend fun deleteEpisodeWithPrefetched(
        episodeId: String,
        projectId: String,
        exportedVideoPath: String,
        episodeShots: List<StoryboardShotEntity>,
        episodeTakes: List<ShotTakeEntity>,
        publishedTheaterEpId: String,
        publishedTheaterVideoUri: String?
    ) {
        val pathsToDelete = buildSet {
            if (exportedVideoPath.isNotBlank()) add(exportedVideoPath)
            episodeShots.forEach { shot ->
                listOf(shot.localVideoPath, shot.keyframeLocalPath, shot.localAudioPath, shot.lipSyncedVideoPath)
                    .filter { it.isNotBlank() }
                    .forEach { add(it) }
            }
            episodeTakes.forEach { take ->
                if (take.localVideoPath.isNotBlank()) add(take.localVideoPath)
            }
            if (!publishedTheaterVideoUri.isNullOrBlank() && publishedTheaterVideoUri.startsWith("/")) {
                add(publishedTheaterVideoUri)
            }
        }

        dao.deleteEpisodeCascade(episodeId, publishedTheaterEpId)
        cleanupEpisodeBgmAssets(listOf(episodeId))
        shotReviewNoteStore.deleteNotesForEpisode(episodeId)
        episodeSnapshotStore.deleteSnapshotsForEpisode(episodeId)
        removeLockedShotIds(episodeShots.map { it.id }.toSet())
        removeLastActiveEpisodeIfMatches(projectId, episodeId)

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
        episodeShotMutationLocks.remove(episodeId)
        theaterEpisodeLocks.remove(episodeId)
        theaterEpisodeLocks.remove(publishedTheaterEpId)
        if (!publishedTheaterVideoUri.isNullOrBlank()) {
            synthesisLocks.remove(publishedTheaterVideoUri)
        }
        if (deletedPaths.isNotEmpty()) {
            deletedPaths.forEach { path -> synthesisLocks.remove(path) }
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
    ): Result<CharacterAsset> =
        bindCharacterVoiceReferenceImpl(projectId, characterId, localAudioFile)

    suspend fun bindCharacterReferenceImage(
        projectId: String,
        characterId: String,
        localImageFile: File
    ): Result<CharacterAsset> =
        bindCharacterReferenceImageImpl(projectId, characterId, localImageFile)

    suspend fun bindSceneReferenceImage(
        projectId: String,
        sceneId: String,
        localImageFile: File
    ): Result<SceneAsset> =
        bindSceneReferenceImageImpl(projectId, sceneId, localImageFile)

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

    /**
     * 编辑类提交（编辑弹窗、预设套用、Agent 改写）专用：按字段合并，不再整行覆盖。
     *
     * 提交对象通常是打开界面时的旧快照；整行 `upsert` 会把期间后台任务写入的
     * 媒体路径、任务状态与分镜顺序全部回退。这里：
     * - 创作字段（提示词、对白、时长、景别等）始终采用提交值；
     * - 生成状态与成片始终以数据库为准；数据库行未变化时接受弹窗中的首帧修改；
     * - 归属字段（章节、项目、序号）始终以数据库为准；分镜已不存在时不做任何写入。
     *
     * @return 合并后的分镜；分镜不存在时返回 `null`。
     */
    suspend fun saveShotEditableFields(shot: StoryboardShot): StoryboardShot? = runInRoomTransaction {
        val current = dao.getShot(shot.id)?.toDomain() ?: return@runInRoomTransaction null
        val sameVersion = current.updatedAt == shot.updatedAt
        val canChangeProvider = sameVersion && current.status in setOf(ShotStatus.DRAFT, ShotStatus.COMPLETED, ShotStatus.FAILED)
        val merged = current.copy(
            scale = shot.scale,
            cameraMovement = shot.cameraMovement,
            characterIds = shot.characterIds,
            visualPrompt = shot.visualPrompt,
            dialogue = shot.dialogue,
            narration = shot.narration,
            emotionMood = shot.emotionMood,
            durationSeconds = shot.durationSeconds,
            sceneId = shot.sceneId,
            providerId = if (canChangeProvider) shot.providerId else current.providerId,
            firstFrameUrl = if (sameVersion) shot.firstFrameUrl else current.firstFrameUrl,
            keyframeLocalPath = if (sameVersion) shot.keyframeLocalPath else current.keyframeLocalPath,
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(merged.toEntity())
        merged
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

    suspend fun splitEpisodeInHalf(episodeId: String): Result<Pair<Episode, Episode>> =
        splitEpisodeInHalfImpl(episodeId)

    suspend fun mergeEpisodeWithNext(episodeId: String): Result<Episode> =
        mergeEpisodeWithNextImpl(episodeId)

    suspend fun mergeCharacters(
        projectId: String,
        sourceCharacterId: String,
        targetCharacterId: String
    ): Result<CharacterAsset> =
        mergeCharactersImpl(projectId, sourceCharacterId, targetCharacterId)

    suspend fun autoAssignCharacterVoices(projectId: String): Result<Int> =
        autoAssignCharacterVoicesImpl(projectId)

    private fun readLockedShotIdsFromDisk(): Set<String> {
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

    fun getLockedShotIds(): Set<String> {
        cachedLockedShotIds?.let { return it }
        return synchronized(lockedShotsReadLock) {
            cachedLockedShotIds ?: readLockedShotIdsFromDisk().also { loaded ->
                cachedLockedShotIds = loaded
            }
        }
    }

    fun isShotLocked(shotId: String): Boolean {
        val cleanId = shotId.trim()
        if (cleanId.isEmpty()) return false
        return cleanId in getLockedShotIds()
    }

    internal fun persistLockedShotIds(ids: Set<String>) {
        val snapshot = ids.toSet()
        atomicWriteText(lockedShotsFile, repoJson.encodeToString(snapshot.sorted()))
        synchronized(lockedShotsReadLock) { cachedLockedShotIds = snapshot }
    }

    suspend fun toggleShotLocked(shotId: String): Boolean {
        val cleanId = shotId.trim()
        require(cleanId.isNotEmpty()) { "分镜 ID 不能为空" }
        return lockedShotsMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = synchronized(lockedShotsReadLock) {
                    (cachedLockedShotIds ?: readLockedShotIdsFromDisk()).toMutableSet()
                }
                val nowLocked = if (cleanId in current) {
                    current.remove(cleanId)
                    false
                } else {
                    current.add(cleanId)
                    true
                }
                persistLockedShotIds(current)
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
        val cleanEpisodeId = episodeId.trim()
        require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }
        var insertedShot: StoryboardShot? = null
        episodeShotMutationLock(cleanEpisodeId).withLock {
            runInRoomTransaction {
                val episode = dao.getEpisode(cleanEpisodeId)?.toDomain() ?: error("剧集不存在")
                val project = dao.getProject(episode.projectId)?.toDomain()
                val existingShots = dao.getEpisodeShots(cleanEpisodeId)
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
                insertedShot = renumbered.first { it.id == newShotId }
            }
        }
        checkNotNull(insertedShot) { "分镜插入失败" }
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
        val cleanEpisodeId = episodeId.trim()
        if (cleanEpisodeId.isEmpty() || shotId.isBlank()) return false
        var reordered = false
        episodeShotMutationLock(cleanEpisodeId).withLock {
            runInRoomTransaction {
                val shots = dao.getEpisodeShots(cleanEpisodeId).sortedBy { it.shotIndex }
                val idx = shots.indexOfFirst { it.id == shotId }
                if (idx < 0) return@runInRoomTransaction
                val targetIdx = if (moveUp) idx - 1 else idx + 1
                if (targetIdx !in shots.indices) return@runInRoomTransaction
                val current = shots[idx]
                val target = shots[targetIdx]
                val now = System.currentTimeMillis()
                val updatedCurrent = current.copy(shotIndex = target.shotIndex, updatedAt = now)
                val updatedTarget = target.copy(shotIndex = current.shotIndex, updatedAt = now)
                dao.upsertShots(listOf(updatedCurrent, updatedTarget))
                reordered = true
            }
        }
        return reordered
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

    internal fun isLipSyncTake(take: ShotTake, currentShot: StoryboardShot): Boolean {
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
    ): ScriptGenerationOutput =
        generateScriptAndStoryboardImpl(projectId, premise, episodeCount, shotsPerEpisode)

    suspend fun generateNextEpisode(projectId: String): Result<Episode> = generateNextEpisodeImpl(projectId)

    suspend fun importNovelAndSplitEpisodes(
        projectId: String,
        novelText: String,
        targetEpisodeCount: Int = 3
    ): Result<List<Episode>> =
        importNovelAndSplitEpisodesImpl(projectId, novelText, targetEpisodeCount)

    suspend fun importNovelBook(
        projectId: String,
        book: ParsedNovelBook
    ): Result<List<Episode>> =
        importNovelBookImpl(projectId, book)

    suspend fun importNovelFile(
        projectId: String,
        file: File
    ): Result<ParsedNovelBook> =
        importNovelFileImpl(projectId, file)

    suspend fun adaptImportedChapterFaithfully(
        episodeId: String,
        targetShotCount: Int = 0
    ): Result<List<StoryboardShot>> =
        adaptImportedChapterFaithfullyImpl(episodeId, targetShotCount)

    suspend fun batchAdaptChaptersFaithfully(
        projectId: String,
        episodeIds: List<String> = emptyList(),
        targetShotCount: Int = 0,
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
    ): Result<Int> =
        batchAdaptChaptersFaithfullyImpl(projectId, episodeIds, targetShotCount, onProgress)

    suspend fun extractStoryBibleFromNovel(projectId: String): Result<Pair<Int, Int>> =
        extractStoryBibleFromNovelImpl(projectId)

    internal fun buildStratifiedNovelSample(
        episodes: List<Episode>,
        fallbackLogline: String,
        maxChars: Int = 12_000
    ): String =
        buildStratifiedNovelSampleImpl(episodes, fallbackLogline, maxChars)

    suspend fun generateCharacterPortrait(characterId: String): Result<CharacterAsset> =
        generateCharacterPortraitImpl(characterId)

    suspend fun generateSceneConceptArt(sceneId: String): Result<SceneAsset> =
        generateSceneConceptArtImpl(sceneId)

    suspend fun generateAllProjectCharacterPortraitsAndScenes(
        projectId: String,
        onProgress: (String) -> Unit = {}
    ): Result<Pair<Int, Int>> =
        generateAllProjectCharacterPortraitsAndScenesImpl(projectId, onProgress)

    suspend fun batchGenerateProjectVisualAssets(
        projectId: String,
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
    ): Result<Pair<Int, Int>> =
        batchGenerateProjectVisualAssetsImpl(projectId, onProgress)

    suspend fun auditionCharacterVoice(
        characterId: String,
        sampleLine: String = ""
    ): Result<File> =
        auditionCharacterVoiceImpl(characterId, sampleLine)

    suspend fun generateShotKeyframe(shotId: String): Result<StoryboardShot> =
        generateShotKeyframeImpl(shotId)

    suspend fun extractPreviousTailFrameToShot(shotId: String): Result<StoryboardShot> =
        extractPreviousTailFrameToShotImpl(shotId)

    suspend fun generateShotAudio(shotId: String): Result<StoryboardShot> = generateShotAudioImpl(shotId)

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

    suspend fun applyLipSyncToShot(shotId: String, audioPublicUrl: String = ""): Result<StoryboardShot> =
        applyLipSyncToShotImpl(shotId, audioPublicUrl)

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
    ): ProductionCostEstimate =
        estimateEpisodeProductionCostImpl(episodeId, enableAutoLipSync)

    suspend fun exportProjectBackupJson(
        projectId: String,
        outputDir: File? = null
    ): Result<ProjectBackupSummary> =
        exportProjectBackupJsonImpl(projectId, outputDir)

    suspend fun importProjectBackupJson(backupFile: File): Result<DramaProject> =
        importProjectBackupJsonImpl(backupFile)

    suspend fun estimateBookRemainingCost(
        projectId: String,
        targetShotsPerUnadaptedChapter: Int = 8
    ): ProductionCostEstimate =
        estimateBookRemainingCostImpl(projectId, targetShotsPerUnadaptedChapter)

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

    suspend fun duplicateProject(projectId: String): Result<DramaProject> = duplicateProjectImpl(projectId)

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
    ): Result<File> =
        exportPortableProjectArchiveImpl(projectId, outputZipFile)

    suspend fun importPortableProjectZip(zipFile: File): Result<DramaProject> =
        importPortableProjectArchive(zipFile)

    suspend fun importPortableProjectArchive(zipFile: File): Result<DramaProject> =
        importPortableProjectArchiveImpl(zipFile)

    suspend fun importAudioFirstChapter(
        projectId: String,
        title: String,
        audioFile: File?,
        subtitleText: String? = null,
        subtitleFormat: String? = null,
        targetShotMs: Long = AudioFirstChapterSplitter.DEFAULT_TARGET_SHOT_MS,
        enrichPromptsWithLlm: Boolean = false
    ): Result<Episode> =
        importAudioFirstChapterImpl(projectId, title, audioFile, subtitleText, subtitleFormat, targetShotMs, enrichPromptsWithLlm)

    suspend fun produceEpisodeAuto(
        episodeId: String,
        burnSubtitles: Boolean = true,
        bgmFile: File? = null,
        enableAutoLipSync: Boolean = false,
        onProgress: (AutoProductionProgress) -> Unit = {}
    ): Result<AutoProductionSummary> =
        produceEpisodeAutoImpl(episodeId, burnSubtitles, bgmFile, enableAutoLipSync, onProgress)

    suspend fun autoProduceAllEpisodes(
        projectId: String,
        burnSubtitles: Boolean = true,
        enableAutoLipSync: Boolean = false,
        maxBudgetCny: Double = 0.0,
        onProgress: (AutoProductionProgress) -> Unit = {}
    ): Result<MultiEpisodeProductionReport> =
        autoProduceAllEpisodesImpl(projectId, burnSubtitles, enableAutoLipSync, maxBudgetCny, onProgress)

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
    ): Pair<Int, Int> =
        generateAllShotsInEpisodeImpl(episodeId, enableTailFrameChaining)

    suspend fun retryFailedShotsInEpisode(episodeId: String): Result<Int> =
        retryFailedShotsInEpisodeImpl(episodeId)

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
    ): Result<String> =
        assembleEpisodeVideoImpl(episodeId, exportToGallery, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, filmColorGrade, includeChapterTitleCard, watermarkText, qualityPreset, reuseCachedIfUnchanged, onProgress)

    suspend fun inspectExportedEpisode(episodeId: String): Result<EpisodeQaReport> =
        runSuspendCatching {
            val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
            val exportedPath = episode.exportedVideoPath.trim()
            require(exportedPath.isNotBlank()) { "当前剧集尚未合成导出成片 MP4" }
            withContext(Dispatchers.IO) {
                VideoQualityInspector.inspectExportedEpisode(File(exportedPath))
            }
        }

    suspend fun generateEpisodeCoverPoster(episodeId: String): Result<File> =
        generateEpisodeCoverPosterImpl(episodeId)

    suspend fun exportJianyingDraft(episodeId: String, bgmFile: File? = null): Result<String> =
        exportJianyingDraftImpl(episodeId, bgmFile)

    suspend fun exportJianyingDraftZip(episodeId: String, bgmFile: File? = null): Result<File> =
        exportJianyingDraftZipImpl(episodeId, bgmFile)

    suspend fun exportEpisodeSrt(episodeId: String): Result<File> = exportEpisodeSrtImpl(episodeId)

    suspend fun mergeChaptersToLongFilm(
        projectId: String,
        episodeIds: List<String>,
        onProgress: (Int) -> Unit = {}
    ): Result<Pair<File, File>> =
        mergeChaptersToLongFilmImpl(projectId, episodeIds, onProgress)

    suspend fun buildLongFilmChapterTimestamps(
        projectId: String,
        episodeIds: List<String> = emptyList()
    ): Result<String> =
        buildLongFilmChapterTimestampsImpl(projectId, episodeIds)

    suspend fun exportStoryboardScriptMarkdown(
        projectId: String,
        episodeId: String? = null
    ): Result<File> =
        exportStoryboardScriptMarkdownImpl(projectId, episodeId)

    suspend fun exportLongFilmToGallery(
        videoPath: String,
        displayTitle: String
    ): Result<String> =
        exportLongFilmToGalleryImpl(videoPath, displayTitle)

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

    suspend fun cleanupCompletedEpisodeTempCache(projectId: String): Result<Long> =
        cleanupCompletedEpisodeTempCacheImpl(projectId)

    suspend fun inspectStorageUsage(): StorageUsageReport = inspectStorageUsageImpl()

    suspend fun cleanupOrphanedTempFiles(): Result<Long> = cleanupOrphanedTempFilesImpl()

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
    ): Result<DramaProject> =
        importNovelDocxAsProjectImpl(inputStream, defaultTitle, genre, aspectRatio, narratorVoiceId)

    suspend fun importNovelMarkdownAsProject(
        rawText: String,
        defaultTitle: String,
        genre: DramaGenre = DramaGenre.GOD_OF_WAR,
        aspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio,
        narratorVoiceId: String = "zh_male_narrator_warm"
    ): Result<DramaProject> =
        importNovelMarkdownAsProjectImpl(rawText, defaultTitle, genre, aspectRatio, narratorVoiceId)

    suspend fun exportEpisodeAudiobook(episodeId: String): Result<Pair<File, File>> =
        exportEpisodeAudiobookImpl(episodeId)

    suspend fun exportEpisodeWebVtt(episodeId: String): Result<File> = exportEpisodeWebVttImpl(episodeId)

    suspend fun importEditedSrtToEpisode(episodeId: String, srtContent: String): Result<Int> =
        importEditedSrtToEpisodeImpl(episodeId, srtContent)

    suspend fun exportStoryboardHtml(episodeId: String): Result<File> = exportStoryboardHtmlImpl(episodeId)

    suspend fun exportMultiChapterJianyingDraft(
        projectId: String,
        episodeIds: List<String>
    ): Result<File> =
        exportMultiChapterJianyingDraftImpl(projectId, episodeIds)

    suspend fun generateCustomLongFilmCover(
        projectId: String,
        customTitle: String,
        customSubtitle: String,
        badgeText: String
    ): Result<File> =
        generateCustomLongFilmCoverImpl(projectId, customTitle, customSubtitle, badgeText)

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

        val shotsByEpisodeId = dao.getProjectShots(projectId).groupBy { it.episodeId }
        val takesByShotId = dao.getProjectTakes(projectId).groupBy { it.shotId }
        val publishedById = dao.getTheaterEpisodesByDrama("user_drama_$projectId").associateBy { it.id }
        val shotIdsToCleanTakes = toDelete.flatMap { ep ->
            shotsByEpisodeId[ep.id].orEmpty().map { it.id }
        }
        for (ep in toDelete) {
            val epShots = shotsByEpisodeId[ep.id].orEmpty()
            val epTakes = epShots.flatMap { shot -> takesByShotId[shot.id].orEmpty() }
            val publishedTheaterEpId = "te_user_${ep.id}"
            deleteEpisodeWithPrefetched(
                episodeId = ep.id,
                projectId = ep.projectId,
                exportedVideoPath = ep.exportedVideoPath,
                episodeShots = epShots,
                episodeTakes = epTakes,
                publishedTheaterEpId = publishedTheaterEpId,
                publishedTheaterVideoUri = publishedById[publishedTheaterEpId]?.videoUri
            )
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
    ): Result<SceneAsset> =
        deriveSceneVariantImpl(projectId, sceneId, variantLabel)

    suspend fun bindLocalShotVideo(
        shotId: String,
        localVideoFile: File
    ): Result<StoryboardShot> =
        bindLocalShotVideoImpl(shotId, localVideoFile)

    suspend fun applyPreviousShotLastFrameAsStartFrame(shotId: String): Result<StoryboardShot> =
        applyPreviousShotLastFrameAsStartFrameImpl(shotId)

    suspend fun buildCharacterAppearanceIndex(projectId: String): Map<String, Pair<List<Int>, Int>> =
        buildCharacterAppearanceIndexImpl(projectId)

    suspend fun findUnusedProjectAssets(projectId: String): UnusedProjectAssets =
        findUnusedProjectAssetsImpl(projectId)

    suspend fun cleanupUnusedProjectAssets(projectId: String): Result<Int> =
        cleanupUnusedProjectAssetsImpl(projectId)

    fun listShotTakes(shotId: String): List<ShotTakeRecord> = listShotTakesImpl(shotId)

    suspend fun restoreShotTake(shotId: String, takeFilePath: String): Result<StoryboardShot> =
        restoreShotTakeImpl(shotId, takeFilePath)

    fun getProjectGlossary(projectId: String): ProjectGlossaryConfig = getProjectGlossaryImpl(projectId)

    suspend fun saveProjectGlossary(projectId: String, config: ProjectGlossaryConfig) =
        saveProjectGlossaryImpl(projectId, config)

    suspend fun analyzeEpisodeNovelFidelity(episodeId: String): Result<NovelFidelityReport> =
        runSuspendCatching {
            require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
            val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
            val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
            val characters = dao.getCharacters(episode.projectId).map { it.toDomain() }
            NovelFidelityChecker.analyze(episode, shots, characters)
        }

    suspend fun inspectAudioVideoDurationSync(episodeId: String): List<AudioVideoSyncIssue> =
        inspectAudioVideoDurationSyncImpl(episodeId)

    suspend fun calibrateShotDurationsToAudio(episodeId: String): Result<Int> =
        calibrateShotDurationsToAudioImpl(episodeId)

    suspend fun previewCompiledShotPrompt(
        projectId: String,
        shotId: String
    ): Result<CompiledPromptPreview> =
        previewCompiledShotPromptImpl(projectId, shotId)

    internal suspend fun resolveContinuityDirectivesForShot(
        projectId: String,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset? = null
    ): String =
        resolveContinuityDirectivesForShotImpl(projectId, shot, characters, scene)

    internal fun primarySidecarStoreDir(): File = appContext?.filesDir ?: sidecarRootDir

    private suspend fun removeLockedShotIds(shotIds: Set<String>) {
        val cleanIds = shotIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (cleanIds.isEmpty()) return
        lockedShotsMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = synchronized(lockedShotsReadLock) {
                    (cachedLockedShotIds ?: readLockedShotIdsFromDisk()).toMutableSet()
                }
                if (current.removeAll(cleanIds)) {
                    persistLockedShotIds(current)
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
    ): Result<String> =
        buildPublishMetadataKitImpl(projectId, episodeIds)

    fun checkAvailableDiskSpaceBytes(): Long {
        val parentDir = exportsDir.parentFile
        val targetDir = when {
            exportsDir.exists() -> exportsDir
            parentDir != null && parentDir.exists() -> parentDir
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
        runSuspendCatching { configStore.getBackgroundWorkPolicy() }
            .getOrDefault(BackgroundWorkPolicy.SAFE_DEFAULT)

    suspend fun saveBackgroundWorkPolicy(policy: BackgroundWorkPolicy) {
        configStore.saveBackgroundWorkPolicy(policy)
    }

    // endregion

    // region 实际花费账本

    /** 读取账本原始条目；文件缺失或损坏行安全跳过。 */
    suspend fun readActualCostLedgerEntries(): List<ActualCostLedgerEntry> =
        readActualCostLedgerEntriesImpl()

    /** 聚合账本：总量 + 项目 / 章节 / 引擎维度 + 最近条目。 */
    suspend fun summarizeActualCostLedger(recentLimit: Int = 20): ActualCostLedgerSummary =
        summarizeActualCostLedgerImpl(recentLimit)

    /** 指定项目的实际累计花费（CNY），用于项目预算展示。 */
    suspend fun getProjectActualCostCny(projectId: String): Double = getProjectActualCostCnyImpl(projectId)

    /**
     * 成本治理硬熔断检查：当 [CostGovernanceConfig.hardStopEnabled] 开启时，
     * 实时核对 `actual_cost_ledger.jsonl` 中的本月累计花费与该项目累计花费，
     * 加上本次预计花费若超过预算上限则抛出 [BudgetExceededException]。
     */
    suspend fun assertWithinBudget(
        projectId: String,
        estimatedNextCostCny: Double,
        stageLabel: String
    ) =
        assertWithinBudgetImpl(projectId, estimatedNextCostCny, stageLabel)

    /** 导出账本 CSV 到 exports 目录。 */
    suspend fun exportActualCostLedgerCsv(): Result<File> = exportActualCostLedgerCsvImpl()

    /** 清空账本，返回被清除的条目数。 */
    suspend fun clearActualCostLedger(): Int = clearActualCostLedgerImpl()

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

    private fun readLastActiveEpisodesMap(): Map<String, String> {
        if (!lastActiveEpisodesFile.exists() || !lastActiveEpisodesFile.isFile) return emptyMap()
        return runCatching {
            val raw = lastActiveEpisodesFile.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) emptyMap() else repoJson.decodeFromString<Map<String, String>>(raw)
        }.getOrDefault(emptyMap())
    }

    internal fun stripNarrationPrefix(line: String): String? {
        val prefixes = listOf("【旁白】", "[旁白]", "（旁白）", "(旁白)", "旁白：", "旁白:")
        for (prefix in prefixes) {
            if (line.startsWith(prefix)) {
                return line.removePrefix(prefix).trim()
            }
        }
        return null
    }

    internal fun formatMediaTimestamp(ms: Long): String {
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

    internal fun sanitizeToken(raw: String, fallback: String): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { fallback }

    internal fun isImageHostReady(hostCfg: ImageHostConfig): Boolean =
        hostCfg.mode == ImageHostMode.LITTERBOX_FREE || hostCfg.uploadUrl.isNotBlank()

    internal fun resolveExistingLocalFile(path: String): File? {
        val trimmed = path.trim()
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return null
        }
        val normalized = trimmed.removePrefix("file://")
        return File(normalized).takeIf { it.exists() && it.isFile && it.length() > 0L }
    }

    internal fun resolveShotVideoFile(shot: StoryboardShot): File? {
        val lipFile = shot.lipSyncedVideoPath.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.exists() && it.length() > 0L }
        if (lipFile != null) return lipFile
        return shot.localVideoPath.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.exists() && it.length() > 0L }
    }

    internal fun isFileInsideDirectory(file: File, directory: File): Boolean {
        val canonicalFile = runCatching { file.canonicalFile }.getOrElse { file.absoluteFile }
        val canonicalDir = runCatching { directory.canonicalFile }.getOrElse { directory.absoluteFile }
        val dirPath = canonicalDir.path
        val prefix = if (dirPath.endsWith(File.separator)) dirPath else dirPath + File.separator
        return canonicalFile.path.startsWith(prefix)
    }

    internal fun atomicCopyFile(source: File, target: File): File {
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
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            }
            replaceFileAtomically(tmpFile, target)
            return target
        } catch (t: Throwable) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw t
        }
    }

    internal fun atomicWriteText(target: File, content: String): File {
        target.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        val tmpFile = File(target.parentFile ?: exportsDir, ".tmp_${System.nanoTime()}_${target.name}")
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            replaceFileAtomically(tmpFile, target)
            if (target.absolutePath == lockedShotsFile.absolutePath) {
                synchronized(lockedShotsReadLock) {
                    cachedLockedShotIds = null
                }
            }
            return target
        } catch (t: Throwable) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw t
        }
    }

    internal fun replaceFileAtomically(tmpFile: File, target: File) {
        try {
            Files.move(
                tmpFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
            return
        } catch (_: AtomicMoveNotSupportedException) {
            // Fall through to backup-rename with rollback
        } catch (_: UnsupportedOperationException) {
            // Fall through to backup-rename with rollback
        }

        val backupFile = File(target.parentFile ?: exportsDir, ".bak_${System.nanoTime()}_${target.name}")
        var movedTargetToBackup = false
        if (target.exists()) {
            try {
                Files.move(
                    target.toPath(),
                    backupFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: UnsupportedOperationException) {
                if (!target.renameTo(backupFile)) {
                    throw IOException("Failed to back up existing target file: ${target.absolutePath}")
                }
            }
            movedTargetToBackup = true
        }

        try {
            try {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: UnsupportedOperationException) {
                if (!tmpFile.renameTo(target)) {
                    throw IOException("Failed to move temp file into target: ${target.absolutePath}")
                }
            }
        } catch (t: Throwable) {
            if (movedTargetToBackup && backupFile.exists()) {
                runCatching {
                    Files.move(
                        backupFile.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }.onFailure {
                    runCatching { backupFile.renameTo(target) }
                }
            }
            throw t
        }

        if (movedTargetToBackup && backupFile.exists()) {
            runCatching { backupFile.delete() }
        }
    }

    internal inline fun <T> runSuspendCatching(block: () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    internal fun reorderPreferred(pool: List<String>, preferred: String): List<String> {
        if (preferred !in pool) return pool
        return listOf(preferred) + pool.filter { it != preferred }
    }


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
    ): Result<File> =
        generateCharacterTurnaroundSheetImpl(projectId, characterId)

    fun getCharacterTurnaroundFile(characterId: String): File? = getCharacterTurnaroundFileImpl(characterId)

    suspend fun getTurnaroundCharacterIds(projectId: String): Set<String> =
        getTurnaroundCharacterIdsImpl(projectId)

    // ==================== Wave-2 方案六：章节分镜版本快照与一键回滚 ====================

    suspend fun saveEpisodeSnapshot(
        projectId: String,
        episodeId: String,
        label: String
    ): Result<EpisodeSnapshot> =
        saveEpisodeSnapshotImpl(projectId, episodeId, label)

    suspend fun listEpisodeSnapshots(episodeId: String): List<EpisodeSnapshot> =
        if (episodeId.isBlank()) emptyList() else episodeSnapshotStore.listSnapshots(episodeId)

    suspend fun restoreEpisodeSnapshot(
        episodeId: String,
        snapshotId: String
    ): Result<List<StoryboardShot>> = episodeShotMutationLock(episodeId).withLock {
        lockedShotsMutex.withLock { restoreEpisodeSnapshotImpl(episodeId, snapshotId) }
    }

    internal fun validateExistingMediaPath(rawPath: String): String {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return ""
        val file = File(trimmed)
        return if (file.exists() && file.isFile && file.length() > 0L) trimmed else ""
    }

    internal suspend fun <T> runInRoomTransaction(block: suspend () -> T): T {
        val db = resolveRoomDatabase()
        return if (db != null) {
            db.withTransaction { block() }
        } else {
            block()
        }
    }

    internal suspend fun <T : Any> saveProducedMedia(
        file: File,
        missingMessage: String,
        write: suspend () -> T?
    ): T {
        val updated = runInRoomTransaction(write)
        if (updated != null) return updated
        withContext(Dispatchers.IO + NonCancellable) { file.delete() }
        error(missingMessage)
    }

    private fun resolveRoomDatabase(): RoomDatabase? {
        // 仓库可能使用独立的 Room 实例，事务必须与当前 DAO 使用同一连接池。
        val daoDatabase = runCatching {
            val field = dao.javaClass.getDeclaredField("__db")
            field.isAccessible = true
            field.get(dao) as? RoomDatabase
        }.getOrNull()
        return daoDatabase ?: (appContext?.applicationContext as? HuangguoApp)?.let { app ->
            runCatching { app.database }.getOrNull()
        }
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
    ): BatchReplacePreview =
        previewBatchReplaceShotsImpl(projectId, episodeId, findText, replaceText, scope, ignoreCase)

    suspend fun applyBatchReplaceShots(
        projectId: String,
        episodeId: String?,
        findText: String,
        replaceText: String,
        scope: BatchReplaceFieldScope = BatchReplaceFieldScope.ALL,
        ignoreCase: Boolean = false
    ): Result<BatchReplacePreview> =
        applyBatchReplaceShotsImpl(projectId, episodeId, findText, replaceText, scope, ignoreCase)

    // ==================== Wave-2 方案八：全书风格情绪板与全局随机种子 ====================

    suspend fun getProjectStyleControls(projectId: String): ProjectStyleControls =
        getProjectStyleControlsImpl(projectId)

    suspend fun updateProjectStyleControls(
        projectId: String,
        moodboardLocalPath: String = "",
        moodboardUrl: String = "",
        globalSeed: Long? = null
    ): ProjectStyleControls =
        updateProjectStyleControlsImpl(projectId, moodboardLocalPath, moodboardUrl, globalSeed)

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

    suspend fun getCharacterVoiceSpeedMap(): Map<String, Float> = getCharacterVoiceSpeedMapImpl()

    suspend fun getCharacterVoiceSpeed(characterId: String): Float = getCharacterVoiceSpeedImpl(characterId)

    suspend fun updateCharacterVoiceSpeed(characterId: String, speed: Float): Float =
        updateCharacterVoiceSpeedImpl(characterId, speed)

    suspend fun extractShotFrameAtMs(
        shotId: String,
        timestampMs: Long,
        setAsNextShotFirstFrame: Boolean = true
    ): Result<File> =
        extractShotFrameAtMsImpl(shotId, timestampMs, setAsNextShotFirstFrame)

    companion object {
        const val LIVE_ACTION_VISUAL_STYLE =
            "真人影视级写实，ARRI 35mm/85mm浅景深，真实皮肤纹理与自然毛孔，自然电影光影，宽银幕电影感构图"
        internal const val MAX_SHOT_TAKE_HISTORY = 5
        internal const val MAX_HTML_INLINE_IMAGE_BYTES = 2L * 1024L * 1024L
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

            fun isNarratorLabel(rawName: String): Boolean {
                val target = rawName.trim()
                return target == "旁白" || target == "画外音" || target.equals("Narrator", ignoreCase = true)
            }

            fun resolveSpeakerByName(rawName: String): CharacterAsset? {
                val target = rawName.trim()
                if (target.isEmpty()) return primarySpeaker
                if (isNarratorLabel(target)) return null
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
                val hasClausePunctuation = rawSpeaker.any { ch ->
                    ch == '，' || ch == ',' || ch == '。' || ch == '！' || ch == '？' ||
                        ch == '、' || ch == '；' || ch == ';' || ch == '“' || ch == '”' ||
                        ch == '「' || ch == '」' || ch == '"'
                }
                if (hasClausePunctuation) return null
                val isNarratorLabel = isNarratorLabel(rawSpeaker)
                val matchesKnownCharacter = characters.any { ch ->
                    val name = ch.name.trim()
                    name.isNotEmpty() && (
                        name.equals(rawSpeaker, ignoreCase = true) ||
                            name.contains(rawSpeaker, ignoreCase = true) ||
                            rawSpeaker.contains(name, ignoreCase = true)
                    )
                }
                if (!isNarratorLabel && !matchesKnownCharacter && rawSpeaker.length > 6) {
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
