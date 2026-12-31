package com.huangguo.drama.data
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.SeedDataFactory
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import android.content.Context
import com.huangguo.drama.HuangguoApp
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.createHighConcurrencyConnectionPool
import com.huangguo.drama.data.remote.createHighConcurrencyOkHttpDispatcher
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.ImageHostUploader
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.data.remote.PreflightAgentSlots
import com.huangguo.drama.data.remote.PreflightProfile
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.ProviderHealthStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.data.remote.ComfyUiImageClient
import com.huangguo.drama.data.remote.ComfyUiWorkflowBuilder
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import android.os.StatFs
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.work.BackgroundWorkPolicy
import com.huangguo.drama.work.BatchGenerationScheduler
import kotlinx.serialization.Serializable
import java.io.InputStream
import java.util.Locale



private val chapterPrefix = Regex("""^第\s*[0-9０-９零〇一二三四五六七八九十百千万两]+\s*[章集]\s*[:：·]?\s*""")

internal fun chapterDisplayLabel(number: Int, title: String): String {
    val name = title.trim().replaceFirst(chapterPrefix, "")
    return "第${number}章 $name".trimEnd()
}

data class StorageUsageReport(
    val exportedVideosBytes: Long,
    val shotClipsBytes: Long,
    val visualAssetsBytes: Long,
    val audioBytes: Long,
    val tempFilesBytes: Long,
    val totalBytes: Long,
    val fileCount: Int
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
    val shot: StoryboardShot,
    val settings: ShotImageSettings,
    val automaticPrompt: String,
    val automaticNegativePrompt: String,
    val automaticReferenceCount: Int,
    val referenceLimit: Int,
    val directUpload: Boolean,
    val providerType: ImageProviderType,
    val estimatedTokens: Int,
    val modelName: String = ""
) {
    val mode: ShotImageMode get() = settings.effectiveMode
    val separateNegative: Boolean get() = providerType == ImageProviderType.DASHSCOPE_WANX_IMG ||
        providerType == ImageProviderType.COMFYUI
    val positivePrompt: String get() = settings.activePromptOverride(mode) ?: automaticPrompt
    val negativePrompt: String get() = if (separateNegative) settings.activeNegativeOverride(mode) ?: automaticNegativePrompt else ""
}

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

class ActualCostLedgerWriter(
    private val ledgerFile: File,
    private val mutex: Mutex = BudgetLedgerCoordinator.ledgerMutex,
    private val json: Json
) {
    suspend fun append(entry: ActualCostLedgerEntry) {
        appendWithStatus(entry)
    }

    /**
     * @return 账本是否成功落账。
     * 写入失败时保留待核销请求，以便核对远端消费。
     */
    suspend fun appendWithStatus(entry: ActualCostLedgerEntry): Boolean {
        val operation = currentCoroutineContext()[OperationCosts]
        val batchId = currentCoroutineContext()[BatchCostContext]?.operationId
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
    val dao: DramaDao,
    val configStore: SecureConfigStore,
    val scriptGenerator: LlmScriptGenerator,
    val exportsDir: File,
    internal val imageService: ImageGenerationService? = null,
    internal val imageHostUploader: ImageHostUploader? = null,
    val keyframesDir: File = File(exportsDir.parentFile ?: exportsDir, "keyframes"),
    val audioDir: File = File(exportsDir.parentFile ?: exportsDir, "audio"),
    internal val httpSupport: HttpAdapterSupport = HttpAdapterSupport(
        OkHttpClient.Builder()
            .dispatcher(createHighConcurrencyOkHttpDispatcher())
            .connectionPool(createHighConcurrencyConnectionPool())
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    ),
    val appContext: Context? = null,
    internal val roomDatabase: RoomDatabase? = null,
    val comicBookStore: com.huangguo.drama.comic.ComicBookStore =
        com.huangguo.drama.comic.ComicBookStore(appContext?.filesDir ?: exportsDir.parentFile ?: exportsDir)
) {
    val shotsDir: File = File(exportsDir.parentFile ?: exportsDir, "shots")
    internal val episodeShotMutationLocks = ConcurrentHashMap<String, Mutex>()
    val undoRedoManager = StoryboardUndoRedoManager()
    private val seedMutex = Mutex()
    internal val lockedShotsFile: File = File(exportsDir.parentFile ?: exportsDir, "locked_shots.json")
    internal val activeShotImageActions = ConcurrentHashMap.newKeySet<String>()
    internal val lockedShotsMutex = Mutex()
    @Volatile
    internal var cachedLockedShotIds: Set<String>? = null
    internal val lockedShotsReadLock = Any()
    internal val shotTakesRootDir: File = File(exportsDir.parentFile ?: exportsDir, "shot_takes")
    internal val glossaryMutex = Mutex()
    internal val costLedgerMutex: Mutex = BudgetLedgerCoordinator.ledgerMutex
    internal val lastActiveEpisodesFile: File = File(exportsDir.parentFile ?: exportsDir, "last_active_episodes.json")
    internal val lastActiveEpisodesLock = Any()
    val sidecarRootDir: File = exportsDir.parentFile ?: exportsDir
    val projectModelRoutingStore = ProjectModelRoutingStore(sidecarRootDir)
    val episodeBgmDir: File = File(sidecarRootDir, "episode_bgm")
    internal val llmScriptGenerator: LlmScriptGenerator
        get() = scriptGenerator
    internal val imageGenerationService: ImageGenerationService?
        get() = imageService
    val shotReviewNoteStore = ShotReviewNoteStore(File(sidecarRootDir, "shot_review_notes.json"))
    val characterTurnaroundsDir: File = File(sidecarRootDir, "character_turnarounds")
    val episodeSnapshotStore = EpisodeSnapshotStore(File(sidecarRootDir, "episode_snapshots"))
    val continuityStateStore = ContinuityStateStore.shared(
        File(appContext?.filesDir ?: sidecarRootDir, ContinuityStateStore.DEFAULT_SUBDIR)
    )
    val continuityV2Store = ContinuityV2Store.shared(
        File(appContext?.filesDir ?: sidecarRootDir, ContinuityV2Store.DEFAULT_SUBDIR)
    )
    internal val projectStyleControlsFile: File = File(sidecarRootDir, "project_style_controls.json")
    internal val projectStyleControlsMutex = Mutex()
    internal val characterVoiceSpeedsFile: File = File(sidecarRootDir, "character_voice_speeds.json")
    internal val characterVoiceSpeedsMutex = Mutex()
    val repoJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }
    val costLedgerFile: File = File(shotsDir.parentFile ?: shotsDir, "actual_cost_ledger.jsonl")
    val actualCostLedger: ActualCostLedgerWriter = ActualCostLedgerWriter(
        ledgerFile = costLedgerFile,
        mutex = costLedgerMutex,
        json = repoJson
    )

    init {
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

    fun observeEpisodes(projectId: String): Flow<List<Episode>> =
        dao.observeEpisodes(projectId).map { list -> list.map { it.toDomain() } }

    fun observeProjectShots(projectId: String): Flow<List<StoryboardShot>> =
        dao.observeProjectShots(projectId).map { list -> list.map { it.toDomain() } }

    fun observeEpisodeShots(episodeId: String): Flow<List<StoryboardShot>> =
        dao.observeEpisodeShots(episodeId).map { list -> list.map { it.toDomain() } }

    val queueEpisodeTitles = dao.observeQueueEpisodeTitles().map { rows ->
        rows.associate { it.id to chapterDisplayLabel(it.episodeNumber, it.title) }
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

    fun episodeShotMutationLock(episodeId: String): Mutex =
        episodeShotMutationLocks.computeIfAbsent(episodeId.trim()) { Mutex() }

    suspend fun comicDeletionProtectedPaths(): Set<String> = collectAllReferencedCanonicalPathsWave7(includeComics = false)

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
                    val episode = checkNotNull(dao.getEpisode(cleanEpisodeId)) { "章节已删除" }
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




    val llmConfigFlow: Flow<LlmModelConfig> = configStore.llmConfigFlow
    val imageConfigFlow: Flow<ImageModelConfig> = configStore.imageConfigFlow
    val imageHostConfigFlow: Flow<ImageHostConfig> = configStore.imageHostConfigFlow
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
                recovered.takeIf { dao.getShot(original.id) == original }
            }
            if (stale.isNotEmpty()) dao.upsertShots(stale)
            stale.size
        }
    }

    suspend fun initializeSeedAndMedia() {
        seedMutex.withLock {
            try {
                recoverPortableImports()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("PortableImport", "便携包导入尚未恢复，保留恢复记录", e)
            }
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
                android.util.Log.w("BudgetLedger", "费用对账未完成，保留待核销请求", e)
            }
            SeedDataFactory.seedIfEmpty(dao)
            recoverOrphanedInFlightShots()
        }
    }


    suspend fun createProject(
        title: String,
        genre: DramaGenre,
        logline: String,
        visualStyle: String,
        providerId: String,
        aspectRatio: String = ComicAspectRatio.PORTRAIT_3_4.ratio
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
            title = title.ifBlank { "未命名漫画" },
            genre = genre,
            logline = logline.ifBlank { "原创漫画故事" },
            visualStyle = visualStyle.ifBlank { "清晰的漫画线稿，细腻的光影，统一的角色造型" },
            aspectRatio = ComicAspectRatio.fromRatio(aspectRatio).ratio,
            coverColorStart = palette.first,
            coverColorEnd = palette.second
        )
        dao.upsertProject(project.toEntity())
        return project
    }

    suspend fun updateProject(project: DramaProject) {
        runInRoomTransaction {
            val previous = dao.getProject(project.id) ?: return@runInRoomTransaction
            dao.upsertProject(project.copy(updatedAt = System.currentTimeMillis()).toEntity())
            if (previous.title != project.title || previous.aspectRatio != project.aspectRatio) {
                dao.invalidateProjectExports(project.id)
            }
        }
    }

    suspend fun updateProjectProductionSettings(
        projectId: String,
        aspectRatio: String,
        storyBibleNotes: String
    ) = runInRoomTransaction {
        val existing = dao.getProject(projectId)?.toDomain() ?: return@runInRoomTransaction
        val resolvedAspectRatio = if (aspectRatio.isNotBlank()) {
            ComicAspectRatio.fromRatio(aspectRatio).ratio
        } else {
            existing.aspectRatio
        }
        val updated = existing.copy(
            aspectRatio = resolvedAspectRatio,
            storyBibleNotes = storyBibleNotes.trim(),
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertProject(updated.toEntity())
        if (resolvedAspectRatio != existing.aspectRatio) dao.invalidateProjectExports(projectId)
    }

    suspend fun applyLiveActionStylePreset(projectId: String): DramaProject? = runInRoomTransaction {
        if (dao.updateProjectVisualStyle(projectId, LIVE_ACTION_VISUAL_STYLE, System.currentTimeMillis()) != 1) {
            return@runInRoomTransaction null
        }
        dao.getProject(projectId)?.toDomain()
    }


    internal val deletionQueue get() = File(sidecarRootDir, "pending_deletions")
    internal val cleanupMutex = Mutex()
    internal val cleanupPending = MutableStateFlow(false)
    val pendingDeletionCleanup: StateFlow<Boolean> = cleanupPending
    internal val assetPreviews = ConcurrentHashMap<String, UnusedProjectAssets>()

    suspend fun retryDeletionCleanup() = retryDeletionCleanupCoreImpl()

    suspend fun deleteProject(projectId: String) = deleteProjectCoreImpl(projectId = projectId)

    internal suspend fun deleteProjectUnderTrashLock(projectId: String) = deleteProjectUnderTrashLockCoreImpl(projectId = projectId)

    suspend fun deleteEpisode(episodeId: String) = deleteEpisodeCoreImpl(episodeId = episodeId)

    suspend fun saveCharacter(character: CharacterAsset) = saveCharacterCoreImpl(character = character)

    suspend fun deleteCharacter(characterId: String) = deleteCharacterCoreImpl(characterId = characterId)

    internal suspend fun cleanupDeletedCharacter(character: CharacterAsset, retained: Set<String>) = cleanupDeletedCharacterCoreImpl(character = character, retained = retained)

    suspend fun updateCharacterOutfitState(
        projectId: String,
        characterId: String,
        outfitState: String
    ): CharacterAsset? = updateCharacterOutfitStateCoreImpl(projectId = projectId, characterId = characterId, outfitState = outfitState)

    suspend fun bindCharacterVoiceReference(
        projectId: String,
        characterId: String,
        localAudioFile: File
    ): Result<CharacterAsset> = bindCharacterVoiceReferenceCoreImpl(projectId = projectId, characterId = characterId, localAudioFile = localAudioFile)

    suspend fun bindCharacterReferenceImage(
        projectId: String,
        characterId: String,
        localImageFile: File
    ): Result<CharacterAsset> = bindCharacterReferenceImageCoreImpl(projectId = projectId, characterId = characterId, localImageFile = localImageFile)

    suspend fun bindSceneReferenceImage(
        projectId: String,
        sceneId: String,
        localImageFile: File
    ): Result<SceneAsset> = bindSceneReferenceImageCoreImpl(projectId = projectId, sceneId = sceneId, localImageFile = localImageFile)

    suspend fun saveScene(scene: SceneAsset) = saveSceneCoreImpl(scene = scene)

    suspend fun deleteScene(sceneId: String) = deleteSceneCoreImpl(sceneId = sceneId)

    suspend fun saveShot(shot: StoryboardShot): Unit = saveShotCoreImpl(shot = shot)

    suspend fun createStoryboardShot(draft: StoryboardShot): Result<StoryboardShot> = createStoryboardShotCoreImpl(draft = draft)

    suspend fun saveDialogEdit(base: StoryboardShot, edited: StoryboardShot): StoryboardShot = saveDialogEditCoreImpl(base = base, edited = edited)

    suspend fun saveShotEditableFields(shot: StoryboardShot): StoryboardShot? = saveShotEditableFieldsCoreImpl(shot = shot)

    suspend fun updateEpisodeBgmPath(episodeId: String, bgmPath: String): Episode? = updateEpisodeBgmPathCoreImpl(episodeId = episodeId, bgmPath = bgmPath)

    suspend fun getEpisodeBgmPath(episodeId: String): String = getEpisodeBgmPathCoreImpl(episodeId = episodeId)

    internal suspend fun cleanupEpisodeBgmAssets(episodeIds: Collection<String>, retained: Set<String> = emptySet()) = cleanupEpisodeBgmAssetsCoreImpl(episodeIds = episodeIds, retained = retained)

    internal fun sanitizeEpisodeBgmId(episodeId: String): String = sanitizeEpisodeBgmIdCoreImpl(episodeId = episodeId)

    suspend fun updateEpisodeNovelSource(
        episodeId: String,
        title: String,
        sourceNovelText: String
    ): Episode? = updateEpisodeNovelSourceCoreImpl(episodeId = episodeId, title = title, sourceNovelText = sourceNovelText)

    suspend fun splitEpisodeInHalf(episodeId: String): Result<Pair<Episode, Episode>> = splitEpisodeInHalfCoreImpl(episodeId = episodeId)

    suspend fun mergeEpisodeWithNext(episodeId: String): Result<Episode> = mergeEpisodeWithNextCoreImpl(episodeId = episodeId)

    suspend fun mergeCharacters(
        projectId: String,
        sourceCharacterId: String,
        targetCharacterId: String
    ): Result<CharacterAsset> = mergeCharactersCoreImpl(projectId = projectId, sourceCharacterId = sourceCharacterId, targetCharacterId = targetCharacterId)

    suspend fun autoAssignCharacterVoices(projectId: String): Result<Int> = autoAssignCharacterVoicesCoreImpl(projectId = projectId)

    fun getLockedShotIds(): Set<String> = getLockedShotIdsCoreImpl()

    fun isShotLocked(shotId: String): Boolean = isShotLockedCoreImpl(shotId = shotId)

    internal fun persistLockedShotIds(ids: Set<String>) = persistLockedShotIdsCoreImpl(ids = ids)

    suspend fun toggleShotLocked(shotId: String): Boolean = toggleShotLockedCoreImpl(shotId = shotId)

    suspend fun insertStoryboardShot(
        episodeId: String,
        afterShotNumber: Int? = null,
        narration: String = "",
        dialogue: String = "",
        visualPrompt: String = ""
    ): Result<StoryboardShot> = insertStoryboardShotCoreImpl(episodeId = episodeId, afterShotNumber = afterShotNumber, narration = narration, dialogue = dialogue, visualPrompt = visualPrompt)

    suspend fun updateShotAssetBindings(
        shotId: String,
        characterIds: List<String>,
        sceneId: String
    ): StoryboardShot? = updateShotAssetBindingsCoreImpl(shotId = shotId, characterIds = characterIds, sceneId = sceneId)

    suspend fun reorderShot(episodeId: String, shotId: String, moveUp: Boolean,
        onCommitted: (StoryboardEditStep) -> Unit = {}): Boolean = reorderShotCoreImpl(episodeId = episodeId, shotId = shotId, moveUp = moveUp, onCommitted = onCommitted)

    suspend fun deleteShot(shotId: String) = deleteShotCoreImpl(shotId = shotId)

    internal suspend fun deleteEpisodeShotsAndMedia(episodeId: String, ids: Set<String>, renumber: Boolean): Int = deleteEpisodeShotsAndMediaCoreImpl(episodeId = episodeId, ids = ids, renumber = renumber)

    suspend fun resolveLlmConfigForProject(projectId: String): LlmModelConfig = resolveLlmConfigForProjectCoreImpl(projectId = projectId)

    suspend fun resolveImageConfigForProject(projectId: String): ImageModelConfig = resolveImageConfigForProjectCoreImpl(projectId = projectId)

    suspend fun resolveImageConfigForPanelOverride(modelOverride: String, fallback: ImageModelConfig): ImageModelConfig = resolveImageConfigForPanelOverrideCoreImpl(modelOverride = modelOverride, fallback = fallback)

    suspend fun resolveFallbackImageConfig(fallback: ImageModelConfig): ImageModelConfig? = resolveFallbackImageConfigCoreImpl(fallback = fallback)

    suspend fun generateScriptAndStoryboard(
        projectId: String,
        premise: String,
        episodeCount: Int,
        shotsPerEpisode: Int
    ): ScriptGenerationOutput = generateScriptAndStoryboardCoreImpl(projectId = projectId, premise = premise, episodeCount = episodeCount, shotsPerEpisode = shotsPerEpisode)

    suspend fun generateNextEpisode(projectId: String): Result<Episode> = generateNextEpisodeCoreImpl(projectId = projectId)

    suspend fun importNovelAndSplitEpisodes(
        projectId: String,
        novelText: String,
        targetEpisodeCount: Int = 3,
        targetShotCount: Int = 0
    ): Result<List<Episode>> = importNovelAndSplitEpisodesCoreImpl(projectId = projectId, novelText = novelText, targetEpisodeCount = targetEpisodeCount, targetShotCount = targetShotCount)

    suspend fun importNovelBook(
        projectId: String,
        book: ParsedNovelBook
    ): Result<List<Episode>> = importNovelBookCoreImpl(projectId = projectId, book = book)

    suspend fun importNovelFile(
        projectId: String,
        file: File
    ): Result<ParsedNovelBook> = importNovelFileCoreImpl(projectId = projectId, file = file)

    suspend fun adaptImportedChapterFaithfully(
        episodeId: String,
        targetShotCount: Int = 0,
        revisionFeedback: String = "",
        onlyIfEmpty: Boolean = false,
        expectedProjectId: String? = null,
        expectedInput: ChapterAdaptationInput? = null
    ): Result<List<StoryboardShot>> = adaptImportedChapterFaithfullyCoreImpl(episodeId = episodeId, targetShotCount = targetShotCount, revisionFeedback = revisionFeedback, onlyIfEmpty = onlyIfEmpty, expectedProjectId = expectedProjectId, expectedInput = expectedInput)

    suspend fun batchAdaptChaptersFaithfully(
        projectId: String,
        episodeIds: List<String> = emptyList(),
        targetShotCount: Int = 0,
        maxConcurrency: Int = 1,
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
    ): Result<Int> = batchAdaptChaptersFaithfullyCoreImpl(projectId = projectId, episodeIds = episodeIds, targetShotCount = targetShotCount, maxConcurrency = maxConcurrency, onProgress = onProgress)

    suspend fun extractStoryBibleFromNovel(projectId: String): Result<Pair<Int, Int>> = extractStoryBibleFromNovelCoreImpl(projectId = projectId)

    fun buildStratifiedNovelSample(
        episodes: List<Episode>,
        fallbackLogline: String,
        maxChars: Int = 12_000
    ): String = buildStratifiedNovelSampleCoreImpl(episodes = episodes, fallbackLogline = fallbackLogline, maxChars = maxChars)

    suspend fun generateCharacterPortrait(characterId: String): Result<CharacterAsset> = generateCharacterPortraitCoreImpl(characterId = characterId)

    suspend fun generateSceneConceptArt(sceneId: String): Result<SceneAsset> = generateSceneConceptArtCoreImpl(sceneId = sceneId)

    suspend fun generateAllProjectCharacterPortraitsAndScenes(
        projectId: String,
        onProgress: (String) -> Unit = {}
    ): Result<Pair<Int, Int>> = generateAllProjectCharacterPortraitsAndScenesCoreImpl(projectId = projectId, onProgress = onProgress)

    suspend fun batchGenerateProjectVisualAssets(
        projectId: String,
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
    ): Result<Pair<Int, Int>> = batchGenerateProjectVisualAssetsCoreImpl(projectId = projectId, onProgress = onProgress)

    suspend fun resolveImageGenerationConcurrency(): Int = resolveImageGenerationConcurrencyCoreImpl()

    suspend fun resolveImageGenerationFailureThreshold(): Int = resolveImageGenerationFailureThresholdCoreImpl()

    suspend fun batchGenerateShotKeyframes(
        shotIds: List<String>,
        useFallbackModel: Boolean = false
    ): BatchShotGenerationResult = batchGenerateShotKeyframesCoreImpl(shotIds = shotIds, useFallbackModel = useFallbackModel)

    suspend fun generateShotKeyframe(shotId: String): Result<StoryboardShot> = generateShotKeyframeCoreImpl(shotId = shotId)

    suspend fun repairShotRegion(
        shotId: String,
        instruction: String,
        denoiseStrength: Float? = null,
        maskLocalPath: String? = null
    ): Result<StoryboardShot> = repairShotRegionCoreImpl(shotId = shotId, instruction = instruction, denoiseStrength = denoiseStrength, maskLocalPath = maskLocalPath)

    suspend fun generateShotKeyframeCandidates(
        shotId: String,
        count: Int
    ): Result<Int> = generateShotKeyframeCandidatesCoreImpl(shotId = shotId, count = count)

    suspend fun refineShotFaceDetail(
        shotId: String,
        denoiseStrength: Float = 0.32f
    ): Result<StoryboardShot> = refineShotFaceDetailCoreImpl(shotId = shotId, denoiseStrength = denoiseStrength)

    suspend fun refineShotBySemanticPreset(
        shotId: String,
        preset: com.huangguo.drama.domain.model.WebtoonRepairSemanticPreset,
        maskLocalPath: String? = null
    ): Result<StoryboardShot> = refineShotBySemanticPresetCoreImpl(shotId = shotId, preset = preset, maskLocalPath = maskLocalPath)

    suspend fun batchRefineShotFaceDetails(
        shotIds: Collection<String>,
        denoiseStrength: Float = 0.32f
    ): Result<Pair<Int, Int>> = batchRefineShotFaceDetailsCoreImpl(shotIds = shotIds, denoiseStrength = denoiseStrength)

    suspend fun insertWebtoonEmotionInsertAfter(
        afterShotId: String
    ): Result<StoryboardShot> = insertWebtoonEmotionInsertAfterCoreImpl(afterShotId = afterShotId)

    suspend fun uploadLocalImageToHost(imageFile: File): Result<String> = uploadLocalImageToHostCoreImpl(imageFile = imageFile)

    suspend fun exportProjectBackupJson(
        projectId: String,
        outputDir: File? = null
    ): Result<ProjectBackupSummary> = exportProjectBackupJsonCoreImpl(projectId = projectId, outputDir = outputDir)

    suspend fun importProjectBackupJson(backupFile: File): Result<DramaProject> = importProjectBackupJsonCoreImpl(backupFile = backupFile)

    suspend fun checkProjectLongFormReadiness(projectId: String): List<PreflightCheckItem> = checkProjectLongFormReadinessCoreImpl(projectId = projectId)

    suspend fun duplicateProject(projectId: String): Result<DramaProject> = duplicateProjectCoreImpl(projectId = projectId)

    suspend fun exportPortableProjectZip(projectId: String): Result<File> = exportPortableProjectZipCoreImpl(projectId = projectId)

    suspend fun exportPortableProjectArchive(
        projectId: String,
        outputZipFile: File
    ): Result<File> = exportPortableProjectArchiveCoreImpl(projectId = projectId, outputZipFile = outputZipFile)

    suspend fun importPortableProjectZip(zipFile: File): Result<DramaProject> = importPortableProjectZipCoreImpl(zipFile = zipFile)

    suspend fun importPortableProjectArchive(zipFile: File): Result<DramaProject> = importPortableProjectArchiveCoreImpl(zipFile = zipFile)

    suspend fun exportStoryboardScriptMarkdown(
        projectId: String,
        episodeId: String? = null
    ): Result<File> = exportStoryboardScriptMarkdownCoreImpl(projectId = projectId, episodeId = episodeId)

    suspend fun enqueueBatchAdaptChaptersWork(
        projectId: String,
        episodeIds: List<String> = emptyList(),
        targetShotCount: Int = 8,
        maxConcurrency: Int = 1,
        policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
    ): String = enqueueBatchAdaptChaptersWorkCoreImpl(projectId = projectId, episodeIds = episodeIds, targetShotCount = targetShotCount, maxConcurrency = maxConcurrency, policy = policy)

    suspend fun cleanupCompletedEpisodeTempCache(projectId: String): Result<Long> = cleanupCompletedEpisodeTempCacheCoreImpl(projectId = projectId)

    suspend fun inspectStorageUsage(): StorageUsageReport = inspectStorageUsageCoreImpl()

    suspend fun cleanupOrphanedTempFiles(): Result<Long> = cleanupOrphanedTempFilesCoreImpl()

    suspend fun setActiveDefaultProvider(providerId: String) = setActiveDefaultProviderCoreImpl(providerId = providerId)

    suspend fun saveLlmConfig(config: LlmModelConfig) = saveLlmConfigCoreImpl(config = config)

    suspend fun saveImageConfig(config: ImageModelConfig) = saveImageConfigCoreImpl(config = config)

    suspend fun saveImageHostConfig(config: ImageHostConfig) = saveImageHostConfigCoreImpl(config = config)

    suspend fun clearTaskLogs() = clearTaskLogsCoreImpl()

    suspend fun clearModelCallLogs(): Int = clearModelCallLogsCoreImpl()

    suspend fun probeLlmConnectivity(draft: LlmModelConfig? = null): Result<String> = probeLlmConnectivityCoreImpl(draft = draft)

    suspend fun probeImageConnectivity(draft: ImageModelConfig? = null): Result<String> = probeImageConnectivityCoreImpl(draft = draft)

    suspend fun probeImageHostConnectivity(draft: ImageHostConfig? = null): Result<String> = probeImageHostConnectivityCoreImpl(draft = draft)

    suspend fun importNovelDocxAsProject(
        inputStream: InputStream,
        defaultTitle: String,
        genre: DramaGenre = DramaGenre.NOVEL_GENERAL,
        aspectRatio: String = ComicAspectRatio.PORTRAIT_3_4.ratio
    ): Result<DramaProject> = importNovelDocxAsProjectCoreImpl(inputStream = inputStream, defaultTitle = defaultTitle, genre = genre, aspectRatio = aspectRatio)

    suspend fun importNovelMarkdownAsProject(
        rawText: String,
        defaultTitle: String,
        genre: DramaGenre = DramaGenre.NOVEL_GENERAL,
        aspectRatio: String = ComicAspectRatio.PORTRAIT_3_4.ratio
    ): Result<DramaProject> = importNovelMarkdownAsProjectCoreImpl(rawText = rawText, defaultTitle = defaultTitle, genre = genre, aspectRatio = aspectRatio)

    suspend fun exportStoryboardHtml(episodeId: String): Result<File> = exportStoryboardHtmlCoreImpl(episodeId = episodeId)

    suspend fun duplicateStoryboardShot(shotId: String,
        onCommitted: (StoryboardEditStep) -> Unit = {}): Result<StoryboardShot> = duplicateStoryboardShotCoreImpl(shotId = shotId, onCommitted = onCommitted)

    suspend fun updateProjectMetadata(
        projectId: String,
        title: String,
        genre: DramaGenre,
        aspectRatio: String,
        visualStyle: String? = null
    ): Result<DramaProject> = updateProjectMetadataCoreImpl(projectId = projectId, title = title, genre = genre, aspectRatio = aspectRatio, visualStyle = visualStyle)

    suspend fun batchDeleteEpisodes(
        projectId: String,
        episodeIds: List<String>
    ): Result<Int> = batchDeleteEpisodesCoreImpl(projectId = projectId, episodeIds = episodeIds)

    suspend fun updateEpisodeStoryMemory(
        episodeId: String,
        storyMemorySummary: String
    ): Result<Episode> = updateEpisodeStoryMemoryCoreImpl(episodeId = episodeId, storyMemorySummary = storyMemorySummary)

    suspend fun deriveSceneVariant(
        projectId: String,
        sceneId: String,
        variantLabel: String
    ): Result<SceneAsset> = deriveSceneVariantCoreImpl(projectId = projectId, sceneId = sceneId, variantLabel = variantLabel)

    suspend fun buildCharacterAppearanceIndex(projectId: String): Map<String, Pair<List<Int>, Int>> = buildCharacterAppearanceIndexCoreImpl(projectId = projectId)

    suspend fun findUnusedProjectAssets(projectId: String): UnusedProjectAssets = findUnusedProjectAssetsCoreImpl(projectId = projectId)

    suspend fun cleanupUnusedProjectAssets(projectId: String, preview: UnusedProjectAssets): Result<Int> = cleanupUnusedProjectAssetsCoreImpl(projectId = projectId, preview = preview)

    suspend fun cleanupUnusedProjectAssets(projectId: String): Result<Int> = cleanupUnusedProjectAssetsCoreImpl(projectId = projectId)

    fun getProjectGlossary(projectId: String): ProjectGlossaryConfig = getProjectGlossaryCoreImpl(projectId = projectId)

    suspend fun saveProjectGlossary(projectId: String, config: ProjectGlossaryConfig) = saveProjectGlossaryCoreImpl(projectId = projectId, config = config)

    suspend fun analyzeEpisodeNovelFidelity(episodeId: String): Result<NovelFidelityReport> = analyzeEpisodeNovelFidelityCoreImpl(episodeId = episodeId)

    suspend fun previewCompiledShotPrompt(
        projectId: String,
        shotId: String
    ): Result<CompiledPromptPreview> = previewCompiledShotPromptCoreImpl(projectId = projectId, shotId = shotId)

    suspend fun resolveContinuityDirectivesForShot(
        projectId: String,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset? = null
    ): String = resolveContinuityDirectivesForShotCoreImpl(projectId = projectId, shot = shot, characters = characters, scene = scene)

    fun primarySidecarStoreDir(): File = primarySidecarStoreDirCoreImpl()

    internal suspend fun removeLockedShotIds(shotIds: Set<String>) = removeLockedShotIdsCoreImpl(shotIds = shotIds)

    internal fun removeLastActiveEpisodeForProject(projectId: String) = removeLastActiveEpisodeForProjectCoreImpl(projectId = projectId)

    fun getLastActiveEpisodeId(projectId: String): String? = getLastActiveEpisodeIdCoreImpl(projectId = projectId)

    fun saveLastActiveEpisodeId(projectId: String, episodeId: String) = saveLastActiveEpisodeIdCoreImpl(projectId = projectId, episodeId = episodeId)

    suspend fun buildPublishMetadataKit(
        projectId: String,
        episodeIds: List<String> = emptyList()
    ): Result<String> = buildPublishMetadataKitCoreImpl(projectId = projectId, episodeIds = episodeIds)

    fun checkAvailableDiskSpaceBytes(): Long = checkAvailableDiskSpaceBytesCoreImpl()

    suspend fun summarizeModelCallLogs(): ModelCallStats = summarizeModelCallLogsCoreImpl()

    suspend fun getBackgroundWorkPolicy(): BackgroundWorkPolicy = getBackgroundWorkPolicyCoreImpl()

    suspend fun saveBackgroundWorkPolicy(policy: BackgroundWorkPolicy) = saveBackgroundWorkPolicyCoreImpl(policy = policy)

    suspend fun readActualCostLedgerEntries(): List<ActualCostLedgerEntry> = readActualCostLedgerEntriesCoreImpl()

    suspend fun summarizeActualCostLedger(recentLimit: Int = 20): ActualCostLedgerSummary = summarizeActualCostLedgerCoreImpl(recentLimit = recentLimit)

    suspend fun getProjectActualCostCny(projectId: String, strict: Boolean = false): Double = getProjectActualCostCnyCoreImpl(projectId = projectId, strict = strict)

    suspend fun assertWithinBudget(
        projectId: String,
        estimatedNextCostCny: Double,
        stageLabel: String
    ) = assertWithinBudgetCoreImpl(projectId = projectId, estimatedNextCostCny = estimatedNextCostCny, stageLabel = stageLabel)

    suspend fun exportActualCostLedgerCsv(): Result<File> = exportActualCostLedgerCsvCoreImpl()

    suspend fun clearActualCostLedger(): Int = clearActualCostLedgerCoreImpl()

    suspend fun exportSanitizedEngineConfigJson(includeSecrets: Boolean = false): String = exportSanitizedEngineConfigJsonCoreImpl(includeSecrets = includeSecrets)

    suspend fun importEngineConfigJson(jsonText: String): Result<Int> = importEngineConfigJsonCoreImpl(jsonText = jsonText)

    suspend fun pruneCompletedGenerationWork() = pruneCompletedGenerationWorkCoreImpl()

    suspend fun cancelAllGenerationWork(): Int = cancelAllGenerationWorkCoreImpl()

    internal fun stripNarrationPrefix(line: String): String? = stripNarrationPrefixCoreImpl(line = line)

    internal fun formatMediaTimestamp(ms: Long): String = formatMediaTimestampCoreImpl(ms = ms)

    internal fun sanitizeToken(raw: String, fallback: String): String = sanitizeTokenCoreImpl(raw = raw, fallback = fallback)

    internal fun isImageHostReady(hostCfg: ImageHostConfig): Boolean = isImageHostReadyCoreImpl(hostCfg = hostCfg)

    internal fun resolveExistingLocalFile(path: String): File? = resolveExistingLocalFileCoreImpl(path = path)

    internal fun resolveShotVideoFile(shot: StoryboardShot): File? = resolveShotVideoFileCoreImpl(shot = shot)

    internal fun isFileInsideDirectory(file: File, directory: File): Boolean = isFileInsideDirectoryCoreImpl(file = file, directory = directory)

    fun atomicCopyFile(source: File, target: File): File = atomicCopyFileCoreImpl(source = source, target = target)

    fun atomicWriteText(target: File, content: String): File = atomicWriteTextCoreImpl(target = target, content = content)

    fun replaceFileAtomically(tmpFile: File, target: File) = replaceFileAtomicallyCoreImpl(tmpFile = tmpFile, target = target)

    internal fun reorderPreferred(pool: List<String>, preferred: String): List<String> = reorderPreferredCoreImpl(pool = pool, preferred = preferred)

    suspend fun getShotReviewNotesForEpisode(episodeId: String): List<ShotReviewNote> = getShotReviewNotesForEpisodeCoreImpl(episodeId = episodeId)

    suspend fun getShotReviewNotesForProject(projectId: String): List<ShotReviewNote> = getShotReviewNotesForProjectCoreImpl(projectId = projectId)

    suspend fun addShotReviewNote(
        projectId: String,
        episodeId: String,
        shotId: String,
        tag: ReviewIssueTag,
        comment: String,
        timestampMs: Long = -1L
    ): ShotReviewNote = addShotReviewNoteCoreImpl(projectId = projectId, episodeId = episodeId, shotId = shotId, tag = tag, comment = comment, timestampMs = timestampMs)

    suspend fun toggleShotReviewNoteResolved(noteId: String, resolved: Boolean): ShotReviewNote? = toggleShotReviewNoteResolvedCoreImpl(noteId = noteId, resolved = resolved)

    suspend fun deleteShotReviewNote(noteId: String): Boolean = deleteShotReviewNoteCoreImpl(noteId = noteId)

    suspend fun generateCharacterTurnaroundSheet(
        projectId: String,
        characterId: String
    ): Result<File> = generateCharacterTurnaroundSheetCoreImpl(projectId = projectId, characterId = characterId)

    fun getCharacterTurnaroundFile(characterId: String): File? = getCharacterTurnaroundFileCoreImpl(characterId = characterId)

    suspend fun getTurnaroundCharacterIds(projectId: String): Set<String> = getTurnaroundCharacterIdsCoreImpl(projectId = projectId)

    suspend fun saveEpisodeSnapshot(
        projectId: String,
        episodeId: String,
        label: String
    ): Result<EpisodeSnapshot> = saveEpisodeSnapshotCoreImpl(projectId = projectId, episodeId = episodeId, label = label)

    suspend fun listEpisodeSnapshots(episodeId: String): List<EpisodeSnapshot> = listEpisodeSnapshotsCoreImpl(episodeId = episodeId)

    suspend fun restoreEpisodeSnapshot(
        episodeId: String,
        snapshotId: String
    ): Result<List<StoryboardShot>> = restoreEpisodeSnapshotCoreImpl(episodeId = episodeId, snapshotId = snapshotId)

    internal fun validateExistingMediaPath(rawPath: String): String = validateExistingMediaPathCoreImpl(rawPath = rawPath)

    suspend fun deleteEpisodeSnapshot(episodeId: String, snapshotId: String): Boolean = deleteEpisodeSnapshotCoreImpl(episodeId = episodeId, snapshotId = snapshotId)

    suspend fun previewBatchReplaceShots(
        projectId: String,
        episodeId: String?,
        findText: String,
        replaceText: String,
        scope: BatchReplaceFieldScope = BatchReplaceFieldScope.ALL,
        ignoreCase: Boolean = false
    ): BatchReplacePreview = previewBatchReplaceShotsCoreImpl(projectId = projectId, episodeId = episodeId, findText = findText, replaceText = replaceText, scope = scope, ignoreCase = ignoreCase)

    suspend fun applyBatchReplaceShots(
        projectId: String,
        episodeId: String?,
        findText: String,
        replaceText: String,
        scope: BatchReplaceFieldScope = BatchReplaceFieldScope.ALL,
        ignoreCase: Boolean = false
    ): Result<BatchReplacePreview> = applyBatchReplaceShotsCoreImpl(projectId = projectId, episodeId = episodeId, findText = findText, replaceText = replaceText, scope = scope, ignoreCase = ignoreCase)

    suspend fun getProjectStyleControls(projectId: String): ProjectStyleControls = getProjectStyleControlsCoreImpl(projectId = projectId)

    suspend fun updateProjectStyleControls(
        projectId: String,
        moodboardLocalPath: String = "",
        moodboardUrl: String = "",
        globalSeed: Long? = null
    ): ProjectStyleControls = updateProjectStyleControlsCoreImpl(projectId = projectId, moodboardLocalPath = moodboardLocalPath, moodboardUrl = moodboardUrl, globalSeed = globalSeed)

    suspend fun preflightAgentSlots(): PreflightAgentSlots? = preflightAgentSlotsCoreImpl()

    fun getProviderHealthStatuses(): List<ProviderHealthStatus> = getProviderHealthStatusesCoreImpl()

    fun resetProviderCircuit(providerId: String? = null) = resetProviderCircuitCoreImpl(providerId = providerId)

    suspend fun getCharacterVoiceSpeedMap(): Map<String, Float> = getCharacterVoiceSpeedMapCoreImpl()

    suspend fun getCharacterVoiceSpeed(characterId: String): Float = getCharacterVoiceSpeedCoreImpl(characterId = characterId)

    suspend fun updateCharacterVoiceSpeed(characterId: String, speed: Float): Float = updateCharacterVoiceSpeedCoreImpl(characterId = characterId, speed = speed)

    suspend fun <T> captureShotEdit(
        episodeId: String, edit: suspend () -> T
    ): Triple<List<StoryboardShot>, T, List<StoryboardShot>> = captureShotEditCoreImpl(episodeId = episodeId, edit = edit)

    internal suspend fun <T> changeShotLocks(change: suspend (MutableSet<String>) -> T): T = changeShotLocksCoreImpl(change = change)

    internal suspend fun <T> requireRoomTransaction(block: suspend () -> T): T = requireRoomTransactionCoreImpl(block = block)

    suspend fun <T> runInRoomTransaction(block: suspend () -> T): T = runInRoomTransactionCoreImpl(block = block)

    internal suspend fun <T : Any> saveProducedMedia(
        file: File,
        missingMessage: String,
        write: suspend () -> T?
    ): T = saveProducedMediaCoreImpl(file = file, missingMessage = missingMessage, write = write)

    companion object {
        const val LIVE_ACTION_VISUAL_STYLE =
            "真人影视级写实，ARRI 35mm/85mm浅景深，真实皮肤纹理与自然毛孔，自然电影光影"
        internal const val MAX_SHOT_TAKE_HISTORY = 5
        internal const val MAX_HTML_INLINE_IMAGE_BYTES = 2L * 1024L * 1024L
        private val DIALOGUE_SPEAKER_LINE_REGEX = Regex("""^\s*([^：:\n]{1,16})[：:]\s*(.+)$""")

        fun parseDialogueTurns(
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
