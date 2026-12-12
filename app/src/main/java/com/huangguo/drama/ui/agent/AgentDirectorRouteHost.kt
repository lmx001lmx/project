package com.huangguo.drama.ui.agent

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.media.EpisodeVideoAssembler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
fun AgentDirectorRouteHost(
    repository: DramaRepository,
    agentCore: NovelAgentCore,
    modelSlotStore: AgentModelSlotStore,
    skillStore: AgentSkillStore? = null,
    projects: List<DramaProject>,
    pendingExternalUri: Uri? = null,
    onExternalUriConsumed: (Uri) -> Unit = {},
    onOpenLegacyStudio: (projectId: String?) -> Unit,
    onOpenQueue: (() -> Unit)? = null,
    onOpenModelHub: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessionState by agentCore.sessionState.collectAsState()
    val registryState by modelSlotStore.registryState.collectAsState()
    val configuredKeyAliases by modelSlotStore.configuredKeyAliasesState.collectAsState()
    val secureConfigStore = remember(context) { SecureConfigStore(context) }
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

    val episodes by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeEpisodes(resolvedProjectId) else flowOf(emptyList<Episode>())
    }.collectAsState(initial = emptyList())

    val characters by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeCharacters(resolvedProjectId) else flowOf(emptyList<CharacterAsset>())
    }.collectAsState(initial = emptyList())

    val scenes by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeScenes(resolvedProjectId) else flowOf(emptyList<SceneAsset>())
    }.collectAsState(initial = emptyList())

    var pendingImportError by remember { mutableStateOf<String?>(null) }
    var isImportingNovel by remember { mutableStateOf(false) }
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

    fun importNovelFromUri(uri: Uri) {
        if (isImportingNovel) return
        scope.launch {
            isImportingNovel = true
            try {
                val (title, text) = withContext(Dispatchers.IO) {
                    val tempFile = copyUriToTempNovelFile(context, uri)
                    try {
                        val parsedBook = NovelChapterParser.parseFile(tempFile)
                        val rawText = parsedBook.chapters.joinToString("\n\n") { chapter ->
                            "${chapter.title}\n${chapter.content}"
                        }
                        val cleanTitle = parsedBook.bookTitle
                            .replace(Regex("^agent_import_[0-9a-fA-F-]+_"), "")
                            .removePrefix("agent_import_")
                            .ifBlank { "导入小说" }
                        cleanTitle to rawText
                    } finally {
                        runCatching { tempFile.delete() }
                    }
                }
                if (text.isBlank()) {
                    Toast.makeText(context, "未能从文件中读取到有效小说正文", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                agentCore.sendUserMessage(
                    text = "我导入了长篇小说《$title》（约 ${text.length} 字）。请严格按原著解析章节、建立世界观与角色设定，先生成主要角色的真人定妆照等我确认，确认后再全自动按 16:9 影视标准出片。",
                    attachedNovelTitle = title,
                    attachedNovelText = text
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                pendingImportError = e.message ?: "读取小说文件失败"
                Toast.makeText(context, "导入失败：$pendingImportError", Toast.LENGTH_LONG).show()
            } finally {
                isImportingNovel = false
            }
        }
    }

    LaunchedEffect(pendingExternalUri) {
        val uri = pendingExternalUri ?: return@LaunchedEffect
        importNovelFromUri(uri)
        onExternalUriConsumed(uri)
    }

    val novelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importNovelFromUri(uri)
        }
    }

    AgentDirectorScreen(
        sessionState = sessionState,
        projects = projects,
        activeProject = activeProject,
        episodes = episodes,
        characters = characters,
        scenes = scenes,
        registryState = registryState,
        configuredKeyAliases = configuredKeyAliases,
        isImportingNovel = isImportingNovel,
        onSendMessage = { text ->
            scope.launch {
                agentCore.sendUserMessage(text = text)
            }
        },
        onImportNovelFile = {
            if (!isImportingNovel) {
                novelPickerLauncher.launch(arrayOf("text/plain", "application/epub+zip", "*/*"))
            }
        },
        onRespondApproval = { requestId, approved, feedback ->
            scope.launch {
                agentCore.respondToApproval(
                    requestId = requestId,
                    approved = approved,
                    userFeedback = feedback
                )
            }
        },
        onUpdatePolicyAndRespondApproval = { newPolicy, approvalId, approved, feedback ->
            scope.launch {
                agentCore.updatePolicyAndRespondApproval(
                    newPolicy = newPolicy,
                    approvalId = approvalId,
                    approved = approved,
                    feedback = feedback
                )
                withContext(Dispatchers.IO) {
                    modelSlotStore.syncBackToLegacyConfig(secureConfigStore)
                }
            }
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
        onDeleteProject = { projectId ->
            scope.launch {
                repository.deleteProject(projectId)
                if (activeProjectId == projectId) {
                    agentCore.createNewSession(projectId = "", projectTitle = "")
                }
            }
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
                val file = File(path)
                if (!file.exists() || !file.isFile || file.length() <= 0L) {
                    Toast.makeText(context, "成片文件不存在", Toast.LENGTH_SHORT).show()
                } else {
                    scope.launch {
                        isExportingVideo = true
                        try {
                            val displayName = file.nameWithoutExtension.ifBlank {
                                activeProject?.title?.ifBlank { "HuangguoDrama" } ?: "HuangguoDrama"
                            }
                            episodeVideoAssembler.saveToPublicMovies(file, displayName)
                            Toast.makeText(
                                context,
                                "已导出至系统相册（Movies/HuangguoDrama）",
                                Toast.LENGTH_LONG
                            ).show()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            Toast.makeText(
                                context,
                                "导出相册失败：${e.message ?: "未知错误"}",
                                Toast.LENGTH_LONG
                            ).show()
                        } finally {
                            isExportingVideo = false
                        }
                    }
                }
            }
        },
        onMergeLongFilm = {
            val title = activeProject?.title?.ifBlank { "当前小说" } ?: "当前小说"
            scope.launch {
                agentCore.sendUserMessage(
                    text = "请把《$title》所有已完成章节按顺序分段合并为一部完整的 16:9 长片 MP4，并回报输出路径。"
                )
            }
        },
        onSaveProfile = { profile, apiKey ->
            scope.launch(Dispatchers.IO) {
                modelSlotStore.upsertProfile(profile = profile, apiKey = apiKey)
                modelSlotStore.syncBackToLegacyConfig(secureConfigStore)
            }
        },
        onDeleteProfile = { profileId ->
            scope.launch(Dispatchers.IO) {
                modelSlotStore.deleteProfile(profileId)
                modelSlotStore.syncBackToLegacyConfig(secureConfigStore)
            }
        },
        onClearApiKey = { alias ->
            scope.launch(Dispatchers.IO) {
                modelSlotStore.clearApiKey(alias)
                modelSlotStore.syncBackToLegacyConfig(secureConfigStore)
            }
        },
        onAssignSlot = { slot, profileId ->
            scope.launch(Dispatchers.IO) {
                modelSlotStore.assignSlot(slot, profileId)
                modelSlotStore.syncBackToLegacyConfig(secureConfigStore)
            }
        },
        onUpdateApprovalPolicy = { policy ->
            scope.launch {
                agentCore.updateApprovalPolicy(policy)
                withContext(Dispatchers.IO) {
                    modelSlotStore.syncBackToLegacyConfig(secureConfigStore)
                }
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

private fun copyUriToTempNovelFile(context: android.content.Context, uri: Uri): File {
    val displayName = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull().orEmpty().ifBlank { "novel.txt" }
    val safeName = displayName.replace(Regex("""[^a-zA-Z0-9._\u4e00-\u9fa5-]"""), "_")
    val tempFile = File(context.cacheDir, "agent_import_${UUID.randomUUID()}_$safeName")
    context.contentResolver.openInputStream(uri)?.use { input ->
        tempFile.outputStream().use { output ->
            input.copyTo(output)
        }
    } ?: error("无法打开所选文件")
    return tempFile
}
