package com.huangguo.drama.ui.agent

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.WorkManager
import coil.compose.AsyncImage
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentSkillStore
import com.huangguo.drama.agent.ApprovalKind
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.agent.currentAgentExports
import com.huangguo.drama.comic.ComicBatchCoordinator
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicShareHelper
import com.huangguo.drama.comic.observeComicStoreEvents
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.isProjectTrashed
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.work.BackgroundJobSpec
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun rememberAgentDirectorRoute(
    repository: DramaRepository,
    agentCore: NovelAgentCore,
    modelSlotStore: AgentModelSlotStore,
    skillStore: AgentSkillStore? = null,
    agentClient: NovelAgentClient? = null,
    comicBookStore: ComicBookStore? = null,
    comicGenerationPipeline: ComicGenerationPipeline? = null,
    projects: List<DramaProject>,
    onImportNovelFile: () -> Unit,
    isImportingNovel: Boolean = false,
    onOpenProjectStudio: (projectId: String?) -> Unit,
    onOpenQueue: (() -> Unit)? = null,
    onOpenModelSettings: () -> Unit,
    onOpenWorkbenchEngines: (() -> Unit)? = null,
    pendingComicProject: String? = null,
    pendingComicChapter: String? = null,
    pendingComicPanel: String? = null,
    onExternalWorkBusyChanged: (Boolean) -> Unit = {},
    onComicProjectOpened: () -> Unit = {},
    bottomNavigation: @Composable () -> Unit
): @Composable () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessionState by agentCore.sessionState.collectAsState()
    val queuedMessageCount by agentCore.queuedMessageCount.collectAsState()
    val streamingAssistantText by agentCore.streamingAssistantText.collectAsState()
    val registryState by modelSlotStore.registryState.collectAsState()
    val configuredKeyAliases by modelSlotStore.configuredKeyAliasesState.collectAsState()
    val comicRequiresVision = registryState.profileFor(AgentModelSlot.VISION)?.credentialsReady(configuredKeyAliases) == true

    val activeProjectId = sessionState.projectId
    val activeProject = remember(projects, activeProjectId) {
        if (activeProjectId.isBlank()) {
            null
        } else {
            projects.firstOrNull { it.id == activeProjectId }
        }
    }
    val resolvedProjectId = activeProject?.id.orEmpty()
    LaunchedEffect(activeProjectId, resolvedProjectId) {
        val isTrashed = runCatchingCancellable {
            activeProjectId.isNotBlank() && activeProject == null && repository.isProjectTrashed(activeProjectId)
        }.getOrDefault(false)
        if (isTrashed && agentCore.sessionState.value.projectId == activeProjectId) {
            agentCore.createNewSession()
        }
    }

    val episodes by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeEpisodes(resolvedProjectId) else flowOf(emptyList<Episode>())
    }.collectAsState(initial = emptyList())

    val exportFlow = remember(resolvedProjectId) {
        if (resolvedProjectId.isBlank()) flowOf(emptyList<Episode>()) else combine(
            repository.observeEpisodes(resolvedProjectId), repository.observeProjectShots(resolvedProjectId)
        ) { rows, shots -> currentAgentExports(resolvedProjectId, rows, shots) }.flowOn(Dispatchers.IO)
    }
    val validExports by exportFlow.collectAsState(initial = emptyList())
    var historyRevision by remember { mutableStateOf(0L) }
    var imagePreview by remember { mutableStateOf<Pair<String, String>?>(null) }

    val characters by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeCharacters(resolvedProjectId) else flowOf(emptyList<CharacterAsset>())
    }.collectAsState(initial = emptyList())

    val scenes by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeScenes(resolvedProjectId) else flowOf(emptyList<SceneAsset>())
    }.collectAsState(initial = emptyList())

    var skillItems by remember { mutableStateOf<List<AgentSkillUiItem>>(emptyList()) }
    val pid = resolvedProjectId
    val globalImageConfig by repository.imageConfigFlow.collectAsState(initial = null)
    var comicImagePrice by remember(pid) { mutableDoubleStateOf(0.0) }
    val sessionId = sessionState.sessionId
    val latestProjectState = rememberUpdatedState(resolvedProjectId)
    val sessionEpoch = agentCore.sessionEpochState.collectAsState().value
    val comicScope = key(pid, sessionId, sessionEpoch) { rememberCoroutineScope() }
    val tasks = remember { mutableStateMapOf<String, ComicUiTask>() }
    val batchCoordinators = remember { mutableStateMapOf<String, ComicBatchCoordinator>() }
    val comicState = remember(pid, sessionId) { AgentComicRouteState() }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
        comicState.progressWriter.flushPending()
    }
    val legacyStorageState = remember(pid, sessionId, sessionEpoch) { AgentLegacyStorageState() }

    val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = legacyStorageState.pendingAction
        legacyStorageState.pendingAction = null
        if (granted) {
            action?.invoke()
        } else {
            Toast.makeText(context, "未授予存储写入权限，无法保存到公共相册/下载目录", Toast.LENGTH_LONG).show()
        }
    }

    val runtime = AgentComicRuntime(
        context = context,
        repository = repository,
        agentCore = agentCore,
        modelSlotStore = modelSlotStore,
        skillStore = skillStore,
        agentClient = agentClient,
        comicBookStore = comicBookStore,
        comicGenerationPipeline = comicGenerationPipeline,
        pid = pid,
        resolvedProjectId = resolvedProjectId,
        activeProjectId = activeProjectId,
        activeProject = activeProject,
        sessionId = sessionId,
        sessionEpoch = sessionEpoch,
        episodes = episodes,
        characters = characters,
        scenes = scenes,
        comicRequiresVision = comicRequiresVision,
        comicImagePrice = comicImagePrice,
        scope = scope,
        comicScope = comicScope,
        state = comicState,
        legacyStorageState = legacyStorageState,
        tasks = tasks,
        batchCoordinators = batchCoordinators,
        latestProjectProvider = { latestProjectState.value }
    )
    runtime.launchLegacyStoragePermission = { permission ->
        legacyStoragePermissionLauncher.launch(permission)
    }

    val bundlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        runtime.onBundlePickerResult(uri)
    }
    runtime.launchBundlePicker = { types -> bundlePicker.launch(types) }
    val comicGalleryPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { pickedUri ->
        runtime.onGalleryPickerResult(pickedUri)
    }
    runtime.launchGalleryPicker = { type -> comicGalleryPicker.launch(type) }
    val comicAssetPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { pickedUri ->
        runtime.onAssetPickerResult(pickedUri)
    }
    runtime.launchAssetPicker = { type -> comicAssetPicker.launch(type) }

    val externalWorkBusy = runtime.isComicBusy || isImportingNovel
    SideEffect { onExternalWorkBusyChanged(externalWorkBusy) }

    DisposableEffect(pid, sessionId, sessionEpoch) {
        onDispose {
            tasks[pid]?.job?.cancel()
            onExternalWorkBusyChanged(false)
        }
    }

    LaunchedEffect(pid, globalImageConfig, registryState) {
        comicImagePrice = runCatchingCancellable {
            val routed = withContext(Dispatchers.IO) { runtime.comicImageConfig() }
            repository.estimateImageCallCostCny(routed)
        }.getOrDefault(0.0)
    }

    val latestComicResult = remember(sessionState.messages) { latestComicToolResultKey(sessionState.messages) }
    val finishedComicBatches by remember(context, pid) {
        runCatchingCancellable {
            WorkManager.getInstance(context).getWorkInfosByTagFlow("${BackgroundJobSpec.TAG_PREFIX_PROJECT}$pid")
                .map { jobs -> finishedComicBatchIds(pid, jobs) }
        }.getOrElse { flowOf(emptySet()) }
    }.collectAsState(initial = emptySet())
    var openComicTarget by remember(pendingComicProject, pendingComicChapter, pendingComicPanel, pid, sessionId) { mutableStateOf(false) }
    val latestRuntime by rememberUpdatedState(runtime)
    LaunchedEffect(comicBookStore, resolvedProjectId, sessionEpoch) {
        val store = comicBookStore ?: return@LaunchedEffect
        val target = resolvedProjectId
        if (target.isBlank()) return@LaunchedEffect
        observeComicStoreEvents(store.rootFilesDir)
            .filter { it.projectId == target }
            .collect {
                if (!latestRuntime.isComicBusy) {
                    delay(150)
                    latestRuntime.reloadComicChapters()
                }
            }
    }
    LaunchedEffect(resolvedProjectId, sessionId, sessionEpoch, comicBookStore, comicRequiresVision,
        latestComicResult, finishedComicBatches, pendingComicProject, pendingComicChapter, pendingComicPanel,
        pendingComicProject == resolvedProjectId && runtime.isComicBusy) {
        val pendingReload = runtime.comicReloadJob
        pendingReload?.join()
        val opening = pendingComicProject == resolvedProjectId
        if (runtime.isComicBusy) return@LaunchedEffect
        if (opening || runtime.comicReloadJob === pendingReload) {
            runtime.reloadComicChapters(preferredChapterId = pendingComicChapter.takeIf { opening })
        }
        if (opening) {
            runtime.comicReloadJob?.join()
            val chapter = runtime.activeComicChapter
            if (pendingComicChapter != null && (chapter == null || chapter.id != pendingComicChapter ||
                    (pendingComicPanel != null && chapter.panels.none { it.id == pendingComicPanel }))) {
                Toast.makeText(context, "分格已删除或无法加载，请重新搜索", Toast.LENGTH_LONG).show()
                onComicProjectOpened()
            } else {
                openComicTarget = true
            }
        }
    }

    fun reloadSkills() {
        val store = skillStore ?: return
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatchingCancellable {
                    store.listSkills().map { s ->
                        AgentSkillUiItem(
                            name = s.name,
                            title = s.title,
                            description = s.description,
                            body = s.body,
                            enabled = s.enabled,
                            builtIn = s.builtIn
                        )
                    }
                }
            }
            loaded.onSuccess { skillItems = it }.onFailure {
                Toast.makeText(context, "读取技能失败：${it.message.orEmpty()}", Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(skillStore) {
        reloadSkills()
    }

    fun canChangeSession(): Boolean {
        val current = agentCore.sessionState.value
        val blocked = current.isRunning || tasks.isNotEmpty() || isImportingNovel ||
            agentCore.queuedMessageCount.value > 0 ||
            current.pendingApproval?.let { it.kind != ApprovalKind.BUDGET_LIMIT } == true
        if (blocked) Toast.makeText(context, "请先完成、停止当前任务或处理审批，再切换会话", Toast.LENGTH_LONG).show()
        return !blocked
    }

    var changingSession by remember { mutableStateOf(false) }
    fun launchAgentAction(block: suspend () -> Unit) {
        if (changingSession || !canChangeSession()) return
        changingSession = true
        scope.launch {
            try {
                runCatchingCancellable { block() }.onFailure {
                    Toast.makeText(context, "操作失败，请重试", Toast.LENGTH_LONG).show()
                }
            } finally {
                changingSession = false
            }
        }
    }

    var compacting by remember { mutableStateOf(false) }
    fun compactContext() {
        if (compacting || changingSession || !canChangeSession()) return
        compacting = true
        scope.launch {
            try {
                runCatchingCancellable { agentCore.compactContextNow() }.onSuccess { compacted ->
                    Toast.makeText(context,
                        if (compacted) "已压缩请求上下文，原始历史已保留" else "当前上下文较精简，无需压缩",
                        Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, "压缩上下文失败：${it.message.orEmpty()}", Toast.LENGTH_LONG).show()
                }
            } finally {
                compacting = false
            }
        }
    }

    // The card may scroll out of composition or disappear while the director resumes work.
    var submittingApproval by remember { mutableStateOf(false) }
    var approvalSeq by remember { mutableIntStateOf(0) }
    fun submitApproval(action: suspend () -> Unit) {
        if (submittingApproval) return
        submittingApproval = true
        val token = ++approvalSeq
        scope.launch {
            try {
                runCatchingCancellable { action() }.onFailure {
                    val message = if (agentCore.sessionState.value.pendingApproval?.kind == ApprovalKind.BUDGET_LIMIT) {
                        "旧费用确认已退役，请直接发送新指令继续"
                    } else {
                        "提交审批失败，请重试"
                    }
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            } finally {
                if (approvalSeq == token) {
                    submittingApproval = false
                }
            }
        }
    }

    fun resolveExportTitle(path: String): String {
        val matched = validExports.firstOrNull { it.exportedComicPath.trim() == path }
        if (matched != null) {
            return "第 ${matched.episodeNumber} 章 · ${matched.title.ifBlank { "漫画成品" }}"
        }
        return path.substringAfterLast('/').substringAfterLast('\\').ifBlank { "漫画成品" }
    }

    return {
        runtime.AgentComicRouteDialogs()
        imagePreview?.let { (previewPath, previewTitle) ->
            AlertDialog(
                onDismissRequest = { imagePreview = null },
                title = { Text(previewTitle, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) },
                text = {
                    val model = remember(previewPath) { resolveAgentImageModel(previewPath) }
                    Box(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 480.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (model != null) {
                            AsyncImage(
                                model = model,
                                contentDescription = previewTitle,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 480.dp)
                            )
                        } else {
                            Text("图片暂不可用", color = HuangguoColors.TextMuted, fontSize = 13.sp)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { imagePreview = null }) { Text("关闭") }
                }
            )
        }

        AgentDirectorScreen(
            sessionState = sessionState,
            openComicExport = openComicTarget && pendingComicChapter == null,
            openComicChapter = pendingComicChapter.takeIf { openComicTarget && pendingComicPanel == null && runtime.activeComicChapter?.id == it },
            openComicPanel = pendingComicPanel.takeIf { openComicTarget && runtime.activeComicChapter?.id == pendingComicChapter },
            onComicProjectOpened = onComicProjectOpened,
            projects = projects,
            activeProject = activeProject,
            isImportingNovel = isImportingNovel,
            episodes = episodes.filter { it.projectId == resolvedProjectId },
            validExports = validExports.filter { it.projectId == resolvedProjectId && it in episodes },
            verifyExport = { ep ->
                agentCore.sessionState.value.projectId == ep.projectId && !repository.isProjectTrashed(ep.projectId) &&
                    ep in exportFlow.first()
            },
            characters = characters,
            scenes = scenes,
            onThinkingChanged = { enabled, effort ->
                scope.launch {
                    runCatchingCancellable { modelSlotStore.updateDirectorThinking(enabled, effort) }
                        .onFailure { Toast.makeText(context, it.message ?: "保存思考设置失败", Toast.LENGTH_LONG).show() }
                }
            },
            registryState = registryState,
            configuredKeyAliases = configuredKeyAliases,
            queuedMessageCount = queuedMessageCount,
            onClearQueuedMessages = agentCore::clearQueuedMessages,
            streamingAssistantText = streamingAssistantText,
            onSendMessage = { text, onQueued ->
                if (changingSession) {
                    Toast.makeText(context, "会话正在切换，请稍后发送", Toast.LENGTH_SHORT).show()
                    return@AgentDirectorScreen
                }
                val epoch = agentCore.currentSessionEpoch
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    runCatchingCancellable {
                        agentCore.sendUserMessage(
                            text = text,
                            expectedSessionId = sessionId,
                            expectedProjectId = activeProjectId,
                            expectedSessionEpoch = epoch,
                            onQueued = onQueued
                        )
                    }.onFailure {
                        Toast.makeText(context, "发送失败，请确认当前会话后重试", Toast.LENGTH_LONG).show()
                    }
                }
            },
            onImportNovelFile = { if (canChangeSession() && !changingSession) onImportNovelFile() },
            onDeleteProject = { projectId ->
                launchAgentAction {
                    runCatchingCancellable { repository.deleteProject(projectId) }
                        .onSuccess {
                            historyRevision++
                            if (agentCore.sessionState.value.projectId == projectId) {
                                agentCore.createNewSession()
                            }
                        }
                        .onFailure { err ->
                            Toast.makeText(
                                context,
                                "删除作品失败：${err.message ?: "请稍后重试"}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                }
            },
            submittingApproval = submittingApproval,
            onRespondApproval = { requestId, approved, feedback ->
                submitApproval { agentCore.respondToApproval(requestId, approved, feedback) }
            },
            onPauseRun = {
                agentCore.pauseRun()
            },
            onSelectProject = { projectId ->
                val targetTitle = projects.firstOrNull { it.id == projectId }?.title.orEmpty()
                launchAgentAction {
                    agentCore.switchProjectSession(projectId = projectId, title = targetTitle)
                }
            },
            historyRevision = historyRevision,
            searchSessions = agentCore::sessionHistory,
            onLoadSession = { id -> launchAgentAction { check(agentCore.loadSession(id)) } },
            onDeleteSessions = { ids ->
                launchAgentAction {
                    try { agentCore.deleteSessions(ids) } finally { historyRevision++ }
                }
            },
            onNewProjectSession = {
                activeProject?.let { project -> launchAgentAction { agentCore.createNewSession(project.id, project.title) } }
            },
            onCreateNewNovelChat = {
                launchAgentAction {
                    agentCore.createNewSession(projectId = "", projectTitle = "")
                }
            },
            onOpenModelSettings = onOpenModelSettings,
            onOpenWorkbenchEngines = onOpenWorkbenchEngines,
            bottomNavigation = bottomNavigation,
            onOpenProjectStudio = {
                onOpenProjectStudio(activeProject?.id)
            },
            onOpenQueue = onOpenQueue,
            onOpenComicFile = { rawPath ->
                val trimmed = rawPath.trim()
                if (trimmed.isEmpty()) {
                    Toast.makeText(context, "漫画成品文件不存在或尚未生成", Toast.LENGTH_SHORT).show()
                } else {
                    scope.launch {
                        val isContentUri = trimmed.startsWith("content://", ignoreCase = true)
                        val mimeType = withContext(Dispatchers.IO) {
                            if (isContentUri) {
                                context.contentResolver.getType(Uri.parse(trimmed))
                                    ?: ComicShareHelper.resolveComicMimeType(trimmed)
                            } else {
                                ComicShareHelper.resolveComicMimeType(trimmed)
                            }
                        }
                        if (mimeType.startsWith("image/", ignoreCase = true)) {
                            val filePath = if (isContentUri) {
                                null
                            } else if (trimmed.startsWith("file://", ignoreCase = true)) {
                                runCatching { Uri.parse(trimmed).path }.getOrNull()
                                    ?: trimmed.removePrefix("file://")
                            } else {
                                trimmed
                            }
                            val fileMissing = filePath != null && withContext(Dispatchers.IO) { !File(filePath).exists() }
                            if (fileMissing) {
                                Toast.makeText(context, "漫画成品文件不存在或尚未生成", Toast.LENGTH_SHORT).show()
                            } else {
                                imagePreview = trimmed to resolveExportTitle(trimmed)
                            }
                        } else {
                            val intentResult = withContext(Dispatchers.IO) {
                                runCatchingCancellable {
                                    if (isContentUri) {
                                        val resolvedUri = Uri.parse(trimmed)
                                        val intent = Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(resolvedUri, mimeType)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            clipData = ClipData.newRawUri("漫画成品", resolvedUri)
                                        }
                                        Intent.createChooser(intent, "打开漫画成品").apply {
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            clipData = ClipData.newRawUri("漫画成品", resolvedUri)
                                        }
                                    } else {
                                        val parsedPath = if (trimmed.startsWith("file://", ignoreCase = true)) {
                                            runCatching { Uri.parse(trimmed).path }.getOrNull()
                                                ?: trimmed.removePrefix("file://")
                                        } else {
                                            trimmed
                                        }
                                        val file = File(parsedPath)
                                        check(file.exists()) { "漫画成品文件不存在或尚未生成" }
                                        ComicShareHelper.buildViewIntent(
                                            context = context,
                                            file = file,
                                            chooserTitle = "打开漫画成品"
                                        ).getOrThrow()
                                    }
                                }
                            }
                            intentResult.onSuccess { chooserIntent ->
                                runCatching { context.startActivity(chooserIntent) }.onFailure { err ->
                                    Toast.makeText(context, "无法打开阅读器：${err.message}", Toast.LENGTH_SHORT).show()
                                }
                            }.onFailure { err ->
                                val msg = if (err is IllegalStateException && err.message == "漫画成品文件不存在或尚未生成") {
                                    "漫画成品文件不存在或尚未生成"
                                } else {
                                    "无法打开阅读器：${err.message}"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            },
            onShareComicFile = { path ->
                val trimmed = path.trim()
                if (trimmed.isEmpty()) {
                    Toast.makeText(context, "漫画成品文件不存在或尚未生成", Toast.LENGTH_SHORT).show()
                    return@AgentDirectorScreen
                }
                scope.launch {
                    val intentResult = withContext(Dispatchers.IO) {
                        runCatchingCancellable {
                            if (trimmed.startsWith("content://", ignoreCase = true)) {
                                val uri = Uri.parse(trimmed)
                                val mimeType = context.contentResolver.getType(uri)
                                    ?: ComicShareHelper.resolveComicMimeType(trimmed)
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = mimeType
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    clipData = ClipData.newRawUri("分享漫画作品", uri)
                                }
                                Intent.createChooser(sendIntent, "分享漫画作品").apply {
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    clipData = ClipData.newRawUri("分享漫画作品", uri)
                                }
                            } else {
                                val parsedPath = if (trimmed.startsWith("file://", ignoreCase = true)) {
                                    runCatching { Uri.parse(trimmed).path }.getOrNull() ?: trimmed.removePrefix("file://")
                                } else {
                                    trimmed
                                }
                                val file = File(parsedPath)
                                check(file.exists()) { "漫画成品文件不存在或尚未生成" }
                                ComicShareHelper.buildShareIntent(
                                    context = context,
                                    files = listOf(file),
                                    chooserTitle = "分享漫画作品"
                                ).getOrThrow()
                            }
                        }
                    }
                    intentResult.onSuccess { shareIntent ->
                        runCatching { context.startActivity(shareIntent) }.onFailure { err ->
                            Toast.makeText(context, "无法分享漫画成品：${err.message}", Toast.LENGTH_SHORT).show()
                        }
                    }.onFailure { err ->
                        val msg = if (err is IllegalStateException && err.message == "漫画成品文件不存在或尚未生成") {
                            "漫画成品文件不存在或尚未生成"
                        } else {
                            "无法分享漫画成品：${err.message}"
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onUpdateApprovalPolicy = { policy ->
                scope.launch {
                    runCatchingCancellable { agentCore.updateApprovalPolicy(policy) }
                        .onFailure { Toast.makeText(context, "保存审批策略失败：${it.message.orEmpty()}", Toast.LENGTH_LONG).show() }
                }
            },
            comicChapters = runtime.comicChapters,
            activeComicChapter = runtime.activeComicChapter,
            isComicBusy = runtime.isComicBusy,
            comicStatusMessage = runtime.comicStatusMessage,
            onCreateComicRequest = { request -> runtime.createComicRequest(request) },
            onSelectComicChapter = { chapterId -> runtime.selectComicChapter(chapterId) },
            onSaveComicPanel = { expected, draft -> runtime.saveComicPanel(expected, draft) },
            onComicReadingProgress = runtime::onComicReadingProgress,
            onMoveComicPanelUp = { panelId -> runtime.moveComicPanelUp(panelId) },
            onMoveComicPanelDown = { panelId -> runtime.moveComicPanelDown(panelId) },
            onDeleteComicPanel = { current, panelId -> runtime.deleteComicPanel(current, panelId) },
            onChangeComicPageLayout = { pageIndex, template -> runtime.changeComicPageLayout(pageIndex, template) },
            onToggleComicBookmark = { pageIndex -> runtime.toggleComicBookmark(pageIndex) },
            onRenameComicChapter = { newTitle -> runtime.renameComicChapter(newTitle) },
            onDeleteComicChapter = { expected -> runtime.deleteComicChapter(expected) },
            onCancelComicBusy = { runtime.cancelComicBusy() },
            onShareComic = { chapterId, paths -> runtime.shareComic(chapterId, paths) },
            onShareComicPanel = { panelId -> runtime.shareComicPanel(panelId) },
            onToggleComicFormat = { newFormat -> runtime.toggleComicFormat(newFormat) },
            onRegenerateComicPanel = { panelId, promptOverride -> runtime.regenerateComicPanel(panelId, promptOverride) },
            onRenderMissingComicPanels = { runtime.renderMissingComicPanels() },
            onComposeComicPages = { runtime.composeComicPages() },
            onInspectComicQuality = { autoHeal, panelId -> runtime.inspectComicQuality(autoHeal, panelId) },
            onToggleComicReadingDirection = { direction -> runtime.toggleComicReadingDirection(direction) },
            onReplaceComicPanelImage = { panelId -> runtime.replaceComicPanelImage(panelId) },
            incompleteComicBatches = runtime.incompleteComicBatches,
            onResumeIncompleteComicBatch = { batch, background -> runtime.resumeIncompleteComicBatch(batch, background) },
            onDiscardIncompleteComicBatch = { batch -> runtime.discardIncompleteComicBatch(batch) },
            comicStudioCallbacks = runtime.buildComicStudioCallbacks(),
            onComicPublicationSettings = { expected, author, cover ->
                runtime.saveComicPublicationSettings(expected, author, cover)
            },
            onInsertComicPanel = { expected, panel, index -> runtime.insertComicPanel(expected, panel, index) },
            onRestoreComicPanelImage = { expected, panelId, path -> runtime.restoreComicPanelImage(expected, panelId, path) },
            onExportComic = { requestedChapterId, exportPdf, exportCbz ->
                runtime.exportComic(requestedChapterId, exportPdf, exportCbz)
            },
            skills = skillItems,
            onSaveSkill = { item ->
                val store = skillStore
                if (store == null) {
                    Result.failure(IllegalStateException("技能存储尚未就绪"))
                } else {
                    val result = withContext(Dispatchers.IO) {
                        store.saveSkill(item.name, item.title, item.description, item.body, item.enabled)
                    }
                    result.map {
                        reloadSkills()
                        Toast.makeText(context, "已保存技能：${item.title.ifBlank { item.name }}", Toast.LENGTH_SHORT).show()
                        Unit
                    }
                }
            },
            onToggleSkillEnabled = { name, enabled ->
                val store = skillStore ?: return@AgentDirectorScreen
                scope.launch {
                    val res = withContext(Dispatchers.IO) { store.setSkillEnabled(name, enabled) }
                    res.onSuccess { reloadSkills() }
                        .onFailure { err ->
                            Toast.makeText(context, "切换技能失败：${err.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                        }
                }
            },
            onDeleteSkill = { name ->
                val store = skillStore ?: return@AgentDirectorScreen
                scope.launch {
                    val res = withContext(Dispatchers.IO) { store.deleteSkill(name) }
                    res.onSuccess {
                        reloadSkills()
                        Toast.makeText(context, "已删除技能：$name", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "删除失败", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onResetBuiltInSkill = { name ->
                val store = skillStore ?: return@AgentDirectorScreen
                scope.launch {
                    val res = withContext(Dispatchers.IO) { store.resetBuiltInSkill(name) }
                    res.onSuccess {
                        reloadSkills()
                        Toast.makeText(context, "已恢复默认技能：$name", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "恢复失败", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onResetAllBuiltIns = {
                val store = skillStore ?: return@AgentDirectorScreen
                scope.launch {
                    val failedNames = withContext(Dispatchers.IO) {
                        AgentSkillStore.defaultBuiltInSkills().mapNotNull { skill ->
                            store.resetBuiltInSkill(skill.name).exceptionOrNull()?.let { skill.name }
                        }
                    }
                    reloadSkills()
                    if (failedNames.isEmpty()) {
                        Toast.makeText(context, "已恢复全部内置技能默认", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(
                            context,
                            "部分内置技能恢复失败：${failedNames.joinToString("、")}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            },
            onCompactContext = ::compactContext
        )
    }
}
