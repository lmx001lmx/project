package com.huangguo.drama

import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.DiagnosticBundleExporter
import com.huangguo.drama.data.ProjectLifecycleRecord
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.cleanupOrphanedStorage
import com.huangguo.drama.data.inspectOrphanedStorage
import com.huangguo.drama.data.projectLifecycleStore
import com.huangguo.drama.data.projectModelRoutingStore
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.ui.models.Wave8EncryptedBackupUiState
import com.huangguo.drama.ui.models.Wave8StorageAndDiagnosticsUiState
import com.huangguo.drama.ui.workbench.Wave8StudioModalHost
import com.huangguo.drama.ui.workbench.buildStudioWave8Actions
import com.huangguo.drama.ui.workbench.discardWorkerCheckpoint
import com.huangguo.drama.ui.workbench.loadWorkerCheckpointUiItems
import com.huangguo.drama.work.BatchGenerationWorker
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ContinuityCategory
import com.huangguo.drama.data.ContinuityEntry
import com.huangguo.drama.data.PresetCategory
import com.huangguo.drama.data.PromptPreset
import com.huangguo.drama.data.analyzeProjectCharacterRelations
import com.huangguo.drama.data.applyPromptPresetToEpisodeShots
import com.huangguo.drama.data.autoCastProjectVoices
import com.huangguo.drama.data.buildProjectPublishPackage
import com.huangguo.drama.data.cleanupObsoleteShotTakes
import com.huangguo.drama.data.continuityStore
import com.huangguo.drama.data.exportActualCostLedgerCsv
import com.huangguo.drama.data.exportEpisodeAssSubtitles
import com.huangguo.drama.data.exportEpisodeFcpXmlBundle
import com.huangguo.drama.data.exportProjectFcpXmlBundle
import com.huangguo.drama.data.exportEpisodeStoryboardPdfBundle
import com.huangguo.drama.data.listShotTakeCandidates
import com.huangguo.drama.data.presetStore
import com.huangguo.drama.data.selectShotFinalTake
import com.huangguo.drama.data.ProjectTemplateManager
import com.huangguo.drama.data.StoryboardUndoRedoManager
import com.huangguo.drama.data.UndoRedoState
import com.huangguo.drama.data.analyzeEpisodePacing
import com.huangguo.drama.data.applyProjectStyleTemplate
import com.huangguo.drama.data.autoOptimizeEpisodePacing
import com.huangguo.drama.data.autoSanitizeEpisodePrompts
import com.huangguo.drama.data.createProjectFromStyleTemplate
import com.huangguo.drama.data.exportCurrentProjectAsTemplate
import com.huangguo.drama.data.lintEpisodePrompts
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.media.AssSubtitleExporter
import com.huangguo.drama.media.ExportDeliveryHelper
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.ui.workbench.ContinuityCategoryUi
import com.huangguo.drama.ui.workbench.ContinuityStateUiItem
import com.huangguo.drama.ui.workbench.ProjectStudioWave3Actions
import com.huangguo.drama.ui.workbench.PromptPresetUiItem
import kotlinx.coroutines.CancellationException
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import kotlinx.coroutines.CoroutineScope
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.queue.GenerationQueueScreen
import com.huangguo.drama.ui.queue.QueueTaskItem
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.ProjectStudioScreen
import com.huangguo.drama.ui.workbench.ProjectStudioWave2Actions
import com.huangguo.drama.ui.workbench.WorkbenchProjectsScreen
import com.huangguo.drama.work.BackgroundDeviceProbe
import com.huangguo.drama.work.BackgroundDeviceState
import com.huangguo.drama.work.BackgroundJobSpec
import com.huangguo.drama.work.BackgroundWorkPolicy
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.QueueWaitingReasonResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class MainActivity : ComponentActivity() {
    private var pendingExternalUri by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )
        extractExternalImportUri(intent)?.let { pendingExternalUri = it }
        val app = application as HuangguoApp
        setContent {
            HuangguoTheme {
                HuangguoRootApp(
                    repository = app.repository,
                    onSpeakDialogue = { text -> app.ttsHelper.speakDialogue(text) },
                    pendingExternalUri = pendingExternalUri,
                    onExternalUriConsumed = { pendingExternalUri = null },
                    onRenderingActiveChanged = { rendering ->
                        if (rendering) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractExternalImportUri(intent)?.let { pendingExternalUri = it }
    }
}

private fun extractExternalImportUri(intent: Intent?): Uri? {
    if (intent == null) return null
    return when (intent.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
        }
        else -> null
    }
}

private fun resolveUriDisplayName(context: Context, uri: Uri): String {
    val queried = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }.getOrNull()
    return queried?.trim()?.takeIf { it.isNotEmpty() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
}

private suspend fun importNovelFileCreatingProject(
    repository: DramaRepository,
    file: File,
    defaultTitle: String,
    genre: DramaGenre,
    aspectRatio: String,
    narratorVoiceId: String,
    providerId: String
): Result<DramaProject> {
    return runCatching {
        val safeTitle = defaultTitle.trim().ifBlank { file.nameWithoutExtension.ifBlank { "导入小说项目" } }
        val created = repository.createProject(
            title = safeTitle,
            genre = genre,
            logline = "从本地小说文件《$safeTitle》导入的长篇影视项目",
            visualStyle = "电影级真人写实质感，35mm自然光影，16:9长篇小说影视化构图",
            providerId = providerId
        )
        val resolvedRatio = VideoAspectRatio.fromRatio(aspectRatio).ratio
        val resolvedVoice = narratorVoiceId.trim().ifBlank { created.narratorVoiceId }
        if (resolvedRatio != created.aspectRatio || resolvedVoice != created.narratorVoiceId) {
            repository.updateProjectProductionSettings(
                projectId = created.id,
                aspectRatio = resolvedRatio,
                narratorVoiceId = resolvedVoice,
                storyBibleNotes = created.storyBibleNotes
            )
        }
        val importRes = repository.importNovelFile(created.id, file)
        if (importRes.isFailure) {
            runCatching { repository.deleteProject(created.id) }
            throw importRes.exceptionOrNull() ?: IllegalStateException("小说解析失败")
        }
        val book = importRes.getOrThrow()
        val finalTitle = book.bookTitle.trim().ifBlank { safeTitle }
        if (finalTitle != created.title) {
            repository.updateProjectMetadata(created.id, finalTitle, genre, resolvedRatio).getOrElse { created }
        } else {
            created
        }
    }
}

private suspend fun importExternalUri(
    context: Context,
    repository: DramaRepository,
    uri: Uri,
    activeProviderId: String
): Result<DramaProject> {
    val displayName = resolveUriDisplayName(context, uri)
    val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
    val rawExt = displayName.substringAfterLast('.', "").lowercase()
    val ext = when {
        rawExt in setOf("txt", "epub", "docx", "md", "markdown", "zip") -> rawExt
        mimeType.contains("zip") && !mimeType.contains("epub") -> "zip"
        mimeType.contains("epub") -> "epub"
        mimeType.contains("wordprocessingml") -> "docx"
        mimeType.contains("markdown") -> "md"
        mimeType.contains("text/plain") -> "txt"
        else -> rawExt
    }
    val defaultTitle = displayName.substringBeforeLast('.').trim().ifBlank { "外部导入项目" }
    var tempFile: File? = null
    return try {
        when (ext) {
            "zip" -> {
                val cached = File(context.cacheDir, "ext_import_${System.currentTimeMillis()}.zip")
                tempFile = cached
                val copied = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        cached.outputStream().use { output -> input.copyTo(output) }
                        true
                    } ?: false
                }
                if (!copied || !cached.exists() || cached.length() == 0L) {
                    Result.failure(IllegalStateException("无法读取外部工程包 (.zip)"))
                } else {
                    repository.importPortableProjectZip(cached)
                }
            }
            "docx" -> {
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                }
                if (bytes == null || bytes.isEmpty()) {
                    Result.failure(IllegalStateException("无法读取外部 Word 文档 (.docx)"))
                } else {
                    repository.importNovelDocxAsProject(
                        inputStream = bytes.inputStream(),
                        defaultTitle = defaultTitle
                    )
                }
            }
            "md", "markdown" -> {
                val rawText = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.orEmpty()
                if (rawText.isBlank()) {
                    Result.failure(IllegalStateException("外部 Markdown 文件为空"))
                } else {
                    repository.importNovelMarkdownAsProject(
                        rawText = rawText,
                        defaultTitle = defaultTitle
                    )
                }
            }
            "txt", "epub" -> {
                val cached = File(context.cacheDir, "ext_novel_${System.currentTimeMillis()}.$ext")
                tempFile = cached
                val copied = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        cached.outputStream().use { output -> input.copyTo(output) }
                        true
                    } ?: false
                }
                if (!copied || !cached.exists() || cached.length() == 0L) {
                    Result.failure(IllegalStateException("无法读取外部小说文件 (.$ext)"))
                } else {
                    importNovelFileCreatingProject(
                        repository = repository,
                        file = cached,
                        defaultTitle = defaultTitle,
                        genre = DramaGenre.GOD_OF_WAR,
                        aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
                        narratorVoiceId = "zh_male_narrator_warm",
                        providerId = activeProviderId
                    )
                }
            }
            else -> Result.failure(IllegalStateException("不支持的外部文件格式${if (ext.isNotBlank()) " (.$ext)" else ""}，仅支持 .txt / .epub / .docx / .md / .zip"))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    } finally {
        tempFile?.let { runCatching { it.delete() } }
    }
}

internal enum class TopTab(val route: String, val label: String, val icon: ImageVector) {
    WORKBENCH("workbench", "工作台", HuangguoIcons.MovieCreation),
    QUEUE("queue", "生成队列", HuangguoIcons.AutoAwesome),
    MODELS("models", "模型引擎", HuangguoIcons.Tune)
}

private val TOP_TAB_ROUTES: Set<String> = TopTab.entries.map { it.route }.toSet()

internal fun buildPlayerRoute(dramaId: String, episodeNumber: Int? = null): String {
    val encodedId = Uri.encode(dramaId.trim())
    return if (episodeNumber != null && episodeNumber > 0) {
        "player/$encodedId?episode=$episodeNumber"
    } else {
        "player/$encodedId"
    }
}

internal fun buildStudioRoute(projectId: String): String =
    "studio/${Uri.encode(projectId.trim())}"

private fun WorkInfo.toQueueTaskItem(
    episodeTitleById: Map<String, String> = emptyMap(),
    projectTitleById: Map<String, String> = emptyMap(),
    policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
    deviceState: BackgroundDeviceState = BackgroundDeviceState.UNKNOWN
): QueueTaskItem {
    val jobSpec = BackgroundJobSpec.fromTags(tags)
    val workName = jobSpec?.workName
        ?: progress.getString(BatchGenerationWorker.KEY_WORK_NAME)
        ?: outputData.getString(BatchGenerationWorker.KEY_WORK_NAME)
        ?: ""
    val rawMode = progress.getString(BatchGenerationWorker.KEY_MODE)
        ?: outputData.getString(BatchGenerationWorker.KEY_MODE)
        ?: jobSpec?.mode
        ?: ""
    val resolvedMode = when {
        rawMode == BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT ||
            tags.any {
                it == BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT ||
                    it.startsWith("auto_produce_project_") ||
                    it.startsWith("auto_project_")
            } -> BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT
        rawMode == BatchGenerationWorker.MODE_MERGE_LONG_FILM ||
            tags.any { it.startsWith("merge_long_film_") } -> BatchGenerationWorker.MODE_MERGE_LONG_FILM
        rawMode == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS ||
            tags.any { it.startsWith("batch_adapt_") } -> BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS
        rawMode == BatchGenerationWorker.MODE_ASSEMBLE_EPISODE ||
            tags.any { it.startsWith("assemble_ep_") } -> BatchGenerationWorker.MODE_ASSEMBLE_EPISODE
        rawMode == BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE ||
            tags.any { it.startsWith("auto_produce_") } -> BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE
        else -> BatchGenerationWorker.MODE_SHOTS_ONLY
    }
    val isProjectScoped = resolvedMode == BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT ||
        resolvedMode == BatchGenerationWorker.MODE_MERGE_LONG_FILM ||
        resolvedMode == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS
    val targetId = if (isProjectScoped) {
        jobSpec?.projectId?.takeIf { it.isNotBlank() }
            ?: progress.getString(BatchGenerationWorker.KEY_PROJECT_ID)?.takeIf { it.isNotBlank() }
            ?: outputData.getString(BatchGenerationWorker.KEY_PROJECT_ID)?.takeIf { it.isNotBlank() }
    } else {
        jobSpec?.episodeId?.takeIf { it.isNotBlank() }
            ?: progress.getString(BatchGenerationWorker.KEY_EPISODE_ID)?.takeIf { it.isNotBlank() }
            ?: outputData.getString(BatchGenerationWorker.KEY_EPISODE_ID)?.takeIf { it.isNotBlank() }
    } ?: tags.firstOrNull {
        it.startsWith("auto_produce_project_") ||
            it.startsWith("auto_project_") ||
            it.startsWith("merge_long_film_") ||
            it.startsWith("batch_adapt_") ||
            it.startsWith("assemble_ep_") ||
            it.startsWith("batch_ep_") ||
            it.startsWith("auto_produce_")
    }
        ?.removePrefix("auto_produce_project_")
        ?.removePrefix("auto_project_")
        ?.removePrefix("merge_long_film_")
        ?.removePrefix("batch_adapt_")
        ?.removePrefix("assemble_ep_")
        ?.removePrefix("batch_ep_")
        ?.removePrefix("auto_produce_")
        ?: id.toString().take(8)
    val stage = progress.getString(BatchGenerationWorker.KEY_STAGE).orEmpty()
    val defaultProgress = if (state == WorkInfo.State.SUCCEEDED) 100 else 0
    val percent = progress.getInt(BatchGenerationWorker.KEY_PROGRESS_PERCENT, defaultProgress).coerceIn(0, 100)
    val isRunning = state == WorkInfo.State.RUNNING ||
        state == WorkInfo.State.ENQUEUED ||
        state == WorkInfo.State.BLOCKED
    val ignoresPowerLimits = tags.contains(BatchGenerationScheduler.TAG_IGNORE_POWER_LIMITS)
    val waitingReason = if (state == WorkInfo.State.ENQUEUED) {
        QueueWaitingReasonResolver.resolvePrimaryReason(policy, deviceState, ignoresPowerLimits)
    } else {
        ""
    }
    val canRunNow = state == WorkInfo.State.ENQUEUED &&
        !ignoresPowerLimits &&
        QueueWaitingReasonResolver.canRunNowByIgnoringPowerLimits(policy, deviceState)
    val stateLabel = when (state) {
        WorkInfo.State.ENQUEUED -> "排队等待中"
        WorkInfo.State.RUNNING -> if (stage.isNotBlank()) "执行中 · $stage" else "执行中"
        WorkInfo.State.SUCCEEDED -> "已完成"
        WorkInfo.State.FAILED -> "执行失败"
        WorkInfo.State.BLOCKED -> "等待依赖"
        WorkInfo.State.CANCELLED -> "已取消"
    }
    val projLabel = projectTitleById[targetId]
        ?: episodeTitleById[targetId]
        ?: "项目 #${targetId.removePrefix("proj_").take(8)}"
    val epLabel = episodeTitleById[targetId]
        ?: "剧集 #${targetId.removePrefix("ep_").take(8)}"
    val title = when (resolvedMode) {
        BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT -> "全书后台多章连制 · $projLabel"
        BatchGenerationWorker.MODE_MERGE_LONG_FILM -> "后台长片合集 · $projLabel"
        BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS -> "后台批量改编 · $projLabel"
        BatchGenerationWorker.MODE_ASSEMBLE_EPISODE -> "后台单集成片 · $epLabel"
        BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE -> "全自动出片 · $epLabel"
        else -> "批量分镜生成 · $epLabel"
    }
    val errorMessage = outputData.getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        ?: progress.getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        ?: ""
    val errorCategory = outputData.getString(BatchGenerationWorker.KEY_ERROR_CATEGORY)
        ?: progress.getString(BatchGenerationWorker.KEY_ERROR_CATEGORY)
        ?: ""
    return QueueTaskItem(
        id = id.toString(),
        title = title,
        stateLabel = stateLabel,
        progressPercent = percent,
        isRunning = isRunning,
        workMode = resolvedMode,
        waitingReason = waitingReason,
        canRunNow = canRunNow,
        workName = workName,
        errorMessage = errorMessage,
        errorCategory = errorCategory
    )
}

@Composable
fun HuangguoRootApp(
    repository: DramaRepository,
    onSpeakDialogue: (String) -> Unit,
    pendingExternalUri: Uri? = null,
    onExternalUriConsumed: () -> Unit = {},
    onRenderingActiveChanged: (Boolean) -> Unit = {}
) {
    val navController = rememberNavController()
    val scope = rememberCoroutineScope()

    val projects by repository.projectsFlow.collectAsState(initial = emptyList())
    val projectShotProgress by repository.observeAllProjectShotProgress().collectAsState(initial = emptyMap())
    val dramas by repository.theaterDramasFlow.collectAsState(initial = emptyList())
    val allEpisodes by repository.allTheaterEpisodesFlow.collectAsState(initial = emptyList())
    val followedDramas by repository.followedDramasFlow.collectAsState(initial = emptyList())
    val watchHistory by repository.watchHistoryFlow.collectAsState(initial = emptyList())
    val videoConfigs by repository.videoConfigsFlow.collectAsState(initial = emptyList())
    val context = LocalContext.current
    val llmConfig by repository.llmConfigFlow.collectAsState(initial = LlmModelConfig())
    val imageConfig by repository.imageConfigFlow.collectAsState(initial = ImageModelConfig())
    val ttsConfig by repository.ttsConfigFlow.collectAsState(initial = TtsModelConfig())
    val lipSyncConfig by repository.lipSyncConfigFlow.collectAsState(initial = LipSyncModelConfig())
    val imageHostConfig by repository.imageHostConfigFlow.collectAsState(initial = ImageHostConfig())
    val activeProviderId by repository.activeProviderIdFlow.collectAsState(initial = VideoProviderType.LOCAL_DEMO.id)
    val taskLogs by repository.taskLogsFlow.collectAsState(initial = emptyList())
    val readyVideoUris by repository.readyVideoUris.collectAsState()
    val backgroundPolicy by repository.backgroundWorkPolicyFlow
        .collectAsState(initial = BackgroundWorkPolicy.SAFE_DEFAULT)
    var backgroundDeviceState by remember { mutableStateOf(BackgroundDeviceState.UNKNOWN) }

    LaunchedEffect(context) {
        while (true) {
            backgroundDeviceState = runCatching { BackgroundDeviceProbe.read(context) }
                .getOrDefault(BackgroundDeviceState.UNKNOWN)
            delay(5_000L)
        }
    }

    val batchWorkInfos by remember(context) {
        runCatching {
            WorkManager.getInstance(context)
                .getWorkInfosByTagFlow(BatchGenerationWorker::class.java.name)
        }.getOrElse { flowOf(emptyList()) }
    }.collectAsState(initial = emptyList())

    val episodeTitleById = remember(allEpisodes) {
        allEpisodes.associate { it.id to "第${it.episodeNumber}集 ${it.title}" }
    }
    val projectTitleById = remember(projects) {
        projects.associate { it.id to it.title }
    }
    val queueTasks = remember(batchWorkInfos, episodeTitleById, projectTitleById, backgroundPolicy, backgroundDeviceState) {
        batchWorkInfos
            .sortedByDescending { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
            .map {
                it.toQueueTaskItem(
                    episodeTitleById = episodeTitleById,
                    projectTitleById = projectTitleById,
                    policy = backgroundPolicy,
                    deviceState = backgroundDeviceState
                )
            }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = currentRoute in TOP_TAB_ROUTES
    var isCreatingProject by remember { mutableStateOf(false) }
    var externalImportBanner by remember { mutableStateOf<String?>(null) }
    var backgroundNotice by remember { mutableStateOf<String?>(null) }
    val projectProgressMap by repository.observeAllProjectEpisodeProgress().collectAsState(initial = emptyMap())
    val undoRedoManager = remember { StoryboardUndoRedoManager() }
    var selectedPublishPlatform by remember { mutableStateOf(PublishPlatformPreset.BILIBILI_1080P) }
    var templateRefreshTick by remember { mutableIntStateOf(0) }
    val availableStyleTemplates = remember(context, templateRefreshTick) {
        (ProjectTemplateManager.builtInTemplates() +
            ProjectTemplateManager.listSavedTemplates(File(context.filesDir, "templates")))
            .distinctBy { it.templateId }
            .map { it.templateId to it.name }
    }



    LaunchedEffect(pendingExternalUri) {
        val uri = pendingExternalUri ?: return@LaunchedEffect
        externalImportBanner = "正在导入外部文件..."
        try {
            val result = importExternalUri(
                context = context,
                repository = repository,
                uri = uri,
                activeProviderId = activeProviderId
            )
            result.onSuccess { imported ->
                externalImportBanner = "已导入外部项目：${imported.title}"
                navController.navigate(buildStudioRoute(imported.id))
            }.onFailure { err ->
                externalImportBanner = "外部文件导入失败：${err.message ?: "格式无效"}"
            }
        } finally {
            onExternalUriConsumed()
        }
    }

    fun navigateTopTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        containerColor = HuangguoColors.ObsidianBg,
        bottomBar = {
            if (showBottomBar) {
                HuangguoBottomBar(
                    currentRoute = currentRoute,
                    runningQueueCount = queueTasks.count { it.isRunning },
                    onSelectTab = { navigateTopTab(it.route) }
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopTab.WORKBENCH.route,
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = if (showBottomBar) innerPadding.calculateBottomPadding() else 0.dp)
        ) {
            composable(TopTab.WORKBENCH.route) {
                var lifecycleRecords by remember {
                    mutableStateOf<Map<String, ProjectLifecycleRecord>>(
                        runCatching { repository.projectLifecycleStore(context.filesDir).loadAll() }.getOrElse { emptyMap() }
                    )
                }
                fun refreshLifecycleRecords() {
                    lifecycleRecords = runCatching {
                        repository.projectLifecycleStore(context.filesDir).loadAll()
                    }.getOrElse { emptyMap() }
                }
                WorkbenchProjectsScreen(
                    projects = projects,
                    videoConfigs = videoConfigs,
                    activeDefaultProviderId = activeProviderId,
                    onOpenProject = { projectId ->
                        if (projectId.isNotBlank()) navController.navigate(buildStudioRoute(projectId))
                    },
                    onCreateProject = { title, genre, logline, style, providerId ->
                        if (!isCreatingProject) {
                            scope.launch {
                                isCreatingProject = true
                                try {
                                    val created = repository.createProject(title, genre, logline, style, providerId)
                                    repository.generateScriptAndStoryboard(created.id, logline, 2, 4)
                                    navController.navigate(buildStudioRoute(created.id))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                } finally {
                                    isCreatingProject = false
                                }
                            }
                        }
                    },
                    onDeleteProject = { id ->
                        scope.launch { repository.deleteProject(id) }
                    },
                    onGoToModelHub = { navigateTopTab(TopTab.MODELS.route) },
                    onImportProjectBackup = { backupFile ->
                        repository.importProjectBackupJson(backupFile)
                    },
                    onCreateProjectWithAspectRatio = { title, genre, logline, style, providerId, aspectRatio ->
                        if (!isCreatingProject) {
                            scope.launch {
                                isCreatingProject = true
                                try {
                                    val created = repository.createProject(title, genre, logline, style, providerId)
                                    if (aspectRatio.isNotBlank() && aspectRatio != created.aspectRatio) {
                                        repository.updateProjectProductionSettings(
                                            created.id,
                                            aspectRatio,
                                            created.narratorVoiceId,
                                            created.storyBibleNotes
                                        )
                                    }
                                    repository.generateScriptAndStoryboard(created.id, logline, 2, 4)
                                    navController.navigate(buildStudioRoute(created.id))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                } finally {
                                    isCreatingProject = false
                                }
                            }
                        }
                    },
                    onDuplicateProject = { projId ->
                        repository.duplicateProject(projId)
                    },
                    onImportPortableZip = { zipFile ->
                        repository.importPortableProjectZip(zipFile)
                    },
                    projectProgressMap = projectProgressMap,
                    onUpdateProjectMetadata = { projectId, title, genre, aspectRatio ->
                        repository.updateProjectMetadata(projectId, title, genre, aspectRatio)
                    },
                    onImportNovelDocx = { inputStream, defaultTitle, genre, aspectRatio, narratorVoiceId ->
                        repository.importNovelDocxAsProject(
                            inputStream = inputStream,
                            defaultTitle = defaultTitle,
                            genre = genre,
                            aspectRatio = aspectRatio,
                            narratorVoiceId = narratorVoiceId
                        )
                    },
                    onImportNovelMarkdown = { rawText, defaultTitle, genre, aspectRatio, narratorVoiceId ->
                        repository.importNovelMarkdownAsProject(
                            rawText = rawText,
                            defaultTitle = defaultTitle,
                            genre = genre,
                            aspectRatio = aspectRatio,
                            narratorVoiceId = narratorVoiceId
                        )
                    },
                    onImportNovelFileAsProject = { file, defaultTitle, genre, aspectRatio, narratorVoiceId ->
                        importNovelFileCreatingProject(
                            repository = repository,
                            file = file,
                            defaultTitle = defaultTitle,
                            genre = genre,
                            aspectRatio = aspectRatio,
                            narratorVoiceId = narratorVoiceId,
                            providerId = activeProviderId
                        )
                    },
                    projectShotProgress = projectShotProgress,
                    availableTemplates = availableStyleTemplates,
                    onCreateProjectWithTemplate = { title, templateId ->
                        if (!isCreatingProject) {
                            scope.launch {
                                isCreatingProject = true
                                try {
                                    val templatesDir = File(context.filesDir, "templates")
                                    val allTemplates = ProjectTemplateManager.builtInTemplates() +
                                        ProjectTemplateManager.listSavedTemplates(templatesDir)
                                    val matchedTemplate = allTemplates.firstOrNull { it.templateId == templateId }
                                        ?: ProjectTemplateManager.builtInTemplates().first()
                                    val created = repository.createProjectFromStyleTemplate(
                                        title = title,
                                        template = matchedTemplate,
                                        baseDir = context.filesDir,
                                        providerId = activeProviderId
                                    )
                                    navController.navigate(buildStudioRoute(created.id))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                } finally {
                                    isCreatingProject = false
                                }
                            }
                        }
                    },
                    lifecycleRecords = lifecycleRecords,
                    onTogglePinProject = { projectId, pinned ->
                        runCatching { repository.projectLifecycleStore(context.filesDir).setPinned(projectId, pinned) }
                        refreshLifecycleRecords()
                    },
                    onToggleArchiveProject = { projectId, archived ->
                        runCatching { repository.projectLifecycleStore(context.filesDir).setArchived(projectId, archived) }
                        refreshLifecycleRecords()
                    },
                    onSoftDeleteProject = { projectId ->
                        runCatching { repository.projectLifecycleStore(context.filesDir).softDeleteProject(projectId) }
                        refreshLifecycleRecords()
                    },
                    onRestoreProject = { projectId ->
                        runCatching { repository.projectLifecycleStore(context.filesDir).restoreProject(projectId) }
                        refreshLifecycleRecords()
                    },
                    onPurgeTrashedProject = { projectId ->
                        scope.launch {
                            runCatching { repository.deleteProject(projectId) }
                            runCatching { repository.projectLifecycleStore(context.filesDir).purgeRecord(projectId) }
                            refreshLifecycleRecords()
                        }
                    },
                    onUpdateProjectTags = { projectId, tags ->
                        runCatching { repository.projectLifecycleStore(context.filesDir).setTags(projectId, tags) }
                        refreshLifecycleRecords()
                    }
                )
            }

            composable(TopTab.QUEUE.route) {
                var checkpointItems by remember(batchWorkInfos.map { it.id to it.state }) {
                    mutableStateOf(loadWorkerCheckpointUiItems(context))
                }
                GenerationQueueScreen(
                    activeTasks = queueTasks,
                    taskLogs = taskLogs,
                    projects = projects,
                    onCancelTask = { taskId ->
                        runCatching {
                            WorkManager.getInstance(context).cancelWorkById(UUID.fromString(taskId))
                        }
                    },
                    onOpenProject = { projectId ->
                        if (projectId.isNotBlank()) navController.navigate(buildStudioRoute(projectId))
                    },
                    onGoToModelHub = { navigateTopTab(TopTab.MODELS.route) },
                    onGoToWorkbench = { navigateTopTab(TopTab.WORKBENCH.route) },
                    onPruneCompletedWork = { repository.pruneCompletedGenerationWork() },
                    onCancelAllWork = { repository.cancelAllGenerationWork() },
                    onRetryAllFailed = {
                        val failedWorks = batchWorkInfos.filter { it.state == WorkInfo.State.FAILED }
                        var requeuedCount = 0
                        failedWorks.forEach { workInfo ->
                            val workName = BatchGenerationScheduler.runNowIgnoringPowerLimits(
                                context = context,
                                tags = workInfo.tags,
                                policy = backgroundPolicy
                            )
                            if (workName != null) {
                                requeuedCount++
                            }
                        }
                        backgroundNotice = if (requeuedCount == 0) {
                            "当前没有可重跑的失败后台任务"
                        } else {
                            "已重新入队 $requeuedCount 个失败后台任务"
                        }
                    },
                    onExportCostLedgerCsv = {
                        val ledgerFile = File(context.filesDir, "actual_cost_ledger.jsonl")
                        val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                        val outCsv = File(exportDir, "cost_ledger_${System.currentTimeMillis()}.csv")
                        repository.exportActualCostLedgerCsv(ledgerFile, outCsv).absolutePath
                    },
                    onRunNowTask = { taskId ->
                        val workInfo = batchWorkInfos.firstOrNull { it.id.toString() == taskId }
                        if (workInfo == null) {
                            backgroundNotice = "未找到该后台任务，可能已被系统回收"
                        } else {
                            val workName = BatchGenerationScheduler.runNowIgnoringPowerLimits(
                                context = context,
                                tags = workInfo.tags,
                                policy = backgroundPolicy
                            )
                            backgroundNotice = if (workName == null) {
                                "无法还原该任务参数，请重新发起后台出片"
                            } else {
                                "已忽略充电与电量限制重新排队（网络策略仍然生效）"
                            }
                        }
                    },
                    onRetryTask = { taskId ->
                        val workInfo = batchWorkInfos.firstOrNull { it.id.toString() == taskId }
                        if (workInfo == null) {
                            backgroundNotice = "未找到该失败任务，可能已被系统回收"
                        } else {
                            val workName = BatchGenerationScheduler.runNowIgnoringPowerLimits(
                                context = context,
                                tags = workInfo.tags,
                                policy = backgroundPolicy
                            )
                            backgroundNotice = if (workName == null) {
                                "无法还原该任务参数，请重新发起后台任务"
                            } else {
                                "已重新入队后台任务：$workName"
                            }
                        }
                    },
                    pausedCheckpoints = checkpointItems,
                    onPauseActiveBatch = { targetKey ->
                        val matchedWork = batchWorkInfos.firstOrNull { info ->
                            info.id.toString() == targetKey ||
                                BackgroundJobSpec.fromTags(info.tags)?.workName == targetKey ||
                                info.tags.contains(targetKey)
                        }
                        val fallbackSpec = matchedWork?.let { BackgroundJobSpec.fromTags(it.tags) }
                        val resolvedWorkName = fallbackSpec?.workName?.ifBlank { targetKey } ?: targetKey
                        runCatching {
                            BatchGenerationScheduler.pauseWork(
                                context = context,
                                workName = resolvedWorkName,
                                fallbackSpec = fallbackSpec
                            )
                        }
                        checkpointItems = loadWorkerCheckpointUiItems(context)
                        backgroundNotice = "已暂停后台任务并保存断点：$resolvedWorkName"
                    },
                    onResumeCheckpoint = { item ->
                        runCatching {
                            BatchGenerationScheduler.resumeWork(
                                context = context,
                                workName = item.workName,
                                policy = backgroundPolicy
                            )
                        }
                        checkpointItems = loadWorkerCheckpointUiItems(context)
                        backgroundNotice = "已从断点恢复后台任务：${item.workName}"
                    },
                    onDiscardCheckpoint = { workName ->
                        discardWorkerCheckpoint(context, workName)
                        checkpointItems = loadWorkerCheckpointUiItems(context)
                        backgroundNotice = "已丢弃后台断点：$workName"
                    }
                )
            }

            composable(
                route = "studio/{projectId}",
                arguments = listOf(navArgument("projectId") { type = NavType.StringType })
            ) { entry ->
                StudioRouteContent(
                    projectId = entry.arguments?.getString("projectId").orEmpty(),
                    repository = repository,
                    context = context,
                    scope = scope,
                    videoConfigs = videoConfigs,
                    backgroundPolicy = backgroundPolicy,
                    undoRedoManager = undoRedoManager,
                    availableStyleTemplates = availableStyleTemplates,
                    selectedPublishPlatform = selectedPublishPlatform,
                    onSelectPublishPlatform = { selectedPublishPlatform = it },
                    onTemplateRefresh = { templateRefreshTick++ },
                    onBack = { navController.popBackStack() },
                    onSpeakDialogue = onSpeakDialogue,
                    onGoToModelHub = { navigateTopTab(TopTab.MODELS.route) },
                    onOpenTheater = { navigateTopTab(TopTab.WORKBENCH.route) },
                    onRenderingActiveChanged = onRenderingActiveChanged
                )
            }

            composable(TopTab.MODELS.route) {
                var lastCrashLog by remember(context) {
                    mutableStateOf(runCatching { HuangguoApp.readLastCrashLog(context) }.getOrDefault(""))
                }
                var modelCallStats by remember { mutableStateOf<ModelCallStats?>(null) }
                var ledgerSummary by remember { mutableStateOf<ActualCostLedgerSummary?>(null) }
                var maxVideoConcurrency by remember { mutableIntStateOf(2) }
                val wave8ConfigStore = remember(context) { SecureConfigStore(context) }
                val audioHostConfig by repository.audioHostConfigFlow.collectAsState(initial = AudioHostConfig())
                val costGovernanceConfig by repository.costGovernanceConfigFlow.collectAsState(initial = CostGovernanceConfig())
                var encryptedBackupState by remember { mutableStateOf(Wave8EncryptedBackupUiState()) }
                var storageDiagnosticsState by remember { mutableStateOf(Wave8StorageAndDiagnosticsUiState()) }
                var pendingImportPassphrase by remember { mutableStateOf<CharArray?>(null) }
                DisposableEffect(Unit) {
                    onDispose {
                        pendingImportPassphrase?.fill('\u0000')
                        pendingImportPassphrase = null
                    }
                }
                val encryptedConfigImportLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    val heldPassphrase = pendingImportPassphrase
                    pendingImportPassphrase = null
                    if (uri == null || heldPassphrase == null) {
                        heldPassphrase?.fill('\u0000')
                        return@rememberLauncherForActivityResult
                    }
                    scope.launch {
                        encryptedBackupState = encryptedBackupState.copy(isImporting = true, isError = false, statusMessage = null)
                        val result = try {
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                        ?: throw IllegalStateException("无法读取所选的 .hgcfg 备份文件")
                                    require(bytes.isNotEmpty()) { "所选 .hgcfg 备份文件为空" }
                                    wave8ConfigStore.importEncryptedConfigBytes(bytes, String(heldPassphrase)).getOrThrow()
                                }
                            }
                        } finally {
                            heldPassphrase.fill('\u0000')
                        }
                        encryptedBackupState = result.fold(
                            onSuccess = { count ->
                                encryptedBackupState.copy(
                                    isImporting = false,
                                    isError = false,
                                    statusMessage = "已恢复加密配置（导入 $count 项）"
                                )
                            },
                            onFailure = { err ->
                                encryptedBackupState.copy(
                                    isImporting = false,
                                    isError = true,
                                    statusMessage = "导入失败：${err.message ?: "口令错误或文件损坏"}"
                                )
                            }
                        )
                    }
                }
                var providerHealthStatuses by remember {
                    mutableStateOf<List<ProviderHealthStatus>>(
                        runCatching { repository.getVideoProviderHealthStatuses() }.getOrElse { emptyList() }
                    )
                }
                LaunchedEffect(taskLogs.size) {
                    modelCallStats = runCatching { repository.summarizeModelCallLogs() }.getOrNull()
                    ledgerSummary = runCatching { repository.summarizeActualCostLedger() }.getOrNull()
                    providerHealthStatuses = runCatching { repository.getVideoProviderHealthStatuses() }.getOrElse { emptyList() }
                }
                LaunchedEffect(Unit) {
                    maxVideoConcurrency = runCatching { repository.getMaxVideoConcurrency() }.getOrDefault(2)
                }
                val preflightProject = projects.firstOrNull()
                var preflightEpisodes by remember(preflightProject?.id) { mutableStateOf<List<com.huangguo.drama.domain.model.Episode>>(emptyList()) }
                var preflightShots by remember(preflightProject?.id) { mutableStateOf<List<com.huangguo.drama.domain.model.StoryboardShot>>(emptyList()) }
                var preflightContinuityWarnings by remember(preflightProject?.id) { mutableStateOf<List<String>>(emptyList()) }
                LaunchedEffect(preflightProject?.id) {
                    val pid = preflightProject?.id ?: return@LaunchedEffect
                    preflightEpisodes = runCatching { repository.observeEpisodes(pid).first() }.getOrElse { emptyList() }
                    preflightShots = runCatching { repository.observeProjectShots(pid).first() }.getOrElse { emptyList() }
                    preflightContinuityWarnings = runCatching {
                        repository.continuityStore(context.filesDir)
                            .detectContinuityWarnings(pid, preflightEpisodes.map { it.toEntity() })
                            .map { "${it.title}：${it.detail}" }
                    }.getOrElse { emptyList() }
                }
                ModelHubAndProfileScreen(
                    videoConfigs = videoConfigs,
                    activeDefaultProviderId = activeProviderId,
                    llmConfig = llmConfig,
                    taskLogs = taskLogs,
                    followedDramas = followedDramas,
                    allDramas = dramas,
                    watchHistory = watchHistory,
                    onSaveVideoConfig = { cfg -> scope.launch { repository.saveVideoModelConfig(cfg) } },
                    onSetDefaultProvider = { id -> scope.launch { repository.setActiveDefaultProvider(id) } },
                    onTestProvider = { cfg -> repository.testProviderConnection(cfg) },
                    onSaveLlmConfig = { cfg -> scope.launch { repository.saveLlmConfig(cfg) } },
                    onClearLogs = { scope.launch { repository.clearTaskLogs() } },
                    onPlayDrama = {},
                    onResumeDrama = { _, _ -> },
                    imageConfig = imageConfig,
                    ttsConfig = ttsConfig,
                    lipSyncConfig = lipSyncConfig,
                    imageHostConfig = imageHostConfig,
                    onSaveImageConfig = { cfg -> scope.launch { repository.saveImageConfig(cfg) } },
                    onSaveTtsConfig = { cfg -> scope.launch { repository.saveTtsConfig(cfg) } },
                    onSaveLipSyncConfig = { cfg -> scope.launch { repository.saveLipSyncConfig(cfg) } },
                    onSaveImageHostConfig = { cfg -> scope.launch { repository.saveImageHostConfig(cfg) } },
                    onProbeLlmConnectivity = { repository.probeLlmConnectivity() },
                    onProbeImageConnectivity = { repository.probeImageConnectivity() },
                    onClearModelLogs = { repository.clearModelCallLogs() },
                    onProbeTtsConnectivity = { repository.probeTtsConnectivity() },
                    onProbeImageHostConnectivity = { repository.probeImageHostConnectivity() },
                    onInspectStorageUsage = { repository.inspectStorageUsage() },
                    onCleanupOrphanedTempFiles = { repository.cleanupOrphanedTempFiles() },
                    lastCrashLog = lastCrashLog,
                    onClearCrashLog = {
                        runCatching { HuangguoApp.clearLastCrashLog(context) }
                        lastCrashLog = ""
                    },
                    onProbeVideoConnectivity = { repository.probeVideoConnectivity() },
                    onProbeLipSyncConnectivity = { repository.probeLipSyncConnectivity() },
                    modelCallStats = modelCallStats,
                    maxVideoConcurrency = maxVideoConcurrency,
                    onSaveMaxVideoConcurrency = { limit ->
                        repository.setMaxVideoConcurrency(limit)
                        maxVideoConcurrency = runCatching { repository.getMaxVideoConcurrency() }.getOrDefault(limit)
                    },
                    onApplyProfilePreset = { preset ->
                        repository.applyProductionProfilePreset(preset).also {
                            maxVideoConcurrency = runCatching { repository.getMaxVideoConcurrency() }.getOrDefault(maxVideoConcurrency)
                        }
                    },
                    onExportSanitizedConfig = {
                        repository.exportSanitizedEngineConfigJson(includeSecrets = false)
                    },
                    onImportConfigJson = { jsonText ->
                        repository.importEngineConfigJson(jsonText)
                    },
                    backgroundWorkPolicy = backgroundPolicy,
                    onSaveBackgroundWorkPolicy = { policy ->
                        repository.saveBackgroundWorkPolicy(policy)
                    },
                    ledgerSummary = ledgerSummary,
                    onRefreshLedger = { repository.summarizeActualCostLedger() },
                    onExportLedgerCsv = { repository.exportActualCostLedgerCsv() },
                    onClearLedger = { repository.clearActualCostLedger() },
                    providerHealthStatuses = providerHealthStatuses,
                    onResetProviderCircuit = { providerId ->
                        runCatching { repository.resetVideoProviderCircuit(providerId) }
                        providerHealthStatuses = runCatching { repository.getVideoProviderHealthStatuses() }.getOrElse { emptyList() }
                    },
                    activeProject = preflightProject,
                    activeEpisodes = preflightEpisodes,
                    activeShots = preflightShots,
                    activeContinuityWarnings = preflightContinuityWarnings,
                    audioHostConfig = audioHostConfig,
                    onSaveAudioHostConfig = { cfg ->
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                runCatching { repository.saveAudioHostConfig(cfg) }
                            }
                        }
                    },
                    costGovernanceConfig = costGovernanceConfig,
                    onSaveCostGovernanceConfig = { cfg ->
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                runCatching { repository.saveCostGovernanceConfig(cfg) }
                            }
                        }
                    },
                    encryptedBackupState = encryptedBackupState,
                    onExportEncryptedConfig = { passphrase ->
                        scope.launch {
                            encryptedBackupState = encryptedBackupState.copy(isExporting = true, isError = false, statusMessage = null)
                            val result = try {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        val bytes = wave8ConfigStore.exportEncryptedConfigBytes(String(passphrase)).getOrThrow()
                                        val outDir = File(context.filesDir, "exports").apply { mkdirs() }
                                        val outFile = File(outDir, "config_backup_${System.currentTimeMillis()}.hgcfg")
                                        outFile.writeBytes(bytes)
                                        outFile
                                    }
                                }
                            } finally {
                                passphrase.fill('\u0000')
                            }
                            encryptedBackupState = result.fold(
                                onSuccess = { f ->
                                    ExportDeliveryHelper.shareFile(context, f, "分享加密配置备份")
                                    encryptedBackupState.copy(
                                        isExporting = false,
                                        isError = false,
                                        lastExportFileName = f.name,
                                        statusMessage = "已导出加密配置：${f.name}"
                                    )
                                },
                                onFailure = { err ->
                                    encryptedBackupState.copy(
                                        isExporting = false,
                                        isError = true,
                                        statusMessage = "导出失败：${err.message ?: "未知错误"}"
                                    )
                                }
                            )
                        }
                    },
                    onImportEncryptedConfig = { passphrase ->
                        pendingImportPassphrase?.fill('\u0000')
                        pendingImportPassphrase = passphrase.copyOf()
                        passphrase.fill('\u0000')
                        encryptedConfigImportLauncher.launch(arrayOf("*/*"))
                    },
                    storageAndDiagnosticsState = storageDiagnosticsState,
                    onScanOrphanedStorage = {
                        scope.launch {
                            storageDiagnosticsState = storageDiagnosticsState.copy(isScanningStorage = true, isError = false)
                            val report = withContext(Dispatchers.IO) {
                                runCatching { repository.inspectOrphanedStorage(includeCacheDir = true) }
                            }
                            storageDiagnosticsState = report.fold(
                                onSuccess = { r ->
                                    storageDiagnosticsState.copy(
                                        isScanningStorage = false,
                                        storageReport = r,
                                        statusMessage = "扫描完成：发现 ${r.orphanedFileCount} 个孤儿文件"
                                    )
                                },
                                onFailure = { err ->
                                    storageDiagnosticsState.copy(
                                        isScanningStorage = false,
                                        isError = true,
                                        statusMessage = "扫描失败：${err.message ?: "未知错误"}"
                                    )
                                }
                            )
                        }
                    },
                    onCleanupOrphanedStorage = {
                        scope.launch {
                            storageDiagnosticsState = storageDiagnosticsState.copy(isCleaningStorage = true, isError = false)
                            val cleaned = withContext(Dispatchers.IO) {
                                repository.cleanupOrphanedStorage(includeCacheDir = true)
                            }
                            storageDiagnosticsState = cleaned.fold(
                                onSuccess = { res ->
                                    val refreshed = withContext(Dispatchers.IO) {
                                        runCatching { repository.inspectOrphanedStorage(includeCacheDir = true) }.getOrNull()
                                    }
                                    storageDiagnosticsState.copy(
                                        isCleaningStorage = false,
                                        storageReport = refreshed,
                                        lastCleanupResult = res,
                                        statusMessage = "已清理 ${res.deletedFileCount} 个孤儿文件"
                                    )
                                },
                                onFailure = { err ->
                                    storageDiagnosticsState.copy(
                                        isCleaningStorage = false,
                                        isError = true,
                                        statusMessage = "清理失败：${err.message ?: "未知错误"}"
                                    )
                                }
                            )
                        }
                    },
                    onExportDiagnosticBundle = {
                        scope.launch {
                            storageDiagnosticsState = storageDiagnosticsState.copy(isExportingDiagnostics = true, isError = false)
                            val res = withContext(Dispatchers.IO) {
                                runCatching {
                                    DiagnosticBundleExporter.exportDiagnosticBundle(
                                        context = context,
                                        configStore = wave8ConfigStore,
                                        taskLogs = taskLogs
                                    ).getOrThrow()
                                }
                            }
                            storageDiagnosticsState = res.fold(
                                onSuccess = { bundle ->
                                    ExportDeliveryHelper.shareFile(context, bundle.zipFile, "分享脱敏诊断包")
                                    storageDiagnosticsState.copy(
                                        isExportingDiagnostics = false,
                                        lastDiagnosticResult = bundle,
                                        statusMessage = "已导出脱敏诊断包：${bundle.zipFile.name}"
                                    )
                                },
                                onFailure = { err ->
                                    storageDiagnosticsState.copy(
                                        isExportingDiagnostics = false,
                                        isError = true,
                                        statusMessage = "导出诊断包失败：${err.message ?: "未知错误"}"
                                    )
                                }
                            )
                        }
                    }
                )
            }
        }
    }

    if (!externalImportBanner.isNullOrBlank()) {
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(HuangguoColors.SurfaceCard)
                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = externalImportBanner.orEmpty(),
                color = HuangguoColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "关闭",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable { externalImportBanner = null }
                    .padding(start = 10.dp)
            )
        }
    }

    if (!backgroundNotice.isNullOrBlank()) {
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(HuangguoColors.SurfaceCard)
                .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = backgroundNotice.orEmpty(),
                color = HuangguoColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "关闭",
                color = HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable { backgroundNotice = null }
                    .padding(start = 10.dp)
            )
        }
    }
    }
}

@Composable
private fun HuangguoBottomBar(
    currentRoute: String?,
    runningQueueCount: Int = 0,
    onSelectTab: (TopTab) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFAFFFFFF))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(HuangguoColors.BorderSubtle)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(vertical = 7.dp, horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TopTab.entries.forEach { tab ->
                val selected = currentRoute == tab.route
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelectTab(tab) }
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = if (selected) {
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 14.dp, vertical = 4.dp)
                        } else {
                            Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                        }
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                            modifier = Modifier.size(21.dp)
                        )
                        if (tab == TopTab.QUEUE && runningQueueCount > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(HuangguoColors.MangoGold)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = tab.label,
                        color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun StudioRouteContent(
    projectId: String,
    repository: DramaRepository,
    context: Context,
    scope: CoroutineScope,
    videoConfigs: List<VideoModelConfig>,
    backgroundPolicy: BackgroundWorkPolicy,
    undoRedoManager: StoryboardUndoRedoManager,
    availableStyleTemplates: List<Pair<String, String>>,
    selectedPublishPlatform: PublishPlatformPreset,
    onSelectPublishPlatform: (PublishPlatformPreset) -> Unit,
    onTemplateRefresh: () -> Unit,
    onBack: () -> Unit,
    onSpeakDialogue: (String) -> Unit,
    onGoToModelHub: () -> Unit,
    onOpenTheater: () -> Unit,
    onRenderingActiveChanged: (Boolean) -> Unit
) {
    val project by repository.observeProject(projectId).collectAsState(initial = null)
    val chars by repository.observeCharacters(projectId).collectAsState(initial = emptyList())
    val scenes by repository.observeScenes(projectId).collectAsState(initial = emptyList())
    val takes by repository.observeProjectTakes(projectId).collectAsState(initial = emptyList())
    val eps by repository.observeEpisodes(projectId).collectAsState(initial = emptyList())
    val shots by repository.observeProjectShots(projectId).collectAsState(initial = emptyList())
    var bookRemainingCost by remember(projectId) { mutableStateOf<ProductionCostEstimate?>(null) }
    var projectActualCostCny by remember(projectId) { mutableStateOf<Double?>(null) }
    var longFormReadinessItems by remember(projectId) { mutableStateOf<List<PreflightCheckItem>>(emptyList()) }
    var lockedShotIds by remember(projectId) { mutableStateOf<Set<String>>(emptySet()) }
    var availableDiskSpaceBytes by remember(projectId) { mutableLongStateOf(-1L) }
    var characterAppearanceIndex by remember(projectId) {
        mutableStateOf<Map<String, Pair<List<Int>, Int>>>(emptyMap())
    }
    var unusedProjectAssets by remember(projectId) { mutableStateOf<UnusedProjectAssets?>(null) }
    var projectGlossary by remember(projectId) { mutableStateOf<ProjectGlossaryConfig?>(null) }
    var showWave8GlobalSearch by remember(projectId) { mutableStateOf(false) }
    var wave8RewriteShotId by remember(projectId) { mutableStateOf<String?>(null) }
    var showWave8ModelRouting by remember(projectId) { mutableStateOf(false) }
    var wave8JumpTarget by remember(projectId) { mutableStateOf<Pair<String, String>?>(null) }
    var wave8ProjectRouting by remember(projectId) {
        mutableStateOf(
            if (projectId.isNotBlank()) {
                runCatching { repository.projectModelRoutingStore(context.filesDir).getEffectiveRouting(projectId) }
                    .getOrElse { ProjectModelRoutingConfig(projectId = projectId) }
            } else ProjectModelRoutingConfig(projectId = projectId)
        )
    }
    var reviewNotesByShotId by remember(projectId) {
        mutableStateOf<Map<String, List<ShotReviewNote>>>(emptyMap())
    }
    val studioLlmConfig by repository.llmConfigFlow.collectAsState(initial = LlmModelConfig())
    val studioImageConfig by repository.imageConfigFlow.collectAsState(initial = ImageModelConfig())
    val initialEpisodeId = remember(projectId) {
        if (projectId.isNotBlank()) repository.getLastActiveEpisodeId(projectId) else null
    }

    DisposableEffect(projectId) {
        onDispose { onRenderingActiveChanged(false) }
    }

    LaunchedEffect(projectId, showWave8GlobalSearch, shots.size) {
        if (projectId.isNotBlank()) {
            reviewNotesByShotId = runCatching {
                repository.getShotReviewNotesForProject(projectId).groupBy { it.shotId }
            }.getOrElse { emptyMap() }
        }
    }

    LaunchedEffect(projectId, eps.size, shots.size, chars.size, scenes.size) {
        if (projectId.isNotBlank()) {
            bookRemainingCost = runCatching {
                repository.estimateBookRemainingCost(projectId)
            }.getOrNull()
            projectActualCostCny = runCatching {
                repository.getProjectActualCostCny(projectId)
            }.getOrNull()
            longFormReadinessItems = runCatching {
                repository.checkProjectLongFormReadiness(projectId)
            }.getOrElse { emptyList() }
            lockedShotIds = runCatching {
                repository.getLockedShotIds()
            }.getOrElse { emptySet() }
            availableDiskSpaceBytes = runCatching {
                repository.checkAvailableDiskSpaceBytes()
            }.getOrDefault(-1L)
            characterAppearanceIndex = runCatching {
                repository.buildCharacterAppearanceIndex(projectId)
            }.getOrElse { emptyMap() }
            unusedProjectAssets = runCatching {
                repository.findUnusedProjectAssets(projectId)
            }.getOrNull()
            projectGlossary = runCatching {
                repository.getProjectGlossary(projectId)
            }.getOrNull()
        }
    }

    val activeProj = project
    if (activeProj != null) {
        var wave3RefreshTick by remember(projectId) { mutableIntStateOf(0) }
        var wave3ContinuityItems by remember(projectId) { mutableStateOf<List<ContinuityStateUiItem>>(emptyList()) }
        var wave3ContinuityWarningCount by remember(projectId) { mutableIntStateOf(0) }
        var wave3ContinuityWarningSummary by remember(projectId) { mutableStateOf("") }
        var wave3PromptPresets by remember(projectId) { mutableStateOf<List<PromptPresetUiItem>>(emptyList()) }
        var wave3CharAnalyticsSummary by remember(projectId) { mutableStateOf("") }
        var activeStudioEpisodeId by remember(projectId) { mutableStateOf(initialEpisodeId.orEmpty()) }
        var undoStateVersion by remember(projectId) { mutableIntStateOf(0) }
        var wave5PromptLintSummary by remember(projectId) { mutableStateOf("") }
        var wave5PromptRiskyCount by remember(projectId) { mutableIntStateOf(0) }
        var wave5PromptHighRiskCount by remember(projectId) { mutableIntStateOf(0) }
        var wave5PacingScore by remember(projectId) { mutableStateOf<Int?>(null) }
        var wave5PacingSummary by remember(projectId) { mutableStateOf("") }
        val currentEpisodeIdForUndo = activeStudioEpisodeId.ifBlank { eps.firstOrNull()?.id.orEmpty() }
        val undoRedoState = remember(currentEpisodeIdForUndo, undoStateVersion) {
            if (currentEpisodeIdForUndo.isNotBlank()) {
                undoRedoManager.getState(currentEpisodeIdForUndo)
            } else {
                UndoRedoState()
            }
        }

        LaunchedEffect(projectId, eps.size, shots.size, chars.size, wave3RefreshTick) {
            val cStore = repository.continuityStore(context.filesDir)
            val epEntities = eps.sortedBy { it.episodeNumber }.map { it.toEntity() }
            val entries = cStore.listEntries(projectId)
            val warnings = cStore.detectContinuityWarnings(projectId, epEntities)
            wave3ContinuityWarningCount = warnings.size
            wave3ContinuityWarningSummary = warnings.firstOrNull()?.let { "${it.title}：${it.detail}" }.orEmpty()
            wave3ContinuityItems = entries.map { entry ->
                ContinuityStateUiItem(
                    id = entry.id,
                    category = when (entry.category) {
                        ContinuityCategory.COSTUME -> ContinuityCategoryUi.COSTUME
                        ContinuityCategory.INJURY_MAKEUP -> ContinuityCategoryUi.INJURY
                        ContinuityCategory.PROP -> ContinuityCategoryUi.PROP
                        ContinuityCategory.WEATHER_TIME -> ContinuityCategoryUi.WEATHER
                        ContinuityCategory.LOCATION_STATE,
                        ContinuityCategory.AGE_STAGE -> ContinuityCategoryUi.OTHER
                    },
                    subject = entry.subjectName,
                    description = entry.description,
                    startEpisodeIndex = entry.startEpisodeIndex,
                    endEpisodeIndex = entry.endEpisodeIndex,
                    isWarning = warnings.any { w -> w.detail.contains(entry.subjectName) },
                    warningMessage = warnings.firstOrNull { w -> w.detail.contains(entry.subjectName) }?.detail.orEmpty()
                )
            }
            val pStore = repository.presetStore(context.filesDir)
            wave3PromptPresets = pStore.listAllPresets().map { p ->
                PromptPresetUiItem(
                    id = p.id,
                    name = p.name,
                    category = p.category.label,
                    promptSnippet = p.promptSuffix,
                    cameraSpec = listOf(p.lensSpec, p.lightingSpec).filter { it.isNotBlank() }.joinToString(" · "),
                    isBuiltIn = p.isBuiltIn
                )
            }
            wave3CharAnalyticsSummary = runCatching {
                repository.analyzeProjectCharacterRelations(projectId).summaryText
            }.getOrDefault("")
        }
        val episodeProgressById by repository
            .observeProjectEpisodeProgress(activeProj.id)
            .collectAsState(initial = emptyMap())
        ProjectStudioScreen(
            project = activeProj,
            characters = chars,
            episodes = eps,
            allShots = shots,
            videoConfigs = videoConfigs,
            onBack = onBack,
            onGenerateScript = { premise, epCount, shotsPerEp ->
                repository.generateScriptAndStoryboard(projectId, premise, epCount, shotsPerEp)
            },
            onSaveCharacter = { ch -> scope.launch { repository.saveCharacter(ch) } },
            onDeleteCharacter = { chId -> scope.launch { repository.deleteCharacter(chId) } },
            onSaveShot = { shot ->
                val epId = shot.episodeId
                val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                val afterShots = beforeShots.map { if (it.id == shot.id) shot else it }
                if (epId.isNotBlank() && beforeShots.isNotEmpty() && beforeShots != afterShots) {
                    undoRedoManager.recordEdit(
                        episodeId = epId,
                        label = "编辑分镜 #${shot.shotIndex}",
                        beforeShots = beforeShots,
                        afterShots = afterShots
                    )
                    activeStudioEpisodeId = epId
                    undoStateVersion++
                }
                scope.launch { repository.saveShot(shot) }
            },
            onDeleteShot = { shotId ->
                val target = shots.firstOrNull { it.id == shotId }
                if (target != null) {
                    val epId = target.episodeId
                    val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                    val afterShots = beforeShots.filterNot { it.id == shotId }
                    if (epId.isNotBlank() && beforeShots != afterShots) {
                        undoRedoManager.recordEdit(
                            episodeId = epId,
                            label = "删除分镜 #${target.shotIndex}",
                            beforeShots = beforeShots,
                            afterShots = afterShots
                        )
                        activeStudioEpisodeId = epId
                        undoStateVersion++
                    }
                }
                scope.launch { repository.deleteShot(shotId) }
            },
            onGenerateShotVideo = { shotId -> repository.generateShotVideo(shotId) },
            onBatchGenerateEpisode = { epId -> repository.generateAllShotsInEpisode(epId) },
            onAssembleEpisode = { epId, burnSubtitles, bgmFile, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    onProgress = onProgress
                )
            },
            onPublishToTheater = { epId ->
                repository.publishEpisodeToTheater(projectId, epId).map { }
            },
            onSpeakDialogue = onSpeakDialogue,
            onGoToModelHub = onGoToModelHub,
            onOpenTheater = onOpenTheater,
            scenes = scenes,
            takes = takes,
            onSaveScene = { sc -> scope.launch { repository.saveScene(sc) } },
            onDeleteScene = { scId -> scope.launch { repository.deleteScene(scId) } },
            onGenerateKeyframe = { shotId -> repository.generateShotKeyframe(shotId) },
            onExtractPrevTailFrame = { shotId -> repository.extractPreviousTailFrameToShot(shotId) },
            onGenerateShotAudio = { shotId -> repository.generateShotAudio(shotId) },
            onApplyLipSync = { shotId -> repository.applyLipSyncToShot(shotId) },
            onUploadLocalImage = { file -> repository.uploadLocalImageToHost(file) },
            onAutoProduceEpisode = { epId, onProg ->
                repository.produceEpisodeAuto(episodeId = epId, onProgress = onProg)
            },
            onSelectShotTake = { shotId, take -> scope.launch { repository.selectShotTake(shotId, take) } },
            onEnqueueBackgroundBatch = { epId ->
                BatchGenerationScheduler.enqueueEpisode(context, epId, policy = backgroundPolicy)
            },
            onExportJianyingDraft = { epId -> repository.exportJianyingDraft(epId) },
            onGenerateCharacterPortrait = { charId -> repository.generateCharacterPortrait(charId) },
            onGenerateSceneConceptArt = { sceneId -> repository.generateSceneConceptArt(sceneId) },
            onExportEpisodeSrt = { epId -> repository.exportEpisodeSrt(epId) },
            onAutoProduceEpisodeWithOptions = { epId, enableAutoLipSync, onProg ->
                repository.produceEpisodeAuto(
                    episodeId = epId,
                    enableAutoLipSync = enableAutoLipSync,
                    onProgress = onProg
                )
            },
            onAssembleEpisodeWithBgmVolume = { epId, burnSubtitles, bgmFile, bgmVolume, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = bgmVolume,
                    onProgress = onProgress
                )
            },
            onAssembleEpisodeWithOptions = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, filmColorGrade ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = bgmVolume,
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade
                )
            },
            onReorderShot = { epId, shotId, moveUp ->
                val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                repository.reorderShot(epId, shotId, moveUp).also { res ->
                    if (res && beforeShots.isNotEmpty()) {
                        val afterShots = runCatching { repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex } }.getOrElse { beforeShots }
                        if (beforeShots != afterShots) {
                            undoRedoManager.recordEdit(
                                episodeId = epId,
                                label = if (moveUp) "上移分镜" else "下移分镜",
                                beforeShots = beforeShots,
                                afterShots = afterShots
                            )
                            activeStudioEpisodeId = epId
                            undoStateVersion++
                        }
                    }
                }
            },
            onGenerateBuiltInBgm = { epId, preset ->
                repository.generateBuiltInBgm(epId, preset)
            },
            onUpdateCharacterOutfitState = { charId, outfitState ->
                repository.updateCharacterOutfitState(projectId, charId, outfitState)
            },
            onBindCharacterVoiceRef = { charId, audioFile ->
                repository.bindCharacterVoiceReference(projectId, charId, audioFile)
            },
            onUpdateShotSfxTransition = { shotId, sfxCue, transitionType ->
                repository.updateShotSfxAndTransition(shotId, sfxCue, transitionType)
            },
            onGenerateCoverPoster = { epId ->
                repository.generateEpisodeCoverPoster(epId)
            },
            onExportJianyingZip = { epId, bgmFile ->
                repository.exportJianyingDraftZip(epId, bgmFile)
            },
            onUpdateShotTimeline = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
                repository.updateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
            },
            onUpdateEpisodeSubtitleStyle = { epId, styleId ->
                repository.updateEpisodeSubtitleStyle(epId, styleId)
            },
            onUpdateEpisodeBgmPath = { epId, bgmPath ->
                repository.updateEpisodeBgmPath(epId, bgmPath)
            },
            onLoadEpisodeBgmPath = { epId -> repository.getEpisodeBgmPath(epId) },
            onGenerateNextEpisode = { projId ->
                repository.generateNextEpisode(projId)
            },
            onInspectExportedEpisode = { epId ->
                repository.inspectExportedEpisode(epId)
            },
            onApplyLiveActionPreset = { projId ->
                repository.applyLiveActionStylePreset(projId)
            },
            onBatchGenerateCharactersAndScenes = { projId ->
                repository.generateAllProjectCharacterPortraitsAndScenes(projId)
            },
            onAutoProduceAllEpisodes = { projId, burnSubtitles, enableAutoLipSync, onProg ->
                repository.autoProduceAllEpisodes(
                    projectId = projId,
                    burnSubtitles = burnSubtitles,
                    enableAutoLipSync = enableAutoLipSync,
                    onProgress = onProg
                )
            },
            onAuditionCharacterVoice = { charId, sampleLine ->
                repository.auditionCharacterVoice(charId, sampleLine)
            },
            onImportNovelSplitEpisodes = { projId, novelText, episodeCount ->
                repository.importNovelAndSplitEpisodes(projId, novelText, episodeCount)
            },
            onUpdateShotLastFrame = { shotId, lastFrameUrl ->
                repository.updateShotLastFrame(shotId, lastFrameUrl)
            },
            onEnqueueBackgroundProduction = { epId ->
                BatchGenerationScheduler.enqueueAutoProduceEpisode(
                    context = context,
                    episodeId = epId,
                    policy = backgroundPolicy
                )
            },
            onEstimateEpisodeCost = { epId ->
                repository.estimateEpisodeProductionCost(epId)
            },
            onExportProjectBackup = { projId ->
                repository.exportProjectBackupJson(projId)
            },
            onRetryFailedShots = { epId ->
                repository.retryFailedShotsInEpisode(epId)
            },
            onImportNovelFile = { projId, file ->
                repository.importNovelFile(projId, file).map { book ->
                    "已导入《${book.bookTitle}》共 ${book.chapters.size} 章（${book.totalWordCount} 字）"
                }
            },
            onUpdateProjectSettings = { projId, aspectRatio, narratorVoiceId, storyBibleNotes ->
                scope.launch {
                    repository.updateProjectProductionSettings(
                        projId,
                        aspectRatio,
                        narratorVoiceId,
                        storyBibleNotes
                    )
                }
            },
            onAdaptChapterFaithfully = { epId, targetShotCount ->
                repository.adaptImportedChapterFaithfully(epId, targetShotCount)
            },
            onExtractStoryBible = { projId ->
                repository.extractStoryBibleFromNovel(projId)
            },
            onMergeChaptersToLongFilm = { projId, episodeIds ->
                repository.mergeChaptersToLongFilm(projId, episodeIds)
            },
            onCleanupProjectCache = { projId ->
                repository.cleanupCompletedEpisodeTempCache(projId)
            },
            onBatchAdaptChaptersFaithfully = { projId, episodeIds, targetShotCount ->
                repository.batchAdaptChaptersFaithfully(
                    projectId = projId,
                    episodeIds = episodeIds,
                    targetShotCount = targetShotCount
                )
            },
            onBuildLongFilmChapters = { projId, episodeIds ->
                repository.buildLongFilmChapterTimestamps(projId, episodeIds)
            },
            onBatchGenerateVisualAssets = { projId ->
                repository.batchGenerateProjectVisualAssets(
                    projectId = projId
                )
            },
            onUpdateEpisodeNovelSource = { epId, title, sourceNovelText ->
                repository.updateEpisodeNovelSource(
                    episodeId = epId,
                    title = title,
                    sourceNovelText = sourceNovelText
                )
            },
            onBindCharacterRefImage = { charId, localImageFile ->
                repository.bindCharacterReferenceImage(
                    projectId = projectId,
                    characterId = charId,
                    localImageFile = localImageFile
                )
            },
            onBindSceneRefImage = { sceneId, localImageFile ->
                repository.bindSceneReferenceImage(
                    projectId = projectId,
                    sceneId = sceneId,
                    localImageFile = localImageFile
                )
            },
            onInsertStoryboardShot = { epId, afterShotNumber, narration, dialogue, visualPrompt ->
                repository.insertStoryboardShot(
                    episodeId = epId,
                    afterShotNumber = afterShotNumber,
                    narration = narration,
                    dialogue = dialogue,
                    visualPrompt = visualPrompt
                )
            },
            onUpdateShotAssetBindings = { shotId, characterIds, sceneId ->
                repository.updateShotAssetBindings(
                    shotId = shotId,
                    characterIds = characterIds,
                    sceneId = sceneId
                )
            },
            onExportStoryboardMarkdown = { projId, epId ->
                repository.exportStoryboardScriptMarkdown(
                    projectId = projId,
                    episodeId = epId
                )
            },
            onExportLongFilmToGallery = { videoPath, displayTitle ->
                repository.exportLongFilmToGallery(
                    videoPath = videoPath,
                    displayTitle = displayTitle
                )
            },
            onEnqueueAutoProduceProject = { projId, episodeIds ->
                repository.enqueueAutoProduceProjectWork(
                    projectId = projId,
                    episodeIds = episodeIds,
                    policy = backgroundPolicy
                )
            },
            onPreviewNarratorVoice = { sampleText, _ ->
                onSpeakDialogue(sampleText)
            },
            onAssembleEpisodeFull = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, includeChapterTitleCard, filmColorGrade, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = bgmVolume,
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade,
                    includeChapterTitleCard = includeChapterTitleCard,
                    onProgress = onProgress
                )
            },
            bookRemainingCost = bookRemainingCost,
            projectActualCostCny = projectActualCostCny,
            longFormReadinessItems = longFormReadinessItems,
            lockedShotIds = lockedShotIds,
            onToggleShotLocked = { shotId ->
                val locked = repository.toggleShotLocked(shotId)
                lockedShotIds = repository.getLockedShotIds()
                locked
            },
            onSplitEpisodeInHalf = { epId ->
                repository.splitEpisodeInHalf(epId)
            },
            onMergeEpisodeWithNext = { epId ->
                repository.mergeEpisodeWithNext(epId)
            },
            onMergeCharacters = { projId, sourceCharacterId, targetCharacterId ->
                repository.mergeCharacters(
                    projectId = projId,
                    sourceCharacterId = sourceCharacterId,
                    targetCharacterId = targetCharacterId
                )
            },
            onAutoAssignCharacterVoices = { projId ->
                repository.autoAssignCharacterVoices(projId)
            },
            onEnqueueAutoProduceProjectWithBudget = { projId, episodeIds, maxBudgetCny ->
                repository.enqueueAutoProduceProjectWork(
                    projectId = projId,
                    episodeIds = episodeIds,
                    maxBudgetCny = maxBudgetCny,
                    policy = backgroundPolicy
                )
            },
            onExportPortableZip = { projId ->
                repository.exportPortableProjectZip(projId)
            },
            initialEpisodeId = initialEpisodeId,
            onActiveEpisodeChanged = { epId ->
                if (activeStudioEpisodeId != epId) {
                    activeStudioEpisodeId = epId
                    wave5PromptLintSummary = ""
                    wave5PromptRiskyCount = 0
                    wave5PromptHighRiskCount = 0
                    wave5PacingScore = null
                    wave5PacingSummary = ""
                }
                if (projectId.isNotBlank()) {
                    repository.saveLastActiveEpisodeId(projectId, epId)
                }
            },
            availableDiskSpaceBytes = availableDiskSpaceBytes,
            characterAppearanceIndex = characterAppearanceIndex,
            unusedProjectAssets = unusedProjectAssets,
            onCleanupUnusedAssets = { projId ->
                repository.cleanupUnusedProjectAssets(projId).also {
                    unusedProjectAssets = runCatching {
                        repository.findUnusedProjectAssets(projId)
                    }.getOrNull()
                }
            },
            onDuplicateShot = { shotId ->
                val srcShot = shots.firstOrNull { it.id == shotId }
                val epId = srcShot?.episodeId.orEmpty()
                val beforeShots = if (epId.isNotBlank()) shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex } else emptyList()
                repository.duplicateStoryboardShot(shotId).also { res ->
                    if (res.isSuccess && epId.isNotBlank()) {
                        val afterShots = runCatching { repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex } }.getOrElse { beforeShots }
                        if (beforeShots != afterShots) {
                            undoRedoManager.recordEdit(
                                episodeId = epId,
                                label = "克隆分镜 #${srcShot?.shotIndex ?: 0}",
                                beforeShots = beforeShots,
                                afterShots = afterShots
                            )
                            activeStudioEpisodeId = epId
                            undoStateVersion++
                        }
                    }
                }
            },
            onBindLocalShotVideo = { shotId, videoFile ->
                repository.bindLocalShotVideo(shotId, videoFile)
            },
            onApplyPrevShotLastFrame = { shotId ->
                repository.applyPreviousShotLastFrameAsStartFrame(shotId)
            },
            onListShotTakes = { shotId ->
                repository.listShotTakes(shotId)
            },
            onRestoreShotTake = { shotId, takePath ->
                repository.restoreShotTake(shotId, takePath)
            },
            onPreviewCompiledPrompt = { projId, shotId ->
                repository.previewCompiledShotPrompt(projId, shotId)
            },
            onAnalyzeNovelFidelity = { epId ->
                repository.analyzeEpisodeNovelFidelity(epId)
            },
            onUpdateEpisodeStoryMemory = { epId, summary ->
                repository.updateEpisodeStoryMemory(epId, summary)
            },
            onBatchDeleteEpisodes = { projId, episodeIds ->
                repository.batchDeleteEpisodes(projId, episodeIds)
            },
            onDeriveSceneVariant = { projId, sceneId, variantLabel ->
                repository.deriveSceneVariant(projId, sceneId, variantLabel)
            },
            projectGlossary = projectGlossary,
            onSaveProjectGlossary = { projId, config ->
                repository.saveProjectGlossary(projId, config)
                projectGlossary = runCatching {
                    repository.getProjectGlossary(projId)
                }.getOrNull()
            },
            onInspectAudioVideoSync = { epId ->
                repository.inspectAudioVideoDurationSync(epId)
            },
            onCalibrateShotDurations = { epId ->
                repository.calibrateShotDurationsToAudio(epId)
            },
            onExportAudiobook = { epId ->
                repository.exportEpisodeAudiobook(epId)
            },
            onExportWebVtt = { epId ->
                repository.exportEpisodeWebVtt(epId)
            },
            onImportEditedSrt = { epId, srtContent ->
                repository.importEditedSrtToEpisode(epId, srtContent)
            },
            onExportStoryboardHtml = { epId ->
                repository.exportStoryboardHtml(epId)
            },
            onExportMultiChapterJianying = { projId, episodeIds ->
                repository.exportMultiChapterJianyingDraft(projId, episodeIds)
            },
            onGenerateCustomLongFilmCover = { projId, customTitle, customSubtitle, badgeText ->
                repository.generateCustomLongFilmCover(projId, customTitle, customSubtitle, badgeText)
            },
            onBuildPublishMetadataKit = { projId, episodeIds ->
                repository.buildPublishMetadataKit(projId, episodeIds)
            },
            onAssembleEpisodePro = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, includeChapterTitleCard, filmColorGrade, watermarkText, qualityPreset, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = bgmVolume,
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade,
                    includeChapterTitleCard = includeChapterTitleCard,
                    watermarkText = watermarkText,
                    qualityPreset = qualityPreset,
                    onProgress = onProgress
                )
            },
            onRenderingActiveChanged = onRenderingActiveChanged,
            episodeProgressById = episodeProgressById,
            onImportAudioFirstChapter = { title, audioFile, subtitleText, subtitleFormat ->
                repository.importAudioFirstChapter(
                    projectId = activeProj.id,
                    title = title,
                    audioFile = audioFile,
                    subtitleText = subtitleText,
                    subtitleFormat = subtitleFormat
                )
            },
            onAssembleEpisodeWithCache = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, includeChapterTitleCard, filmColorGrade, watermarkText, qualityPreset, reuseCachedIfUnchanged, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = bgmVolume,
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade,
                    includeChapterTitleCard = includeChapterTitleCard,
                    watermarkText = watermarkText,
                    qualityPreset = qualityPreset,
                    onProgress = onProgress,
                    reuseCachedIfUnchanged = reuseCachedIfUnchanged
                )
            },
            wave2Actions = remember(repository) { buildStudioWave2Actions(repository) },
            wave3Actions = buildStudioWave3Actions(
                projectId = projectId,
                repository = repository,
                context = context,
                eps = eps,
                chars = chars,
                shots = shots,
                undoRedoManager = undoRedoManager,
                undoRedoState = undoRedoState,
                wave3ContinuityItems = wave3ContinuityItems,
                wave3ContinuityWarningCount = wave3ContinuityWarningCount,
                wave3ContinuityWarningSummary = wave3ContinuityWarningSummary,
                wave3PromptPresets = wave3PromptPresets,
                wave3CharAnalyticsSummary = wave3CharAnalyticsSummary,
                availableStyleTemplates = availableStyleTemplates,
                selectedPublishPlatform = selectedPublishPlatform,
                onSelectPublishPlatform = onSelectPublishPlatform,
                onWave3Refresh = { wave3RefreshTick++ },
                onTemplateRefresh = onTemplateRefresh,
                onActiveStudioEpisodeChange = { activeStudioEpisodeId = it },
                onUndoStateBump = { undoStateVersion++ },
                wave5PromptLintSummary = wave5PromptLintSummary,
                wave5PromptRiskyCount = wave5PromptRiskyCount,
                wave5PromptHighRiskCount = wave5PromptHighRiskCount,
                wave5PacingScore = wave5PacingScore,
                wave5PacingSummary = wave5PacingSummary,
                onUpdatePromptLint = { summaryText, risky, highRisk ->
                    wave5PromptLintSummary = summaryText
                    wave5PromptRiskyCount = risky
                    wave5PromptHighRiskCount = highRisk
                },
                onUpdatePacing = { score, summaryText ->
                    wave5PacingScore = score
                    wave5PacingSummary = summaryText
                }
            ),
            wave8Actions = buildStudioWave8Actions(
                context = context,
                repo = repository,
                allShotsProvider = { shots },
                onOpenGlobalSearch = { showWave8GlobalSearch = true },
                onOpenSingleShotRewrite = { shotId -> wave8RewriteShotId = shotId },
                onOpenProjectModelRouting = { showWave8ModelRouting = true },
                backgroundPolicy = backgroundPolicy
            ),
            projectRoutingConfig = wave8ProjectRouting,
            jumpToEpisodeAndShot = wave8JumpTarget,
            onConsumedJumpTarget = { wave8JumpTarget = null },
            onEnqueueBackgroundBatchAdapt = { projId, episodeIds, targetShotCount ->
                repository.enqueueBatchAdaptChaptersWork(
                    projectId = projId,
                    episodeIds = episodeIds,
                    targetShotCount = targetShotCount,
                    policy = backgroundPolicy
                )
            }
        )
        Wave8StudioModalHost(
            context = context,
            repo = repository,
            scope = scope,
            project = activeProj,
            episodes = eps,
            allShots = shots,
            characters = chars,
            scenes = scenes,
            llmConfig = studioLlmConfig,
            globalDefaultVideoProviderId = videoConfigs.firstOrNull { it.isEnabled }?.providerType?.id.orEmpty(),
            globalDefaultImageModel = studioImageConfig.modelName,
            showGlobalSearch = showWave8GlobalSearch,
            onDismissGlobalSearch = { showWave8GlobalSearch = false },
            onJumpToEpisodeShot = { epId, shotId -> wave8JumpTarget = epId to shotId },
            rewriteTargetShotId = wave8RewriteShotId,
            onDismissSingleShotRewrite = { wave8RewriteShotId = null },
            showModelRouting = showWave8ModelRouting,
            projectRoutingConfig = wave8ProjectRouting,
            onProjectRoutingUpdated = { updated -> wave8ProjectRouting = updated },
            onDismissModelRouting = { showWave8ModelRouting = false },
            reviewNotesByShotId = reviewNotesByShotId,
            onMessage = { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(HuangguoColors.ObsidianBg),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (projectId.isBlank()) "项目参数缺失" else "正在加载项目或项目不存在",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 14.sp
                )
                Spacer(modifier = Modifier.height(12.dp))
                TextButton(onClick = onBack) {
                    Text("返回工作台", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private fun buildStudioWave2Actions(
    repository: DramaRepository
): ProjectStudioWave2Actions {
    return ProjectStudioWave2Actions(
        onLoadEpisodeReviewNotes = { epId ->
            repository.getShotReviewNotesForEpisode(epId)
        },
        onAddShotReviewNote = { projId, epId, shotId, tag, comment ->
            repository.addShotReviewNote(projId, epId, shotId, tag, comment)
        },
        onAddShotReviewNoteWithTimestamp = { projId, epId, shotId, tag, comment, timestampMs ->
            repository.addShotReviewNote(projId, epId, shotId, tag, comment, timestampMs)
        },
        onToggleShotReviewNoteResolved = { noteId, resolved ->
            repository.toggleShotReviewNoteResolved(noteId, resolved)
        },
        onDeleteShotReviewNote = { noteId ->
            repository.deleteShotReviewNote(noteId)
        },
        onGenerateCharacterTurnaround = { projId, charId ->
            repository.generateCharacterTurnaroundSheet(projId, charId)
        },
        onLoadTurnaroundCharacterIds = { projId ->
            repository.getTurnaroundCharacterIds(projId)
        },
        onLoadEpisodeSnapshots = { epId ->
            repository.listEpisodeSnapshots(epId)
        },
        onSaveEpisodeSnapshot = { projId, epId, label ->
            repository.saveEpisodeSnapshot(projId, epId, label)
        },
        onRestoreEpisodeSnapshot = { epId, snapshotId ->
            repository.restoreEpisodeSnapshot(epId, snapshotId)
        },
        onDeleteEpisodeSnapshot = { epId, snapshotId ->
            repository.deleteEpisodeSnapshot(epId, snapshotId)
        },
        onPreviewBatchReplace = { projId, epId, findText, replaceText, fieldScope, ignoreCase ->
            repository.previewBatchReplaceShots(projId, epId, findText, replaceText, fieldScope, ignoreCase)
        },
        onApplyBatchReplace = { projId, epId, findText, replaceText, fieldScope, ignoreCase ->
            repository.applyBatchReplaceShots(projId, epId, findText, replaceText, fieldScope, ignoreCase)
        },
        onLoadStyleControls = { projId ->
            repository.getProjectStyleControls(projId)
        },
        onUpdateStyleControls = { projId, moodboardLocalPath, moodboardUrl, globalSeed ->
            repository.updateProjectStyleControls(projId, moodboardLocalPath, moodboardUrl, globalSeed)
        },
        onLoadCharacterVoiceSpeeds = {
            repository.getCharacterVoiceSpeedMap()
        },
        onUpdateCharacterVoiceSpeed = { charId, speed ->
            repository.updateCharacterVoiceSpeed(charId, speed)
        },
        onExtractShotFrameAtMs = { shotId, timestampMs, setAsNextShotFirstFrame ->
            repository.extractShotFrameAtMs(shotId, timestampMs, setAsNextShotFirstFrame)
        }
    )
}

private fun buildStudioWave3Actions(
    projectId: String,
    repository: DramaRepository,
    context: Context,
    eps: List<Episode>,
    chars: List<CharacterAsset>,
    shots: List<StoryboardShot>,
    undoRedoManager: StoryboardUndoRedoManager,
    undoRedoState: UndoRedoState,
    wave3ContinuityItems: List<ContinuityStateUiItem>,
    wave3ContinuityWarningCount: Int,
    wave3ContinuityWarningSummary: String,
    wave3PromptPresets: List<PromptPresetUiItem>,
    wave3CharAnalyticsSummary: String,
    availableStyleTemplates: List<Pair<String, String>>,
    selectedPublishPlatform: PublishPlatformPreset,
    onSelectPublishPlatform: (PublishPlatformPreset) -> Unit,
    onWave3Refresh: () -> Unit,
    onTemplateRefresh: () -> Unit,
    onActiveStudioEpisodeChange: (String) -> Unit,
    onUndoStateBump: () -> Unit,
    wave5PromptLintSummary: String,
    wave5PromptRiskyCount: Int,
    wave5PromptHighRiskCount: Int,
    wave5PacingScore: Int?,
    wave5PacingSummary: String,
    onUpdatePromptLint: (String, Int, Int) -> Unit,
    onUpdatePacing: (Int?, String) -> Unit
): ProjectStudioWave3Actions {
    return ProjectStudioWave3Actions(
        continuityStates = wave3ContinuityItems,
        continuityWarningsCount = wave3ContinuityWarningCount,
        continuityWarningSummary = wave3ContinuityWarningSummary,
        onAddContinuityState = { projId, epId, catUi, subject, desc ->
            try {
                val epIdx = eps.firstOrNull { it.id == epId }?.episodeNumber ?: 1
                val mappedCat = when (catUi) {
                    ContinuityCategoryUi.COSTUME -> ContinuityCategory.COSTUME
                    ContinuityCategoryUi.INJURY -> ContinuityCategory.INJURY_MAKEUP
                    ContinuityCategoryUi.PROP -> ContinuityCategory.PROP
                    ContinuityCategoryUi.WEATHER -> ContinuityCategory.WEATHER_TIME
                    ContinuityCategoryUi.OTHER -> ContinuityCategory.LOCATION_STATE
                }
                repository.continuityStore(context.filesDir).upsertEntry(
                    ContinuityEntry(
                        id = "cont_${System.currentTimeMillis()}",
                        projectId = projId,
                        category = mappedCat,
                        subjectName = subject.trim(),
                        description = desc.trim(),
                        startEpisodeIndex = epIdx
                    )
                )
                onWave3Refresh()
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onDeleteContinuityState = { stateId ->
            try {
                repository.continuityStore(context.filesDir).deleteEntry(projectId, stateId)
                onWave3Refresh()
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoExtractContinuity = { projId, epId ->
            try {
                val ep = eps.firstOrNull { it.id == epId }
                val rawText = ep?.sourceNovelText?.ifBlank { ep.synopsis }.orEmpty()
                val cStore = repository.continuityStore(context.filesDir)
                val candidates = cStore.extractRuleBasedCandidates(
                    projectId = projId,
                    episodeIndex = ep?.episodeNumber ?: 1,
                    chapterText = rawText,
                    characterNames = chars.map { it.name }
                )
                candidates.forEach { cStore.upsertEntry(it) }
                onWave3Refresh()
                Result.success(candidates.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        promptPresets = wave3PromptPresets,
        onApplyPresetToShot = { shotId, presetUi ->
            try {
                val shot = shots.firstOrNull { it.id == shotId }
                    ?: error("未找到指定分镜")
                val pStore = repository.presetStore(context.filesDir)
                val preset = pStore.getPresetById(presetUi.id) ?: PromptPreset(
                    id = presetUi.id,
                    name = presetUi.name,
                    category = PresetCategory.CUSTOM,
                    lensSpec = presetUi.cameraSpec,
                    lightingSpec = "",
                    colorGradeSpec = "",
                    promptSuffix = presetUi.promptSnippet
                )
                val isLocked = repository.isShotLocked(shotId)
                if (isLocked) {
                    error("该分镜已定稿锁定，请先解锁后再套用预设")
                }
                val beforeShots = shots.filter { it.episodeId == shot.episodeId }.sortedBy { it.shotIndex }
                val updated = pStore.applyPresetToShot(shot, preset, isLocked = false)
                repository.saveShot(updated)
                val afterShots = beforeShots.map { if (it.id == updated.id) updated else it }
                if (beforeShots != afterShots) {
                    undoRedoManager.recordEdit(
                        episodeId = shot.episodeId,
                        label = "套用预设「${preset.name}」",
                        beforeShots = beforeShots,
                        afterShots = afterShots
                    )
                    onActiveStudioEpisodeChange(shot.episodeId)
                    onUndoStateBump()
                }
                Result.success(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onApplyPresetToEpisode = { epId, presetUi ->
            try {
                val pStore = repository.presetStore(context.filesDir)
                val preset = pStore.getPresetById(presetUi.id) ?: PromptPreset(
                    id = presetUi.id,
                    name = presetUi.name,
                    category = PresetCategory.CUSTOM,
                    lensSpec = presetUi.cameraSpec,
                    lightingSpec = "",
                    colorGradeSpec = "",
                    promptSuffix = presetUi.promptSnippet
                )
                val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                val count = repository.applyPromptPresetToEpisodeShots(projectId, epId, preset)
                if (count > 0) {
                    val afterShots = runCatching { repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex } }.getOrElse { beforeShots }
                    if (beforeShots != afterShots) {
                        undoRedoManager.recordEdit(
                            episodeId = epId,
                            label = "全集套用预设「${preset.name}」",
                            beforeShots = beforeShots,
                            afterShots = afterShots
                        )
                        onActiveStudioEpisodeChange(epId)
                        onUndoStateBump()
                    }
                }
                Result.success(count)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onSaveCustomPresetFromShot = { _, name, _, snippet ->
            try {
                val saved = repository.presetStore(context.filesDir).saveCustomPreset(
                    PromptPreset(
                        id = "custom_${System.currentTimeMillis()}",
                        name = name.trim(),
                        category = PresetCategory.CUSTOM,
                        lensSpec = "自定义",
                        lightingSpec = "",
                        colorGradeSpec = "",
                        promptSuffix = snippet.trim(),
                        isBuiltIn = false
                    )
                )
                onWave3Refresh()
                Result.success(
                    PromptPresetUiItem(
                        id = saved.id,
                        name = saved.name,
                        category = saved.category.label,
                        promptSnippet = saved.promptSuffix,
                        cameraSpec = saved.lensSpec,
                        isBuiltIn = false
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onDeleteCustomPreset = { presetId ->
            try {
                val deleted = repository.presetStore(context.filesDir).deleteCustomPreset(presetId)
                if (deleted) onWave3Refresh()
                Result.success(deleted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onLoadShotTakes = { shotId ->
            repository.listShotTakeCandidates(shotId)
        },
        onSelectFinalTake = { shotId, takeId ->
            try {
                check(repository.selectShotFinalTake(shotId, takeId)) { "未能切换定稿 Take" }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onCleanupObsoleteTakes = { shotId, keepTakeId ->
            try {
                Result.success(repository.cleanupObsoleteShotTakes(shotId, keepTakeId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportFcpXml = { epId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "fcpxml_${epId}.fcpxml")
                Result.success(repository.exportEpisodeFcpXmlBundle(projectId, epId, out).xmlFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportProjectFcpXml = { projId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "fcpxml_project_${projId}.fcpxml")
                val res = repository.exportProjectFcpXmlBundle(projId, out)
                Result.success(res.xmlFile.absolutePath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportAssSubtitles = { epId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "subtitles_${epId}.ass")
                Result.success(repository.exportEpisodeAssSubtitles(projectId, epId, out))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportBilingualSubtitles = { epId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val epShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }.map { it.toEntity() }
                val srtOut = File(exportDir, "bilingual_${epId}.srt")
                val vttOut = File(exportDir, "bilingual_${epId}.vtt")
                AssSubtitleExporter.exportBilingualSrt(epShots, emptyMap(), srtOut)
                AssSubtitleExporter.exportBilingualVtt(epShots, emptyMap(), vttOut)
                Result.success(srtOut to vttOut)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onGeneratePublishPack = { projId, epId ->
            try {
                val exportDir = File(context.filesDir, "exports/publish_${epId}").apply { mkdirs() }
                val ep = eps.firstOrNull { it.id == epId }
                val videoFile = ep?.exportedVideoPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
                val coverFile = repository.findLatestProjectCoverFile(projId, ep?.episodeNumber)
                    ?: File(context.filesDir, "covers/${projId}_cover.png").takeIf { it.exists() }
                val subtitleFiles = repository.findEpisodeSubtitleFiles(projId, epId)
                val res = repository.buildProjectPublishPackage(
                    projectId = projId,
                    platform = selectedPublishPlatform,
                    videoFile = videoFile,
                    coverFile = coverFile,
                    subtitleFiles = subtitleFiles,
                    outputRootDir = exportDir
                )
                Result.success(res.zipFile ?: res.packageDir)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportStoryboardPdf = { epId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "storyboard_${epId}.pdf")
                Result.success(repository.exportEpisodeStoryboardPdfBundle(projectId, epId, out).pdfFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoCastVoices = { projId ->
            try {
                Result.success(repository.autoCastProjectVoices(projId).assignedCount)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        characterAnalyticsSummary = wave3CharAnalyticsSummary,
        availableTemplates = availableStyleTemplates,
        onApplyStyleTemplate = { projId, templateId ->
            try {
                val templatesDir = File(context.filesDir, "templates")
                val allTemplates = ProjectTemplateManager.builtInTemplates() +
                    ProjectTemplateManager.listSavedTemplates(templatesDir)
                val matched = allTemplates.firstOrNull { it.templateId == templateId }
                    ?: error("未找到指定风格模板: $templateId")
                val applied = repository.applyProjectStyleTemplate(
                    projectId = projId,
                    template = matched,
                    baseDir = context.filesDir
                )
                check(applied) { "套用风格模板失败" }
                onWave3Refresh()
                Result.success("已套用风格模板「${matched.name}」")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportCurrentTemplate = { projId, templateName ->
            try {
                val templatesDir = File(context.filesDir, "templates").apply { mkdirs() }
                val outFile = repository.exportCurrentProjectAsTemplate(
                    projectId = projId,
                    templateName = templateName,
                    templatesDir = templatesDir,
                    baseDir = context.filesDir
                )
                onTemplateRefresh()
                Result.success(outFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        selectedPublishPlatform = selectedPublishPlatform,
        onSelectPublishPlatform = { preset ->
            onSelectPublishPlatform(preset)
        },
        canUndo = undoRedoState.canUndo,
        canRedo = undoRedoState.canRedo,
        undoCount = undoRedoState.undoCount,
        redoCount = undoRedoState.redoCount,
        nextUndoLabel = undoRedoState.nextUndoLabel,
        nextRedoLabel = undoRedoState.nextRedoLabel,
        onUndoShotEdit = { epId ->
            try {
                val undone = undoRedoManager.undo(epId)
                if (undone == null) {
                    Result.failure(IllegalStateException("当前无可撤销的分镜编辑"))
                } else {
                    val (step, _) = undone
                    repository.replaceEpisodeShotsAtomically(epId, step.beforeShots)
                    onActiveStudioEpisodeChange(epId)
                    onUndoStateBump()
                    Result.success("已撤销：${step.label}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onRedoShotEdit = { epId ->
            try {
                val redone = undoRedoManager.redo(epId)
                if (redone == null) {
                    Result.failure(IllegalStateException("当前无可重做的分镜编辑"))
                } else {
                    val (step, _) = redone
                    repository.replaceEpisodeShotsAtomically(epId, step.afterShots)
                    onActiveStudioEpisodeChange(epId)
                    onUndoStateBump()
                    Result.success("已重做：${step.label}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        promptLintSummary = wave5PromptLintSummary,
        promptRiskyShotCount = wave5PromptRiskyCount,
        promptHighRiskCount = wave5PromptHighRiskCount,
        pacingScore = wave5PacingScore,
        pacingSummary = wave5PacingSummary,
        onRunPromptLint = { epId ->
            try {
                val summary = repository.lintEpisodePrompts(epId)
                onUpdatePromptLint(summary.summaryText, summary.riskyShotCount, summary.highRiskCount)
                Result.success(summary.summaryText)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoSanitizePrompts = { epId ->
            try {
                val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                val count = repository.autoSanitizeEpisodePrompts(projectId, epId)
                if (count > 0) {
                    val afterShots = runCatching { repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex } }.getOrElse { beforeShots }
                    if (beforeShots != afterShots) {
                        undoRedoManager.recordEdit(
                            episodeId = epId,
                            label = "一键过审改写（$count 镜）",
                            beforeShots = beforeShots,
                            afterShots = afterShots
                        )
                        onActiveStudioEpisodeChange(epId)
                        onUndoStateBump()
                    }
                }
                val updatedSummary = repository.lintEpisodePrompts(epId)
                onUpdatePromptLint(updatedSummary.summaryText, updatedSummary.riskyShotCount, updatedSummary.highRiskCount)
                Result.success(count)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAnalyzePacing = { epId ->
            try {
                val report = repository.analyzeEpisodePacing(epId)
                onUpdatePacing(report.rhythmScore, report.summaryText)
                Result.success(report.summaryText)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoOptimizePacing = { epId ->
            try {
                val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                val opt = repository.autoOptimizeEpisodePacing(projectId, epId)
                if (opt.modifiedCount > 0) {
                    val afterShots = runCatching { repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex } }.getOrElse { beforeShots }
                    if (beforeShots != afterShots) {
                        undoRedoManager.recordEdit(
                            episodeId = epId,
                            label = "一键节奏优化（${opt.modifiedCount} 镜）",
                            beforeShots = beforeShots,
                            afterShots = afterShots
                        )
                        onActiveStudioEpisodeChange(epId)
                        onUndoStateBump()
                    }
                }
                val updatedReport = repository.analyzeEpisodePacing(epId)
                onUpdatePacing(updatedReport.rhythmScore, updatedReport.summaryText)
                Result.success(opt.modifiedCount)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    )
}
