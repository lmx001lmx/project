package com.huangguo.drama.ui.agent

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberUpdatedState
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.agent.AgentApprovalRequest
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.estimateModelRequestCny
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.UUID
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentSkillStore
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicBatchChapterInput
import com.huangguo.drama.comic.ComicBatchCoordinator
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.comic.ComicMotionConflict
import com.huangguo.drama.comic.isUsable
import com.huangguo.drama.comic.mergeEditorDraft
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.huangguo.drama.comic.hasReadableImage
import com.huangguo.drama.comic.meetsQuality
import com.huangguo.drama.comic.comicBatchFile
import com.huangguo.drama.comic.ComicResumeConflict
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPageRenderer
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.ComicShareHelper
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.copyBounded
import com.huangguo.drama.resolveUriDisplayName
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.media.EpisodeVideoAssembler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import com.huangguo.drama.agent.currentAgentExports
import com.huangguo.drama.data.isProjectTrashed
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class ComicUiTask(val id: UUID, val type: String, val job: Job)
private data class MotionRequest(
    val chapter: ComicChapter,
    val conflict: ComicMotionConflict?
)

private fun formatComicDocumentDelivery(
    label: String,
    file: File,
    saved: Result<String>
): String {
    val dest = saved.getOrNull()
    return when {
        dest == null -> "${label}已导出到应用内目录 ${file.absolutePath}（系统下载保存失败：${saved.exceptionOrNull()?.message.orEmpty()}）"
        dest.startsWith("content://") -> "${label}已保存到下载目录 Download/HuangguoComic"
        else -> "${label}已保存到 $dest"
    }
}

private fun qualitySummary(results: List<ComicQualityStatus>): String = results.groupingBy { it }.eachCount().entries.joinToString("，") { (status, count) ->
    val label = when (status) {
        ComicQualityStatus.VISION_PASSED -> "视觉通过"
        ComicQualityStatus.VISION_FAILED -> "视觉未通过"
        ComicQualityStatus.VISION_ERROR -> "视觉调用异常"
        ComicQualityStatus.LOCAL_ONLY -> "仅本地检查"
        ComicQualityStatus.NOT_CHECKED -> "未检查"
    }
    "$label $count 格"
}

private fun ComicChapter.shareFormats(): Map<String, List<String>> {
    if (exportedVersion != contentVersion) return emptyMap()
    return buildMap {
        if (exportedPdfPath.isNotBlank()) put("PDF", listOf(exportedPdfPath))
        if (exportedCbzPath.isNotBlank()) put("CBZ", listOf(exportedCbzPath))
        val images = renderedImagePaths()
        if (images.size > (if (exportedCoverPath.isBlank()) 0 else 1) && images.all { it.isNotBlank() })
            put(if (format == ComicFormat.WEBTOON_STRIP) "条漫长图" else "分页图", images)
    }
}

@Composable
internal fun rememberAgentDirectorRoute(
    repository: DramaRepository,
    agentCore: NovelAgentCore,
    modelSlotStore: AgentModelSlotStore,
    skillStore: AgentSkillStore? = null,
    agentClient: NovelAgentClient? = null,
    comicBookStore: ComicBookStore? = null,
    comicGenerationPipeline: ComicGenerationPipeline? = null,
    projects: List<DramaProject>,
    onImportNovelFile: () -> Unit,
    onOpenLegacyStudio: (projectId: String?) -> Unit,
    onOpenQueue: (() -> Unit)? = null,
    onOpenModelSettings: () -> Unit,
    bottomNavigation: @Composable () -> Unit
): @Composable () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessionState by agentCore.sessionState.collectAsState()
    val registryState by modelSlotStore.registryState.collectAsState()
    val configuredKeyAliases by modelSlotStore.configuredKeyAliasesState.collectAsState()
    val episodeVideoAssembler = remember(context) { EpisodeVideoAssembler(context.applicationContext) }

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
        if (activeProjectId.isNotBlank() && activeProject == null && repository.isProjectTrashed(activeProjectId) &&
            agentCore.sessionState.value.projectId == activeProjectId) {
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

    val characters by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeCharacters(resolvedProjectId) else flowOf(emptyList<CharacterAsset>())
    }.collectAsState(initial = emptyList())

    val scenes by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeScenes(resolvedProjectId) else flowOf(emptyList<SceneAsset>())
    }.collectAsState(initial = emptyList())

    var isExportingVideo by remember { mutableStateOf(false) }
    var skillItems by remember { mutableStateOf<List<AgentSkillUiItem>>(emptyList()) }
    val pid = resolvedProjectId.ifBlank { NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID }
    val sessionId = sessionState.sessionId
    val latestProject by rememberUpdatedState(resolvedProjectId)
    val comicScope = key(pid, sessionId) { rememberCoroutineScope() }
    val tasks = remember { mutableStateMapOf<String, ComicUiTask>() }
    val batchCoordinators = remember { mutableStateMapOf<String, ComicBatchCoordinator>() }
    val isComicBusy = tasks[pid] != null
    var comicChapters by remember(pid, sessionId) { mutableStateOf<List<ComicChapterSummary>>(emptyList()) }
    var activeComicChapter by remember(pid, sessionId) { mutableStateOf<ComicChapter?>(null) }
    val progressLock = remember(pid, sessionId) { Mutex() }
    var comicStatusMessage by remember(pid, sessionId) { mutableStateOf("") }
    var comicReloadJob by remember(pid, sessionId) { mutableStateOf<Job?>(null) }
    var shareChapter by remember(pid, sessionId) { mutableStateOf<ComicChapter?>(null) }
    var motionRequest by remember(pid, sessionId) { mutableStateOf<MotionRequest?>(null) }
    fun isCurrent() = latestProject == resolvedProjectId && agentCore.sessionState.value.let {
        it.sessionId == sessionId && it.projectId == resolvedProjectId
    }
    DisposableEffect(pid, sessionId) {
        onDispose { tasks[pid]?.job?.cancel() }
    }

    fun reloadComicChapters(preferredChapterId: String? = null) {
        val store = comicBookStore ?: return
        comicReloadJob?.cancel()
        comicReloadJob = comicScope.launch {
            val damaged = mutableListOf<String>()
            val loadedSummaries = withContext(Dispatchers.IO) {
                runCatching { store.scanChapters(pid) { id, _ -> damaged += id }.map { it.toSummary() } }
                    .getOrElse { damaged += "目录读取失败"; emptyList() }
            }
            if (!isCurrent()) return@launch
            if (damaged.isNotEmpty()) {
                comicStatusMessage = "漫画读取异常：${damaged.take(3).joinToString()}。已保留原文件，请从备份恢复。"
            }
            comicChapters = loadedSummaries
            val targetId = preferredChapterId
                ?: activeComicChapter?.id?.takeIf { id -> loadedSummaries.any { it.id == id } }
                ?: loadedSummaries.lastOrNull()?.id
            val loadedChapter = if (targetId != null) {
                withContext(Dispatchers.IO) { runCatching { store.loadChapter(pid, targetId) }.getOrNull() }
            } else {
                null
            }
            if (!isCurrent()) return@launch
            activeComicChapter = loadedChapter
            if (preferredChapterId != null && loadedChapter == null) comicStatusMessage = "该漫画话次已删除或不可用"
        }
    }

    fun launchComicTask(type: String, paid: Boolean = false, action: suspend (progress: (String) -> Unit) -> Unit) {
        if (tasks[pid] != null || !isCurrent()) {
            Toast.makeText(context, "请等待当前漫画任务完成或取消", Toast.LENGTH_SHORT).show()
            return
        }
        comicReloadJob?.cancel()
        val id = UUID.randomUUID()
        fun current() = isCurrent() && tasks[pid]?.let { it.id == id && it.job.isActive } == true
        val live = ComicCallBudget(repository, pid, ::current)
        val job = comicScope.launch(start = CoroutineStart.LAZY) {
            try {
                val owner = checkNotNull(coroutineContext[Job])
                withContext(Dispatchers.IO) { comicBookStore?.trackProjectJob(pid, owner) }
                withContext(live) {
                    live.verify()
                    val execute: suspend () -> Unit = {
                        action { text -> comicScope.launch { if (current()) comicStatusMessage = text } }
                        live.verify()
                    }
                    if (!paid) execute() else modelSlotStore.withExecutionConfig(repository.configStore) { execute() }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                if (current()) Toast.makeText(context, "$type 失败：${err.message.orEmpty()}", Toast.LENGTH_LONG).show()
            }
        }
        tasks[pid] = ComicUiTask(id, type, job)
        comicStatusMessage = type
        job.invokeOnCompletion {
            scope.launch {
                if (tasks[pid]?.id == id) {
                    tasks.remove(pid)
                    if (isCurrent()) {
                        comicStatusMessage = ""
                        reloadComicChapters(activeComicChapter?.id)
                    }
                }
            }
        }
        job.start()
    }

    suspend fun loadExact(chapterId: String): ComicChapter = withContext(Dispatchers.IO) {
        currentCoroutineContext()[ComicCallBudget]?.verify()
        checkNotNull(comicBookStore?.loadChapter(pid, chapterId)?.takeIf { it.id == chapterId && it.projectId == pid }) {
            "目标漫画已删除或不可用"
        }
    }

    var payment by remember(pid, sessionId) { mutableStateOf<Pair<AgentApprovalRequest, CompletableDeferred<Boolean>>?>(null) }
    suspend fun paidChapter(tool: String, label: String, estimate: Double, expected: ComicChapter? = null,
                            block: suspend () -> ComicChapter): ComicChapter {
        val image = repository.resolveImageConfigForProject(pid)
        val guard = checkNotNull(currentCoroutineContext()[ComicCallBudget]).withSnapshot {
            check(repository.resolveImageConfigForProject(pid) == image) { "绘图模型已变更，请重新确认" }
        }
        return agentCore.runComicUiOperation(pid, tool, label, estimate, confirm = { request ->
            val answer = CompletableDeferred<Boolean>()
            payment = request to answer
            try { answer.await() } finally { payment = null }
        }) {
            withContext(Dispatchers.IO + guard) {
                guard.verify()
                if (expected != null) {
                    val current = loadExact(expected.id)
                    check(current.createdAtMs == expected.createdAtMs && current.contentVersion == expected.contentVersion &&
                        current.panels == expected.panels) { "漫画已变更，请重新确认" }
                }
                block()
            }
        }
    }

    fun convert(request: MotionRequest, overwrite: Boolean) {
        motionRequest = null
        launchComicTask("转换动态漫") {
            val conflict = if (overwrite) checkNotNull(request.conflict) else null
            repository.importComicMotion(request.chapter, conflict) {
                checkNotNull(currentCoroutineContext()[ComicCallBudget]).verify()
            }
            Toast.makeText(context, "已导入动态漫分镜", Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(resolvedProjectId, sessionId, comicBookStore) {
        reloadComicChapters()
    }

    val latestComicToolSuccessKey = remember(sessionState.messages) {
        sessionState.messages
            .asReversed()
            .firstNotNullOfOrNull { msg ->
                msg.toolInvocations
                    .asReversed()
                    .firstOrNull { inv ->
                        inv.status == ToolCallStatus.SUCCEEDED &&
                            inv.toolName in NovelAgentComicTools.TOOL_NAMES
                    }
                    ?.let { inv -> "${msg.id}:${inv.id}:${inv.finishedAtMs}" }
            }
    }
    LaunchedEffect(latestComicToolSuccessKey) {
        if (latestComicToolSuccessKey != null) {
            reloadComicChapters()
        }
    }

    fun reloadSkills() {
        val store = skillStore ?: return
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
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
                }.getOrDefault(emptyList())
            }
            skillItems = loaded
        }
    }

    LaunchedEffect(skillStore) {
        reloadSkills()
    }

    fun launchAgentAction(block: suspend () -> Unit) {
        scope.launch {
            runCatchingCancellable { block() }.onFailure {
                Toast.makeText(context, "操作失败，请重试", Toast.LENGTH_LONG).show()
            }
        }
    }

    // The card may scroll out of composition or disappear while the director resumes work.
    var submittingApproval by remember(sessionState.sessionId, sessionState.pendingApproval?.id) {
        mutableStateOf(false)
    }
    fun submitApproval(action: suspend () -> Unit) {
        if (submittingApproval) return
        submittingApproval = true
        scope.launch {
            try {
                runCatchingCancellable { action() }.onFailure {
                    Toast.makeText(context, "提交审批失败，请重试", Toast.LENGTH_LONG).show()
                }
            } finally {
                submittingApproval = false
            }
        }
    }

    return {
        payment?.let { (request, answer) ->
            AlertDialog(onDismissRequest = { answer.complete(false) }, title = { Text(request.title) },
                text = { Text(request.description) },
                confirmButton = { TextButton(onClick = { answer.complete(true) }) { Text("仅批准本次操作") } },
                dismissButton = { TextButton(onClick = { answer.complete(false) }) { Text("取消") } })
        }
        motionRequest?.let { request ->
            AlertDialog(onDismissRequest = { motionRequest = null }, title = { Text("转为动态漫 · ${request.chapter.title}") },
                text = {
                    Column {
                        Text("新建独立分集可保留已有视频和分镜。")
                        request.conflict?.let { (ep, shots, takes) ->
                            Text("覆盖第 ${ep.episodeNumber} 集《${ep.title}》将删除原有 ${shots.size} 个分镜、${takes.size} 条拍摄素材，并使原导出失效。")
                            TextButton(onClick = { convert(request, true) }) { Text("确认覆盖第 ${ep.episodeNumber} 集") }
                        }
                    }
                }, confirmButton = { TextButton(onClick = { convert(request, false) }) { Text("新建独立分集") } },
                dismissButton = { TextButton(onClick = { motionRequest = null }) { Text("取消") } })
        }
        shareChapter?.let { chapter ->
            AlertDialog(onDismissRequest = { shareChapter = null }, title = { Text("选择分享格式") },
                text = { Column {
                    chapter.shareFormats().keys.forEach { format ->
                        TextButton(onClick = {
                            shareChapter = null
                            launchComicTask("准备分享") {
                                val intent = withContext(Dispatchers.IO) {
                                    val live = loadExact(chapter.id)
                                    check(live.createdAtMs == chapter.createdAtMs && live.contentVersion == chapter.contentVersion) { "漫画已修改，请重新导出" }
                                    val files = live.shareFormats().getValue(format).map { File(it) }
                                    check(files.all { ComicShareHelper.isSafeExportFile(it) }) { "漫画成品不完整，请重新导出" }
                                    ComicShareHelper.buildShareIntent(context = context, files = files, chooserTitle = "分享漫画 · $format").getOrThrow()
                                }
                                currentCoroutineContext()[ComicCallBudget]?.verify()
                                context.startActivity(intent)
                            }
                        }) { Text(format) }
                    }
                } }, confirmButton = { TextButton(onClick = { shareChapter = null }) { Text("取消") } })
        }

        AgentDirectorScreen(
            sessionState = sessionState,
            projects = projects,
            activeProject = activeProject,
            episodes = episodes.filter { it.projectId == resolvedProjectId },
            validExports = validExports.filter { it.projectId == resolvedProjectId && it in episodes },
            verifyExport = { ep ->
                agentCore.sessionState.value.projectId == ep.projectId && !repository.isProjectTrashed(ep.projectId) &&
                    ep in exportFlow.first()
            },
            characters = characters,
            scenes = scenes,
            registryState = registryState,
            configuredKeyAliases = configuredKeyAliases,
            onSendMessage = { text ->
                launchAgentAction { agentCore.sendUserMessage(text = text) }
            },
            onImportNovelFile = onImportNovelFile,
            submittingApproval = submittingApproval,
            onRespondApproval = { requestId, approved, feedback ->
                submitApproval { agentCore.respondToApproval(requestId, approved, feedback) }
            },
            onUpdatePolicyAndRespondApproval = { newPolicy, approvalId, approved, feedback ->
                submitApproval { agentCore.updatePolicyAndRespondApproval(newPolicy, approvalId, approved, feedback) }
            },
            onPauseRun = {
                agentCore.pauseRun()
            },
            onSelectProject = { projectId ->
                val targetTitle = projects.firstOrNull { it.id == projectId }?.title.orEmpty()
                scope.launch {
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
                scope.launch {
                    agentCore.createNewSession(projectId = "", projectTitle = "")
                }
            },
            onOpenModelSettings = onOpenModelSettings,
            bottomNavigation = bottomNavigation,
            onOpenLegacyStudio = {
                onOpenLegacyStudio(activeProject?.id)
            },
            onOpenQueue = onOpenQueue,
            onPlayVideo = { rawPath ->
                val trimmed = rawPath.trim()
                val resolvedUri: Uri? = when {
                    trimmed.startsWith("content://", ignoreCase = true) -> {
                        runCatching { Uri.parse(trimmed) }.getOrNull()
                    }
                    trimmed.startsWith("file://", ignoreCase = true) -> {
                        val parsedPath = runCatching { Uri.parse(trimmed).path }.getOrNull()
                            ?: trimmed.removePrefix("file://")
                        val file = File(parsedPath)
                        if (file.exists()) {
                            runCatching {
                                FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                            }.getOrNull()
                        } else {
                            null
                        }
                    }
                    else -> {
                        val file = File(trimmed)
                        if (file.exists()) {
                            runCatching {
                                FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                            }.getOrNull()
                        } else {
                            null
                        }
                    }
                }
                if (resolvedUri == null) {
                    Toast.makeText(context, "成片文件不存在或尚未生成", Toast.LENGTH_SHORT).show()
                } else {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(resolvedUri, "video/mp4")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            clipData = ClipData.newRawUri("成片视频", resolvedUri)
                        }
                        val chooserIntent = Intent.createChooser(intent, "播放成片").apply {
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            clipData = ClipData.newRawUri("成片视频", resolvedUri)
                        }
                        context.startActivity(chooserIntent)
                    }.onFailure { err ->
                        Toast.makeText(context, "无法打开播放器：${err.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onExportVideo = { path ->
                if (isExportingVideo) {
                    Toast.makeText(context, "正在导出相册，请稍候", Toast.LENGTH_SHORT).show()
                } else {
                    isExportingVideo = true
                    scope.launch {
                        try {
                            val destination = withVideoExportSource(context, path) { file, name ->
                                val result = episodeVideoAssembler.saveToPublicMovies(file, name)
                                check(Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || result.startsWith("content://")) {
                                    "系统相册不可写"
                                }
                                result
                            }
                            val message = if (destination.startsWith("content://")) {
                                "已导出至系统相册（Movies/HuangguoDrama）"
                            } else "已保存至 $destination"
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Toast.makeText(context, "导出相册失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                        } finally {
                            isExportingVideo = false
                        }
                    }
                }
            },
            onMergeLongFilm = {
                val title = activeProject?.title?.ifBlank { "当前小说" } ?: "当前小说"
                launchAgentAction {
                    agentCore.sendUserMessage(
                        text = "请把《$title》所有已完成章节按顺序分段合并为一部完整的 ${activeProject?.aspectRatio ?: "16:9"} 长片 MP4，并回报输出路径。"
                    )
                }
            },
            onUpdateApprovalPolicy = { policy ->
                scope.launch {
                    agentCore.updateApprovalPolicy(policy)
                }
            },
            comicChapters = comicChapters,
            activeComicChapter = activeComicChapter,
            isComicBusy = isComicBusy,
            comicStatusMessage = comicStatusMessage,
            onCreateComicRequest = { request ->
                val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
                val store = comicBookStore ?: return@AgentDirectorScreen
                launchComicTask("生成漫画", paid = true) { progress ->
                    val custom = request.customText.isNotBlank()
                    val readingDirection = if (request.rightToLeft) ComicReadingDirection.RTL else ComicReadingDirection.LTR
                    val targets = if (custom) {
                        val last = withContext(Dispatchers.IO) { store.listChapterSummaries(pid).maxOfOrNull { it.chapterNumber } ?: 0 }
                        listOf(maxOf(last, episodes.filter { it.projectId == pid }.maxOfOrNull { it.episodeNumber } ?: 0) + 1)
                    } else request.chapterNumbers.distinct()
                    require(targets.isNotEmpty()) { "请选择有正文的章节或填写自定义剧情" }
                    val inputs = targets.map { number ->
                        val episode = if (custom) null else episodes.singleOrNull { it.projectId == pid && it.episodeNumber == number }
                        val text = request.customText.trim().ifBlank { episode?.sourceNovelText.orEmpty().trim().ifBlank { episode?.synopsis.orEmpty().trim() } }
                        require(text.isNotBlank()) { "第 $number 章没有正文或摘要，请填写自定义剧情" }
                        val title = request.customTitle.trim().ifBlank { episode?.title.orEmpty().ifBlank { "第 $number 话" } }
                        ComicBatchChapterInput(chapterNumber = number, title = title, text = text)
                    }
                    val selected = characters.filter { it.projectId == pid && request.selectedCharacterNames?.contains(it.name.trim()) != false }
                    val sceneSnapshot = scenes.filter { it.projectId == pid }
                    val portraits = selected.associate { it.name to it.referenceImageUrl.trim() }.filterValues { it.isNotBlank() }
                    val references = sceneSnapshot.associate { it.name to it.referenceImageUrl.trim() }.filterValues { it.isNotBlank() }
                    val anchors = selected.associate { it.name to listOf(it.appearancePrompt, it.wardrobePrompt).filter(String::isNotBlank).joinToString("，") }
                    val slot = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.SCRIPT)?.takeIf {
                        !it.first.requiresApiKey || it.second.isNotBlank()
                    } ?: modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.DIRECTOR)
                    val vision = if (request.enableQualityGate) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
                    val gate = if (request.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
                    val imageConfig = repository.resolveImageConfigForProject(pid)
                    val model = imageConfig.modelName
                    val imageCost = repository.estimateImageCallCostCny(imageConfig)
                    val safePid = pid.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val optionsKey = UUID.nameUUIDFromBytes(
                        "${request.artStyle.name}\u0000${request.format.name}\u0000${readingDirection.name}\u0000${request.targetPanelCount ?: 0}\u0000${request.selectedCharacterNames?.sorted()?.joinToString(",").orEmpty()}".toByteArray()
                    ).toString()
                    val manifestFile = if (custom) null else withContext(Dispatchers.IO) {
                        comicBatchFile(File(context.filesDir, "comic_batches/${safePid}_$optionsKey.json"), inputs)
                    }
                    val coordinator = ComicBatchCoordinator(
                        manifestFile = manifestFile,
                        loadChapter = { id -> store.loadChapter(pid, id) },
                        isChapterComplete = { id ->
                            store.loadChapter(pid, id)?.let { chapter ->
                                chapter.artStyle == request.artStyle &&
                                    chapter.format == request.format &&
                                    chapter.readingDirection == readingDirection &&
                                    chapter.panels.isNotEmpty() &&
                                    chapter.panels.all { it.meetsQuality(gate, vision?.first) } &&
                                    chapter.renderedImagePaths().isNotEmpty() &&
                                    chapter.renderedImagePaths().all { ComicExporter.isDecodableImage(File(it)) }
                            } == true
                        }
                    )
                    batchCoordinators[pid] = coordinator
                    val batchResult = try {
                        withContext(Dispatchers.IO) {
                            coordinator.runBatchChapters(
                                chapters = inputs,
                                onStageUpdate = { _, stage -> progress(stage) }
                            ) { input, reportStage ->
                                val chapterId = input.chapterId.ifBlank { "comic_ch_${input.chapterNumber}_${UUID.randomUUID()}" }
                                val existing = store.loadChapter(pid, chapterId)?.also {
                                    if (it.artStyle != request.artStyle || it.format != request.format ||
                                        it.readingDirection != readingDirection || it.panels.isEmpty()) throw ComicResumeConflict()
                                }
                                val adapted = if (existing != null) {
                                    withContext(Dispatchers.Main.immediate) {
                                        if (!isCurrent()) throw CancellationException()
                                        activeComicChapter = existing
                                    }
                                    existing
                                } else {
                                    reportStage("正在编排第 ${input.chapterNumber} 话漫画分镜…")
                                    val scriptCost = if (slot?.first?.requiresApiKey == true && slot.second.isNotBlank()) {
                                        ComicScriptAdapter.splitLongChapterText(input.text).sumOf { part ->
                                            val messages = ComicScriptAdapter.buildComicScriptMessages(
                                                input.title, part, request.artStyle,
                                                request.format, selected, sceneSnapshot, targetPanelCount = request.targetPanelCount
                                            )
                                            estimateModelRequestCny(messages.sumOf { it.content.orEmpty().length } + 256)
                                        }
                                    } else 0.0
                                    withContext(Dispatchers.Main.immediate) {
                                        if (!isCurrent()) throw CancellationException()
                                        paidChapter(
                                            NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
                                            "第 ${input.chapterNumber} 话《${input.title}》分镜改编",
                                            scriptCost
                                        ) {
                                            pipeline.adaptChapter(
                                                pid, chapterId, input.title, input.text,
                                                request.artStyle, request.format, selected, sceneSnapshot, slot?.first, slot?.second.orEmpty(),
                                                chapterNumber = input.chapterNumber, targetPanelCount = request.targetPanelCount ?: 0,
                                                readingDirection = readingDirection
                                            )
                                        }.also { activeComicChapter = it }
                                    }
                                }
                                fun visionEstimate(panels: List<com.huangguo.drama.comic.ComicPanel>): Double =
                                    if (vision == null) 0.0 else panels.sumOf {
                                        estimateModelRequestCny(it.visualPrompt.length + it.cameraAngle.length +
                                            it.sceneName.length + it.characterNames.sumOf { name -> name.length + 1 } + 1024)
                                    }
                                val unchecked = adapted.panels.filter {
                                    gate != null && it.hasReadableImage() && !gate.accepts(it, vision?.first) &&
                                        it.qualityStatus != ComicQualityStatus.VISION_FAILED
                                }
                                val checked = if (unchecked.isEmpty()) adapted else withContext(Dispatchers.Main.immediate) {
                                    if (!isCurrent()) throw CancellationException()
                                    val label = "第 ${input.chapterNumber} 话补检 ${unchecked.size} 格已有图片"
                                    reportStage(label)
                                    paidChapter(NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY, label, visionEstimate(unchecked), adapted) {
                                        pipeline.renderChapterPanels(pid, adapted.id, qualityGate = gate, qualityLlmProfile = vision?.first,
                                            qualityApiKey = vision?.second.orEmpty(), inspectExistingOnly = true)
                                    }.also { activeComicChapter = it }
                                }
                                check(gate == null || checked.panels.none { it.hasReadableImage() && it.qualityStatus == ComicQualityStatus.VISION_ERROR }) {
                                    "视觉审核异常，请核实模型配置并重试补检"
                                }
                                val pendingPanels = checked.panels.filter { !it.meetsQuality(gate, vision?.first) }
                                val rendered = if (pendingPanels.isEmpty()) {
                                    checked
                                } else {
                                    reportStage("$model · 正在绘制第 ${input.chapterNumber} 话…")
                                    val newPanels = if (gate == null) emptyList() else pendingPanels.filterNot { it.hasReadableImage() }
                                    val ceiling = 2 * imageCost * (pendingPanels.size + newPanels.size) +
                                        visionEstimate(pendingPanels) + visionEstimate(newPanels)
                                    withContext(Dispatchers.Main.immediate) {
                                        if (!isCurrent()) throw CancellationException()
                                        paidChapter(
                                            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
                                            "$model · 第 ${input.chapterNumber} 话《${adapted.title}》待绘制 ${pendingPanels.size} 格（含重试及返修上限）",
                                            ceiling,
                                            checked
                                        ) {
                                            check(repository.resolveImageConfigForProject(pid) == imageConfig) { "绘图模型已改变" }
                                            pipeline.renderChapterPanels(
                                                pid, adapted.id, characterPortraitMap = portraits,
                                                sceneReferenceMap = references, characterAppearanceAnchors = anchors,
                                                qualityGate = gate, qualityLlmProfile = vision?.first, qualityApiKey = vision?.second.orEmpty(),
                                                autoHealFailedPanels = request.enableQualityGate,
                                                onProgress = { done, total, _ -> reportStage("$model · 第 ${input.chapterNumber} 话绘制分格 ($done/$total)") }
                                            )
                                        }.also { activeComicChapter = it }
                                    }
                                }
                                val chapterQuality = rendered.panels.map { it.qualityStatus }
                                val failed = rendered.panels.count { !it.meetsQuality(gate, vision?.first) }
                                check(failed == 0) { "$failed 格未完成。${qualitySummary(chapterQuality)}" }
                                reportStage("正在合成第 ${input.chapterNumber} 话页面…")
                                val composed = pipeline.composeAndExportChapter(pid, rendered.id, exportPdf = false, exportCbz = false)
                                withContext(Dispatchers.Main.immediate) {
                                    if (!isCurrent()) throw CancellationException()
                                    activeComicChapter = composed
                                }
                                composed.id
                            }
                        }
                    } finally {
                        batchCoordinators.remove(pid, coordinator)
                    }
                    if (!isCurrent()) throw CancellationException()
                    val completedChapters = withContext(Dispatchers.IO) {
                        batchResult.completedChapterIds.mapNotNull { cid -> store.loadChapter(pid, cid) }
                    }
                    completedChapters.lastOrNull()?.let { lastChapter ->
                        if (activeComicChapter?.id != lastChapter.id) {
                            activeComicChapter = lastChapter
                        }
                    }
                    check(batchResult.failedChapterNumbers.isEmpty()) {
                        "第 ${batchResult.failedChapterNumbers.joinToString("、")} 话未完成，再次提交可断点续作"
                    }
                    manifestFile?.let { runCatching { it.delete() } }
                    val quality = completedChapters.flatMap { ch -> ch.panels.map { it.qualityStatus } }
                    val notices = buildList {
                        completedChapters.forEach { ch ->
                            if (ch.truncated) add("第 ${ch.chapterNumber} 话原文截断至 ${ch.processedChars} 字")
                            ch.fidelityReport?.let { report ->
                                if (report.missingSnippets.isNotEmpty()) {
                                    add("第 ${ch.chapterNumber} 话 ${report.missingSnippets.size} 条对白待补充")
                                }
                            } ?: add("第 ${ch.chapterNumber} 话对白覆盖率待复核")
                        }
                    }
                    val suffix = buildList {
                        if (request.enableQualityGate && quality.isNotEmpty()) add(qualitySummary(quality))
                        if (notices.isNotEmpty()) add(notices.joinToString("；"))
                    }.joinToString("；")
                    Toast.makeText(
                        context,
                        "漫画生成完成（共 ${targets.size} 话）${if (suffix.isNotEmpty()) "：$suffix" else ""}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            },
            onSelectComicChapter = { chapterId ->
                if (tasks[pid] == null) {
                    activeComicChapter = null
                    reloadComicChapters(preferredChapterId = chapterId)
                }
            },
            onSaveComicPanel = { expected, draft ->
                runCatchingCancellable {
                    val store = checkNotNull(comicBookStore)
                    val current = checkNotNull(activeComicChapter)
                    check(tasks[pid] == null && current.projectId == pid && expected.id == draft.id) { "漫画任务正在运行" }
                    val updated = withContext(Dispatchers.IO) {
                        ComicCallBudget(repository, pid, ::isCurrent).verify()
                        checkNotNull(store.updatePanel(pid, current.id, expected.id) { panel ->
                            panel.mergeEditorDraft(expected, draft)
                        }) { "分格已删除" }
                    }
                    check(isCurrent() && activeComicChapter?.id == current.id)
                    activeComicChapter = updated
                    reloadComicChapters(current.id)
                }
            },
            onComicReadingProgress = { chapterId, index ->
                val chapter = activeComicChapter
                if (isCurrent() && chapter?.id == chapterId && chapter.lastReadPageIndex != index) {
                    activeComicChapter = chapter.copy(lastReadPageIndex = index)
                    comicScope.launch {
                        progressLock.withLock {
                            if (activeComicChapter?.let { it.id == chapterId && it.lastReadPageIndex != index } == true) return@withLock
                            withContext(Dispatchers.IO) {
                                comicBookStore?.updateReadingProgress(pid, chapterId, index, expectedChapter = chapter)
                            }
                        }
                    }
                }
            },
            onMoveComicPanelUp = { panelId ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                if (!isComicBusy) {
                    val ids = current.panels.sortedBy { it.panelIndex }.map { it.id }.toMutableList()
                    val idx = ids.indexOf(panelId)
                    if (idx > 0) {
                        ids.removeAt(idx)
                        ids.add(idx - 1, panelId)
                        launchComicTask("更新漫画") {
                            val updated = withContext(Dispatchers.IO) {
                                store.reorderPanels(current.projectId, current.id, ids, current)
                            }
                            if (updated != null) activeComicChapter = updated
                        }
                    }
                }
            },
            onMoveComicPanelDown = { panelId ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                if (!isComicBusy) {
                    val ids = current.panels.sortedBy { it.panelIndex }.map { it.id }.toMutableList()
                    val idx = ids.indexOf(panelId)
                    if (idx in 0 until ids.lastIndex) {
                        ids.removeAt(idx)
                        ids.add(idx + 1, panelId)
                        launchComicTask("更新漫画") {
                            val updated = withContext(Dispatchers.IO) {
                                store.reorderPanels(current.projectId, current.id, ids, current)
                            }
                            if (updated != null) activeComicChapter = updated
                        }
                    }
                }
            },
            onDeleteComicPanel = { current, panelId ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                if (!isComicBusy) {
                    launchComicTask("删除分格") {
                        val updated = withContext(Dispatchers.IO) {
                            store.deletePanel(pid, current.id, panelId, expectedChapter = current)
                        }
                        if (updated != null) {
                            activeComicChapter = updated
                            comicChapters = withContext(Dispatchers.IO) { store.listChapterSummaries(updated.projectId) }
                            Toast.makeText(context, "已删除该分格", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onChangeComicPageLayout = { pageIndex, template ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                if (!isComicBusy) {
                    launchComicTask("更新漫画") {
                        val updated = withContext(Dispatchers.IO) {
                            store.updatePageLayout(current.projectId, current.id, pageIndex, template, current)
                        }
                        if (updated != null) {
                            activeComicChapter = updated
                            Toast.makeText(context, "已切换为「${template.label}」", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onToggleComicBookmark = { pageIndex ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                launchComicTask("更新漫画") {
                    val updatedBookmarks = current.bookmarkedPageIndices.toMutableSet().apply {
                        if (!add(pageIndex)) remove(pageIndex)
                    }.sorted()
                    val updated = withContext(Dispatchers.IO) {
                        store.updateReadingProgress(current.projectId, current.id, pageIndex, updatedBookmarks, current)
                    }
                    if (updated != null) activeComicChapter = updated
                }
            },
            onRenameComicChapter = { newTitle ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                launchComicTask("更新漫画") {
                    val updated = withContext(Dispatchers.IO) {
                        store.renameChapter(current.projectId, current.id, newTitle, current)
                    }
                    if (updated != null) {
                        activeComicChapter = updated
                        comicChapters = withContext(Dispatchers.IO) { store.listChapterSummaries(updated.projectId) }
                        Toast.makeText(context, "已重命名为《${updated.title}》", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDeleteComicChapter = { expected ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val chapterId = expected.id
                launchComicTask("删除漫画") {
                    val deleted = withContext(Dispatchers.IO) {
                        val paths = repository.comicDeletionProtectedPaths()
                        store.deleteChapter(pid, chapterId, paths, expectedChapter = expected)
                    }
                    if (deleted) {
                        if (activeComicChapter?.id == chapterId) activeComicChapter = null
                        reloadComicChapters()
                        Toast.makeText(context, "已删除该漫画章节", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onCancelComicBusy = {
                batchCoordinators.remove(pid)?.let { coordinator ->
                    coordinator.cancelCurrentBatch(coordinator.progress.value.taskId.ifBlank { null })
                }
                tasks[pid]?.let { task ->
                    comicStatusMessage = "正在取消${task.type}…"
                    comicScope.launch { task.job.cancelAndJoin() }
                }
            },
            onShareComic = { chapterId, _ ->
                launchComicTask("检查漫画成品") {
                    val chapter = loadExact(chapterId)
                    check(chapter.shareFormats().isNotEmpty()) { "请先导出当前版本的 PDF、CBZ 或图片" }
                    shareChapter = chapter
                }
            },
            onShareComicPanel = { panelId ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                launchComicTask("分享分格") {
                    val intent = withContext(Dispatchers.IO) {
                        val chapter = loadExact(current.id)
                        val panel = chapter.panels.single { it.id == panelId }
                        check(panel.isUsable()) { "该分格尚未生成可用图片" }
                        val out = File(store.exportsDir(pid, chapter.id), "share_${panel.id}_${chapter.contentVersion}.png")
                        val file = ComicPageRenderer().renderSinglePanelWithBubbles(panel = panel, artStyle = chapter.artStyle,
                            outputFile = out, verticalText = chapter.readingDirection == ComicReadingDirection.RTL)
                        check(ComicShareHelper.isSafeExportFile(file)) { "分格尚未生成" }
                        ComicShareHelper.buildShareIntent(context = context, files = listOf(file), chooserTitle = "分享第 ${panel.panelIndex + 1} 格").getOrThrow()
                    }
                    currentCoroutineContext()[ComicCallBudget]?.verify()
                    context.startActivity(intent)
                }
            },
            onConvertComicToMotion = { chapterId ->
                launchComicTask("读取动态漫目标") {
                    check(resolvedProjectId.isNotBlank()) { "请先绑定作品工程" }
                    val chapter = loadExact(chapterId)
                    val episode = repository.observeEpisodes(pid).first().singleOrNull { it.episodeNumber == chapter.chapterNumber }
                    val conflict = episode?.let { repository.inspectComicMotionConflict(pid, it.id) }
                    currentCoroutineContext()[ComicCallBudget]?.verify()
                    motionRequest = MotionRequest(chapter, conflict)
                }
            },
            onToggleComicFormat = { newFormat ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                if (!isComicBusy) {
                    launchComicTask("切换漫画格式") {
                        val updated = withContext(Dispatchers.IO) {
                            val live = loadExact(current.id)
                            check(live.contentVersion == current.contentVersion && live.createdAtMs == current.createdAtMs)
                            val pages = ComicScriptAdapter.autoAssignPages(live.panels, newFormat)
                            val pageByPanel = pages.flatMap { page -> page.panelIds.map { it to page.pageIndex } }.toMap()
                            val panels = live.panels.map { it.copy(pageIndex = pageByPanel.getValue(it.id)) }
                            val newPageByOld = live.panels.sortedBy { it.panelIndex }.groupBy { it.pageIndex }
                                .mapValues { (_, group) -> pageByPanel.getValue(group.first().id) }
                            val changed = live.copy(format = newFormat, panels = panels, pages = pages,
                                lastReadPageIndex = newPageByOld[live.lastReadPageIndex] ?: 0,
                                bookmarkedPageIndices = live.bookmarkedPageIndices.mapNotNull(newPageByOld::get).distinct().sorted(),
                                updatedAtMs = System.currentTimeMillis())
                            currentCoroutineContext()[ComicCallBudget]?.verify()
                            val task = store.beginTask(pid, current.id, job = currentCoroutineContext()[Job])
                            try {
                                check(task.initial == live) { "漫画已更新，请重新切换格式" }
                                store.commitAdaptation(task, changed)
                            } finally {
                                store.finishTask(task)
                            }
                        }
                        activeComicChapter = updated
                        comicChapters = withContext(Dispatchers.IO) { store.listChapterSummaries(updated.projectId) }
                    }
                }
            },
            onRegenerateComicPanel = { panelId, promptOverride ->
                val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                launchComicTask("单格重绘", paid = true) { progress ->
                    val expected = current.panels.single { it.id == panelId }
                    val config = repository.resolveImageConfigForProject(pid)
                    val label = "${config.modelName} · 《${current.title}》第 ${expected.panelIndex + 1} 格重绘"
                    progress(label)
                    val updated = paidChapter(NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL, label,
                        2 * repository.estimateImageCallCostCny(config), current) {
                        pipeline.regenerateSinglePanel(pid, current.id, panelId, promptOverride,
                            characters.filter { it.projectId == pid }.associate { it.name to it.referenceImageUrl }.filterValues { it.isNotBlank() })
                    }
                    currentCoroutineContext()[ComicCallBudget]?.verify()
                    activeComicChapter = updated
                    val result = updated.panels.single { it.id == panelId }
                    check(withContext(Dispatchers.IO) { result.isUsable() } && result.revision > expected.revision &&
                        result.imagePath.isNotBlank() && result.failureReason.isBlank()) {
                        result.failureReason.ifBlank { result.errorMessage.ifBlank { "未生成新图片" } }
                    }
                    Toast.makeText(context, "该分格已重绘完成", Toast.LENGTH_SHORT).show()
                }
            },
            onRenderMissingComicPanels = {
                val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                launchComicTask("补绘分格", paid = true) { progress ->
                    val config = repository.resolveImageConfigForProject(pid)
                    val missing = withContext(Dispatchers.IO) { current.panels.count { !it.isUsable() } }
                    val label = "${config.modelName} · 《${current.title}》补绘 $missing 格"
                    progress(label)
                    val composed = paidChapter(NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS, label,
                        2 * repository.estimateImageCallCostCny(config) * missing, current) {
                        val rendered = pipeline.renderChapterPanels(pid, current.id,
                            characterPortraitMap = characters.filter { it.projectId == pid }.associate { it.name to it.referenceImageUrl }.filterValues { it.isNotBlank() },
                            onProgress = { done, total, _ -> progress("$label ($done/$total)…") })
                        check(rendered.panels.all { it.isUsable() }) { "仍有未完成分格，请检查失败原因" }
                        pipeline.composeAndExportChapter(pid, rendered.id, exportPdf = false, exportCbz = false)
                    }
                    currentCoroutineContext()[ComicCallBudget]?.verify()
                    activeComicChapter = composed
                    Toast.makeText(context, "漫画页面合成完成", Toast.LENGTH_SHORT).show()
                }
            },
            onExportComic = { requestedChapterId, exportPdf, exportCbz ->
                val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
                launchComicTask("导出漫画") {
                    val target = loadExact(requestedChapterId ?: checkNotNull(activeComicChapter).id)
                    val exported = withContext(Dispatchers.IO) {
                        pipeline.composeAndExportChapter(pid, target.id, exportPdf = exportPdf, exportCbz = exportCbz)
                    }
                    check(exported.exportedVersion == exported.contentVersion && exported.exportPaths().isNotEmpty()) { "漫画成品无效" }
                    check(!exportPdf || exported.exportedPdfPath.isNotBlank()) { "未生成 PDF" }
                    check(!exportCbz || exported.exportedCbzPath.isNotBlank()) { "未生成 CBZ" }
                    val projectTitle = activeProject?.title?.ifBlank { exported.title } ?: exported.title
                    val deliveryMsg = withContext(Dispatchers.IO) {
                        when {
                            exportPdf && exported.exportedPdfPath.isNotBlank() -> {
                                val pdfFile = File(exported.exportedPdfPath)
                                val displayName = ComicShareHelper.buildComicExportFileName(
                                    projectTitle = projectTitle,
                                    chapterNumber = exported.chapterNumber,
                                    suffix = "漫画书",
                                    extension = "pdf"
                                )
                                val saved = ComicShareHelper.saveDocumentToDownloads(
                                    context = context,
                                    docFile = pdfFile,
                                    displayName = displayName
                                )
                                formatComicDocumentDelivery("PDF", pdfFile, saved)
                            }
                            exportCbz && exported.exportedCbzPath.isNotBlank() -> {
                                val cbzFile = File(exported.exportedCbzPath)
                                val displayName = ComicShareHelper.buildComicExportFileName(
                                    projectTitle = projectTitle,
                                    chapterNumber = exported.chapterNumber,
                                    suffix = "漫画包",
                                    extension = "cbz"
                                )
                                val saved = ComicShareHelper.saveDocumentToDownloads(
                                    context = context,
                                    docFile = cbzFile,
                                    displayName = displayName
                                )
                                formatComicDocumentDelivery("CBZ 漫画包", cbzFile, saved)
                            }
                            else -> {
                                val imagePaths = exported.renderedImagePaths()
                                var savedCount = 0
                                val savedTargets = mutableListOf<String>()
                                var lastError = ""
                                imagePaths.forEachIndexed { idx, path ->
                                    currentCoroutineContext().ensureActive()
                                    val imgFile = File(path)
                                    if (ComicShareHelper.isSafeExportFile(imgFile)) {
                                        val displayName = ComicShareHelper.buildComicExportFileName(
                                            projectTitle = projectTitle,
                                            chapterNumber = exported.chapterNumber,
                                            suffix = String.format(java.util.Locale.ROOT, "P%02d", idx + 1),
                                            extension = "png"
                                        )
                                        val result = ComicShareHelper.saveImageToGallery(context, imgFile, displayName = displayName)
                                        val target = result.getOrNull()
                                        if (target != null) {
                                            savedCount++
                                            savedTargets += target
                                        } else {
                                            lastError = result.exceptionOrNull()?.message.orEmpty()
                                        }
                                    }
                                }
                                when {
                                    savedCount == imagePaths.size && savedCount > 0 && savedTargets.all { it.startsWith("content://") } ->
                                        "已保存 $savedCount 张高清漫画图到系统相册 Pictures/HuangguoComic"
                                    savedCount == imagePaths.size && savedCount > 0 -> {
                                        val dir = File(savedTargets.first()).parent ?: savedTargets.first()
                                        "已保存 $savedCount 张高清漫画图到 $dir"
                                    }
                                    savedCount > 0 ->
                                        "应用内已合成 ${imagePaths.size} 张，已保存 $savedCount 张"
                                    else ->
                                        "应用内已合成 ${imagePaths.size} 张，未保存到系统相册" +
                                            if (lastError.isNotBlank()) "（$lastError）" else ""
                                }
                            }
                        }
                    }
                    currentCoroutineContext()[ComicCallBudget]?.verify()
                    activeComicChapter = exported
                    Toast.makeText(context, deliveryMsg, Toast.LENGTH_LONG).show()
                }
            },
            skills = skillItems,
            onSaveSkill = { item ->
                val store = skillStore ?: return@AgentDirectorScreen
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        store.saveSkill(
                            name = item.name,
                            title = item.title,
                            description = item.description,
                            body = item.body,
                            enabled = item.enabled
                        )
                    }
                    res.onSuccess {
                        reloadSkills()
                        Toast.makeText(context, "已保存技能：${item.title.ifBlank { item.name }}", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(context, "保存技能失败：${err.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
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
            onCompactContext = {
                scope.launch {
                    val compacted = agentCore.compactContextNow()
                    Toast.makeText(
                        context,
                        if (compacted) "已压缩历史上下文，节省 Token" else "当前上下文较精简，无需压缩",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }
}

internal suspend fun <T> withVideoExportSource(
    context: Context,
    rawPath: String,
    export: suspend (File, String) -> T
): T = withContext(Dispatchers.IO) {
    val path = rawPath.trim()
    val uri = Uri.parse(path).normalizeScheme()
    if (uri.scheme == "content") {
        val name = resolveUriDisplayName(context, uri).substringBeforeLast('.').take(100).ifBlank { "HuangguoDrama" }
        val temp = File.createTempFile("agent_video_", ".mp4", context.cacheDir)
        try {
            val available = (context.cacheDir.usableSpace - 32L * 1024 * 1024).coerceAtLeast(0)
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { copyBounded(input, it, available) }
            } ?: error("无法读取成片视频")
            export(temp, name)
        } finally {
            temp.delete()
        }
    } else {
        val file = when (uri.scheme) {
            null -> File(path)
            "file" -> File(requireNotNull(uri.path))
            else -> error("不支持的视频地址")
        }
        require(file.isFile && file.length() > 0) { "成片文件不存在或为空" }
        export(file, file.nameWithoutExtension.ifBlank { "HuangguoDrama" })
    }
}

@Composable
internal fun AgentModelRoutingRoute(
    modelSlotStore: AgentModelSlotStore,
    agentClient: NovelAgentClient?,
    onBack: () -> Unit
) {
    val registry by modelSlotStore.registryState.collectAsState()
    val aliases by modelSlotStore.configuredKeyAliasesState.collectAsState()
    AgentModelSettingsScreen(
        registryState = registry,
        configuredKeyAliases = aliases,
        onBack = onBack,
        onSaveProfile = { profile, apiKey ->
            runCatchingCancellable { modelSlotStore.upsertProfile(profile, apiKey); Unit }
        },
        onDeleteProfile = { profileId ->
            runCatchingCancellable { modelSlotStore.deleteProfile(profileId); Unit }
        },
        onAssignSlot = { slot, profileId ->
            runCatchingCancellable { modelSlotStore.assignSlot(slot, profileId); Unit }
        },
        onProbeProvider = agentClient?.let { client ->
            { providerKind, baseUrl, rawKey, fallbackAlias ->
                withContext(Dispatchers.IO) {
                    val effectiveKey = rawKey?.trim()?.takeIf { it.isNotBlank() }
                        ?: fallbackAlias?.trim()?.takeIf { alias ->
                            alias.isNotBlank() && modelSlotStore.registryState.value.profiles.any {
                                it.apiKeyAlias == alias && it.sameConnection(providerKind, baseUrl)
                            }
                        }?.let { modelSlotStore.getApiKey(it) }
                        ?: ""
                    client.probeProviderModels(
                        providerKind = providerKind,
                        baseUrl = baseUrl,
                        apiKey = effectiveKey
                    )
                }
            }
        },
    )
}
