package com.huangguo.drama.ui.agent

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
import com.huangguo.drama.agent.NovelAgentClient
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import com.huangguo.drama.agent.currentAgentExports
import com.huangguo.drama.data.isProjectTrashed
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun AgentDirectorRouteHost(
    repository: DramaRepository,
    agentCore: NovelAgentCore,
    modelSlotStore: AgentModelSlotStore,
    skillStore: AgentSkillStore? = null,
    agentClient: NovelAgentClient? = null,
    projects: List<DramaProject>,
    onImportNovelFile: () -> Unit,
    onOpenLegacyStudio: (projectId: String?) -> Unit,
    onOpenQueue: (() -> Unit)? = null,
    onOpenModelHub: (() -> Unit)? = null
) {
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
        onRespondApproval = { requestId, approved, feedback ->
            agentCore.respondToApproval(requestId, approved, feedback)
        },
        onUpdatePolicyAndRespondApproval = { newPolicy, approvalId, approved, feedback ->
            agentCore.updatePolicyAndRespondApproval(newPolicy, approvalId, approved, feedback)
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
        onOpenModelSettings = {
            // Handled inline by AgentDirectorScreen's Scheme A dual-tab settings view
        },
        onOpenLegacyStudio = {
            onOpenLegacyStudio(activeProject?.id)
        },
        onOpenQueue = onOpenQueue,
        onOpenModelHub = onOpenModelHub,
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
        onSaveProfile = { profile, apiKey ->
            scope.launch(Dispatchers.IO) {
                modelSlotStore.upsertProfile(profile = profile, apiKey = apiKey)
            }
        },
        onDeleteProfile = { profileId ->
            scope.launch(Dispatchers.IO) {
                modelSlotStore.deleteProfile(profileId)
            }
        },
        onClearApiKey = { alias ->
            scope.launch(Dispatchers.IO) {
                modelSlotStore.clearApiKey(alias)
            }
        },
        onAssignSlot = { slot, profileId ->
            scope.launch(Dispatchers.IO) {
                modelSlotStore.assignSlot(slot, profileId)
            }
        },
        onProbeProvider = agentClient?.let { client ->
            { providerKind, baseUrl, rawKey, fallbackAlias ->
                withContext(Dispatchers.IO) {
                    val effectiveKey = rawKey?.trim()?.takeIf { it.isNotBlank() }
                        ?: fallbackAlias?.trim()?.takeIf { it.isNotBlank() }?.let { modelSlotStore.getApiKey(it) }
                        ?: ""
                    client.probeProviderModels(
                        providerKind = providerKind,
                        baseUrl = baseUrl,
                        apiKey = effectiveKey
                    )
                }
            }
        },
        onUpdateApprovalPolicy = { policy ->
            scope.launch {
                agentCore.updateApprovalPolicy(policy)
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
