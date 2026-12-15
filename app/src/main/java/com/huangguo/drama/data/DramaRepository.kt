package com.huangguo.drama.data

import com.huangguo.drama.lanOnlyCleartext
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicMotionBridge
import com.huangguo.drama.comic.ComicMotionConflict

import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.LanOnlyCleartextInterceptor
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.local.ShotSfxMixStore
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
import com.huangguo.drama.media.QaVerdict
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
    val unusedSceneIds: List<String>,
    internal val projectId: String = ""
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
        val operation = currentCoroutineContext()[OperationCosts]
        val batchId = currentCoroutineContext()[BatchCostLimit]?.operationId?.takeIf { it.isNotBlank() }
            ?: entry.batchOperationId
        val linked = entry.copy(
            operationId = operation?.id ?: entry.operationId,
            batchOperationId = batchId
        )
        return try {
            val writeAndBump: suspend () -> Unit = {
                withContext(Dispatchers.IO) {
                    ledgerFile.parentFile?.mkdirs()
                    val line = json.encodeToString(ActualCostLedgerEntry.serializer(), linked) + "\n"
                    FileOutputStream(ledgerFile, true).use { stream ->
                        stream.write(line.toByteArray(Charsets.UTF_8))
                        stream.fd.sync()
                    }
                }
                BudgetLedgerCoordinator.bumpLedgerVersion(ledgerFile)
                operation?.record(linked.amountCny)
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
            .lanOnlyCleartext()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    ),
    internal val appContext: Context? = null,
    private val roomDatabase: RoomDatabase? = null
) {
    internal val shotsDir: File = File(exportsDir.parentFile ?: exportsDir, "shots")
    internal val _readyVideoUris = MutableStateFlow<Set<String>>(emptySet())
    val readyVideoUris: StateFlow<Set<String>> = _readyVideoUris
    private val synthesisLocks = ConcurrentHashMap<String, Mutex>()
    private val theaterEpisodeLocks = ConcurrentHashMap<String, Mutex>()
    private val episodeShotMutationLocks = ConcurrentHashMap<String, Mutex>()
    val undoRedoManager = StoryboardUndoRedoManager()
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
    internal val continuityStateStore = ContinuityStateStore.shared(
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
        coordinator.archiveBeforeSubmit = { shot ->
            withContext(Dispatchers.IO) { archiveCurrentShotVideoIfNeeded(shot) }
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
        coordinator.isShotLocked = ::isShotLocked
        scriptGenerator.defaultBudgetGate = { est, label -> assertWithinBudget("", est, label) }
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

    val queueEpisodeTitles = dao.observeQueueEpisodeTitles().map { rows ->
        rows.associate { it.id to "第${it.episodeNumber}集 ${it.title}" }
    }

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

    internal fun isVideoGenerating(shotId: String): Boolean = coordinator.isGenerating(shotId)

    suspend fun comicDeletionProtectedPaths(): Set<String> = collectAllReferencedCanonicalPathsWave7(includeComics = false)

    suspend fun inspectComicMotionConflict(projectId: String, episodeId: String): ComicMotionConflict? =
        requireRoomTransaction {
            val episode = dao.getEpisode(episodeId)?.toDomain() ?: return@requireRoomTransaction null
            require(episode.projectId == projectId) { "分集不属于当前工程" }
            val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }
            val takes = shots.flatMap { shot -> dao.getShotTakes(shot.id).map { it.toDomain() } }
            ComicMotionConflict(episode, shots, takes)
        }

    /** Only a confirmed snapshot authorizes replacement. Number collisions always allocate another episode. */
    suspend fun importComicMotion(
        chapter: ComicChapter,
        overwrite: ComicMotionConflict? = null,
        allowStaleArtwork: Boolean = false,
        beforeCommit: suspend () -> Unit = {}
    ): Episode = withContext(Dispatchers.IO) {
        val projectId = chapter.projectId
        requireProductionAllowed(projectId)
        require(chapter.panels.isNotEmpty()) { "本话没有可转换的分格" }
        require(allowStaleArtwork || chapter.panels.none { it.needsRedraw }) {
            "存在已修改描述但尚未重绘的分格，请先重绘或明确确认沿用旧图后再转动态漫"
        }
        val store = ComicBookStore(primarySidecarStoreDir())
        fun verifySource() {
            val live = checkNotNull(store.loadChapter(projectId, chapter.id)) { "漫画已删除" }
            check(live.createdAtMs == chapter.createdAtMs && live.contentVersion == chapter.contentVersion &&
                live.panels == chapter.panels) { "漫画已修改，请重新确认" }
        }
        verifySource()
        val caller = currentCoroutineContext()
        val (episode, shots) = ComicMotionBridge.buildMotionEpisodeAndShots(chapter, projectId,
            chapter.chapterNumber, targetKeyframesDir = keyframesDir,
            allowStaleArtwork = allowStaleArtwork, checkActive = { caller.ensureActive() })
        var committed = false
        var snapshot: EpisodeSnapshot? = null
        try {
            val requestedId = overwrite?.episode?.id ?: episode.id
            episodeShotMutationLock(requestedId).withLock {
                beforeCommit()
                requireProductionAllowed(projectId)
                verifySource()
                caller.ensureActive()
                // Finish the transaction and set the ownership flag together, even on prompt cancellation.
                withContext(NonCancellable) {
                    val saved = requireRoomTransaction {
                        caller.ensureActive()
                        check(dao.getProject(projectId) != null) { "工程已删除" }
                        val target = if (overwrite == null) {
                            val id = if (dao.getEpisode(requestedId) == null) requestedId else "motion_${UUID.randomUUID()}"
                            val number = (dao.getProjectEpisodes(projectId).maxOfOrNull { it.episodeNumber } ?: 0) + 1
                            episode.copy(id = id, episodeNumber = number, title = "动态漫 · ${episode.title}")
                                .also { dao.insertImportedEpisodes(listOf(it.toEntity())) }
                        } else {
                            val live = inspectComicMotionConflict(projectId, requestedId)
                            check(live != null && live.episode == overwrite.episode && live.shots == overwrite.shots &&
                                live.takes.sortedBy { it.id } == overwrite.takes.sortedBy { it.id }) { "分集、分镜或拍摄记录已变更，请重新确认" }
                            live.shots.forEach { requireShotEditable(it) }
                            snapshot = episodeSnapshotStore.saveSnapshot(projectId, requestedId, "动态漫覆盖前",
                                live.shots, preserveHistory = true, takes = live.takes, deferRetention = true)
                            live.episode
                        }
                        val converted = shots.map { it.copy(id = UUID.randomUUID().toString(), episodeId = target.id) }
                        caller.ensureActive()
                        replaceEpisodeShotsAtomicallyLocked(target.id, converted, overwrite?.shots.orEmpty())
                        checkNotNull(dao.getEpisode(target.id)).toDomain()
                    }
                    committed = true
                    saved
                }
            }
        } finally {
            if (!committed) shots.map { it.keyframeLocalPath }.filter { it.isNotBlank() }.forEach { File(it).delete() }
            snapshot?.let { pending ->
                withContext(NonCancellable) {
                    // Keep the extra recovery copy if maintenance fails after Room committed.
                    runCatching { episodeSnapshotStore.finishDeferredSnapshot(pending, committed) }
                }
            }
        }
    }

    suspend fun replaceEpisodeShotsAtomically(
        episodeId: String,
        targetShots: List<StoryboardShot>,
        expectedShots: List<StoryboardShot>? = null,
        snapshotBeforeReplace: Boolean = false
    ) {
        val cleanEpisodeId = episodeId.trim()
        if (cleanEpisodeId.isEmpty()) return
        episodeShotMutationLock(cleanEpisodeId).withLock {
            if (snapshotBeforeReplace) {
                requireNotNull(expectedShots) { "覆盖前必须确认原分镜" }
                requireRoomTransaction {
                    val episode = checkNotNull(dao.getEpisode(cleanEpisodeId)) { "分集已删除" }
                    check(dao.getEpisodeShots(cleanEpisodeId).map { it.toDomain() } == expectedShots) { "分镜已变更" }
                    saveSnapshotWithTakes(episode.projectId, cleanEpisodeId, "替换分镜前", expectedShots)
                    replaceEpisodeShotsAtomicallyLocked(cleanEpisodeId, targetShots, expectedShots)
                }
            } else replaceEpisodeShotsAtomicallyLocked(cleanEpisodeId, targetShots, expectedShots)
        }
    }

    /**
     * 在已持有 [episodeShotMutationLock] 的前提下整体替换章节分镜。
     * 供“读取-合并-写回”必须在同一把锁内完成的调用方使用（例如 Markdown 导入）。
     */
    internal suspend fun replaceEpisodeShotsAtomicallyLocked(
        cleanEpisodeId: String,
        targetShots: List<StoryboardShot>,
        expectedShots: List<StoryboardShot>? = null
    ) {
        runInRoomTransaction {
            val existingShots = dao.getEpisodeShots(cleanEpisodeId)
            val episode = dao.getEpisode(cleanEpisodeId) ?: error("章节已删除")
            check(expectedShots == null || existingShots.map { it.toDomain() } == expectedShots) {
                "章节已变更，已取消替换，请刷新重试"
            }
            val originals = existingShots.associateBy { it.id }
            val normalizedTargets = targetShots.map { shot ->
                require(shot.projectId == episode.projectId && shot.id.isNotBlank() &&
                    (shot.id in originals || dao.getShot(shot.id) == null)) { "分镜归属冲突：${shot.id}" }
                if (shot.episodeId == cleanEpisodeId) shot else shot.copy(episodeId = cleanEpisodeId)
            }
            val targetIds = normalizedTargets.map { it.id }.toSet()
            require(targetIds.size == normalizedTargets.size) { "不能写入重复分镜 ID" }
            val removed = existingShots.filter { it.id !in targetIds }
            val changed = normalizedTargets.filter { originals[it.id]?.toDomain() != it }
            removed.forEach { requireShotEditable(it.toDomain()) }
            changed.forEach { shot ->
                originals[shot.id]?.let { requireShotEditable(it.toDomain()) }
                requireShotEditable(shot)
            }
            if (removed.isNotEmpty() || changed.isNotEmpty()) dao.invalidateEpisodeExport(cleanEpisodeId)
            removed.forEach { dao.deleteShotCascade(it.id) }
            if (changed.isNotEmpty()) dao.upsertShots(changed.map { it.toEntity() })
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
        val recoveredShots = mutableMapOf<StoryboardShotEntity, StoryboardShotEntity>()
        for (projectId in projectIds) {
            val shots = dao.getProjectShots(projectId)
            for (shot in shots) {
                val status = runCatching { ShotStatus.valueOf(shot.statusName) }.getOrNull()
                val nextStatus = when (status) {
                    ShotStatus.QUEUED, ShotStatus.SUBMITTING, ShotStatus.DOWNLOADING -> if (shot.remoteTaskId.isNotBlank()) {
                        ShotStatus.POLLING
                    } else {
                        ShotStatus.DRAFT
                    }
                    ShotStatus.POLLING -> if (shot.remoteTaskId.isBlank()) ShotStatus.DRAFT else null
                    else -> null
                }
                if (nextStatus != null) {
                    recoveredShots[shot] = shot.copy(
                        statusName = nextStatus.name,
                        progressPercent = if (nextStatus == ShotStatus.DRAFT) 0 else shot.progressPercent,
                        updatedAt = now
                    )
                }
            }
        }
        if (recoveredShots.isEmpty()) return 0
        return runInRoomTransaction {
            val stale = recoveredShots.mapNotNull { (original, recovered) ->
                recovered.takeIf { !coordinator.isGenerating(original.id) && dao.getShot(original.id) == original }
            }
            if (stale.isNotEmpty()) dao.upsertShots(stale)
            stale.size
        }
    }

    suspend fun initializeSeedAndMedia() {
        val episodes = seedMutex.withLock {
            recoverPortableImports()
            retryDeletionCleanup()
            try {
                recoverCharacterRewrites()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("CharacterVariants", "角色变体迁移尚未恢复，保留恢复记录", e)
            }
            try {
                val unresolved = BudgetLedgerCoordinator.withLedgerLock {
                    BudgetLedgerCoordinator.reconcile(costLedgerFile, readActualCostLedgerEntriesImpl(strict = true))
                }
                unresolved.forEach { pending ->
                    dao.insertTaskLog(TaskLogEntry(
                        id = "budget_reconcile_${pending.id}", timestamp = pending.createdAtMs,
                        providerName = pending.label, shotId = "", action = "BUDGET_RECONCILE", success = false,
                        message = "${pending.projectId} 请求费用待核实，仍预留 ¥${pending.amountCny}（${pending.id}）"
                    ).toEntity())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("BudgetLedger", "费用对账未完成，保留预算预留", e)
            }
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
                    !uri.startsWith("/") || File(uri).let { it.isFile && it.canRead() && it.length() >= 1024L }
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
        val alreadyReady = withContext(Dispatchers.IO) { file.isFile && file.canRead() && file.length() >= 1024L }
        if (alreadyReady) {
            _readyVideoUris.update { it + uri }
            return
        }
        // Published videos point at the user's actual export. Only bundled previews can be regenerated.
        if (ep.id.startsWith("te_user_") || ep.dramaId.startsWith("user_drama_") ||
            !withContext(Dispatchers.IO) { isFileInsideDirectory(file, theaterCacheDir) }) {
            _readyVideoUris.update { it - uri }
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
        runInRoomTransaction {
            val previous = dao.getProject(project.id) ?: return@runInRoomTransaction
            if (previous.narratorVoiceId.trim() != project.narratorVoiceId.trim()) {
                invalidateVoiceMedia(project.id, narratorChanged = true)
            }
            dao.upsertProject(project.copy(updatedAt = System.currentTimeMillis(),
                isPublishedToTheater = previous.isPublishedToTheater).toEntity())
            if (previous.title != project.title || previous.aspectRatio != project.aspectRatio) {
                dao.invalidateProjectExports(project.id)
            }
        }
    }

    suspend fun updateProjectProductionSettings(
        projectId: String,
        aspectRatio: String,
        narratorVoiceId: String,
        storyBibleNotes: String
    ) = runInRoomTransaction {
        val existing = dao.getProject(projectId)?.toDomain() ?: return@runInRoomTransaction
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
        if (resolvedNarratorVoiceId != existing.narratorVoiceId.trim()) invalidateVoiceMedia(projectId, narratorChanged = true)
        dao.upsertProject(updated.toEntity())
        if (resolvedAspectRatio != existing.aspectRatio) dao.invalidateProjectExports(projectId)
    }

    suspend fun applyLiveActionStylePreset(projectId: String): DramaProject? = runInRoomTransaction {
        if (dao.updateProjectVisualStyle(projectId, LIVE_ACTION_VISUAL_STYLE, System.currentTimeMillis()) != 1) {
            return@runInRoomTransaction null
        }
        dao.getProject(projectId)?.toDomain()
    }

    @Serializable
    private data class DeletionCleanup(
        val projectId: String,
        val episodes: List<String>,
        val shots: List<String>,
        val paths: Set<String>,
        val wholeProject: Boolean = false,
        val characters: List<String> = emptyList(),
        val theaterIds: List<String> = emptyList(),
        val priorArcs: com.huangguo.drama.data.local.ProjectArcConfig? = null,
        val priorContinuity: String? = null,
        val deletedNumbers: Set<Int> = emptySet()
    )

    private val deletionQueue get() = File(sidecarRootDir, "pending_deletions")
    private val cleanupMutex = Mutex()
    private val cleanupPending = MutableStateFlow(false)
    val pendingDeletionCleanup: StateFlow<Boolean> = cleanupPending

    // Write ahead of the Room commit. Recovery checks that the deletion actually committed
    // before touching any files (including after process death during the transaction).
    private suspend fun journalDeletion(task: DeletionCleanup): File = withContext(Dispatchers.IO) {
        atomicWriteText(File(deletionQueue, "${UUID.randomUUID()}.json"), repoJson.encodeToString(task))
    }

    // Chapter sidecars live outside Room. If Room rolls back after the sidecars were
    // shifted, replay their before-images only when the expected shift is still visible.
    private suspend fun prepareChapterDeletion(task: DeletionCleanup) {
        val id = task.projectId
        val numbers = dao.getEpisodeSummaries(id).filter { it.id in task.episodes }.mapTo(hashSetOf()) { it.episodeNumber }
        val entries = continuityStateStore.entriesForArchive(id)
        journalDeletion(task.copy(priorArcs = projectArcStore().getArcConfig(id),
            priorContinuity = ContinuityStateStore.encodePayloadJson(id, entries), deletedNumbers = numbers))
        syncArcsAfterDeletion(id, task.episodes)
    }

    private suspend fun rollbackChapterDeletion(task: DeletionCleanup) {
        val arcs = task.priorArcs ?: return
        if (task.episodes.any { dao.getEpisode(it)?.projectId != task.projectId }) return
        val shifted = arcs.arcs.map { arc -> arc.copy(episodeIds = arc.episodeIds - task.episodes.toSet()) }
        val store = projectArcStore()
        if (shifted != arcs.arcs && store.getArcConfig(task.projectId).arcs == shifted) store.saveArcConfig(arcs)
        val previous = ContinuityStateStore.parseArchiveEntries(requireNotNull(task.priorContinuity), task.projectId)
        val current = continuityStateStore.entriesForArchive(task.projectId).associateBy { it.id }
        val restore = previous.filter {
            val after = remapContinuity(it, deleted = task.deletedNumbers)
            after != it && current[it.id] == after
        }
        if (restore.isNotEmpty()) continuityStateStore.upsertEntriesBatch(restore)
    }

    private suspend fun deleteChaptersAtomically(block: suspend () -> Unit) {
        collectAllReferencedCanonicalPathsWave7()
        try {
            runInRoomTransaction(block)
        } catch (failure: Throwable) {
            retryDeletionCleanup()
            throw failure
        }
    }

    internal suspend fun retryDeletionCleanup() = withContext(NonCancellable + Dispatchers.IO) {
        cleanupMutex.withLock {
            val files = deletionQueue.listFiles { file -> file.extension == "json" && !file.name.startsWith(".") }
            var pending = files == null && deletionQueue.exists()
            for (file in files.orEmpty()) {
                try {
                    val task = repoJson.decodeFromString<DeletionCleanup>(file.readText())
                    val committed = runInRoomTransaction {
                        (!task.wholeProject || dao.getProject(task.projectId) == null) &&
                            task.episodes.none { dao.getEpisode(it) != null } && task.shots.none { dao.getShot(it) != null }
                    }
                    if (committed) finishDeletion(task) else rollbackChapterDeletion(task)
                    check(file.delete() || !file.exists())
                } catch (e: Exception) {
                    pending = true
                }
            }
            cleanupPending.value = pending
        }
    }

    private suspend fun finishDeletion(task: DeletionCleanup) {
        val projectId = task.projectId
        val comicStores = if (task.wholeProject) {
            listOf(sidecarRootDir, primarySidecarStoreDir()).distinctBy { it.canonicalPath }.map(::ComicBookStore)
        } else emptyList()
        comicStores.forEach { it.detachDeletedProject(projectId) }
        // A damaged surviving comic keeps this journal pending until its references can be verified.
        // Exclude the permanently deleted project's own bible/self-references so its exclusive media can be reclaimed.
        val retained = collectAllReferencedCanonicalPathsWave7(
            excludedProjectId = if (task.wholeProject) projectId else null
        )
        comicStores.forEach { it.purgeDeletedMedia(projectId, retained) }
        if (task.wholeProject) {
            listOf(sidecarRootDir, primarySidecarStoreDir()).distinctBy { it.canonicalPath }.forEach { root ->
                com.huangguo.drama.comic.ComicBibleStore(root).deleteBible(projectId)
            }
        }
        val removed = mutableSetOf<String>()
        fun remove(file: File) {
            if (file.canonicalPath in retained) return
            check(!file.exists() || file.delete()) { "清理失败：${file.name}" }
            removed.add(file.absolutePath)
        }
        task.paths.filter { File(it).isAbsolute }.forEach { remove(File(it)) }
        if (task.wholeProject) {
            sidecarRootDir.portableAssetDirectories().forEach { dir ->
                val owner = File(dir, PORTABLE_OWNER_FILE)
                if (!owner.isFile || owner.readText() != projectId) return@forEach
                // Includes extracted staging copies, replaced assets and snapshot-only media.
                val prefix = dir.canonicalPath + File.separator
                dir.walkBottomUp().onFail { _, error -> throw error }.forEach { file ->
                    if (file != dir && file != owner && file.canonicalPath.startsWith(prefix)) {
                        if (file.isFile) remove(file) else if (file.isDirectory) file.delete()
                    }
                }
                remove(owner)
                if (retained.none { it.startsWith(prefix) }) check(dir.delete() || !dir.exists())
            }
        }
        task.shots.forEach { id ->
            val dir = shotTakesDir(id)
            val prefix = dir.canonicalPath + File.separator
            if (dir.isDirectory && retained.none { it.startsWith(prefix) }) {
                check(dir.deleteRecursively())
                removed.add(dir.absolutePath)
            }
            runCatching { BudgetLedgerCoordinator.clearAcceptedVideoTask(costLedgerFile, id) }
        }
        _readyVideoUris.update { it - removed }
        removed.forEach { synthesisLocks.remove(it) }
        removeShotMixes(task.shots)
        removeLockedShotIds(task.shots.toSet())
        cleanupEpisodeBgmAssets(task.episodes, retained)
        task.episodes.forEach { id ->
            shotReviewNoteStore.deleteNotesForEpisode(id)
            episodeSnapshotStore.deleteSnapshotsForEpisode(id)
            check(filmPlanDir(id).deleteRecursively())
            removeLastActiveEpisodeIfMatches(projectId, id)
            episodeShotMutationLocks.remove(id)
            theaterEpisodeLocks.remove(id)
            theaterEpisodeLocks.remove("te_user_$id")
        }
        task.theaterIds.forEach { theaterEpisodeLocks.remove(it) }
        if (!task.wholeProject) {
            shotReviewNoteStore.deleteNotesForShots(task.shots.toSet())
            return
        }
        shotReviewNoteStore.deleteNotesForProject(projectId)
        episodeSnapshotStore.deleteSnapshotsForProject(projectId)
        deleteProjectStyleControls(projectId)
        // A storage failure must keep the deletion journal pending, not orphan paid drafts.
        listOfNotNull(primarySidecarStoreDir(), sidecarRootDir, appContext?.cacheDir)
            .distinctBy { it.canonicalPath }.forEach { root ->
                scriptGenerator.clearCheckpointsForProject(root, projectId)
            }
        task.characters.forEach { id ->
            remove(turnaroundFileFor(id))
            deleteCharacterVoiceSpeed(id)
        }
        removeLastActiveEpisodeForProject(projectId)
        glossaryMutex.withLock {
            remove(glossaryFile(projectId))
            remove(File(sidecarRootDir, "glossary_${sanitizeToken(projectId, "proj")}.json"))
        }
        listOfNotNull(sidecarRootDir, appContext?.filesDir).distinctBy { it.canonicalPath }.forEach { root ->
            val report = ProjectSidecarRegistry.purgeProjectSidecars(root, projectId, task.shots)
            check(!report.hasErrors) { report.errors.joinToString() }
        }
        continuityCandidateDirs().forEach { dir ->
            listOf(ContinuityStateStore.toSafeProjectId(projectId), sanitizeToken(projectId, "proj")).distinct().forEach {
                remove(File(dir, "continuity_$it.json"))
            }
        }
        exportsDir.listFiles()?.filter { it.isFile && it.name.startsWith("longfilm_${projectId}_") }?.forEach(::remove)
    }

    suspend fun deleteProject(projectId: String) = trashLock(projectId).withLock {
        deleteProjectUnderTrashLock(projectId)
    }

    internal suspend fun deleteProjectUnderTrashLock(projectId: String) {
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
            projectShots.forEach { addAll(it.toDomain().localMediaPaths()) }
            projectTakes.forEach { take ->
                if (take.localVideoPath.isNotBlank()) add(take.localVideoPath)
            }
            projectScenes.forEach { addAll(it.toDomain().localMediaPaths()) }
            projectCharacters.forEach { addAll(it.toDomain().localMediaPaths()) }
            projectEpisodes.forEach { ep ->
                if (ep.exportedVideoPath.isNotBlank()) add(ep.exportedVideoPath)
            }
            publishedEpisodes.forEach { te ->
                if (te.videoUri.startsWith("/")) add(te.videoUri)
            }
        }

        // Physical removal is journalled. Verify surviving references after commit, excluding self-references.
        collectAllReferencedCanonicalPathsWave7(includeComics = false, excludedProjectId = projectId)
        runInRoomTransaction {
            check(dao.getProjectEpisodes(projectId) == projectEpisodes && dao.getProjectShots(projectId) == projectShots &&
                dao.getProjectTakes(projectId) == projectTakes && dao.getCharacters(projectId) == projectCharacters &&
                dao.getScenes(projectId) == projectScenes) { "删除期间项目内容已变更，请重试" }
            projectShots.forEach { requireNoVideoWork(it.toDomain()) }
            journalDeletion(DeletionCleanup(projectId, projectEpisodes.map { it.id }, projectShots.map { it.id },
                pathsToDelete, true, projectCharacters.map { it.id }, publishedEpisodes.map { it.id }))
            dao.deleteProjectCascadeAll(projectId, linkedDramaIds)
        }
        projectEpisodes.forEach { undoRedoManager.clearEpisode(it.id) }
        assetPreviews.remove(projectId)
        retryDeletionCleanup()
    }

    private suspend fun renumberAfterDeletion(projectId: String) {
        dao.getEpisodeSummaries(projectId).forEachIndexed { index, item ->
            if (item.episodeNumber != index + 1) check(dao.renumberEpisode(projectId, item.id, index + 1) == 1)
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
            episodeShots.forEach { addAll(it.toDomain().localMediaPaths()) }
            episodeTakes.forEach { take ->
                if (take.localVideoPath.isNotBlank()) add(take.localVideoPath)
            }
            if (!publishedTheaterVideoUri.isNullOrBlank() && publishedTheaterVideoUri.startsWith("/")) {
                add(publishedTheaterVideoUri)
            }
        }

        deleteChaptersAtomically {
            check(dao.getEpisode(episodeId)?.projectId == projectId &&
                dao.getEpisode(episodeId)?.exportedVideoPath == exportedVideoPath &&
                dao.getProjectTakes(projectId).filter { take -> episodeShots.any { it.id == take.shotId } } == episodeTakes &&
                dao.getEpisodeShots(episodeId).sortedBy { it.shotIndex } == episodeShots.sortedBy { it.shotIndex }) { "删除期间章节已变更，请重试" }
            episodeShots.forEach { requireShotEditable(it.toDomain()) }
            prepareChapterDeletion(DeletionCleanup(projectId, listOf(episodeId), episodeShots.map { it.id }, pathsToDelete))
            dao.deleteEpisodeCascade(episodeId, publishedTheaterEpId)
            renumberAfterDeletion(projectId)
        }
        undoRedoManager.clearEpisode(episodeId)
        retryDeletionCleanup()
    }

    suspend fun saveCharacter(character: CharacterAsset) {
        runInRoomTransaction {
            val previous = dao.getCharacter(character.id)
            require(previous == null || previous.projectId == character.projectId) { "角色不属于当前项目" }
            if (previous != null && (previous.voiceId != character.voiceId || previous.voiceStyle != character.voiceStyle ||
                previous.voiceReferencePath != character.voiceReferencePath || previous.voiceReferenceUrl != character.voiceReferenceUrl ||
                previous.name != character.name)) {
                invalidateVoiceMedia(character.projectId, setOf(character.id), renamed = character.takeIf { previous.name != it.name })
            }
            dao.upsertCharacter(character.toEntity())
            if (previous != null && (previous.name != character.name || previous.accentColor != character.accentColor)) {
                dao.invalidateProjectExports(character.projectId)
            }
        }
    }

    suspend fun deleteCharacter(characterId: String) {
        if (characterId.isBlank()) return
        val projectId = dao.getCharacter(characterId)?.projectId ?: return
        val character = withCharacterRemoval(projectId, characterId, null) {
            val current = dao.getCharacter(characterId) ?: return@withCharacterRemoval null
            check(current.projectId == projectId) { "角色归属已变更" }
            rewriteCharacterBindings(current.projectId, characterId, null)
            invalidateVoiceMedia(projectId, setOf(characterId))
            dao.deleteCharacter(characterId)
            current.toDomain()
        } ?: return
        cleanupDeletedCharacter(character, collectAllReferencedCanonicalPathsWave7())
    }

    internal suspend fun cleanupDeletedCharacter(character: CharacterAsset, retained: Set<String>) {
        deleteCharacterVoiceSpeed(character.id)
        withContext(Dispatchers.IO) {
            val paths = setOf(character.voiceReferencePath, character.referenceImageUrl, turnaroundFileFor(character.id).absolutePath)
            paths.filter { it.startsWith("/") && canonicalOrAbsolute(it) !in retained }.forEach { path ->
                runCatching { File(path).delete() }
            }
        }
    }

    suspend fun updateCharacterOutfitState(
        projectId: String,
        characterId: String,
        outfitState: String
    ): CharacterAsset? = runInRoomTransaction {
        val character = dao.getCharacters(projectId)
            .firstOrNull { it.id == characterId }
            ?.toDomain()
            ?: return@runInRoomTransaction null
        val updated = character.copy(outfitState = outfitState.trim())
        dao.upsertCharacter(updated.toEntity())
        updated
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
        val scene = runInRoomTransaction {
            val current = dao.getScene(sceneId) ?: return@runInRoomTransaction null
            val affected = dao.getProjectShots(current.projectId).filter { it.sceneId == sceneId }
            val now = System.currentTimeMillis()
            if (affected.isNotEmpty()) dao.upsertShots(affected.map { entity ->
                val shot = entity.toDomain()
                requireShotEditable(shot)
                shot.copy(sceneId = "", updatedAt = now).invalidateChangedMedia(shot).toEntity()
            })
            affected.map { it.episodeId }.distinct().forEach { dao.invalidateEpisodeExport(it) }
            dao.deleteScene(sceneId)
            current
        } ?: return
        val localPath = scene.localImagePath
        if (localPath.isNotBlank() && canonicalOrAbsolute(localPath) !in collectAllReferencedCanonicalPathsWave7()) {
            withContext(Dispatchers.IO) {
                runCatching { File(localPath).delete() }
            }
        }
    }

    suspend fun saveShot(shot: StoryboardShot): Unit = runInRoomTransaction {
        requireProductionAllowed(shot.projectId)
        val current = dao.getShot(shot.id)?.toDomain()
        if (current != null) {
            require(current.projectId == shot.projectId && current.episodeId == shot.episodeId) { "分镜归属冲突" }
            requireShotEditable(current)
        } else {
            check(!isShotLocked(shot.id) && !isVideoGenerating(shot.id)) { "分镜已锁定或生成中" }
        }
        val updated = shot.copy(updatedAt = System.currentTimeMillis())
        val saved = if (current == null) updated else updated.invalidateChangedMedia(current)
        dao.upsertShot(saved.toEntity())
        if (saved != updated) dao.invalidateEpisodeExport(shot.episodeId)
    }

    /** Append a draft without ever turning an edit of a deleted row into a create. */
    suspend fun createStoryboardShot(draft: StoryboardShot): Result<StoryboardShot> = runSuspendCatching {
        requireProductionAllowed(draft.projectId)
        runInRoomTransaction {
            require(draft.id.isNotBlank() && draft.episodeId.isNotBlank() && draft.projectId.isNotBlank()) { "分镜归属不能为空" }
            val episode = dao.getEpisode(draft.episodeId) ?: error("章节已删除")
            require(episode.projectId == draft.projectId && dao.getProject(draft.projectId) != null) { "章节不属于当前项目" }
            check(dao.getShot(draft.id) == null) { "分镜已创建，请刷新后重试" }
            requireShotEditable(draft)
            val lastIndex = dao.getEpisodeShots(episode.id).maxOfOrNull { it.shotIndex } ?: 0
            val created = draft.copy(
                shotIndex = Math.addExact(lastIndex.coerceAtLeast(0), 1),
                durationSeconds = draft.durationSeconds.coerceIn(1, 30),
                status = ShotStatus.DRAFT, progressPercent = 0, errorMessage = "",
                remoteTaskId = "", remotePollEndpoint = "", remoteVideoUrl = "", localVideoPath = "",
                localAudioPath = "", audioDurationMs = 0L, lipSyncedVideoPath = "", updatedAt = System.currentTimeMillis()
            )
            dao.insertImportedShots(listOf(created.toEntity()))
            dao.invalidateEpisodeExport(episode.id)
            created
        }
    }

    internal suspend fun <T> captureShotEdit(
        episodeId: String, edit: suspend () -> T
    ): Triple<List<StoryboardShot>, T, List<StoryboardShot>> = runInRoomTransaction {
        val before = dao.getEpisodeShots(episodeId).map { it.toDomain() }
        val result = edit()
        Triple(before, result, dao.getEpisodeShots(episodeId).map { it.toDomain() })
    }

    internal suspend fun saveDialogEdit(base: StoryboardShot, edited: StoryboardShot): StoryboardShot = runInRoomTransaction {
        requireProductionAllowed(base.projectId)
        val current = dao.getShot(base.id)?.toDomain() ?: error("分镜已删除，未保存更改")
        val merged = current.mergeDialogChanges(base, edited)
        checkNotNull(saveShotEditableFields(merged)) { "分镜归属已变化，请重新打开" }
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
        requireProductionAllowed(shot.projectId)
        val current = dao.getShot(shot.id)?.toDomain() ?: return@runInRoomTransaction null
        if (current.episodeId != shot.episodeId || current.projectId != shot.projectId) return@runInRoomTransaction null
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
        if (merged.copy(updatedAt = current.updatedAt) == current) return@runInRoomTransaction current
        requireShotEditable(current)
        val saved = merged.invalidateChangedMedia(current)
        dao.upsertShot(saved.toEntity())
        if (saved.copy(updatedAt = current.updatedAt) != current) dao.invalidateEpisodeExport(current.episodeId)
        saved
    }

    suspend fun updateShotSfxAndTransition(
        shotId: String,
        sfxCue: String,
        transitionType: String
    ): StoryboardShot? {
        return runInRoomTransaction {
            requireShotEditable(dao.getShot(shotId)?.toDomain() ?: return@runInRoomTransaction null)
            dao.updateShotSfxAndTransitionAtomic(
                shotId, sfxCue.trim(), transitionType.trim().ifBlank { "cut" }, System.currentTimeMillis()
            )
            dao.getShot(shotId)?.toDomain()?.also { dao.invalidateEpisodeExport(it.episodeId) }
        }
    }

    suspend fun updateShotTimeline(
        shotId: String,
        trimStartMs: Long,
        trimEndMs: Long,
        audioOffsetMs: Long
    ): StoryboardShot? {
        val safeStart = trimStartMs.coerceAtLeast(0L)
        val safeEnd = if (trimEndMs > 0L) trimEndMs.coerceAtLeast(safeStart + 200L) else 0L
        val safeOffset = audioOffsetMs.coerceIn(-1000L, 1000L)
        return runInRoomTransaction {
            requireShotEditable(dao.getShot(shotId)?.toDomain() ?: return@runInRoomTransaction null)
            dao.updateShotTimelineAtomic(shotId, safeStart, safeEnd, safeOffset, System.currentTimeMillis())
            dao.getShot(shotId)?.toDomain()?.also { dao.invalidateEpisodeExport(it.episodeId) }
        }
    }

    suspend fun updateShotLastFrame(
        shotId: String,
        lastFrameUrl: String
    ): StoryboardShot? {
        return runInRoomTransaction {
            val shot = dao.getShot(shotId)?.toDomain() ?: return@runInRoomTransaction null
            if (shot.lastFrameUrl == lastFrameUrl.trim()) return@runInRoomTransaction shot
            requireShotEditable(shot)
            val edited = shot.copy(lastFrameUrl = lastFrameUrl.trim(), updatedAt = System.currentTimeMillis())
                .invalidateChangedMedia(shot)
            dao.upsertShot(edited.toEntity())
            dao.invalidateEpisodeExport(shot.episodeId)
            edited
        }
    }

    suspend fun updateEpisodeSubtitleStyle(
        episodeId: String,
        subtitleStyleId: String
    ): Episode? {
        return runInRoomTransaction {
            val ep = dao.getEpisode(episodeId)?.toDomain() ?: return@runInRoomTransaction null
            val preset = SubtitleStylePreset.fromId(subtitleStyleId)
            if (ep.subtitleStyleId == preset.id) return@runInRoomTransaction ep
            val updated = ep.copy(subtitleStyleId = preset.id, exportedVideoPath = "", exportedAt = 0L)
            dao.upsertEpisode(updated.toEntity())
            updated
        }
    }

    suspend fun updateEpisodeBgmPath(episodeId: String, bgmPath: String): Episode? {
        if (episodeId.isBlank()) return null
        return runInRoomTransaction {
            val episode = dao.getEpisode(episodeId) ?: return@runInRoomTransaction null
            withContext(Dispatchers.IO) {
                val safeId = sanitizeEpisodeBgmId(episodeId)
                atomicWriteText(File(episodeBgmDir, "$safeId.path"), bgmPath.trim())
            }
            dao.invalidateEpisodeExport(episode.id)
            dao.getEpisode(episode.id)?.toDomain()
        }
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
    private suspend fun removeShotMixes(ids: Collection<String>) = withContext(Dispatchers.IO) {
        listOf(sidecarRootDir, primarySidecarStoreDir()).distinct().forEach { ShotSfxMixStore(it).removeShots(ids) }
    }

    internal suspend fun cleanupEpisodeBgmAssets(episodeIds: Collection<String>, retained: Set<String> = emptySet()) {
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
                            val insideManagedDir = candidateDirs.any { it.canonicalFile == file.canonicalFile.parentFile }
                            if (insideManagedDir && file.isFile && file.canonicalPath !in retained && isEpisodeOwnedBgmFile(file.name, episodeId, safeId)) {
                                file.delete()
                            }
                        }
                    }
                }
                runCatching { if (sidecar.exists()) sidecar.delete() }

                candidateDirs.forEach { dir ->
                    runCatching {
                        dir.listFiles()?.forEach { file ->
                            if (file.isFile && file.canonicalPath !in retained && isEpisodeOwnedBgmFile(file.name, episodeId, safeId)) {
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
        val expected = dao.getEpisode(episodeId) ?: return null
        return runInRoomTransaction {
            val current = dao.getEpisode(episodeId) ?: return@runInRoomTransaction null
            check(current.title == expected.title && current.sourceNovelText == expected.sourceNovelText &&
                current.projectId == expected.projectId) { "原著已被修改，请刷新后重新校对" }
            val updated = current.copy(title = cleanTitle, sourceNovelText = cleanSource)
            if (updated != current) {
                dao.upsertEpisode(updated)
                dao.invalidateEpisodeExport(episodeId)
            }
            dao.getEpisode(episodeId)?.toDomain()
        }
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
        return changeShotLocks { current ->
            if (current.remove(cleanId)) return@changeShotLocks false
            dao.getShot(cleanId)?.let { requireNoVideoWork(it.toDomain()) }
            current.add(cleanId)
        }
    }

    // Serialize lock changes with Room writers, including nested edits which already hold
    // lockedShotsMutex. Writers only read the lock snapshot; they never re-enter the mutex.
    internal suspend fun <T> changeShotLocks(change: suspend (MutableSet<String>) -> T): T = lockedShotsMutex.withLock {
        runInRoomTransaction {
            val original = getLockedShotIds()
            val current = original.toMutableSet()
            val result = change(current)
            if (current != original) withContext(Dispatchers.IO) { persistLockedShotIds(current) }
            result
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
                val changed = merged.mapIndexedNotNull { idx, shot ->
                    val targetIndex = idx + 1
                    if (shot.shotIndex == targetIndex && shot.id != newShotId) {
                        null
                    } else {
                        shot.copy(shotIndex = targetIndex, updatedAt = now)
                    }
                }
                changed.forEach { requireShotEditable(it) }
                check(dao.getShot(newShotId) == null) { "分镜 ID 已存在，请重试" }
                dao.upsertShots(changed.map { it.toEntity() })
                dao.invalidateEpisodeExport(cleanEpisodeId)
                insertedShot = newShot
            }
        }
        checkNotNull(insertedShot) { "分镜插入失败" }
    }

    suspend fun updateShotAssetBindings(
        shotId: String,
        characterIds: List<String>,
        sceneId: String
    ): StoryboardShot? = runInRoomTransaction {
        if (shotId.isBlank()) return@runInRoomTransaction null
        val shot = dao.getShot(shotId)?.toDomain() ?: return@runInRoomTransaction null
        val cleanCharIds = characterIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val updated = shot.copy(
            characterIds = cleanCharIds,
            sceneId = sceneId.trim(),
            updatedAt = System.currentTimeMillis()
        )
        saveShotEditableFields(updated)
    }

    suspend fun reorderShot(episodeId: String, shotId: String, moveUp: Boolean,
        onCommitted: (StoryboardEditStep) -> Unit = {}): Boolean {
        val cleanEpisodeId = episodeId.trim()
        if (cleanEpisodeId.isEmpty() || shotId.isBlank()) return false
        val edit = episodeShotMutationLock(cleanEpisodeId).withLock {
            runInRoomTransaction {
                val shots = dao.getEpisodeShots(cleanEpisodeId).sortedBy { it.shotIndex }
                val idx = shots.indexOfFirst { it.id == shotId }
                if (idx < 0) return@runInRoomTransaction null
                val targetIdx = if (moveUp) idx - 1 else idx + 1
                if (targetIdx !in shots.indices) return@runInRoomTransaction null
                val current = shots[idx]
                val target = shots[targetIdx]
                requireShotEditable(current.toDomain())
                requireShotEditable(target.toDomain())
                val now = System.currentTimeMillis()
                val updatedCurrent = current.copy(shotIndex = target.shotIndex, updatedAt = now)
                val updatedTarget = target.copy(shotIndex = current.shotIndex, updatedAt = now)
                dao.upsertShots(listOf(updatedCurrent, updatedTarget))
                dao.invalidateEpisodeExport(cleanEpisodeId)
                StoryboardEditStep(if (moveUp) "上移分镜" else "下移分镜", shots.map { it.toDomain() },
                    dao.getEpisodeShots(cleanEpisodeId).map { it.toDomain() })
            }
        } ?: return false
        onCommitted(edit)
        return true
    }

    suspend fun deleteShot(shotId: String) {
        if (shotId.isBlank()) return
        val episodeId = dao.getShot(shotId)?.episodeId ?: return
        deleteEpisodeShotsAndMedia(episodeId, setOf(shotId), renumber = false)
    }

    internal suspend fun deleteEpisodeShotsAndMedia(episodeId: String, ids: Set<String>, renumber: Boolean): Int =
        episodeShotMutationLock(episodeId).withLock {
            collectAllReferencedCanonicalPathsWave7()
            val deleted = runInRoomTransaction {
                val rows = dao.getEpisodeShots(episodeId)
                val locked = getLockedShotIds()
                val removed = rows.filter { row ->
                    if (row.id !in ids) return@filter false
                    if (!renumber) requireShotEditable(row.toDomain())
                    row.id !in locked && !isVideoGenerating(row.id) && !row.toDomain().hasActiveVideoWork()
                }
                val deleted = removed.mapTo(hashSetOf()) { it.id }
                if (deleted.isEmpty()) return@runInRoomTransaction deleted
                val candidates = removed.flatMap { listOf(it.localVideoPath, it.keyframeLocalPath, it.localAudioPath, it.lipSyncedVideoPath) } +
                    dao.getProjectTakes(removed.first().projectId).filter { it.shotId in deleted }.map { it.localVideoPath }
                journalDeletion(DeletionCleanup(removed.first().projectId, emptyList(), deleted.toList(),
                    candidates.filter { it.isNotBlank() }.toSet()))
                deleted.forEach { dao.deleteShotCascade(it) }
                if (renumber) {
                    val now = System.currentTimeMillis()
                    var nextIndex = 1
                    val changed = rows.filterNot { it.id in deleted }.mapNotNull { row ->
                        // Leave gaps before a running task rather than changing its persisted input.
                        if (row.toDomain().hasActiveVideoWork() || isVideoGenerating(row.id)) nextIndex = row.shotIndex
                        val index = nextIndex++
                        if (row.shotIndex == index) null else row.copy(shotIndex = index, updatedAt = now)
                    }
                    if (changed.isNotEmpty()) dao.upsertShots(changed)
                }
                dao.invalidateEpisodeExport(episodeId)
                deleted
            }
            if (deleted.isNotEmpty()) retryDeletionCleanup()
            deleted.size
    }

    suspend fun selectShotTake(shotId: String, take: ShotTake) = runInRoomTransaction {
        val shot = dao.getShot(shotId)?.toDomain() ?: error("分镜已删除")
        requireShotEditable(shot)
        require(take.shotId == shotId && take.projectId == shot.projectId && dao.getShotTakes(shotId).any {
            it.toDomain().copy(isSelected = take.isSelected) == take
        }) { "历史版本已变更或不属于此镜头" }
        require(if (take.localVideoPath.isBlank()) take.remoteVideoUrl.isNotBlank()
            else validateExistingMediaPath(take.localVideoPath).isNotEmpty()) { "历史版本文件已丢失" }
        val resolvedLipSyncedPath = if (isLipSyncTake(take, shot)) {
            take.localVideoPath.trim()
        } else {
            ""
        }
        val updatedShot = shot.copy(
            localVideoPath = take.localVideoPath,
            remoteVideoUrl = take.remoteVideoUrl,
            remoteTaskId = "", remotePollEndpoint = "", errorMessage = "",
            lipSyncedVideoPath = resolvedLipSyncedPath,
            providerId = take.providerId,
            modelName = take.modelName,
            status = ShotStatus.COMPLETED,
            progressPercent = 100,
            updatedAt = System.currentTimeMillis()
        )
        dao.selectShotTakeAtomic(shotId, take.id, updatedShot.toEntity())
        dao.invalidateEpisodeExport(shot.episodeId)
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
        if (currentCoroutineContext()[com.huangguo.drama.agent.AgentExecutionConfig] != null) return globalCfg
        val overrideModel = withContext(Dispatchers.IO) {
            projectModelRoutingStore.getRouting(projectId)?.llmModelName?.trim().orEmpty()
        }
        return if (overrideModel.isNotEmpty()) globalCfg.copy(modelName = overrideModel) else globalCfg
    }

    suspend fun resolveImageConfigForProject(projectId: String): ImageModelConfig {
        val globalCfg = configStore.getImageConfig()
        if (currentCoroutineContext()[com.huangguo.drama.agent.AgentExecutionConfig] != null) return globalCfg
        val overrideModel = withContext(Dispatchers.IO) {
            projectModelRoutingStore.getRouting(projectId)?.imageModelName?.trim().orEmpty()
        }
        return if (overrideModel.isNotEmpty()) globalCfg.copy(modelName = overrideModel) else globalCfg
    }

    suspend fun resolveTtsConfigForProject(projectId: String): TtsModelConfig =
        routedTtsConfig(projectId, forEstimate = false)

    // Estimates only need a price band. Missing credentials for an unused stage must not
    // prevent polling or downloading an already-paid video.
    internal suspend fun estimateTtsConfigForProject(projectId: String): TtsModelConfig =
        routedTtsConfig(projectId, forEstimate = true)

    private suspend fun routedTtsConfig(projectId: String, forEstimate: Boolean): TtsModelConfig {
        val globalCfg = configStore.getTtsConfig()
        if (currentCoroutineContext()[com.huangguo.drama.agent.AgentExecutionConfig] != null) {
            return if (forEstimate) TtsModelConfig(globalCfg.providerType) else globalCfg
        }
        val overrideRaw = withContext(Dispatchers.IO) {
            projectModelRoutingStore.getRouting(projectId)?.ttsProviderType?.trim().orEmpty()
        }
        if (overrideRaw.isEmpty()) return if (forEstimate) TtsModelConfig(globalCfg.providerType) else globalCfg
        val resolvedType = TtsProviderType.entries.firstOrNull {
            it.id.equals(overrideRaw, ignoreCase = true) || it.name.equals(overrideRaw, ignoreCase = true)
        } ?: if (forEstimate) globalCfg.providerType else error("项目配音路由已失效，请在项目模型路由中重新选择配音服务")
        if (forEstimate) return TtsModelConfig(resolvedType)
        val config = if (resolvedType == globalCfg.providerType) globalCfg else TtsModelConfig(resolvedType)
        val local = resolvedType == TtsProviderType.LOCAL_SYNTH_TTS ||
            (resolvedType == TtsProviderType.FISH_SPEECH && LanOnlyCleartextInterceptor.isLanOrLocalUrl(config.baseUrl))
        check(local || (config.apiKey.isNotBlank() && config.baseUrl.isNotBlank() && config.modelName.isNotBlank())) {
            "项目配音服务 ${resolvedType.displayName} 未配置，请在「模型与我」选择该服务并填写地址、模型与 API Key，或切换到本地配音"
        }
        return config
    }

    suspend fun resolveLipSyncConfigForProject(projectId: String): LipSyncModelConfig =
        routedLipSyncConfig(projectId, forEstimate = false)

    internal suspend fun estimateLipSyncConfigForProject(projectId: String): LipSyncModelConfig =
        routedLipSyncConfig(projectId, forEstimate = true)

    private suspend fun routedLipSyncConfig(projectId: String, forEstimate: Boolean): LipSyncModelConfig {
        val globalCfg = configStore.getLipSyncConfig()
        val overrideRaw = withContext(Dispatchers.IO) {
            projectModelRoutingStore.getRouting(projectId)?.lipSyncProviderType?.trim().orEmpty()
        }
        if (overrideRaw.isEmpty()) return if (forEstimate) LipSyncModelConfig(globalCfg.providerType) else globalCfg
        val resolvedType = LipSyncProviderType.entries.firstOrNull {
            it.id.equals(overrideRaw, ignoreCase = true) || it.name.equals(overrideRaw, ignoreCase = true)
        } ?: if (forEstimate) globalCfg.providerType else error("项目对口型路由已失效，请在项目模型路由中重新选择对口型服务")
        if (forEstimate) return LipSyncModelConfig(resolvedType)
        val config = if (resolvedType == globalCfg.providerType) globalCfg else LipSyncModelConfig(resolvedType)
        val local = resolvedType == LipSyncProviderType.DISABLED ||
            (resolvedType == LipSyncProviderType.MUSETALK_COMPAT && LanOnlyCleartextInterceptor.isLanOrLocalUrl(config.baseUrl))
        check(local || (config.apiKey.isNotBlank() && config.baseUrl.isNotBlank())) {
            "项目对口型服务 ${resolvedType.displayName} 未配置，请在「模型与我」选择该服务并填写地址及凭据，或关闭对口型"
        }
        return config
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
        targetShotCount: Int = 0,
        revisionFeedback: String = ""
    ): Result<List<StoryboardShot>> =
        adaptImportedChapterFaithfullyImpl(episodeId, targetShotCount, revisionFeedback)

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
        targetShotsPerUnadaptedChapter: Int = 8,
        enableAutoLipSync: Boolean = false
    ): ProductionCostEstimate =
        estimateBookRemainingCostImpl(projectId, targetShotsPerUnadaptedChapter, enableAutoLipSync)

    suspend fun checkProjectLongFormReadiness(projectId: String): List<PreflightCheckItem> {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val llmConfig = resolveLlmConfigForProject(projectId)
        val ttsConfig = runSuspendCatching { resolveTtsConfigForProject(projectId) }
            .getOrElse { estimateTtsConfigForProject(projectId) }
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
    ): Result<AutoProductionSummary> = withContext(currentCoroutineContext()[OperationCosts] ?: OperationCosts()) {
        produceEpisodeAutoImpl(episodeId, burnSubtitles, bgmFile, enableAutoLipSync, onProgress)
    }

    suspend fun autoProduceAllEpisodes(
        projectId: String,
        burnSubtitles: Boolean = true,
        enableAutoLipSync: Boolean = false,
        maxBudgetCny: Double = 0.0,
        onProgress: (AutoProductionProgress) -> Unit = {}
    ): Result<MultiEpisodeProductionReport> =
        autoProduceAllEpisodesImpl(projectId, burnSubtitles, enableAutoLipSync, maxBudgetCny, onProgress)

    suspend fun generateShotVideo(shotId: String, forceNewSubmit: Boolean = false, expected: StoryboardShot? = null): Result<StoryboardShot> {
        if (shotId.isBlank()) {
            return Result.failure(IllegalArgumentException("分镜 ID 不能为空"))
        }
        return coordinator.generateShot(shotId, forceNewSubmit, expected = expected)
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
        finishing: EpisodeFinishingOptions = EpisodeFinishingOptions(),
        requireVoiceover: Boolean = false,
        expectedBgmPath: String? = null,
        onProgress: (Int) -> Unit = {}
    ): Result<String> =
        assembleEpisodeVideoImpl(episodeId, exportToGallery, burnSubtitles, bgmFile, bgmVolume,
            includeCliffhangerEndCard, filmColorGrade, includeChapterTitleCard, watermarkText,
            qualityPreset, reuseCachedIfUnchanged, finishing, requireVoiceover, expectedBgmPath, onProgress)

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
    suspend fun enqueueAutoProduceProjectWork(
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

    suspend fun enqueueBatchAdaptChaptersWork(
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
            val projectRow = dao.getProject(projectId) ?: error("项目不存在")
            val project = projectRow.toDomain()
            val episodeRow = dao.getEpisode(episodeId) ?: error("剧集不存在")
            val episode = episodeRow.toDomain()
            require(episode.projectId == projectId) { "剧集不属于当前项目" }
            val shotRows = dao.getEpisodeShots(episodeId)
            val shots = shotRows.map { it.toDomain() }

            val hasExportedVideo = episode.exportedVideoPath.isNotBlank() && (shots.isEmpty() || episode.exportedAt > 0L) &&
                shots.none { it.updatedAt > episode.exportedAt } &&
                withContext(Dispatchers.IO) {
                    VideoQualityInspector.inspectExportedEpisode(
                        File(episode.exportedVideoPath),
                        expectedMinDurationMs = 1L
                    ).verdict == QaVerdict.PASSED
                }
            val videoPath = if (hasExportedVideo) {
                episode.exportedVideoPath
            } else {
                assembleEpisodeVideo(episodeId, exportToGallery = false, burnSubtitles = episode.burnSubtitles,
                    requireVoiceover = true).getOrThrow()
            }

            val publishedRow = if (hasExportedVideo) episodeRow else dao.getEpisode(episodeId) ?: error("章节已删除")
            check(publishedRow.copy(exportedVideoPath = episodeRow.exportedVideoPath, exportedAt = episodeRow.exportedAt) == episodeRow &&
                publishedRow.exportedVideoPath == videoPath) { "合成期间章节已变化，请重试" }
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
            val videoReport = withContext(Dispatchers.IO) {
                VideoQualityInspector.inspectExportedEpisode(File(videoPath), expectedMinDurationMs = 1L)
            }
            check(videoReport.verified && videoReport.durationMs > 0L) {
                "成片视频校验失败（${videoReport.summary}），请重新导出后再上架"
            }
            val durationMs = videoReport.durationMs
            val theaterEp = TheaterEpisodeItem(
                id = theaterEpId,
                dramaId = dramaId,
                episodeNumber = episode.episodeNumber,
                title = episode.title,
                synopsis = episode.synopsis,
                videoUri = videoPath,
                durationMs = durationMs,
                likesCount = existingEp?.likesCount ?: 1024,
                isLiked = existingEp?.isLiked ?: false,
                modelLabel = "$providerBadge · ${project.aspectRatio}",
                danmakuList = existingEp?.danmakuList ?: listOf(
                    DanmakuComment("ud1", "导演亲自下场拍的短剧太有排面了！", 400L, 0xFFFFB800, true),
                    DanmakuComment("ud2", "前排围观工作台自制大片", 1800L, 0xFFFFFFFF)
                )
            )

            dao.publishEpisodeToTheaterAtomic(
                drama = drama.toEntity(),
                project = projectRow,
                theaterEpisode = theaterEp.toEntity(),
                expectedEpisode = publishedRow,
                expectedShots = shotRows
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
            val latest = dao.getTheaterEpisode(episode.id)?.toDomain() ?: return@withLock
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
            val latest = dao.getTheaterEpisode(episode.id)?.toDomain() ?: return@withLock
            val next = latest.danmakuList + DanmakuComment(
                id = "dm_${UUID.randomUUID().toString().take(6)}",
                text = trimmed,
                timeOffsetMs = 500L,
                colorHex = 0xFFFFB800,
                isHighlight = true
            )
            dao.updateEpisodeDanmaku(latest.id, latest.copy(danmakuList = next).toEntity().danmakuJson)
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

    suspend fun probeLlmConnectivity(draft: LlmModelConfig? = null): Result<String> = runSuspendCatching {
        val cfg = draft ?: configStore.getLlmConfig()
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

    suspend fun probeImageConnectivity(draft: ImageModelConfig? = null): Result<String> = runSuspendCatching {
        val cfg = draft ?: configStore.getImageConfig()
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

    suspend fun probeTtsConnectivity(draft: TtsModelConfig? = null): Result<String> = runSuspendCatching {
        val cfg = draft ?: configStore.getTtsConfig()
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

    suspend fun probeImageHostConnectivity(draft: ImageHostConfig? = null): Result<String> = runSuspendCatching {
        val cfg = draft ?: configStore.getImageHostConfig()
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

    suspend fun duplicateStoryboardShot(shotId: String,
        onCommitted: (StoryboardEditStep) -> Unit = {}): Result<StoryboardShot> = runSuspendCatching {
        require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
        val source = dao.getShot(shotId)?.toDomain() ?: error("未找到源分镜")
        requireShotEditable(source)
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
        check(episodeShots.getOrNull(sourcePos) == source) { "源分镜已修改，请重试" }
        replaceEpisodeShotsAtomically(source.episodeId, renumbered, episodeShots)
        onCommitted(StoryboardEditStep("克隆分镜 #${source.shotIndex}", episodeShots, renumbered))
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
        runInRoomTransaction {
            val existing = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
            val resolvedRatio = if (aspectRatio.isNotBlank()) VideoAspectRatio.fromRatio(aspectRatio).ratio else existing.aspectRatio
            val updated = existing.copy(
                title = cleanTitle,
                genre = genre,
                aspectRatio = resolvedRatio,
                updatedAt = System.currentTimeMillis()
            )
            dao.upsertProject(updated.toEntity())
            if (existing.title != cleanTitle || existing.aspectRatio != resolvedRatio) dao.invalidateProjectExports(projectId)
            updated
        }
    }

    suspend fun batchDeleteEpisodes(
        projectId: String,
        episodeIds: List<String>
    ): Result<Int> = runSuspendCatching {
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val targetSet = episodeIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (targetSet.isEmpty()) return@runSuspendCatching 0

        val initialEpisodeRows = dao.getProjectEpisodes(projectId)
        val allEpisodes = initialEpisodeRows
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        val toDelete = allEpisodes.filter { it.id in targetSet }
        if (toDelete.isEmpty()) return@runSuspendCatching 0

        val initialShots = dao.getProjectShots(projectId)
        val deletedShots = initialShots.filter { it.episodeId in targetSet }
        val deletedIds = deletedShots.mapTo(hashSetOf()) { it.id }
        val initialTakes = dao.getProjectTakes(projectId)
        val publishedById = dao.getTheaterEpisodesByDrama("user_drama_$projectId").associateBy { it.id }
        val publishedTheaterIds = toDelete.map { "te_user_${it.id}" }
        val candidates = buildSet<String> {
            toDelete.forEach { ep -> ep.exportedVideoPath.takeIf(String::isNotBlank)?.let(::add) }
            deletedShots.forEach { addAll(it.toDomain().localMediaPaths()) }
            initialTakes.filter { it.shotId in deletedIds && it.localVideoPath.startsWith('/') }.forEach { add(it.localVideoPath) }
            publishedTheaterIds.mapNotNull { publishedById[it]?.videoUri }.filter { it.startsWith("/") }.forEach(::add)
        }
        deleteChaptersAtomically {
            check(dao.getProjectEpisodes(projectId) == initialEpisodeRows && dao.getProjectShots(projectId) == initialShots &&
                dao.getProjectTakes(projectId) == initialTakes) {
                "批量删除期间项目内容已变更，请重试"
            }
            deletedShots.forEach { requireShotEditable(it.toDomain()) }
            val ids = toDelete.map { it.id }
            prepareChapterDeletion(DeletionCleanup(projectId, ids, deletedIds.toList(), candidates))
            toDelete.forEach { ep -> dao.deleteEpisodeCascade(ep.id, "te_user_${ep.id}") }
            renumberAfterDeletion(projectId)
        }
        toDelete.forEach { undoRedoManager.clearEpisode(it.id) }
        retryDeletionCleanup()
        toDelete.size
    }

    suspend fun updateEpisodeStoryMemory(
        episodeId: String,
        storyMemorySummary: String
    ): Result<Episode> = runSuspendCatching {
        require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
        runInRoomTransaction {
            check(dao.updateEpisodeMemory(episodeId, storyMemorySummary.trim()) == 1) { "剧集不存在" }
            dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
        }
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

    private val assetPreviews = ConcurrentHashMap<String, UnusedProjectAssets>()

    suspend fun findUnusedProjectAssets(projectId: String): UnusedProjectAssets =
        findUnusedProjectAssetsImpl(projectId).also { assetPreviews[projectId] = it }

    suspend fun cleanupUnusedProjectAssets(projectId: String, preview: UnusedProjectAssets): Result<Int> {
        assetPreviews.remove(projectId, preview)
        return cleanupUnusedProjectAssetsImpl(projectId, preview)
    }

    /** Compatibility for callers which already obtained a preview on this repository. */
    suspend fun cleanupUnusedProjectAssets(projectId: String): Result<Int> =
        assetPreviews.remove(projectId)?.let { cleanupUnusedProjectAssetsImpl(projectId, it) } ?: Result.success(0)

    fun listShotTakes(shotId: String): List<ShotTakeRecord> = listShotTakesImpl(shotId)

    // Archives are only pruned by reference-aware cleanup. The implementation checks
    // editability before copying media and rechecks the source shot at commit time.
    suspend fun restoreShotTake(shotId: String, takeFilePath: String): Result<StoryboardShot> =
        restoreShotTakeImpl(shotId, takeFilePath)

    fun getProjectGlossary(projectId: String): ProjectGlossaryConfig = getProjectGlossaryImpl(projectId)

    suspend fun saveProjectGlossary(projectId: String, config: ProjectGlossaryConfig) {
        runInRoomTransaction {
            val previous = withContext(Dispatchers.IO) { getProjectGlossary(projectId) }
            saveProjectGlossaryImpl(projectId, config)
            if (previous.introVideoPath != config.introVideoPath.trim() || previous.outroVideoPath != config.outroVideoPath.trim()) {
                dao.invalidateProjectExports(projectId.trim())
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

    internal suspend fun removeLockedShotIds(shotIds: Set<String>) {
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

    internal fun removeLastActiveEpisodeForProject(projectId: String) {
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

    suspend fun probeLipSyncConnectivity(draft: LipSyncModelConfig? = null): Result<String> = runSuspendCatching {
        val cfg = draft ?: configStore.getLipSyncConfig()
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
    suspend fun getProjectActualCostCny(projectId: String, strict: Boolean = false): Double =
        getProjectActualCostCnyImpl(projectId, strict)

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

    suspend fun pruneCompletedGenerationWork() {
        val ctx = appContext
            ?: runCatching { HuangguoApp.instance.applicationContext }.getOrNull()
            ?: error("后台调度服务不可用")
        BatchGenerationScheduler.pruneCompletedWork(ctx)
    }

    suspend fun cancelAllGenerationWork(): Int {
        val ctx = appContext
            ?: runCatching { HuangguoApp.instance.applicationContext }.getOrNull()
            ?: error("后台调度服务不可用")
        return BatchGenerationScheduler.cancelAllGenerationWork(ctx)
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

    internal suspend fun <T> requireRoomTransaction(block: suspend () -> T): T =
        checkNotNull(resolveRoomDatabase()) { "无法获取工程数据库事务" }.withTransaction { block() }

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
        val updated = lockedShotsMutex.withLock { runInRoomTransaction(write) }
        if (updated != null) return updated
        withContext(Dispatchers.IO + NonCancellable) { file.delete() }
        error(missingMessage)
    }

    private fun resolveRoomDatabase(): RoomDatabase? {
        roomDatabase?.let { return it }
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
