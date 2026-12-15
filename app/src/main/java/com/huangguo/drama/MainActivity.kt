package com.huangguo.drama

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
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
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import com.huangguo.drama.ui.agent.ModelCenterScreen
import com.huangguo.drama.ui.agent.AgentModelRoutingRoute
import com.huangguo.drama.ui.queue.BackgroundTaskStrip
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.huangguo.drama.data.CorruptedProjectLifecycleException
import com.huangguo.drama.data.DiagnosticBundleExporter
import com.huangguo.drama.data.ProjectLifecycleRecord
import com.huangguo.drama.data.cleanupOrphanedStorage
import com.huangguo.drama.data.inspectOrphanedStorage
import com.huangguo.drama.data.projectLifecycleStore
import com.huangguo.drama.data.restoreTrashedProject
import com.huangguo.drama.data.isProjectTrashed
import com.huangguo.drama.data.trashLock
import kotlinx.coroutines.sync.withLock
import com.huangguo.drama.data.purgeTrashedProjectIfUnchanged
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.ui.models.Wave8EncryptedBackupUiState
import com.huangguo.drama.ui.models.Wave8StorageAndDiagnosticsUiState
import com.huangguo.drama.ui.workbench.discardWorkerCheckpoint
import com.huangguo.drama.ui.workbench.loadCurrentWorkerCheckpointUiItems
import com.huangguo.drama.work.BatchGenerationWorker
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentSkillStore
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.ui.agent.rememberAgentDirectorRoute
import com.huangguo.drama.ui.agent.ExternalImportReview
import com.huangguo.drama.ui.agent.readNovelPreview
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.continuityStore
import com.huangguo.drama.data.exportActualCostLedgerCsv
import com.huangguo.drama.data.ProjectTemplateManager
import com.huangguo.drama.data.createProjectFromStyleTemplate
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.media.ExportDeliveryHelper
import com.huangguo.drama.media.PublishPlatformPreset
import kotlinx.coroutines.CancellationException
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.queue.BatchCheckpointUiItem
import com.huangguo.drama.ui.queue.GenerationQueueScreen
import com.huangguo.drama.ui.queue.QueueTaskItem
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.ui.theme.HuangguoTheme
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
import java.io.ByteArrayOutputStream
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        if (android.os.Build.VERSION.SDK_INT >= 35 && !recreatingActivity) {
            val budget = com.huangguo.drama.work.ForegroundTimeBudget.shared
            budget.onForeground(this, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            budget.onForeground(this, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        }
        recreatingActivity = false
    }

    override fun onStop() {
        recreatingActivity = isChangingConfigurations
        super.onStop()
    }

    private var pendingExternalUri by mutableStateOf<Uri?>(null)

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // Non-intrusive session check: no blocking fallback UI if denied.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )
        requestNotificationPermissionIfNeeded()
        val restoredPendingUri = savedInstanceState?.getString(STATE_PENDING_EXTERNAL_URI)
            ?.takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { Uri.parse(raw) }.getOrNull() }
        if (restoredPendingUri != null) {
            pendingExternalUri = restoredPendingUri
        }
        receiveExternalImport(intent, savedInstanceState != null)
        val app = application as HuangguoApp
        setContent {
            HuangguoTheme {
                HuangguoRootApp(
                    repository = app.repository,
                    agentCore = app.novelAgentCore,
                    agentClient = app.novelAgentClient,
                    comicBookStore = app.comicBookStore,
                    comicGenerationPipeline = app.comicGenerationPipeline,
                    agentModelSlotStore = app.agentModelSlotStore,
                    agentSkillStore = app.agentSkillStore,
                    onSpeakDialogue = { text -> app.ttsHelper.speakDialogue(text) },
                    onPreviewNarratorVoice = { text, voiceId ->
                        val profile = app.repository.cloudTtsService?.resolveLocalAndroidTtsProfile(voiceId)
                        val message = app.ttsHelper.previewNarratorVoice(text, voiceId, profile)
                        Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                    },
                    pendingExternalUri = pendingExternalUri,
                    onExternalUriConsumed = { consumedUri ->
                        pendingExternalUri = resolvePendingExternalUriAfterConsumed(
                            currentPendingUri = pendingExternalUri,
                            consumedUri = consumedUri
                        )
                    },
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingExternalUri?.let { uri ->
            outState.putString(STATE_PENDING_EXTERNAL_URI, uri.toString())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveExternalImport(intent, false)
    }

    private fun receiveExternalImport(intent: Intent?, restored: Boolean) {
        if (intent == null || !shouldProcessExternalImportIntent(intent, restored)) return
        val uri = extractExternalImportUri(intent)
        if (uri != null) pendingExternalUri = uri
        else Toast.makeText(this, externalImportHint(intent), Toast.LENGTH_LONG).show()
        markExternalImportIntentConsumed(intent)
        setIntent(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shouldRequestNotificationPermission(
                sdkInt = Build.VERSION.SDK_INT,
                isAlreadyGranted = granted,
                alreadyRequestedInSession = notificationPermissionRequestedInSession
            )
        ) {
            notificationPermissionRequestedInSession = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    companion object {
        private var recreatingActivity = false
        internal const val STATE_PENDING_EXTERNAL_URI = "huangguo.state.PENDING_EXTERNAL_URI"
        private var notificationPermissionRequestedInSession = false
    }
}

internal fun resolvePendingExternalUriAfterConsumed(
    currentPendingUri: Uri?,
    consumedUri: Uri
): Uri? = if (currentPendingUri == consumedUri) null else currentPendingUri

internal inline fun <R> runCatchingCancellable(block: () -> R): Result<R> {
    return try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }
}

internal fun shouldRequestNotificationPermission(
    sdkInt: Int,
    isAlreadyGranted: Boolean,
    alreadyRequestedInSession: Boolean
): Boolean {
    if (sdkInt < Build.VERSION_CODES.TIRAMISU) return false
    if (isAlreadyGranted) return false
    if (alreadyRequestedInSession) return false
    return true
}

internal enum class TopTab(val route: String, val label: String, val icon: ImageVector) {
    DIRECTOR("agent_director", "总导演", HuangguoIcons.AutoAwesome),
    WORKBENCH("workbench", "工作台", HuangguoIcons.MovieCreation),
    QUEUE("queue", "队列", HuangguoIcons.CloudQueue),
    MODELS("models", "模型", HuangguoIcons.Tune)
}

internal fun mainTabs(agentEnabled: Boolean) = TopTab.entries.filter { agentEnabled || it != TopTab.DIRECTOR }

private const val ROUTE_ROLES = "model_roles"
private const val ROUTE_ENGINES = "workbench_engines"
private const val MAX_ENCRYPTED_CONFIG_BYTES = 8L * 1024 * 1024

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

private fun resolveWorkNameFromWorkInfo(info: WorkInfo): String =
    BackgroundJobSpec.fromTags(info.tags)?.workName?.trim()?.takeIf { it.isNotEmpty() }
        ?: info.progress.getString(BatchGenerationWorker.KEY_WORK_NAME)?.trim()?.takeIf { it.isNotEmpty() }
        ?: info.outputData.getString(BatchGenerationWorker.KEY_WORK_NAME)?.trim()?.takeIf { it.isNotEmpty() }
        ?: info.tags.firstOrNull { tag ->
            tag.startsWith("auto_produce_project_") ||
                tag.startsWith("auto_project_") ||
                tag.startsWith("merge_long_film_") ||
                tag.startsWith("batch_adapt_") ||
                tag.startsWith("batch_comic_") ||
                tag.startsWith("assemble_ep_") ||
                tag.startsWith("batch_ep_") ||
                tag.startsWith("auto_produce_")
        }?.trim()
        .orEmpty()

private fun WorkInfo.toQueueTaskItem(
    episodeTitleById: Map<String, String> = emptyMap(),
    projectTitleById: Map<String, String> = emptyMap(),
    policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
    deviceState: BackgroundDeviceState = BackgroundDeviceState.UNKNOWN
): QueueTaskItem {
    val jobSpec = BackgroundJobSpec.fromTags(tags)
    val workName = resolveWorkNameFromWorkInfo(this)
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
        rawMode == BatchGenerationWorker.MODE_BATCH_COMIC ||
            tags.any { it.startsWith("batch_comic_") } -> BatchGenerationWorker.MODE_BATCH_COMIC
        rawMode == BatchGenerationWorker.MODE_ASSEMBLE_EPISODE ||
            tags.any { it.startsWith("assemble_ep_") } -> BatchGenerationWorker.MODE_ASSEMBLE_EPISODE
        rawMode == BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE ||
            tags.any { it.startsWith("auto_produce_") } -> BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE
        else -> BatchGenerationWorker.MODE_SHOTS_ONLY
    }
    val isProjectScoped = resolvedMode == BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT ||
        resolvedMode == BatchGenerationWorker.MODE_MERGE_LONG_FILM ||
        resolvedMode == BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS ||
        resolvedMode == BatchGenerationWorker.MODE_BATCH_COMIC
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
            it.startsWith("batch_comic_") ||
            it.startsWith("assemble_ep_") ||
            it.startsWith("batch_ep_") ||
            it.startsWith("auto_produce_")
    }
        ?.removePrefix("auto_produce_project_")
        ?.removePrefix("auto_project_")
        ?.removePrefix("merge_long_film_")
        ?.removePrefix("batch_adapt_")
        ?.removePrefix("batch_comic_")
        ?.removePrefix("assemble_ep_")
        ?.removePrefix("batch_ep_")
        ?.removePrefix("auto_produce_")
        ?: id.toString().take(8)
    val stage = outputData.getString(BatchGenerationWorker.KEY_STAGE) ?: progress.getString(BatchGenerationWorker.KEY_STAGE).orEmpty()
    val paused = stage == BatchGenerationWorker.STAGE_PAUSED
    val defaultProgress = outputData.getInt(BatchGenerationWorker.KEY_PROGRESS_PERCENT,
        if (state == WorkInfo.State.SUCCEEDED && !paused) 100 else 0)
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
        WorkInfo.State.SUCCEEDED -> if (paused) "已暂停" else "已完成"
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
        BatchGenerationWorker.MODE_BATCH_COMIC -> "后台批量漫画 · $projLabel"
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
        lipSyncWarning = outputData.getString(BatchGenerationWorker.KEY_LIP_SYNC_WARNING).orEmpty(),
        errorCategory = errorCategory
    )
}

@Composable
fun HuangguoRootApp(
    repository: DramaRepository,
    onSpeakDialogue: (String) -> Unit,
    pendingExternalUri: Uri? = null,
    onExternalUriConsumed: (Uri) -> Unit = {},
    onRenderingActiveChanged: (Boolean) -> Unit = {},
    agentCore: NovelAgentCore? = null,
    agentClient: NovelAgentClient? = null,
    comicBookStore: ComicBookStore? = null,
    comicGenerationPipeline: ComicGenerationPipeline? = null,
    agentModelSlotStore: AgentModelSlotStore? = null,
    agentSkillStore: AgentSkillStore? = null,
    onPreviewNarratorVoice: (String, String) -> Unit = { text, _ -> onSpeakDialogue(text) }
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
    var lifecycleRecords by remember(repository) { mutableStateOf<Map<String, ProjectLifecycleRecord>?>(null) }
    var backgroundNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(repository, context) {
        runCatchingCancellable {
            withContext(Dispatchers.IO) { repository.projectLifecycleStore(context.filesDir).loadAll() }
        }.onSuccess { loaded ->
            if (lifecycleRecords == null) lifecycleRecords = loaded
        }.onFailure { err ->
            backgroundNotice = err.message ?: "项目生命周期文件已损坏，已阻止生产与覆盖写入"
        }
    }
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
            backgroundDeviceState = runCatchingCancellable { BackgroundDeviceProbe.read(context) }
                .getOrDefault(BackgroundDeviceState.UNKNOWN)
            delay(5_000L)
        }
    }

    val batchWorkInfos by remember(context) {
        runCatchingCancellable {
            WorkManager.getInstance(context)
                .getWorkInfosByTagFlow(BatchGenerationWorker::class.java.name)
        }.getOrElse { flowOf(emptyList()) }
    }.collectAsState(initial = emptyList())

    val episodeTitleById by repository.queueEpisodeTitles.collectAsState(initial = emptyMap())
    val projectTitleById = remember(projects) {
        projects.associate { it.id to it.title }
    }
    val queueTasks = remember(batchWorkInfos, episodeTitleById, projectTitleById, backgroundPolicy, backgroundDeviceState) {
        batchWorkInfos
            .sortedBy { info ->
                when (info.state) {
                    WorkInfo.State.RUNNING -> 0
                    WorkInfo.State.ENQUEUED -> 1
                    WorkInfo.State.BLOCKED -> 2
                    else -> 3
                }
            }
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
    val agentEnabled = agentCore != null && agentModelSlotStore != null
    val tabs = remember(agentEnabled) { mainTabs(agentEnabled) }
    val enginesRoute = if (agentEnabled) ROUTE_ENGINES else TopTab.MODELS.route
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val activeTasks = remember(queueTasks) { queueTasks.filter { it.isRunning } }
    val showBottomBar = !keyboardOpen && currentRoute != TopTab.DIRECTOR.route && tabs.any { it.route == currentRoute }
    val showStudioProgress = !keyboardOpen && currentRoute == "studio/{projectId}" && activeTasks.isNotEmpty()
    var isCreatingProject by remember { mutableStateOf(false) }
    var externalImportBanner by remember { mutableStateOf<String?>(null) }
    var modelProjectId by rememberSaveable { mutableStateOf("") }
    val pendingLifecycle = remember { mutableSetOf<String>() }
    fun updateLifecycleRecord(errorLabel: String, mutate: com.huangguo.drama.data.ProjectLifecycleStore.() -> Unit) {
        scope.launch {
            runCatchingCancellable {
                withContext(Dispatchers.IO) {
                    val store = repository.projectLifecycleStore(context.filesDir)
                    store.mutate()
                    store.loadAll()
                }
            }.onSuccess { updated ->
                lifecycleRecords = updated
            }.onFailure { err ->
                backgroundNotice = err.message ?: errorLabel
            }
        }
    }
    fun changeLifecycle(id: String, success: String, pause: Boolean = false, change: suspend () -> Unit) {
        if (!pendingLifecycle.add(id)) return
        scope.launch {
            try {
                withContext(Dispatchers.IO) { change() }
                backgroundNotice = success
                if (pause) {
                    runCatchingCancellable { BatchGenerationScheduler.pauseTrashedProject(context, repository, id) }
                        .onFailure { backgroundNotice = "$success，请检查后台任务暂停状态" }
                }
                lifecycleRecords = withContext(Dispatchers.IO) { repository.projectLifecycleStore(context.filesDir).loadAll() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                backgroundNotice = "项目操作或列表刷新失败：${e.message ?: "请重试"}"
            } finally { pendingLifecycle.remove(id) }
        }
    }
    fun createAndStart(title: String, genre: com.huangguo.drama.domain.model.DramaGenre, logline: String,
                       style: String, providerId: String, ratio: String = "") {
        if (isCreatingProject) return
        isCreatingProject = true
        scope.launch {
            try {
                val created = repository.createProject(title, genre, logline, style, providerId)
                var stage = "生产设置保存"
                runCatchingCancellable {
                    if (ratio.isNotBlank() && ratio != created.aspectRatio) repository.updateProjectProductionSettings(
                        created.id, ratio, created.narratorVoiceId, created.storyBibleNotes)
                    stage = "首次剧本生成"
                    repository.generateScriptAndStoryboard(created.id, logline, 2, 4)
                }.onFailure { backgroundNotice = "《${created.title}》已创建，${stage}失败：${it.message ?: "请在本项目重试"}" }
                navController.navigate(buildStudioRoute(created.id))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { backgroundNotice = "创建未完成：${e.message ?: "请检查项目列表"}" }
            finally { isCreatingProject = false }
        }
    }
    val cleanupPending by repository.pendingDeletionCleanup.collectAsState()
    LaunchedEffect(cleanupPending) {
        if (cleanupPending) backgroundNotice = "删除已完成，部分文件待下次启动重试清理"
    }
    val projectProgressMap by repository.observeAllProjectEpisodeProgress().collectAsState(initial = emptyMap())
    suspend fun deleteProjectOrNotify(id: String): Boolean =
        runCatchingCancellable { repository.deleteProject(id) }.onFailure { error ->
            Toast.makeText(context, "删除项目失败：${error.message ?: "请稍后重试"}", Toast.LENGTH_LONG).show()
        }.isSuccess
    var selectedPublishPlatform by remember { mutableStateOf(PublishPlatformPreset.BILIBILI_1080P) }
    var templateRefreshTick by remember { mutableIntStateOf(0) }
    var availableStyleTemplates by remember {
        mutableStateOf(
            ProjectTemplateManager.builtInTemplates().map { it.templateId to it.name }
        )
    }
    LaunchedEffect(context, templateRefreshTick) {
        availableStyleTemplates = withContext(Dispatchers.IO) {
            runCatchingCancellable {
                (ProjectTemplateManager.builtInTemplates() +
                    ProjectTemplateManager.listSavedTemplates(File(context.filesDir, "templates")))
                    .distinctBy { it.templateId }
                    .map { it.templateId to it.name }
            }.getOrElse {
                ProjectTemplateManager.builtInTemplates().map { it.templateId to it.name }
            }
        }
    }

    var pickedUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var pickerOriginDirectorTarget by remember { mutableStateOf<Triple<String, String, Long>?>(null) }
    fun directorTarget() = agentCore?.captureMessageTarget()
    val novelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) pickerOriginDirectorTarget = null
        pickedUri = uri
    }
    val reviewUri = pendingExternalUri ?: pickedUri
    if (reviewUri != null) key(reviewUri, pendingExternalUri != null) {
        val reviewTarget = remember {
            if (pendingExternalUri != null) directorTarget() else pickerOriginDirectorTarget
        }
        fun consume() {
            if (pendingExternalUri != null) onExternalUriConsumed(reviewUri) else {
                pickerOriginDirectorTarget = null
                pickedUri = null
            }
        }
        ExternalImportReview(
            uri = reviewUri,
            agentEnabled = agentCore != null && agentModelSlotStore != null,
            describe = { describeExternalDocument(context, it) },
            preview = { readNovelPreview(context, it) },
            onDismiss = ::consume,
            onImportProject = { document ->
                consume()
                scope.launch {
                    externalImportBanner = "正在导入外部文件..."
                    runCatchingCancellable {
                        importExternalDocument(context, repository, document, activeProviderId)
                    }.onSuccess { imported ->
                        externalImportBanner = "已导入外部项目：${imported.title}"
                        navController.navigate(buildStudioRoute(imported.id))
                    }.onFailure { err ->
                        externalImportBanner = "外部文件导入失败：${err.message ?: "格式无效"}"
                    }
                }
            },
            onSend = { novel ->
                consume()
                if (reviewTarget == null) {
                    externalImportBanner = "原会话已失效，请重新选择小说文件"
                } else if (agentCore != null) {
                    if (currentRoute != TopTab.DIRECTOR.route) {
                        navController.popBackStack(TopTab.DIRECTOR.route, inclusive = false)
                    }
                    scope.launch {
                        runCatchingCancellable {
                            agentCore.sendUserMessage(
                                text = "我导入了长篇小说《${novel.title}》（约 ${novel.text.length} 字）。请严格按原著解析章节、建立世界观与角色设定，先生成主要角色的真人定妆照等我确认，确认后再按项目画幅全自动出片。",
                                attachedNovelTitle = novel.title,
                                attachedNovelText = novel.text,
                                attachedBook = novel.book,
                                expectedSessionId = reviewTarget.first,
                                expectedProjectId = reviewTarget.second,
                                expectedSessionEpoch = reviewTarget.third
                            )
                        }.onFailure { err ->
                            externalImportBanner = err.message ?: "发送小说失败，请重新选择文件后重试"
                        }
                    }
                }
            }
        )
    }

    fun navigateTopTab(route: String) {
        if (route == currentRoute) return
        // A queue opened over Studio belongs to that project, not to the saved workbench tab.
        val saveTab = navController.previousBackStackEntry?.destination?.route != "studio/{projectId}"
        if (route == navController.graph.findStartDestination().route) {
            navController.popBackStack(route, inclusive = false, saveState = saveTab)
            return
        }
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = saveTab }
            launchSingleTop = true
            restoreState = true
        }
    }

    val pendingPauses = remember { mutableSetOf<String>() }
    fun pauseBatch(targetKey: String, onCheckpoints: (List<BatchCheckpointUiItem>) -> Unit = {}) {
        val matchedWork = batchWorkInfos.firstOrNull { info ->
            !info.state.isFinished && (info.id.toString() == targetKey ||
                resolveWorkNameFromWorkInfo(info) == targetKey ||
                info.tags.contains(targetKey))
        } ?: run {
            backgroundNotice = "任务状态已变化，请刷新队列"
            return
        }
        val fallbackSpec = BackgroundJobSpec.fromTags(matchedWork.tags)
        val resolvedWorkName = resolveWorkNameFromWorkInfo(matchedWork)
            .takeIf { it.isNotBlank() && it != matchedWork.id.toString() }
            ?: run {
                backgroundNotice = "暂停任务失败：无法识别后台任务名称"
                return
            }
        if (!pendingPauses.add(resolvedWorkName)) return
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    val pauseResult = runCatchingCancellable {
                        BatchGenerationScheduler.pauseWork(
                            context = context,
                            workName = resolvedWorkName,
                            fallbackSpec = fallbackSpec
                        )
                    }
                    pauseResult to runCatchingCancellable { loadCurrentWorkerCheckpointUiItems(context) }.getOrNull()
                }
                updated.second?.let(onCheckpoints)
                backgroundNotice = if (updated.first.getOrNull() != null) {
                    "已暂停后台任务并保存断点：$resolvedWorkName"
                } else {
                    "暂停任务失败：断点未能保存（$resolvedWorkName）"
                }
            } finally {
                pendingPauses.remove(resolvedWorkName)
            }
        }
    }

    @Composable
    fun MainNavigation(route: String?) {
        Column {
            if (route != TopTab.QUEUE.route && activeTasks.isNotEmpty()) {
                BackgroundTaskStrip(activeTasks, onPause = { pauseBatch(it) }, onQueue = { navigateTopTab(TopTab.QUEUE.route) })
            }
            HuangguoBottomBar(tabs, route, activeTasks.size) { navigateTopTab(it.route) }
        }
    }

    // Jobs belong to the app screen. Only the director UI enters and leaves the navigation stack.
    val directorRoute = if (agentCore != null && agentModelSlotStore != null) {
        rememberAgentDirectorRoute(
            repository = repository,
            agentCore = agentCore,
            agentClient = agentClient,
            comicBookStore = comicBookStore,
            comicGenerationPipeline = comicGenerationPipeline,
            modelSlotStore = agentModelSlotStore,
            skillStore = agentSkillStore,
            projects = lifecycleRecords?.let { records ->
                projects.filterNot { records[it.id]?.isTrashed == true }
            }.orEmpty(),
            onImportNovelFile = {
                pickerOriginDirectorTarget = directorTarget()
                runCatchingCancellable { novelPicker.launch(arrayOf("*/*")) }
                    .onFailure {
                        pickerOriginDirectorTarget = null
                        externalImportBanner = "无法打开文件选择器"
                    }
            },
            onOpenLegacyStudio = { activeProjectId ->
                if (activeProjectId.isNullOrBlank()) navigateTopTab(TopTab.WORKBENCH.route)
                else navController.navigate(buildStudioRoute(activeProjectId)) { launchSingleTop = true }
            },
            onOpenQueue = { navigateTopTab(TopTab.QUEUE.route) },
            onOpenModelSettings = { navigateTopTab(TopTab.MODELS.route) },
            bottomNavigation = { MainNavigation(TopTab.DIRECTOR.route) }
        )
    } else null

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        containerColor = HuangguoColors.ObsidianBg,
        bottomBar = {
            if (showBottomBar) MainNavigation(currentRoute)
            else if (showStudioProgress) {
                Box(Modifier.navigationBarsPadding()) {
                    BackgroundTaskStrip(activeTasks, onPause = { pauseBatch(it) }, onQueue = {
                        navController.navigate(TopTab.QUEUE.route) { launchSingleTop = true }
                    })
                }
            }
        }
    ) { innerPadding ->
        val bottom = if (showBottomBar || showStudioProgress) innerPadding.calculateBottomPadding() else 0.dp
        NavHost(
            navController = navController,
            startDestination = tabs.first().route,
            modifier = Modifier.fillMaxSize().padding(bottom = bottom)
                .consumeWindowInsets(androidx.compose.foundation.layout.PaddingValues(bottom = bottom))
        ) {
            if (directorRoute != null) {
                composable(TopTab.DIRECTOR.route) { directorRoute() }
            }
            composable(TopTab.WORKBENCH.route) {
                WorkbenchProjectsScreen(
                    projects = projects,
                    videoConfigs = videoConfigs,
                    activeDefaultProviderId = activeProviderId,
                    onOpenProject = { projectId ->
                        if (projectId.isNotBlank()) navController.navigate(buildStudioRoute(projectId))
                    },
                    onCreateProject = { title, genre, logline, style, providerId ->
                        createAndStart(title, genre, logline, style, providerId)
                    },
                    onDeleteProject = { id ->
                        scope.launch { deleteProjectOrNotify(id) }
                    },
                    onGoToModelHub = { navController.navigate(enginesRoute) },
                    onImportProjectBackup = { backupFile ->
                        repository.importProjectBackupJson(backupFile)
                    },
                    onCreateProjectWithAspectRatio = { title, genre, logline, style, providerId, aspectRatio ->
                        createAndStart(title, genre, logline, style, providerId, aspectRatio)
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
                                    val allTemplates = withContext(Dispatchers.IO) {
                                        ProjectTemplateManager.builtInTemplates() +
                                            ProjectTemplateManager.listSavedTemplates(templatesDir)
                                    }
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
                    lifecycleRecords = lifecycleRecords.orEmpty(),
                    onTogglePinProject = { projectId, pinned ->
                        updateLifecycleRecord("置顶状态保存失败，请重试") { setPinned(projectId, pinned) }
                    },
                    onToggleArchiveProject = { projectId, archived ->
                        updateLifecycleRecord("归档状态保存失败，请重试") { setArchived(projectId, archived) }
                    },
                    onSoftDeleteProject = { projectId ->
                        changeLifecycle(projectId, "项目已移入回收站", pause = true) {
                            trashLock(projectId).withLock {
                                check(repository.observeProject(projectId).first() != null) { "项目不存在" }
                                repository.projectLifecycleStore(context.filesDir).softDeleteProject(projectId)
                            }
                        }
                    },
                    onRestoreProject = { projectId ->
                        changeLifecycle(projectId, "项目已恢复") {
                            repository.restoreTrashedProject(context.filesDir, projectId)
                        }
                    },
                    onPurgeTrashedProject = { projectId ->
                        val candidate = lifecycleRecords?.get(projectId)
                        changeLifecycle(projectId, "项目已彻底删除") {
                            check(candidate != null && repository.purgeTrashedProjectIfUnchanged(context.filesDir, candidate)) { "回收站状态已变化" }
                        }
                    },
                    onUpdateProjectTags = { projectId, tags ->
                        updateLifecycleRecord("标签保存失败，请重试") { setTags(projectId, tags) }
                    },
                )
            }

            composable(TopTab.QUEUE.route) {
                val workStatesKey = remember(batchWorkInfos) { batchWorkInfos.map { it.id to it.state } }
                var checkpointItems by remember { mutableStateOf<List<BatchCheckpointUiItem>>(emptyList()) }
                LaunchedEffect(context, workStatesKey) {
                    checkpointItems = withContext(Dispatchers.IO) {
                        runCatchingCancellable { loadCurrentWorkerCheckpointUiItems(context) }.getOrElse { emptyList() }
                    }
                }
                fun requeue(tasks: List<WorkInfo>) {
                    scope.launch {
                        val results = withContext(Dispatchers.IO) {
                            tasks.map { task ->
                                runCatchingCancellable {
                                    BatchGenerationScheduler.requeue(context, task, backgroundPolicy)
                                }
                            }
                        }
                        val count = results.count { it.isSuccess }
                        val failure = results.firstNotNullOfOrNull { it.exceptionOrNull()?.message }
                        backgroundNotice = when {
                            tasks.isEmpty() -> "未找到可重新入队的任务"
                            count < tasks.size -> "已重新入队 $count 个任务，${tasks.size - count} 个未入队。${failure.orEmpty()}"
                            else -> "已重新入队 $count 个任务，网络限制仍然生效"
                        }
                    }
                }
                GenerationQueueScreen(
                    activeTasks = queueTasks,
                    onBackToStudio = if (navController.previousBackStackEntry?.destination?.route == "studio/{projectId}") {
                        { navController.popBackStack(); Unit }
                    } else null,
                    taskLogs = taskLogs,
                    projects = projects,
                    onCancelTask = { taskId ->
                        scope.launch {
                            val result = runCatchingCancellable {
                                val task = batchWorkInfos.firstOrNull { it.id.toString() == taskId }
                                task != null && BatchGenerationScheduler.cancel(context, task)
                            }
                            backgroundNotice = result.fold(
                                { if (it) "后台任务已取消" else "任务状态已变化，请刷新队列" },
                                { "取消失败：${it.message.orEmpty()}" }
                            )
                        }
                    },
                    onOpenProject = { projectId ->
                        if (projectId.isNotBlank()) navController.navigate(buildStudioRoute(projectId))
                    },
                    onGoToModelHub = { navController.navigate(enginesRoute) },
                    onGoToWorkbench = { navigateTopTab(TopTab.WORKBENCH.route) },
                    onPruneCompletedWork = {
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatchingCancellable { repository.pruneCompletedGenerationWork() }
                            }
                            backgroundNotice = if (result.isSuccess) "已完成队列清理" else
                                "队列清理失败：${result.exceptionOrNull()?.message ?: "未知错误"}"
                        }
                    },
                    onCancelAllWork = {
                        scope.launch {
                            backgroundNotice = runCatchingCancellable { repository.cancelAllGenerationWork() }.fold(
                                { "已取消 $it 个后台任务" }, { it.message ?: "取消后台任务失败" }
                            )
                        }
                    },
                    onRetryAllFailed = {
                        requeue(batchWorkInfos.filter { it.state == WorkInfo.State.FAILED })
                    },
                    onExportCostLedgerCsv = {
                        withContext(Dispatchers.IO) {
                            val ledgerFile = File(context.filesDir, "actual_cost_ledger.jsonl")
                            val outCsv = File(context.filesDir, "exports/cost_ledger_${System.currentTimeMillis()}.csv")
                            repository.exportActualCostLedgerCsv(ledgerFile, outCsv).absolutePath
                        }
                    },
                    onRunNowTask = { taskId ->
                        requeue(batchWorkInfos.filter { it.id.toString() == taskId && it.state == WorkInfo.State.ENQUEUED })
                    },
                    onRetryTask = { taskId ->
                        requeue(batchWorkInfos.filter { it.id.toString() == taskId && it.state == WorkInfo.State.FAILED })
                    },
                    pausedCheckpoints = checkpointItems,
                    onPauseActiveBatch = { targetKey -> pauseBatch(targetKey) { checkpointItems = it } },
                    onResumeCheckpoint = { item ->
                        scope.launch {
                            val resumeResult = withContext(Dispatchers.IO) {
                                val workName = runCatchingCancellable {
                                    BatchGenerationScheduler.resumeWork(
                                        context = context,
                                        workName = item.workName,
                                        policy = backgroundPolicy,
                                        maxBudgetCnyOverride = item.budgetOverride
                                    )
                                }
                                workName to runCatchingCancellable { loadCurrentWorkerCheckpointUiItems(context) }.getOrNull()
                            }
                            resumeResult.second?.let { checkpointItems = it }
                            backgroundNotice = when {
                                resumeResult.first.isFailure -> {
                                    "恢复任务时出错：${resumeResult.first.exceptionOrNull()?.message ?: "未知错误"}"
                                }
                                resumeResult.first.getOrNull() == null -> {
                                    "任务未恢复：预算已用完或断点不存在，请提高该任务预算后再恢复"
                                }
                                else -> {
                                    "已从断点恢复后台任务：${resumeResult.first.getOrNull()}"
                                }
                            }
                        }
                    },
                    onDiscardCheckpoint = { workName ->
                        val hasActiveWork = batchWorkInfos.any { info ->
                            !info.state.isFinished &&
                                (resolveWorkNameFromWorkInfo(info) == workName || info.tags.contains(workName))
                        }
                        if (hasActiveWork) {
                            backgroundNotice = "任务仍在运行，不能清理它的断点或章节清单：$workName"
                        } else {
                            scope.launch {
                                val updated = withContext(Dispatchers.IO) {
                                    runCatchingCancellable {
                                        discardWorkerCheckpoint(context, workName)
                                        loadCurrentWorkerCheckpointUiItems(context)
                                    }
                                }
                                updated.onSuccess { checkpointItems = it }
                                backgroundNotice = if (updated.isSuccess) "已丢弃后台断点：$workName" else
                                    "断点清理失败：${updated.exceptionOrNull()?.message ?: "未知错误"}"
                            }
                        }
                    }
                )
            }

            composable(
                route = "studio/{projectId}",
                arguments = listOf(navArgument("projectId") { type = NavType.StringType })
            ) { entry ->
                val studioId = entry.arguments?.getString("projectId").orEmpty()
                var admitted by remember(studioId, lifecycleRecords?.get(studioId)) { mutableStateOf(false) }
                LaunchedEffect(studioId, lifecycleRecords?.get(studioId)) {
                    val result = runCatchingCancellable {
                        !repository.isProjectTrashed(studioId) && repository.observeProject(studioId).first() != null
                    }
                    admitted = result.getOrDefault(false)
                    if (!admitted) {
                        val err = result.exceptionOrNull()
                        backgroundNotice = if (err is CorruptedProjectLifecycleException) {
                            err.message ?: "项目生命周期文件已损坏，已阻止进入工作台"
                        } else {
                            "项目不可用，请先从回收站恢复"
                        }
                        navController.popBackStack()
                    }
                }
                if (!admitted) return@composable
                var theaterEpisode by rememberSaveable(studioId) { mutableStateOf<String?>(null) }
                theaterEpisode?.let { sourceId ->
                    com.huangguo.drama.ui.workbench.ProjectTheaterDialog(
                        episodes = allEpisodes.filter { it.dramaId == "user_drama_$studioId" }.sortedBy { it.episodeNumber },
                        initialId = "te_user_$sourceId",
                        aspectRatio = projects.firstOrNull { it.id == studioId }?.aspectRatio ?: "16:9",
                        onDismiss = { theaterEpisode = null }
                    )
                }
                StudioRouteContent(
                    projectId = studioId,
                    repository = repository,
                    context = context,
                    scope = scope,
                    videoConfigs = videoConfigs,
                    backgroundPolicy = backgroundPolicy,
                    undoRedoManager = repository.undoRedoManager,
                    availableStyleTemplates = availableStyleTemplates,
                    selectedPublishPlatform = selectedPublishPlatform,
                    onSelectPublishPlatform = { selectedPublishPlatform = it },
                    onTemplateRefresh = { templateRefreshTick++ },
                    onBack = { navController.popBackStack() },
                    onSpeakDialogue = onSpeakDialogue,
                    onPreviewNarratorVoice = onPreviewNarratorVoice,
                    onGoToModelHub = { modelProjectId = studioId; navController.navigate(enginesRoute) },
                    onOpenTheater = { theaterEpisode = it },
                    onRenderingActiveChanged = onRenderingActiveChanged
                )
            }

            if (agentCore != null && agentModelSlotStore != null) {
                composable(TopTab.MODELS.route) {
                    val registry by agentModelSlotStore.registryState.collectAsState()
                    val aliases by agentModelSlotStore.configuredKeyAliasesState.collectAsState()
                    ModelCenterScreen(
                        registry = registry,
                        aliases = aliases,
                        onSetup = agentModelSlotStore::setupDirector,
                        onDirector = { navigateTopTab(TopTab.DIRECTOR.route) },
                        onRoles = { navController.navigate(ROUTE_ROLES) },
                        onWorkbench = { navController.navigate(enginesRoute) }
                    )
                }
                composable(ROUTE_ROLES) {
                    AgentModelRoutingRoute(agentModelSlotStore, agentClient) { navController.popBackStack() }
                }
            }
            composable(enginesRoute) {
                var lastCrashLog by remember(context) { mutableStateOf("") }
                LaunchedEffect(context) {
                    lastCrashLog = withContext(Dispatchers.IO) {
                        runCatchingCancellable { HuangguoApp.readLastCrashLog(context) }.getOrDefault("")
                    }
                }
                var modelCallStats by remember { mutableStateOf<ModelCallStats?>(null) }
                var ledgerSummary by remember { mutableStateOf<ActualCostLedgerSummary?>(null) }
                var maxVideoConcurrency by remember { mutableIntStateOf(2) }
                val wave8ConfigStore = repository.configStore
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
                                runCatchingCancellable {
                                    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                                        val output = ByteArrayOutputStream()
                                        copyBounded(input, output, MAX_ENCRYPTED_CONFIG_BYTES)
                                        output.toByteArray()
                                    } ?: error("无法读取所选的 .hgcfg 备份文件")
                                    wave8ConfigStore.importEncryptedConfigWithReport(bytes, String(heldPassphrase)).getOrThrow()
                                }
                            }
                        } finally {
                            heldPassphrase.fill('\u0000')
                        }
                        encryptedBackupState = result.fold(
                            onSuccess = { report ->
                                encryptedBackupState.copy(
                                    isImporting = false,
                                    isError = false,
                                    statusMessage = if (report.restoredAgent) {
                                        "已恢复工作台和 Agent 模型库、六槽绑定、独立密钥及审批策略（${report.count} 项）"
                                    } else {
                                        "已恢复工作台 ${report.count} 项。旧备份不含 Agent 配置，保留本机模型、密钥及审批策略，请核对六槽绑定。"
                                    }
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
                        runCatchingCancellable { repository.getVideoProviderHealthStatuses() }.getOrElse { emptyList() }
                    )
                }
                LaunchedEffect(taskLogs.size) {
                    modelCallStats = runCatchingCancellable { repository.summarizeModelCallLogs() }.getOrNull()
                    ledgerSummary = runCatchingCancellable { repository.summarizeActualCostLedger() }.getOrNull()
                    providerHealthStatuses = runCatchingCancellable { repository.getVideoProviderHealthStatuses() }.getOrElse { emptyList() }
                }
                LaunchedEffect(Unit) {
                    maxVideoConcurrency = runCatchingCancellable { repository.getMaxVideoConcurrency() }.getOrDefault(2)
                }
                val preflightProject = projects.firstOrNull { it.id == modelProjectId && lifecycleRecords?.get(it.id)?.isTrashed != true }
                var preflightEpisodes by remember(preflightProject?.id) { mutableStateOf<List<com.huangguo.drama.domain.model.Episode>>(emptyList()) }
                var preflightShots by remember(preflightProject?.id) { mutableStateOf<List<com.huangguo.drama.domain.model.StoryboardShot>>(emptyList()) }
                var preflightContinuityWarnings by remember(preflightProject?.id) { mutableStateOf<List<String>>(emptyList()) }
                LaunchedEffect(preflightProject?.id) {
                    val pid = preflightProject?.id ?: return@LaunchedEffect
                    repository.observeProjectShots(pid).collect { preflightShots = it }
                }
                LaunchedEffect(preflightProject?.id) {
                    val pid = preflightProject?.id ?: return@LaunchedEffect
                    repository.observeEpisodes(pid).collect { episodes ->
                        preflightEpisodes = episodes
                        preflightContinuityWarnings = withContext(Dispatchers.IO) {
                            runCatchingCancellable { repository.continuityStore(context.filesDir)
                                .detectContinuityWarnings(pid, episodes.map { it.toEntity() })
                                .map { "${it.title}：${it.detail}" } }.getOrElse { listOf("连续性记录读取失败") }
                        }
                    }
                }
                ModelHubAndProfileScreen(
                    modifier = Modifier.navigationBarsPadding(),
                    onBack = if (agentEnabled) ({ navController.popBackStack(); Unit }) else null,
                    ledgerRepository = repository,
                    videoConfigs = videoConfigs,
                    activeDefaultProviderId = activeProviderId,
                    llmConfig = llmConfig,
                    taskLogs = taskLogs,
                    followedDramas = followedDramas,
                    allDramas = dramas,
                    watchHistory = watchHistory,
                    onSaveVideoConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveVideoModelConfig(cfg) } },
                    onSetDefaultProvider = { id -> withContext(Dispatchers.IO) { repository.setActiveDefaultProvider(id) } },
                    onTestProvider = { cfg -> repository.testProviderConnection(cfg) },
                    onSaveLlmConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveLlmConfig(cfg) } },
                    onClearLogs = { scope.launch { repository.clearTaskLogs() } },
                    onPlayDrama = null,
                    onResumeDrama = null,
                    imageConfig = imageConfig,
                    ttsConfig = ttsConfig,
                    lipSyncConfig = lipSyncConfig,
                    imageHostConfig = imageHostConfig,
                    onSaveImageConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveImageConfig(cfg) } },
                    onSaveTtsConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveTtsConfig(cfg) } },
                    onSaveLipSyncConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveLipSyncConfig(cfg) } },
                    onSaveImageHostConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveImageHostConfig(cfg) } },
                    onProbeLlmConnectivity = { repository.probeLlmConnectivity(it) },
                    onProbeImageConnectivity = { repository.probeImageConnectivity(it) },
                    onClearModelLogs = { repository.clearModelCallLogs() },
                    onProbeTtsConnectivity = { repository.probeTtsConnectivity(it) },
                    onProbeImageHostConnectivity = { repository.probeImageHostConnectivity(it) },
                    onInspectStorageUsage = { repository.inspectStorageUsage() },
                    onCleanupOrphanedTempFiles = { repository.cleanupOrphanedTempFiles() },
                    lastCrashLog = lastCrashLog,
                    onClearCrashLog = {
                        lastCrashLog = ""
                        scope.launch(Dispatchers.IO) {
                            runCatchingCancellable { HuangguoApp.clearLastCrashLog(context) }
                        }
                    },
                    onProbeVideoConnectivity = { repository.probeVideoConnectivity() },
                    onProbeLipSyncConnectivity = { repository.probeLipSyncConnectivity(it) },
                    modelCallStats = modelCallStats,
                    maxVideoConcurrency = maxVideoConcurrency,
                    onSaveMaxVideoConcurrency = { limit ->
                        repository.setMaxVideoConcurrency(limit)
                        maxVideoConcurrency = runCatchingCancellable { repository.getMaxVideoConcurrency() }.getOrDefault(limit)
                    },
                    onApplyProfilePreset = { preset ->
                        repository.applyProductionProfilePreset(preset).also {
                            maxVideoConcurrency = runCatchingCancellable { repository.getMaxVideoConcurrency() }.getOrDefault(maxVideoConcurrency)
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
                        runCatchingCancellable { repository.resetVideoProviderCircuit(providerId) }
                        providerHealthStatuses = runCatchingCancellable { repository.getVideoProviderHealthStatuses() }.getOrElse { emptyList() }
                    },
                    activeProject = preflightProject,
                    activeEpisodes = preflightEpisodes,
                    activeShots = preflightShots,
                    activeContinuityWarnings = preflightContinuityWarnings,
                    audioHostConfig = audioHostConfig,
                    onSaveAudioHostConfig = { cfg ->
                        withContext(Dispatchers.IO) { repository.saveAudioHostConfig(cfg) }
                    },
                    costGovernanceConfig = costGovernanceConfig,
                    onSaveCostGovernanceConfig = { cfg ->
                        withContext(Dispatchers.IO) { repository.saveCostGovernanceConfig(cfg) }
                    },
                    encryptedBackupState = encryptedBackupState,
                    onExportEncryptedConfig = { passphrase ->
                        scope.launch {
                            encryptedBackupState = encryptedBackupState.copy(isExporting = true, isError = false, statusMessage = null)
                            val result = try {
                                withContext(Dispatchers.IO) {
                                    runCatchingCancellable {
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
                                runCatchingCancellable { repository.inspectOrphanedStorage(includeCacheDir = true) }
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
                                        runCatchingCancellable { repository.inspectOrphanedStorage(includeCacheDir = true) }.getOrNull()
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
                                runCatchingCancellable {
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
    tabs: List<TopTab>,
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
                .selectableGroup()
                .padding(vertical = 4.dp, horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEach { tab ->
                val selected = currentRoute == tab.route
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .selectable(selected = selected, role = Role.Tab) { onSelectTab(tab) }
                        .padding(vertical = 4.dp),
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
                            contentDescription = if (tab == TopTab.QUEUE && runningQueueCount > 0) "$runningQueueCount 个后台任务" else null,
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
