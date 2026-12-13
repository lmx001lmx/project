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
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.comic.ComicMotionBridge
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

@Composable
fun AgentDirectorRouteHost(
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
    var comicChapters by remember { mutableStateOf<List<ComicChapterSummary>>(emptyList()) }
    var activeComicChapter by remember { mutableStateOf<ComicChapter?>(null) }
    var isComicBusy by remember { mutableStateOf(false) }
    var comicStatusMessage by remember { mutableStateOf("") }
    var comicReloadJob by remember { mutableStateOf<Job?>(null) }
    var comicTaskJob by remember { mutableStateOf<Job?>(null) }

    fun reloadComicChapters(preferredChapterId: String? = null) {
        val store = comicBookStore ?: return
        val pid = resolvedProjectId.ifBlank { "default_comic_project" }
        comicReloadJob?.cancel()
        comicReloadJob = scope.launch {
            val loadedSummaries = withContext(Dispatchers.IO) {
                runCatching { store.listChapterSummaries(pid) }.getOrDefault(emptyList())
            }
            if (resolvedProjectId.ifBlank { "default_comic_project" } != pid) return@launch
            comicChapters = loadedSummaries
            val targetId = preferredChapterId
                ?: activeComicChapter?.id?.takeIf { id -> loadedSummaries.any { it.id == id } }
                ?: loadedSummaries.lastOrNull()?.id
            val loadedChapter = if (targetId != null) {
                withContext(Dispatchers.IO) { runCatching { store.loadChapter(pid, targetId) }.getOrNull() }
            } else {
                null
            }
            if (resolvedProjectId.ifBlank { "default_comic_project" } != pid) return@launch
            activeComicChapter = loadedChapter
        }
    }

    LaunchedEffect(resolvedProjectId, comicBookStore) {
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
        comicChapters = comicChapters,
        activeComicChapter = activeComicChapter,
        isComicBusy = isComicBusy,
        comicStatusMessage = comicStatusMessage,
        onCreateComicChapter = { chapterNumber, format, artStyle ->
            val pipeline = comicGenerationPipeline
            val store = comicBookStore
            if (pipeline == null || store == null) {
                Toast.makeText(context, "漫画管线尚未初始化", Toast.LENGTH_SHORT).show()
            } else if (!isComicBusy) {
                isComicBusy = true
                comicStatusMessage = "正在编排第 $chapterNumber 章漫画分镜..."
                val pid = resolvedProjectId.ifBlank { "default_comic_project" }
                val targetEpisode = episodes.firstOrNull { it.episodeNumber == chapterNumber } ?: episodes.firstOrNull()
                val chapterTitle = targetEpisode?.title?.ifBlank { "第 $chapterNumber 话" } ?: "第 $chapterNumber 话"
                val chapterText = targetEpisode?.sourceNovelText?.takeIf { it.isNotBlank() }
                    ?: targetEpisode?.synopsis?.takeIf { it.isNotBlank() }
                    ?: activeProject?.logline?.takeIf { it.isNotBlank() }
                    ?: "《${activeProject?.title.orEmpty().ifBlank { "未命名小说" }}》第 $chapterNumber 章开篇剧情。"
                val portraitMap = characters.mapNotNull { c ->
                    c.referenceImageUrl.trim().takeIf { it.isNotEmpty() }?.let { c.name to it }
                }.toMap()
                scope.launch {
                    try {
                        val directorProfile = registryState.profileFor(AgentModelSlot.DIRECTOR)
                        val directorKey = withContext(Dispatchers.IO) {
                            directorProfile?.apiKeyAlias?.takeIf { it.isNotBlank() }?.let { modelSlotStore.getApiKey(it) }.orEmpty()
                        }
                        val chapterId = "comic_ch_${chapterNumber}_${System.currentTimeMillis().toString(36)}"
                        val adapted = withContext(Dispatchers.IO) {
                            pipeline.adaptChapter(
                                projectId = pid,
                                chapterId = chapterId,
                                chapterTitle = chapterTitle,
                                chapterText = chapterText,
                                artStyle = artStyle,
                                format = format,
                                characters = characters,
                                scenes = scenes,
                                llmProfile = directorProfile,
                                apiKey = directorKey,
                                chapterNumber = chapterNumber
                            )
                        }
                        activeComicChapter = adapted
                        comicChapters = withContext(Dispatchers.IO) { store.listChapterSummaries(pid) }
                        comicStatusMessage = "已拆解 ${adapted.panels.size} 格分镜，正在出图..."
                        val rendered = withContext(Dispatchers.IO) {
                            pipeline.renderChapterPanels(
                                projectId = pid,
                                chapterId = adapted.id,
                                characterPortraitMap = portraitMap,
                                onProgress = { done, total, _ ->
                                    comicStatusMessage = "正在绘制漫画分格 ($done/$total)..."
                                }
                            )
                        }
                        activeComicChapter = rendered
                        comicStatusMessage = "正在合成漫画页面..."
                        val composed = withContext(Dispatchers.IO) {
                            pipeline.composeAndExportChapter(
                                projectId = pid,
                                chapterId = rendered.id,
                                exportPdf = false,
                                exportCbz = false
                            )
                        }
                        activeComicChapter = composed
                        comicChapters = withContext(Dispatchers.IO) { store.listChapterSummaries(pid) }
                        comicStatusMessage = ""
                        Toast.makeText(context, "第 $chapterNumber 话漫画生成完成（${composed.panels.size} 格）", Toast.LENGTH_SHORT).show()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        comicStatusMessage = ""
                        Toast.makeText(context, "生成漫画失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                    } finally {
                        isComicBusy = false
                    }
                }
            }
        },
        onCreateComicRequest = { request ->
            val pipeline = comicGenerationPipeline
            val store = comicBookStore
            if (pipeline == null || store == null) {
                Toast.makeText(context, "漫画引擎未初始化", Toast.LENGTH_SHORT).show()
            } else if (!isComicBusy) {
                isComicBusy = true
                val pid = resolvedProjectId.ifBlank { "default_comic_project" }
                val targetChapters = request.chapterNumbers.ifEmpty { listOf(1) }
                val selectedChars = if (request.selectedCharacterNames.isNotEmpty()) {
                    characters.filter { it.name in request.selectedCharacterNames }
                } else {
                    characters
                }
                val portraitMap = selectedChars.mapNotNull { c ->
                    c.referenceImageUrl.trim().takeIf { it.isNotEmpty() }?.let { c.name to it }
                }.toMap()
                val sceneMap = scenes.mapNotNull { s ->
                    s.referenceImageUrl.trim().takeIf { it.isNotEmpty() }?.let { s.name to it }
                }.toMap()
                val appearanceAnchors = selectedChars.mapNotNull { c ->
                    val desc = listOf(c.appearancePrompt, c.wardrobePrompt).filter { it.isNotBlank() }.joinToString("，")
                    desc.takeIf { it.isNotBlank() }?.let { c.name to it }
                }.toMap()
                comicTaskJob?.cancel()
                comicTaskJob = scope.launch {
                    try {
                        val slot = modelSlotStore?.resolveProfileWithApiKey(AgentModelSlot.SCRIPT)
                            ?: modelSlotStore?.resolveProfileWithApiKey(AgentModelSlot.DIRECTOR)
                        val visionSlot = if (request.enableQualityGate) {
                            modelSlotStore?.resolveProfileWithApiKey(AgentModelSlot.VISION)
                        } else null
                        val qualityGate = if (request.enableQualityGate) ComicQualityGate() else null
                        for ((idx, chNum) in targetChapters.withIndex()) {
                            comicStatusMessage = if (targetChapters.size > 1) {
                                "批量生成第 $chNum 话 (${idx + 1}/${targetChapters.size})：编排分镜..."
                            } else {
                                "正在编排第 $chNum 章漫画分镜..."
                            }
                            val matchedEp = episodes.firstOrNull { it.episodeNumber == chNum }
                            val rawText = request.customText.trim().ifBlank {
                                matchedEp?.sourceNovelText?.takeIf { it.isNotBlank() }
                                    ?: matchedEp?.synopsis?.takeIf { it.isNotBlank() }
                                    ?: activeProject?.logline?.takeIf { it.isNotBlank() }
                                    ?: "第 $chNum 章剧情"
                            }
                            val chTitle = request.customTitle.trim().ifBlank {
                                matchedEp?.title?.ifBlank { "第 $chNum 话" } ?: "第 $chNum 话"
                            }
                            val chapterId = "comic_ch_${chNum}_${System.currentTimeMillis().toString(36)}"
                            val adaptedBase = withContext(Dispatchers.IO) {
                                pipeline.adaptChapter(
                                    projectId = pid,
                                    chapterId = chapterId,
                                    chapterTitle = chTitle,
                                    chapterText = rawText,
                                    artStyle = request.artStyle,
                                    format = request.format,
                                    characters = selectedChars,
                                    scenes = scenes,
                                    llmProfile = slot?.first,
                                    apiKey = slot?.second.orEmpty(),
                                    chapterNumber = chNum
                                )
                            }
                            val adapted = withContext(Dispatchers.IO) {
                                store.saveChapter(
                                    adaptedBase.copy(
                                        readingDirection = if (request.rightToLeft) ComicReadingDirection.RTL else ComicReadingDirection.LTR,
                                        updatedAtMs = System.currentTimeMillis()
                                    )
                                )
                            }
                            activeComicChapter = adapted
                            comicChapters = withContext(Dispatchers.IO) { store.listChapterSummaries(pid) }
                            comicStatusMessage = "第 $chNum 话已拆解 ${adapted.panels.size} 格，正在出图..."
                            val rendered = withContext(Dispatchers.IO) {
                                pipeline.renderChapterPanels(
                                    projectId = pid,
                                    chapterId = adapted.id,
                                    characterPortraitMap = portraitMap,
                                    sceneReferenceMap = sceneMap,
                                    characterAppearanceAnchors = appearanceAnchors,
                                    qualityGate = qualityGate,
                                    qualityLlmProfile = visionSlot?.first,
                                    qualityApiKey = visionSlot?.second.orEmpty(),
                                    autoHealFailedPanels = request.enableQualityGate,
                                    onProgress = { done, total, _ ->
                                        comicStatusMessage = "第 $chNum 话绘制分格 ($done/$total)..."
                                    }
                                )
                            }
                            activeComicChapter = rendered
                            comicStatusMessage = "正在合成第 $chNum 话页面..."
                            val composed = withContext(Dispatchers.IO) {
                                pipeline.composeAndExportChapter(
                                    projectId = pid,
                                    chapterId = rendered.id,
                                    exportPdf = false,
                                    exportCbz = false
                                )
                            }
                            activeComicChapter = composed
                            comicChapters = withContext(Dispatchers.IO) { store.listChapterSummaries(pid) }
                        }
                        comicStatusMessage = ""
                        Toast.makeText(context, "漫画生成完成（共 ${targetChapters.size} 话）", Toast.LENGTH_SHORT).show()
                    } catch (ce: CancellationException) {
                        comicStatusMessage = ""
                        Toast.makeText(context, "已取消漫画生成", Toast.LENGTH_SHORT).show()
                        throw ce
                    } catch (e: Exception) {
                        comicStatusMessage = ""
                        Toast.makeText(context, "漫画生成失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                    } finally {
                        isComicBusy = false
                    }
                }
            }
        },
        onSelectComicChapter = { chapterId ->
            reloadComicChapters(preferredChapterId = chapterId)
        },
        onUpdateComicPanelMetadata = { panelId, cameraAngle, characterNames, aspect ->
            val store = comicBookStore ?: return@AgentDirectorScreen
            val current = activeComicChapter ?: return@AgentDirectorScreen
            if (!isComicBusy) {
                scope.launch {
                    val updated = withContext(Dispatchers.IO) {
                        store.updatePanel(current.projectId, current.id, panelId) { p ->
                            p.copy(
                                cameraAngle = cameraAngle.trim().ifBlank { p.cameraAngle },
                                characterNames = characterNames,
                                aspect = aspect
                            )
                        }
                        store.invalidateRenderedPages(current.projectId, current.id)
                    }
                    if (updated != null) {
                        activeComicChapter = updated
                        Toast.makeText(context, "分格元数据已保存", Toast.LENGTH_SHORT).show()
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
                    scope.launch {
                        val updated = withContext(Dispatchers.IO) {
                            store.reorderPanels(current.projectId, current.id, ids)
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
                    scope.launch {
                        val updated = withContext(Dispatchers.IO) {
                            store.reorderPanels(current.projectId, current.id, ids)
                        }
                        if (updated != null) activeComicChapter = updated
                    }
                }
            }
        },
        onDeleteComicPanel = { panelId ->
            val store = comicBookStore ?: return@AgentDirectorScreen
            val current = activeComicChapter ?: return@AgentDirectorScreen
            if (!isComicBusy) {
                scope.launch {
                    val updated = withContext(Dispatchers.IO) {
                        store.deletePanel(current.projectId, current.id, panelId)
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
                scope.launch {
                    val updated = withContext(Dispatchers.IO) {
                        store.updatePageLayout(current.projectId, current.id, pageIndex, template)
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
            scope.launch {
                val updatedBookmarks = current.bookmarkedPageIndices.toMutableSet().apply {
                    if (!add(pageIndex)) remove(pageIndex)
                }.sorted()
                val updated = withContext(Dispatchers.IO) {
                    store.updateReadingProgress(current.projectId, current.id, pageIndex, updatedBookmarks)
                }
                if (updated != null) activeComicChapter = updated
            }
        },
        onRenameComicChapter = { newTitle ->
            val store = comicBookStore ?: return@AgentDirectorScreen
            val current = activeComicChapter ?: return@AgentDirectorScreen
            scope.launch {
                val updated = withContext(Dispatchers.IO) {
                    store.renameChapter(current.projectId, current.id, newTitle)
                }
                if (updated != null) {
                    activeComicChapter = updated
                    comicChapters = withContext(Dispatchers.IO) { store.listChapterSummaries(updated.projectId) }
                    Toast.makeText(context, "已重命名为《${updated.title}》", Toast.LENGTH_SHORT).show()
                }
            }
        },
        onDeleteComicChapter = { chapterId ->
            val store = comicBookStore ?: return@AgentDirectorScreen
            val pid = resolvedProjectId.ifBlank { "default_comic_project" }
            scope.launch {
                val deleted = withContext(Dispatchers.IO) { store.deleteChapter(pid, chapterId) }
                if (deleted) {
                    if (activeComicChapter?.id == chapterId) activeComicChapter = null
                    reloadComicChapters()
                    Toast.makeText(context, "已删除该漫画章节", Toast.LENGTH_SHORT).show()
                }
            }
        },
        onCancelComicBusy = {
            comicTaskJob?.cancel()
            comicTaskJob = null
            isComicBusy = false
            comicStatusMessage = ""
        },
        onShareComic = { chapterId, paths ->
            val files = paths.map { File(it) }.filter { ComicShareHelper.isSafeExportFile(it) }
            if (files.isEmpty()) {
                Toast.makeText(context, "暂无可分享的已导出漫画文件，请先导出长图或 PDF", Toast.LENGTH_SHORT).show()
            } else {
                val shareIntent = ComicShareHelper.buildShareIntent(
                    context = context,
                    files = files,
                    chooserTitle = "分享漫画（$chapterId）"
                )
                shareIntent.onSuccess { intent ->
                    runCatching { context.startActivity(intent) }
                        .onFailure { Toast.makeText(context, "未找到可用的分享应用", Toast.LENGTH_SHORT).show() }
                }.onFailure { err ->
                    Toast.makeText(context, "分享失败：${err.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                }
            }
        },
        onShareComicPanel = { panelId ->
            val store = comicBookStore ?: return@AgentDirectorScreen
            val current = activeComicChapter ?: return@AgentDirectorScreen
            val panel = current.panels.firstOrNull { it.id == panelId } ?: return@AgentDirectorScreen
            scope.launch {
                val renderedFile = withContext(Dispatchers.IO) {
                    runCatching {
                        val outFile = File(
                            store.exportsDir(current.projectId, current.id),
                            "share_${panel.id}_r${panel.revision}.png"
                        )
                        ComicPageRenderer().renderSinglePanelWithBubbles(
                            panel = panel,
                            artStyle = current.artStyle,
                            outputFile = outFile,
                            verticalText = current.readingDirection == ComicReadingDirection.RTL
                        )
                    }.getOrNull()
                }
                val targetFile = renderedFile?.takeIf { ComicShareHelper.isSafeExportFile(it) }
                    ?: File(panel.imagePath).takeIf { ComicShareHelper.isSafeExportFile(it) }
                if (targetFile == null) {
                    Toast.makeText(context, "该分格尚未出图，无法分享", Toast.LENGTH_SHORT).show()
                } else {
                    ComicShareHelper.buildShareIntent(
                        context = context,
                        files = listOf(targetFile),
                        chooserTitle = "分享漫画第 ${panel.panelIndex + 1} 格"
                    ).onSuccess { intent ->
                        runCatching { context.startActivity(intent) }
                            .onFailure { Toast.makeText(context, "未找到可用的分享应用", Toast.LENGTH_SHORT).show() }
                    }.onFailure { err ->
                        Toast.makeText(context, "分享失败：${err.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        },
        onConvertComicToMotion = { chapterId ->
            val store = comicBookStore ?: return@AgentDirectorScreen
            val pid = resolvedProjectId.ifBlank { "default_comic_project" }
            scope.launch {
                val chapter = withContext(Dispatchers.IO) {
                    store.loadChapter(pid, chapterId)
                } ?: activeComicChapter ?: return@launch
                val (_, motionShots) = ComicMotionBridge.buildMotionEpisodeAndShots(
                    chapter = chapter,
                    projectId = pid,
                    episodeNumber = chapter.chapterNumber
                )
                val matchedEpisode = episodes.firstOrNull { it.episodeNumber == chapter.chapterNumber }
                if (matchedEpisode != null && motionShots.isNotEmpty()) {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            repository.replaceEpisodeShotsAtomically(
                                episodeId = matchedEpisode.id,
                                targetShots = motionShots.map { it.copy(episodeId = matchedEpisode.id) }
                            )
                        }
                    }
                    if (result.isSuccess) {
                        Toast.makeText(
                            context,
                            "已将《${chapter.title}》${motionShots.size} 格漫画导入第 ${matchedEpisode.episodeNumber} 集影视分镜，可直接生成动态漫视频",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        Toast.makeText(context, "导入动态漫分镜失败：${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                    }
                } else {
                    agentCore.sendUserMessage(
                        "请将漫画《${chapter.title}》（chapter_id=${chapter.id}，共 ${chapter.panels.size} 格）转为动态漫视频分镜并生成视频。"
                    )
                    Toast.makeText(context, "已发送动态漫转换指令给总脑导演", Toast.LENGTH_SHORT).show()
                }
            }
        },
        onToggleComicFormat = { newFormat ->
            val store = comicBookStore ?: return@AgentDirectorScreen
            val current = activeComicChapter ?: return@AgentDirectorScreen
            if (!isComicBusy) {
                scope.launch {
                    val updated = withContext(Dispatchers.IO) {
                        val pages = ComicScriptAdapter.autoAssignPages(current.panels, newFormat)
                        store.saveChapter(current.copy(format = newFormat, pages = pages, updatedAtMs = System.currentTimeMillis()))
                    }
                    activeComicChapter = updated
                    comicChapters = withContext(Dispatchers.IO) { store.listChapterSummaries(updated.projectId) }
                }
            }
        },
        onUpdateComicPanelBubbles = { panelId, bubbles ->
            val store = comicBookStore ?: return@AgentDirectorScreen
            val current = activeComicChapter ?: return@AgentDirectorScreen
            if (!isComicBusy) {
                scope.launch {
                    val updated = withContext(Dispatchers.IO) {
                        store.updatePanelBubbles(current.projectId, current.id, panelId, bubbles)
                    }
                    if (updated != null) {
                        activeComicChapter = updated
                        Toast.makeText(context, "气泡已更新（0 费用本地生效）", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        },
        onRegenerateComicPanel = { panelId, promptOverride ->
            val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
            val current = activeComicChapter ?: return@AgentDirectorScreen
            if (!isComicBusy) {
                isComicBusy = true
                comicStatusMessage = "正在重绘单格..."
                val portraitMap = characters.mapNotNull { c ->
                    c.referenceImageUrl.trim().takeIf { it.isNotEmpty() }?.let { c.name to it }
                }.toMap()
                scope.launch {
                    try {
                        val updated = withContext(Dispatchers.IO) {
                            pipeline.regenerateSinglePanel(
                                projectId = current.projectId,
                                chapterId = current.id,
                                panelId = panelId,
                                promptOverride = promptOverride,
                                characterPortraitMap = portraitMap
                            )
                        }
                        activeComicChapter = updated
                        comicChapters = withContext(Dispatchers.IO) {
                            comicBookStore?.listChapterSummaries(updated.projectId) ?: comicChapters
                        }
                        comicStatusMessage = ""
                        Toast.makeText(context, "该分格已重绘完成", Toast.LENGTH_SHORT).show()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        comicStatusMessage = ""
                        Toast.makeText(context, "单格重绘失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                    } finally {
                        isComicBusy = false
                    }
                }
            }
        },
        onRenderMissingComicPanels = {
            val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
            val current = activeComicChapter ?: return@AgentDirectorScreen
            if (!isComicBusy) {
                isComicBusy = true
                comicStatusMessage = "正在补齐未完成分格并合成页面..."
                val portraitMap = characters.mapNotNull { c ->
                    c.referenceImageUrl.trim().takeIf { it.isNotEmpty() }?.let { c.name to it }
                }.toMap()
                scope.launch {
                    try {
                        val rendered = withContext(Dispatchers.IO) {
                            pipeline.renderChapterPanels(
                                projectId = current.projectId,
                                chapterId = current.id,
                                characterPortraitMap = portraitMap,
                                onProgress = { done, total, _ ->
                                    comicStatusMessage = "正在补绘分格 ($done/$total)..."
                                }
                            )
                        }
                        val composed = withContext(Dispatchers.IO) {
                            pipeline.composeAndExportChapter(
                                projectId = rendered.projectId,
                                chapterId = rendered.id,
                                exportPdf = false,
                                exportCbz = false
                            )
                        }
                        activeComicChapter = composed
                        comicChapters = withContext(Dispatchers.IO) {
                            comicBookStore?.listChapterSummaries(composed.projectId) ?: comicChapters
                        }
                        comicStatusMessage = ""
                        Toast.makeText(context, "漫画页面合成完成", Toast.LENGTH_SHORT).show()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        comicStatusMessage = ""
                        Toast.makeText(context, "合成失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                    } finally {
                        isComicBusy = false
                    }
                }
            }
        },
        onExportComic = { requestedChapterId, exportPdf, exportCbz ->
            val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
            val store = comicBookStore
            val pid = resolvedProjectId.ifBlank { "default_comic_project" }
            if (!isComicBusy) {
                isComicBusy = true
                comicStatusMessage = when {
                    exportPdf -> "正在导出高清 PDF 漫画书..."
                    exportCbz -> "正在打包 CBZ 漫画档案..."
                    else -> "正在合成高清漫画长图..."
                }
                scope.launch {
                    try {
                        val target = withContext(Dispatchers.IO) {
                            if (!requestedChapterId.isNullOrBlank() && store != null) {
                                store.loadChapter(pid, requestedChapterId)
                            } else {
                                activeComicChapter
                            }
                        } ?: throw IllegalStateException("未找到待导出的漫画章节")
                        val exported = withContext(Dispatchers.IO) {
                            pipeline.composeAndExportChapter(
                                projectId = target.projectId,
                                chapterId = target.id,
                                exportPdf = exportPdf,
                                exportCbz = exportCbz
                            )
                        }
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
                                    if (saved.isSuccess) "PDF 已保存到下载目录 Download/HuangguoComic" else "PDF 已导出到应用内目录"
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
                                    if (saved.isSuccess) "CBZ 已保存到下载目录 Download/HuangguoComic" else "CBZ 漫画包已导出到应用内目录"
                                }
                                else -> {
                                    val imagePaths = exported.exportedStripPaths
                                        .ifEmpty { exported.pages.map { it.renderedPagePath }.filter { it.isNotBlank() } }
                                    var savedCount = 0
                                    imagePaths.forEachIndexed { idx, path ->
                                        val imgFile = File(path)
                                        if (ComicShareHelper.isSafeExportFile(imgFile)) {
                                            val displayName = ComicShareHelper.buildComicExportFileName(
                                                projectTitle = projectTitle,
                                                chapterNumber = exported.chapterNumber,
                                                suffix = String.format(java.util.Locale.ROOT, "P%02d", idx + 1),
                                                extension = "png"
                                            )
                                            if (ComicShareHelper.saveImageToGallery(context, imgFile, displayName = displayName).isSuccess) {
                                                savedCount++
                                            }
                                        }
                                    }
                                    if (savedCount > 0) {
                                        "已保存 $savedCount 张高清漫画图到系统相册 Pictures/HuangguoComic"
                                    } else {
                                        "已合成 ${imagePaths.size} 张高清漫画图"
                                    }
                                }
                            }
                        }
                        activeComicChapter = exported
                        comicChapters = withContext(Dispatchers.IO) {
                            store?.listChapterSummaries(exported.projectId) ?: comicChapters
                        }
                        comicStatusMessage = ""
                        Toast.makeText(context, deliveryMsg, Toast.LENGTH_LONG).show()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        comicStatusMessage = ""
                        Toast.makeText(context, "导出失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                    } finally {
                        isComicBusy = false
                    }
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
