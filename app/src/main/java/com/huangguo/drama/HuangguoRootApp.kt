package com.huangguo.drama

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentSessionState
import com.huangguo.drama.agent.AgentSkillStore
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.data.CorruptedProjectLifecycleException
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.observeComicProjectProgress
import com.huangguo.drama.data.remote.SingleShotAiRewriter
import com.huangguo.drama.data.ProjectTemplateManager
import com.huangguo.drama.data.toProjectDraft
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.data.isProjectTrashed
import com.huangguo.drama.data.projectLifecycleStore
import com.huangguo.drama.ui.agent.AgentModelRoutingRoute
import com.huangguo.drama.ui.agent.ModelCenterScreen
import com.huangguo.drama.ui.agent.rememberAgentDirectorRoute
import com.huangguo.drama.ui.comic.ComicBibleSheet
import com.huangguo.drama.ui.queue.BackgroundTaskStrip
import com.huangguo.drama.ui.queue.QueueRoute
import com.huangguo.drama.ui.queue.rememberQueueState
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.work.BackgroundWorkPolicy
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@Composable
fun HuangguoRootApp(
    repository: DramaRepository,
    singleShotAiRewriter: SingleShotAiRewriter? = null,
    pendingExternalUri: Uri? = null,
    onExternalUriConsumed: (Uri) -> Unit = {},
    onRenderingActiveChanged: (Boolean) -> Unit = {},
    agentCore: NovelAgentCore? = null,
    agentClient: NovelAgentClient? = null,
    comicBookStore: ComicBookStore? = null,
    comicGenerationPipeline: ComicGenerationPipeline? = null,
    agentModelSlotStore: AgentModelSlotStore? = null,
    agentSkillStore: AgentSkillStore? = null,
    pendingSharedText: String? = null,
    onSharedTextConsumed: (String) -> Unit = {},
    comicLink: com.huangguo.drama.comic.ComicLink? = null,
    onComicLinkConsumed: (com.huangguo.drama.comic.ComicLink) -> Unit = {},
) {
    val navController = rememberNavController()
    val scope = rememberCoroutineScope()

    val projects by repository.projectsFlow.collectAsState(initial = emptyList())
    val projectShotProgress by repository.observeAllProjectShotProgress().collectAsState(initial = emptyMap())
    val context = LocalContext.current
    val library = remember(repository) { ProjectLibraryState() }
    val lifecycleStore = remember(repository, context) {
        repository.projectLifecycleStore(context.filesDir)
    }
    val lifecycleFlow = remember(lifecycleStore) { lifecycleStore.observeAll() }
    val lifecycleRecords by lifecycleFlow.collectAsState()
    var lifecycleReady by remember(lifecycleStore) { mutableStateOf(false) }
    val notices = remember { mutableStateOf<String?>(null) }
    var backgroundNotice by notices
    LaunchedEffect(lifecycleStore) {
        runCatchingCancellable {
            withContext(Dispatchers.IO) { lifecycleStore.loadAll() }
        }.onSuccess {
            lifecycleReady = true
        }.onFailure { err ->
            backgroundNotice = err.message ?: "项目生命周期文件已损坏，已阻止生产与覆盖写入"
        }
    }
    val comicProjectIds = remember(projects) { projects.map { it.id } }
    val comicProgressByProject by remember(repository, comicProjectIds) {
        repository.observeComicProjectProgress(comicProjectIds)
    }.collectAsState(initial = emptyMap())
    val modelInputs = collectModelHubInputs(repository)
    val taskLogs by repository.taskLogsFlow.collectAsState(initial = emptyList())
    val backgroundPolicy by repository.backgroundWorkPolicyFlow
        .collectAsState(initial = BackgroundWorkPolicy.SAFE_DEFAULT)
    val queue = rememberQueueState(repository, projects, backgroundPolicy, notices, scope)
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val agentEnabled = agentCore != null && agentModelSlotStore != null
    val agentSessionFlow: StateFlow<AgentSessionState?> = remember(agentCore) {
        agentCore?.sessionState ?: MutableStateFlow<AgentSessionState?>(null)
    }
    val agentSession by agentSessionFlow.collectAsState()
    val agentQueuedCountFlow: StateFlow<Int> = remember(agentCore) {
        agentCore?.queuedMessageCount ?: MutableStateFlow(0)
    }
    val agentQueuedCount by agentQueuedCountFlow.collectAsState()
    var agentExternalWorkBusy by remember(agentCore) { mutableStateOf(false) }
    val tabs = remember(agentEnabled) { mainTabs(agentEnabled) }
    val enginesRoute = if (agentEnabled) ROUTE_ENGINES else TopTab.MODELS.route
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val activeTasks = remember(queue.tasks) { queue.tasks.filter { it.isRunning } }
    val showBottomBar = !keyboardOpen && currentRoute != TopTab.DIRECTOR.route && tabs.any { it.route == currentRoute }
    val showStudioProgress = !keyboardOpen && currentRoute == "studio/{projectId}" && activeTasks.isNotEmpty()
    val externalImportBanner = remember { mutableStateOf<String?>(null) }
    pendingSharedText?.let { text ->
        var importing by remember(text) { mutableStateOf(false) }
        val directorTarget = remember(text, agentCore) {
            agentCore?.captureMessageTarget()?.takeIf { agentCore.isSessionReady(it.third) }
        }
        AlertDialog(
            onDismissRequest = { if (!importing) onSharedTextConsumed(text) },
            title = { Text("导入分享的文本（${text.length} 字）") },
            text = { Text(text.take(320), maxLines = 10) },
            dismissButton = {
                TextButton(enabled = !importing, onClick = { onSharedTextConsumed(text) }) { Text("取消") }
            },
            confirmButton = {
                Column {
                    if (agentEnabled && agentCore != null) {
                        TextButton(enabled = !importing && directorTarget != null, onClick = {
                            val target = directorTarget ?: return@TextButton
                            if (importing) return@TextButton
                            importing = true
                            scope.launch {
                                try {
                                    runCatchingCancellable {
                                        val title = text.trimStart().lineSequence().first().take(40)
                                        agentCore.sendUserMessage(
                                            text = "我分享了小说文本《$title》。请按原文解析章节与角色，先生成角色设定图等待确认，再继续生成漫画。",
                                            attachedNovelTitle = title,
                                            attachedNovelText = text,
                                            expectedSessionId = target.first,
                                            expectedProjectId = target.second,
                                            expectedSessionEpoch = target.third,
                                            onQueued = {
                                                onSharedTextConsumed(text)
                                                navController.navigate(TopTab.DIRECTOR.route) { launchSingleTop = true }
                                            }
                                        )
                                    }.onFailure {
                                        externalImportBanner.value = "发送文本失败：${it.message ?: "请重试"}"
                                    }
                                } finally {
                                    importing = false
                                }
                            }
                        }) { Text("发送给导演") }
                    }
                    TextButton(enabled = !importing, onClick = {
                        if (importing) return@TextButton
                        importing = true
                        scope.launch {
                            runCatchingCancellable {
                                withContext(Dispatchers.IO) {
                                    val file = File.createTempFile("shared_", ".txt", context.cacheDir)
                                    try {
                                        file.writeText(text)
                                        importNovelFileCreatingProject(
                                            repository, file, text.trimStart().lineSequence().first().take(40),
                                            DramaGenre.NOVEL_GENERAL, ComicAspectRatio.PORTRAIT_3_4.ratio, ""
                                        ).getOrThrow()
                                    } finally {
                                        file.delete()
                                    }
                                }
                            }.onSuccess {
                                onSharedTextConsumed(text)
                                navController.navigate(buildStudioRoute(it.id))
                            }.onFailure {
                                importing = false
                                externalImportBanner.value = "文本导入失败：${it.message ?: "请检查文本格式"}"
                            }
                        }
                    }) { Text(if (importing) "处理中…" else "导入本地项目") }
                }
            }
        )
    }
    var pendingComicChapter by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingComicPanel by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingComicProject by rememberSaveable { mutableStateOf<String?>(null) }
    var globalStyleBible by remember { mutableStateOf<ComicBibleState?>(null) }
    var globalStyleProjectId by remember { mutableStateOf("") }
    var globalStyleDefaultPrompt by remember { mutableStateOf("") }
    var globalStyleLoadingProject by remember { mutableStateOf<String?>(null) }
    var modelProjectId by rememberSaveable { mutableStateOf("") }
    val cleanupPending by repository.pendingDeletionCleanup.collectAsState()
    LaunchedEffect(cleanupPending) {
        if (cleanupPending) backgroundNotice = "删除已完成，部分文件待下次启动重试清理"
    }
    val projectProgressMap by repository.observeAllProjectEpisodeProgress().collectAsState(initial = emptyMap())
    var templateRefreshTick by remember { mutableIntStateOf(0) }
    var availableStyleTemplates by remember {
        mutableStateOf(
            ProjectTemplateManager.builtInTemplates().map { it.toProjectDraft() }
        )
    }
    LaunchedEffect(context, templateRefreshTick) {
        availableStyleTemplates = withContext(Dispatchers.IO) {
            runCatchingCancellable {
                (ProjectTemplateManager.builtInTemplates() +
                    ProjectTemplateManager.listSavedTemplates(File(context.filesDir, "templates")))
                    .distinctBy { it.templateId }
                    .map { it.toProjectDraft() }
            }.getOrElse {
                ProjectTemplateManager.builtInTemplates().map { it.toProjectDraft() }
            }
        }
    }

    val novelImporter = rememberNovelImporter(
        repository = repository,
        pendingExternalUri = pendingExternalUri,
        onExternalUriConsumed = onExternalUriConsumed,
        agentCore = agentCore,
        agentEnabled = agentEnabled,
        currentRoute = currentRoute,
        navController = navController,
        scope = scope,
        banner = externalImportBanner,
    )

    fun navigateTopTab(route: String) {
        if (route == currentRoute) return
        if (route == TopTab.QUEUE.route && currentRoute == "studio/{projectId}") {
            navController.navigate(route) { launchSingleTop = true }
            return
        }
        val saveTab = navController.currentBackStackEntry?.destination?.route != "studio/{projectId}"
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

    LaunchedEffect(comicLink) {
        val link = comicLink ?: return@LaunchedEffect
        runCatchingCancellable {
            val core = checkNotNull(agentCore) { "漫画工坊未初始化" }
            val project = withContext(Dispatchers.IO) {
                val target = checkNotNull(repository.observeProject(link.project).first()) { "作品不存在" }
                check(!repository.isProjectTrashed(link.project)) { "作品已移入回收站" }
                val chapter = checkNotNull(comicBookStore?.loadChapter(link.project, link.chapter)) { "漫画话次不存在" }
                check(link.panel == null || chapter.panels.any { it.id == link.panel }) { "分格不存在" }
                target
            }
            if (core.sessionState.value.projectId != project.id) {
                check(!core.sessionState.value.isRunning) { "请先暂停导演任务再切换作品" }
                core.switchProjectSession(project.id, project.title)
            }
            check(core.sessionState.value.projectId == project.id) { "无法切换作品" }
            pendingComicProject = project.id
            pendingComicChapter = link.chapter
            pendingComicPanel = link.panel
            navigateTopTab(TopTab.DIRECTOR.route)
        }.onFailure { backgroundNotice = it.message ?: "无法打开漫画链接" }
        onComicLinkConsumed(link)
    }

    @Composable
    fun MainNavigation(route: String?) {
        Column {
            if (route != TopTab.QUEUE.route && activeTasks.isNotEmpty()) {
                BackgroundTaskStrip(
                    activeTasks,
                    onPause = { queue.pauseBatch(it) },
                    onQueue = { navigateTopTab(TopTab.QUEUE.route) },
                    onCancelTask = { queue.cancelTask(it) },
                    onOpenProject = { projectId ->
                        if (projectId.isNotBlank()) {
                            navController.navigate(buildStudioRoute(projectId)) { launchSingleTop = true }
                        }
                    }
                )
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
            projects = if (lifecycleReady) projects.filterNot { lifecycleRecords[it.id]?.isTrashed == true } else emptyList(),
            onImportNovelFile = novelImporter.openPicker,
            isImportingNovel = novelImporter.isImporting,
            onOpenProjectStudio = { activeProjectId ->
                if (activeProjectId.isNullOrBlank()) navigateTopTab(TopTab.WORKBENCH.route)
                else navController.navigate(buildStudioRoute(activeProjectId)) { launchSingleTop = true }
            },
            onOpenQueue = { navigateTopTab(TopTab.QUEUE.route) },
            onOpenModelSettings = { navigateTopTab(TopTab.MODELS.route) },
            onOpenWorkbenchEngines = { navController.navigate(enginesRoute) { launchSingleTop = true } },
            pendingComicProject = pendingComicProject,
            pendingComicChapter = pendingComicChapter,
            pendingComicPanel = pendingComicPanel,
            onExternalWorkBusyChanged = { agentExternalWorkBusy = it },
            onComicProjectOpened = {
                pendingComicProject = null
                pendingComicChapter = null
                pendingComicPanel = null
            },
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
                        BackgroundTaskStrip(
                            activeTasks,
                            onPause = { queue.pauseBatch(it) },
                            onQueue = {
                                navController.navigate(TopTab.QUEUE.route) { launchSingleTop = true }
                            },
                            onCancelTask = { queue.cancelTask(it) },
                            onOpenProject = { projectId ->
                                if (projectId.isNotBlank()) {
                                    navController.navigate(buildStudioRoute(projectId)) { launchSingleTop = true }
                                }
                            }
                        )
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
                    ProjectLibraryRoute(
                        repository = repository,
                        scope = scope,
                        projects = projects,
                        availableStyleTemplates = availableStyleTemplates,
                        projectProgressMap = projectProgressMap,
                        projectShotProgress = projectShotProgress,
                        comicProgressByProject = comicProgressByProject,
                        lifecycleRecords = lifecycleRecords,
                        library = library,
                        notices = notices,
                        onOpenProject = { navController.navigate(buildStudioRoute(it)) },
                        onGoToModelHub = { navigateTopTab(TopTab.MODELS.route) },
                        onOpenDirector = if (agentEnabled) ({ navigateTopTab(TopTab.DIRECTOR.route) }) else null
                    )
                }
                composable(TopTab.QUEUE.route) {
                    QueueRoute(
                        repository, queue, projects, taskLogs,
                        onBackToStudio = if (navController.previousBackStackEntry?.destination?.route == "studio/{projectId}") {
                            { navController.popBackStack(); Unit }
                        } else null,
                        onOpenProject = { projectId ->
                            if (projectId.isNotBlank()) {
                                navController.navigate(buildStudioRoute(projectId)) {
                                    launchSingleTop = true
                                }
                            }
                        },
                        onGoToModelHub = { modelProjectId = navController.previousBackStackEntry?.arguments?.getString("projectId")
                            ?: activeTasks.map { it.projectId }.filter { it.isNotBlank() }.distinct().singleOrNull()
                            ?: agentCore?.sessionState?.value?.projectId.orEmpty(); navController.navigate(enginesRoute) { launchSingleTop = true } },
                        onGoToWorkbench = { navigateTopTab(TopTab.WORKBENCH.route) },
                    )
                }
                composable(
                    route = "studio/{projectId}",
                    arguments = listOf(navArgument("projectId") { type = NavType.StringType })
                ) { entry ->
                    val studioId = entry.arguments?.getString("projectId").orEmpty()
                    var admitted by rememberSaveable(studioId) { mutableStateOf(false) }
                    LaunchedEffect(studioId, lifecycleRecords[studioId]) {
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

                    val studioProjectTitle = projects.firstOrNull { it.id == studioId }?.title.orEmpty()
                    val currentAgentSession = agentSession
                    val busyOnOtherProject = agentCore != null && currentAgentSession != null &&
                        currentAgentSession.isBusyOnOtherProject(studioId, agentQueuedCount, agentExternalWorkBusy)
                    var switchingAgentProject by remember(studioId) { mutableStateOf(false) }

                    LaunchedEffect(
                        agentCore, studioId, studioProjectTitle, currentAgentSession?.projectId,
                        currentAgentSession?.projectTitle, currentAgentSession?.isRunning,
                        currentAgentSession?.pendingApproval?.id, agentQueuedCount, agentExternalWorkBusy
                    ) {
                        val core = agentCore ?: return@LaunchedEffect
                        if (studioId.isBlank()) return@LaunchedEffect
                        val current = core.sessionState.value
                        if (current.projectId == studioId) {
                            if (current.projectTitle.isBlank() && studioProjectTitle.isNotBlank() &&
                                !current.hasBlockingWork(core.queuedMessageCount.value, agentExternalWorkBusy)) {
                                runCatchingCancellable { core.switchProjectSession(studioId, studioProjectTitle) }
                            }
                            return@LaunchedEffect
                        }
                        if (current.hasBlockingWork(core.queuedMessageCount.value, agentExternalWorkBusy)) return@LaunchedEffect
                        runCatchingCancellable {
                            core.switchProjectSession(studioId, studioProjectTitle)
                        }.onFailure { backgroundNotice = it.message ?: "同步导演会话失败，请稍后重试" }
                    }

                    val openDirectorForStudio: (() -> Unit)? = if (agentEnabled) {
                        {
                            scope.launch {
                                val core = agentCore
                                if (core != null) {
                                    val current = core.sessionState.value
                                    if (current.projectId != studioId &&
                                        !current.hasBlockingWork(core.queuedMessageCount.value, agentExternalWorkBusy)) {
                                        runCatchingCancellable { core.switchProjectSession(studioId, studioProjectTitle) }
                                    }
                                }
                                navigateTopTab(TopTab.DIRECTOR.route)
                            }
                        }
                    } else null

                    val openGlobalStyleForStudio: () -> Unit = {
                        if (globalStyleLoadingProject == null && globalStyleBible == null) {
                            if (studioId == NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID) {
                                backgroundNotice = "保留项目不参与工作区画风维护，已有漫画数据未更改"
                            } else {
                                globalStyleLoadingProject = studioId
                                scope.launch {
                                    try {
                                        runCatchingCancellable {
                                            val store = comicBookStore ?: repository.comicBookStore
                                            val loaded = withContext(Dispatchers.IO) {
                                                ComicBibleStore(store.rootFilesDir).loadBible(studioId)
                                                    ?: ComicBibleState(projectId = studioId)
                                            }
                                            val liveProject = repository.observeProject(studioId).first()
                                                ?: error("项目已删除或不可用")
                                            globalStyleDefaultPrompt = liveProject.visualStyle
                                            globalStyleProjectId = studioId
                                            globalStyleBible = loaded
                                        }.onFailure { backgroundNotice = it.message ?: "无法读取全局画风圣经" }
                                    } finally {
                                        globalStyleLoadingProject = null
                                    }
                                }
                            }
                        }
                    }

                    StudioRouteContent(
                        projectId = studioId,
                        repository = repository,
                        singleShotAiRewriter = singleShotAiRewriter,
                        comicProgress = comicProgressByProject[studioId],
                        onOpenGlobalStyle = openGlobalStyleForStudio,
                        onOpenDirector = openDirectorForStudio,
                        agentSessionBanner = if (busyOnOtherProject && currentAgentSession != null) {
                            {
                                ActiveProjectBusyBanner(
                                    activeProjectTitle = currentAgentSession.projectTitle,
                                    studioProjectTitle = studioProjectTitle,
                                    statusText = currentAgentSession.activeStatusText,
                                    switching = switchingAgentProject,
                                    onReturnToDirector = { navigateTopTab(TopTab.DIRECTOR.route) },
                                    onPauseAndSwitch = {
                                        if (!switchingAgentProject) {
                                            switchingAgentProject = true
                                            scope.launch {
                                                try {
                                                    runCatchingCancellable {
                                                        val core = checkNotNull(agentCore) { "漫画工坊未初始化" }
                                                        core.pauseRun()
                                                        core.switchProjectSession(studioId, studioProjectTitle)
                                                    }.onFailure { backgroundNotice = it.message ?: "切换导演会话失败" }
                                                } finally {
                                                    switchingAgentProject = false
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                        } else null,
                        context = context,
                        scope = scope,
                        backgroundPolicy = backgroundPolicy,
                        undoRedoManager = repository.undoRedoManager,
                        availableStyleTemplates = remember(availableStyleTemplates) {
                            availableStyleTemplates.map { it.templateId to it.name }
                        },
                        onTemplateRefresh = { templateRefreshTick++ },
                        onBack = { navController.popBackStack() },
                        onGoToModelHub = {
                            modelProjectId = studioId
                            val targetRoute = if (agentEnabled) ROUTE_ROLES else enginesRoute
                            navController.navigate(targetRoute) { launchSingleTop = true }
                        },
                        onOpenQueue = { navigateTopTab(TopTab.QUEUE.route) },
                        onOpenComicStudio = { chapterId, panelId ->
                            scope.launch {
                                runCatchingCancellable {
                                    val core = checkNotNull(agentCore) { "漫画工坊未初始化" }
                                    check(directorRoute != null && comicBookStore != null && comicGenerationPipeline != null) {
                                        "漫画工坊未初始化"
                                    }
                                    val target = checkNotNull(projects.firstOrNull { it.id == studioId }) { "找不到当前作品" }
                                    if (core.sessionState.value.projectId != studioId) {
                                        check(!core.sessionState.value.isRunning) { "请先暂停导演任务再切换作品" }
                                        core.switchProjectSession(studioId, target.title)
                                    }
                                    check(core.sessionState.value.projectId == studioId) { "无法打开当前作品" }
                                    pendingComicChapter = chapterId
                                    pendingComicPanel = panelId
                                    pendingComicProject = studioId
                                    navigateTopTab(TopTab.DIRECTOR.route)
                                }.onFailure { backgroundNotice = it.message ?: "无法打开漫画工坊" }
                            }
                        },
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
                            onRoles = { navController.navigate(ROUTE_ROLES) { launchSingleTop = true } },
                            onWorkbench = { navController.navigate(enginesRoute) { launchSingleTop = true } }
                        )
                    }
                    composable(ROUTE_ROLES) {
                        AgentModelRoutingRoute(
                            modelSlotStore = agentModelSlotStore,
                            agentClient = agentClient,
                            onBack = { navController.popBackStack() },
                            onOpenWorkbenchEngines = { navController.navigate(enginesRoute) { launchSingleTop = true } }
                        )
                    }
                }
                composable(enginesRoute) {
                    ModelHubRoute(
                        repository = repository,
                        scope = scope,
                        inputs = modelInputs,
                        taskLogs = taskLogs,
                        preflightProject = projects.firstOrNull {
                            it.id == modelProjectId && lifecycleRecords[it.id]?.isTrashed != true
                        },
                        onOpenModelRoles = if (agentEnabled) ({ navController.navigate(ROUTE_ROLES) { launchSingleTop = true } }) else null,
                        onBack = if (agentEnabled) ({ navController.popBackStack(); Unit }) else null
                    )
                }
            }
        }

        globalStyleBible?.let { initialBible ->
            ComicBibleSheet(
                initialState = initialBible,
                initialTab = 3,
                defaultGlobalStylePrompt = globalStyleDefaultPrompt,
                onDismiss = {
                    globalStyleBible = null
                    globalStyleProjectId = ""
                    globalStyleDefaultPrompt = ""
                },
                onSave = { updated ->
                    check(updated.projectId == globalStyleProjectId) { "视觉设定与当前项目不匹配" }
                    check(updated.projectId != NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID) {
                        "保留项目的漫画数据不可通过工作区画风维护"
                    }
                    val store = comicBookStore ?: repository.comicBookStore
                    withContext(Dispatchers.IO) {
                        ComicBibleStore(store.rootFilesDir).saveEditedBible(updated)
                    }
                }
            )
        }

        AppNotice(externalImportBanner.value, HuangguoColors.MangoGold) { externalImportBanner.value = null }
        AppNotice(backgroundNotice, HuangguoColors.SkyProcessing) { backgroundNotice = null }
    }
}
