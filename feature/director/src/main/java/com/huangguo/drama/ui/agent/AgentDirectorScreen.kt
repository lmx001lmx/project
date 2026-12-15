package com.huangguo.drama.ui.agent

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.AgentMessageRole
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentSessionState
import com.huangguo.drama.agent.AgentSessionSummary
import com.huangguo.drama.agent.AgentToolInvocation
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicIncompleteBatch
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.comic.ComicBibleSheet
import com.huangguo.drama.ui.comic.ComicCreationDialog
import com.huangguo.drama.ui.comic.ComicCreationRequest
import com.huangguo.drama.ui.comic.ComicLibraryData
import com.huangguo.drama.ui.comic.ComicReaderScreen
import com.huangguo.drama.ui.comic.ComicStudioCallbacks
import com.huangguo.drama.ui.comic.ComicThumbnail
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale
import kotlinx.coroutines.launch

private enum class AgentSubPage {
    NONE,
    SETTINGS_HUB,
    SKILLS,
    COMIC_READER
}

@Composable
fun AgentDirectorScreen(
    sessionState: AgentSessionState,
    projects: List<DramaProject>,
    activeProject: DramaProject?,
    episodes: List<Episode>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    registryState: AgentModelRegistryState,
    onSendMessage: (text: String, onQueued: () -> Unit) -> Unit,
    onImportNovelFile: () -> Unit,
    submittingApproval: Boolean,
    onRespondApproval: (requestId: String, approved: Boolean, feedback: String) -> Unit,
    onPauseRun: () -> Unit,
    onSelectProject: (String) -> Unit,
    onCreateNewNovelChat: () -> Unit,
    onOpenModelSettings: () -> Unit,
    onOpenLegacyStudio: (() -> Unit)? = null,
    onPlayVideo: (String) -> Unit,
    onExportVideo: (String) -> Unit,
    onMergeLongFilm: () -> Unit,
    bottomNavigation: @Composable () -> Unit,
    onUpdateApprovalPolicy: (AgentApprovalPolicy) -> Unit,
    modifier: Modifier = Modifier,
    configuredKeyAliases: Set<String> = emptySet(),
    isImportingNovel: Boolean = false,
    validExports: List<Episode>,
    verifyExport: suspend (Episode) -> Boolean,
    historyRevision: Long,
    searchSessions: suspend (String) -> List<AgentSessionSummary>,
    onLoadSession: (String) -> Unit,
    onDeleteSessions: (List<String>) -> Unit,
    onNewProjectSession: () -> Unit,
    onOpenQueue: (() -> Unit)? = null,
    skills: List<AgentSkillUiItem> = emptyList(),
    onSaveSkill: (AgentSkillUiItem) -> Unit = {},
    onToggleSkillEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onDeleteSkill: (String) -> Unit = {},
    onResetBuiltInSkill: (String) -> Unit = {},
    onCompactContext: (() -> Unit)? = null,
    comicChapters: List<ComicChapterSummary> = emptyList(),
    activeComicChapter: ComicChapter? = null,
    isComicBusy: Boolean = false,
    comicStatusMessage: String = "",
    onCreateComicChapter: (chapterNumber: Int, format: ComicFormat, artStyle: ComicArtStyle) -> Unit = { _, _, _ -> },
    onCreateComicRequest: (suspend (ComicCreationRequest) -> Unit)? = null,
    onSelectComicChapter: (String) -> Unit = {},
    onToggleComicFormat: (ComicFormat) -> Unit = {},
    onSaveComicPanel: suspend (ComicPanel, ComicPanel) -> Result<Unit>,
    onComicReadingProgress: (String, Int) -> Unit = { _, _ -> },
    onMoveComicPanelUp: (panelId: String) -> Unit = {},
    onMoveComicPanelDown: (panelId: String) -> Unit = {},
    onDeleteComicPanel: (ComicChapter, String) -> Unit = { _, _ -> },
    onChangeComicPageLayout: (pageIndex: Int, template: ComicPageLayoutTemplate) -> Unit = { _, _ -> },
    onToggleComicBookmark: (pageIndex: Int) -> Unit = {},
    onRenameComicChapter: (newTitle: String) -> Unit = {},
    onDeleteComicChapter: (ComicChapter) -> Unit = {},
    onCancelComicBusy: () -> Unit = {},
    onShareComic: (chapterId: String, paths: List<String>) -> Unit = { _, _ -> },
    onShareComicPanel: (panelId: String) -> Unit = {},
    onConvertComicToMotion: (chapterId: String) -> Unit = {},
    onRegenerateComicPanel: (panelId: String, promptOverride: String?) -> Unit = { _, _ -> },
    onRenderMissingComicPanels: () -> Unit = {},
    onExportComic: (chapterId: String?, exportPdf: Boolean, exportCbz: Boolean) -> Unit = { _, _, _ -> },
    onComicPublicationSettings: (ComicChapter, String, Boolean) -> Unit = { _, _, _ -> },
    onInsertComicPanel: (ComicChapter, ComicPanel, Int) -> Unit = { _, _, _ -> },
    onRestoreComicPanelImage: (ComicChapter, String, String) -> Unit = { _, _, _ -> },
    onExportComicOmnibus: (List<String>, String, Boolean, Boolean, Boolean) -> Unit = { _, _, _, _, _ -> },
    onReplaceComicPanelImage: ((panelId: String) -> Unit)? = null,
    onToggleComicReadingDirection: (ComicReadingDirection) -> Unit = {},
    onInspectComicQuality: (autoHeal: Boolean, panelId: String?) -> Unit = { _, _ -> },
    incompleteComicBatches: List<ComicIncompleteBatch> = emptyList(),
    onResumeIncompleteComicBatch: ((ComicIncompleteBatch, Boolean) -> Unit)? = null,
    onDiscardIncompleteComicBatch: ((ComicIncompleteBatch) -> Unit)? = null,
    comicStudioCallbacks: ComicStudioCallbacks = ComicStudioCallbacks(),
    onUpdatePolicyAndRespondApproval: (
        newPolicy: AgentApprovalPolicy,
        approvalId: String,
        approved: Boolean,
        feedback: String
    ) -> Unit
) {
    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    var showBibleSheet by rememberSaveable { mutableStateOf(false) }
    var showPipelineSheet by rememberSaveable { mutableStateOf(false) }
    var inspectedToolInvocation by remember { mutableStateOf<AgentToolInvocation?>(null) }
    var activeSubPage by rememberSaveable(sessionState.projectId, sessionState.sessionId) { mutableStateOf(AgentSubPage.NONE) }
    val focusManager = LocalFocusManager.current
    val drafts = rememberSaveable(saver = DirectorDrafts.saver) { DirectorDrafts() }
    val draftKey = sessionState.projectId to sessionState.sessionId
    val composerText = drafts[draftKey]
    var showPlusMenuDialog by remember { mutableStateOf(false) }
    var showComicCreationDialog by remember(sessionState.projectId, sessionState.sessionId) { mutableStateOf(false) }
    var showComicBibleFromDirector by remember(sessionState.projectId, sessionState.sessionId) { mutableStateOf(false) }
    var initialComicTarget by remember(sessionState.projectId, sessionState.sessionId) { mutableStateOf<ComicThumbnail?>(null) }

    val openModelSettings: () -> Unit = {
        focusManager.clearFocus()
        activeSubPage = AgentSubPage.NONE
        onOpenModelSettings()
    }
    val openSettingsHub: () -> Unit = {
        focusManager.clearFocus()
        activeSubPage = AgentSubPage.SETTINGS_HUB
    }

    val readySlotCount = remember(registryState, configuredKeyAliases) {
        AgentModelSlot.entries.count { slot ->
            val profile = registryState.profileFor(slot)
            profile != null && profile.credentialsReady(configuredKeyAliases)
        }
    }
    val isDirectorReady = remember(registryState, configuredKeyAliases) {
        val directorProfile = registryState.profileFor(AgentModelSlot.DIRECTOR)
        directorProfile != null &&
            directorProfile.credentialsReady(configuredKeyAliases)
    }

    val modelBannerSummary = remember(registryState, configuredKeyAliases) {
        fun slotShort(slot: AgentModelSlot): String {
            val profile = registryState.profileFor(slot) ?: return "未配置"
            val ready = profile.credentialsReady(configuredKeyAliases)
            val label = profile.name.ifBlank { profile.modelName }.ifBlank { "未配置" }
            val thinkingTag = if (slot == AgentModelSlot.DIRECTOR && profile.thinkingEnabled && profile.supportsThinkingConfig) {
                "[思考·${profile.thinkingEffort.shortLabel}]"
            } else {
                ""
            }
            return if (ready) "$label$thinkingTag" else "$label(缺密钥)"
        }
        "总导演 ${slotShort(AgentModelSlot.DIRECTOR)} · 视频 ${slotShort(AgentModelSlot.VIDEO)} · 绘图 ${slotShort(AgentModelSlot.IMAGE)} ▸"
    }

    val completedEpisodes = validExports.filter { it.projectId == activeProject?.id }
    val latestExport = completedEpisodes.maxByOrNull { it.exportedAt }
    fun deliver(episode: Episode, action: (String) -> Unit) {
        scope.launch {
            if (runCatchingCancellable { verifyExport(episode) }.getOrDefault(false)) {
                action(episode.exportedVideoPath)
            } else Toast.makeText(context, "成片已失效，请重新合成", Toast.LENGTH_SHORT).show()
        }
    }

    val approvalShortLabel = remember(sessionState.approvalPolicy) {
        val p = sessionState.approvalPolicy
        when {
            !p.pauseAfterCharacterPortraits && !p.pauseOnBudgetLimit && !p.pauseAfterChapterStoryboard -> "审批:关"
            !p.pauseAfterCharacterPortraits && !p.pauseAfterChapterStoryboard -> "审批:仅预算"
            else -> "审批:开"
        }
    }

    val closeSubPage: () -> Unit = {
        focusManager.clearFocus()
        activeSubPage = when (activeSubPage) {
            AgentSubPage.SKILLS -> AgentSubPage.SETTINGS_HUB
            AgentSubPage.COMIC_READER -> AgentSubPage.NONE
            AgentSubPage.SETTINGS_HUB -> AgentSubPage.NONE
            AgentSubPage.NONE -> AgentSubPage.NONE
        }
    }
    BackHandler(enabled = activeSubPage != AgentSubPage.NONE, onBack = closeSubPage)
    BackHandler(enabled = activeSubPage == AgentSubPage.NONE && drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    // 始终保持 ModalNavigationDrawer 与聊天列表状态存活，二级页面作为覆盖层挂载，彻底避免返回后丢失滚动位置
    Box(modifier = modifier.fillMaxSize()) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            modifier = Modifier.fillMaxSize(),
            drawerContent = {
                AgentBookshelfDrawerContent(
                    projects = projects,
                    activeProjectId = activeProject?.id ?: sessionState.projectId.ifBlank { null },
                    episodes = episodes,
                    validExports = completedEpisodes,
                    onSelectProject = onSelectProject,
                    onCreateNewNovelChat = onCreateNewNovelChat,
                    onPlayVideo = onPlayVideo,
                    onMergeLongFilm = onMergeLongFilm,
                    onOpenLegacyStudio = onOpenLegacyStudio,
                    onCloseDrawer = { scope.launch { drawerState.close() } },
                    visible = drawerState.isOpen,
                    activeSessionId = sessionState.sessionId,
                    historyRevision = historyRevision + sessionState.updatedAtMs,
                    searchSessions = searchSessions,
                    onLoadSession = onLoadSession,
                    onDeleteSessions = onDeleteSessions,
                    onNewProjectSession = onNewProjectSession,
                    onOpenModelSettings = openModelSettings,
                    onOpenQueue = onOpenQueue
                )
            }
        ) {
            Scaffold(
                containerColor = HuangguoColors.ObsidianBg,
                topBar = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(HuangguoColors.ObsidianBg)
                            .statusBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // 1. 顶部书卷标题栏（对齐 NativeChatActivity）
                        AgentDirectorTopBar(
                            title = activeProject?.title?.ifBlank { sessionState.projectTitle }
                                ?: sessionState.projectTitle.ifBlank { "新对话" },
                            onOpenDrawer = { scope.launch { drawerState.open() } },
                            onOpenBible = { showBibleSheet = true },
                            onOpenSettings = openSettingsHub
                        )

                        // 2. 模型状态胶囊 Banner（点击直达模型与密钥）
                        Text(
                            text = modelBannerSummary,
                            color = if (isDirectorReady) HuangguoColors.TextMuted else HuangguoColors.WarningInk,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (isDirectorReady) HuangguoColors.SandContainer else HuangguoColors.WarningSoftBg
                                )
                                .clickable(onClick = openModelSettings)
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        )

                        // 3. 轻量横向工具条（新对话 / 审批开关 / 队列 / 进度 / 长片）
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            WarmPaperSandChip(label = "新对话") {
                                onCreateNewNovelChat()
                                Toast.makeText(context, "已新建对话", Toast.LENGTH_SHORT).show()
                            }
                            val anyApprovalGate = sessionState.approvalPolicy.pauseAfterCharacterPortraits ||
                                sessionState.approvalPolicy.pauseOnBudgetLimit ||
                                sessionState.approvalPolicy.pauseAfterChapterStoryboard
                            WarmPaperSandChip(
                                label = approvalShortLabel,
                                accentText = anyApprovalGate
                            ) {
                                val cur = sessionState.approvalPolicy
                                val next = when {
                                    !cur.pauseAfterCharacterPortraits && !cur.pauseOnBudgetLimit && !cur.pauseAfterChapterStoryboard -> cur.copy(
                                        pauseAfterCharacterPortraits = true,
                                        pauseOnBudgetLimit = true,
                                        pauseAfterChapterStoryboard = false
                                    )
                                    cur.pauseAfterCharacterPortraits || cur.pauseAfterChapterStoryboard -> cur.copy(
                                        pauseAfterCharacterPortraits = false,
                                        pauseOnBudgetLimit = true,
                                        pauseAfterChapterStoryboard = false
                                    )
                                    else -> cur.copy(
                                        pauseAfterCharacterPortraits = false,
                                        pauseOnBudgetLimit = false,
                                        pauseAfterChapterStoryboard = false
                                    )
                                }
                                onUpdateApprovalPolicy(next)
                            }
                            WarmPaperSandChip(
                                label = if (comicChapters.isNotEmpty()) "漫画(${comicChapters.size})" else "漫画",
                                accentText = isComicBusy
                            ) {
                                if (activeComicChapter != null) {
                                    activeSubPage = AgentSubPage.COMIC_READER
                                } else {
                                    showComicCreationDialog = true
                                }
                            }
                            WarmPaperSandChip(label = "技能") {
                                activeSubPage = AgentSubPage.SKILLS
                            }
                            WarmPaperSandChip(
                                label = if (episodes.isNotEmpty()) {
                                    "监控(${completedEpisodes.size}/${episodes.size})"
                                } else {
                                    "监控"
                                }
                            ) {
                                showPipelineSheet = true
                            }
                            if (onCompactContext != null && sessionState.messages.size >= 4) {
                                WarmPaperSandChip(label = "压缩") { onCompactContext() }
                            }
                            if (sessionState.spentCny > 0.0) {
                                WarmPaperSandChip(
                                    label = "已用 ¥${String.format(Locale.US, "%.1f", sessionState.spentCny)}"
                                ) {
                                    openSettingsHub()
                                }
                            }
                            if (completedEpisodes.isNotEmpty()) {
                                WarmPaperSandChip(label = "合并长片", accentText = true) {
                                    onMergeLongFilm()
                                }
                            }
                        }

                        // 4. 暖纸实时任务进度卡（仅在运行或导入时展示）
                        if (sessionState.isRunning || isImportingNovel) {
                            WarmPaperLiveRunCard(
                                title = if (isImportingNovel) {
                                    "正在解析并导入小说文件…"
                                } else {
                                    sessionState.activeStatusText.ifBlank { "总导演正在调度执行…" }
                                },
                                badge = if (isImportingNovel) "导入中" else "执行中",
                                canStop = sessionState.isRunning && !isImportingNovel,
                                onStop = onPauseRun,
                                onClick = { showPipelineSheet = true }
                            )
                        }

                        // 5. 成品快捷播放 / 导出栏（有成片时自动浮现，对齐 NativeChatActivity 导出栏）
                        if (latestExport != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(HuangguoColors.MangoGold)
                                        .clickable { deliver(latestExport, onPlayVideo) }
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "播放最新成片",
                                        color = Color.White,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(HuangguoColors.SurfaceCard)
                                        .border(1.dp, HuangguoColors.MangoGold, RoundedCornerShape(999.dp))
                                        .clickable { deliver(latestExport, onExportVideo) }
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "导出/分享成片",
                                        color = HuangguoColors.MangoGold,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                },
                bottomBar = {
                    Column {
                        AgentComposerBar(
                            text = composerText,
                            onTextChange = { drafts[draftKey] = it },
                            isRunning = sessionState.isRunning,
                            isImportingNovel = isImportingNovel,
                            hasProject = activeProject != null,
                            hasCompletedEpisodes = completedEpisodes.isNotEmpty(),
                            onOpenPlusMenu = { showPlusMenuDialog = true },
                            onImportNovelFile = onImportNovelFile,
                            onQuickPrompt = { prompt ->
                                if (sessionState.isRunning) {
                                    Toast.makeText(context, "当前正在执行，请稍候", Toast.LENGTH_SHORT).show()
                                } else if (!isDirectorReady) {
                                    Toast.makeText(context, "请先配置总导演 API Key", Toast.LENGTH_SHORT).show()
                                    openModelSettings()
                                } else {
                                    onSendMessage(prompt) {}
                                }
                            },
                            onSend = {
                                val trimmed = drafts[draftKey].trim()
                                if (trimmed.isNotEmpty()) {
                                    onSendMessage(trimmed) {
                                        if (drafts[draftKey].trim() == trimmed) drafts[draftKey] = ""
                                    }
                                }
                            },
                            onPauseRun = onPauseRun
                        )
                        if (WindowInsets.ime.getBottom(LocalDensity.current) == 0) bottomNavigation()
                    }
                }
            ) { innerPadding ->
                val pendingApproval = sessionState.pendingApproval
                if (sessionState.messages.isEmpty() && pendingApproval == null) {
                    AgentEmptyWelcomeHero(
                        readySlotCount = readySlotCount,
                        isDirectorReady = isDirectorReady,
                        onImportNovelFile = onImportNovelFile,
                        onQuickPrompt = { text -> onSendMessage(text) {} },
                        onOpenModelSettings = openModelSettings,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    )
                } else {
                    val listState = rememberLazyListState()
                    val totalItems = sessionState.messages.size + if (pendingApproval != null) 1 else 0
                    val showScrollToBottom by remember {
                        derivedStateOf { listState.canScrollForward }
                    }
                    LaunchedEffect(totalItems, pendingApproval?.id) {
                        if (totalItems > 0) {
                            val layoutInfo = listState.layoutInfo
                            val lastVisibleIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                            val isNearBottom = layoutInfo.totalItemsCount <= 1 ||
                                lastVisibleIndex >= layoutInfo.totalItemsCount - 3
                            if (isNearBottom) {
                                listState.animateScrollToItem(totalItems - 1)
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(sessionState.messages, key = { it.id }) { message ->
                                when (message.role) {
                                    AgentMessageRole.USER -> {
                                        UserMessageBubble(message = message)
                                    }

                                    AgentMessageRole.SYSTEM -> {
                                        SystemNoticePill(content = message.content)
                                    }

                                    AgentMessageRole.ASSISTANT -> {
                                        DirectorMessageCard(
                                            message = message,
                                            onPlayVideo = onPlayVideo,
                                            onExportVideo = onExportVideo,
                                            onInspectTool = { inspectedToolInvocation = it },
                                            liveChapters = comicChapters,
                                            onOpenComicReader = { chapterId ->
                                                if (isComicBusy) {
                                                    Toast.makeText(context, "请等待当前漫画任务结束后切换话次", Toast.LENGTH_SHORT).show()
                                                    return@DirectorMessageCard
                                                }
                                                initialComicTarget = null
                                                onSelectComicChapter(chapterId)
                                                activeSubPage = AgentSubPage.COMIC_READER
                                            },
                                            onOpenComicPanel = { target ->
                                                if (isComicBusy) {
                                                    Toast.makeText(context, "请等待当前漫画任务结束后切换话次", Toast.LENGTH_SHORT).show()
                                                    return@DirectorMessageCard
                                                }
                                                initialComicTarget = target
                                                onSelectComicChapter(target.chapterId)
                                                activeSubPage = AgentSubPage.COMIC_READER
                                            },
                                            onExportComicPdf = { chapterId ->
                                                onExportComic(chapterId, true, false)
                                            },
                                            onShareComic = onShareComic,
                                            onConvertComicToMotion = onConvertComicToMotion
                                        )
                                    }
                                }
                            }

                            if (pendingApproval != null) {
                                item(key = "pending_approval_${pendingApproval.id}") {
                                    AgentApprovalCard(
                                        approval = pendingApproval,
                                        sessionState = sessionState,
                                        isSubmittingApproval = submittingApproval,
                                        onRespondApproval = onRespondApproval,
                                        onUpdatePolicyAndRespondApproval = onUpdatePolicyAndRespondApproval
                                    )
                                }
                            }
                        }

                        // 悬浮一键回底圆形按钮（对齐 NativeChatActivity scrollBottomBtn）
                        if (showScrollToBottom && totalItems > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 12.dp, bottom = 12.dp)
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.BorderSubtle, CircleShape)
                                    .clickable {
                                        scope.launch {
                                            listState.animateScrollToItem((totalItems - 1).coerceAtLeast(0))
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "↓",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        // 覆盖层：统一设置总控页（TaskSettingsActivity 架构）
        if (activeSubPage == AgentSubPage.SETTINGS_HUB) {
            AgentSettingsHubScreen(
                registryState = registryState,
                configuredKeyAliases = configuredKeyAliases,
                approvalPolicy = sessionState.approvalPolicy,
                spentCny = sessionState.spentCny,
                projectCount = projects.size,
                onBack = closeSubPage,
                onOpenModelSettings = openModelSettings,
                onUpdateApprovalPolicy = onUpdateApprovalPolicy,
                onOpenSkills = { activeSubPage = AgentSubPage.SKILLS },
                enabledSkillCount = skills.count { it.enabled },
                totalSkillCount = skills.size,
                onOpenQueue = onOpenQueue?.let { openQ ->
                    {
                        activeSubPage = AgentSubPage.NONE
                        openQ()
                    }
                },
                onOpenLegacyStudio = onOpenLegacyStudio?.let { openS ->
                    {
                        activeSubPage = AgentSubPage.NONE
                        openS()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // 覆盖层：暖纸技能管理页（AgentSkillsScreen）
        if (activeSubPage == AgentSubPage.SKILLS) {
            AgentSkillsScreen(
                skills = skills,
                onBack = closeSubPage,
                onSaveSkill = onSaveSkill,
                onToggleEnabled = onToggleSkillEnabled,
                onDeleteSkill = onDeleteSkill,
                onResetBuiltIn = onResetBuiltInSkill,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 覆盖层：暖纸漫画阅读器与单格气泡编辑器（ComicReaderScreen）
        if (activeSubPage == AgentSubPage.COMIC_READER) {
            if (activeComicChapter != null) {
                ComicReaderScreen(
                    chapter = activeComicChapter,
                    chapters = comicChapters,
                    isBusy = isComicBusy,
                    statusMessage = comicStatusMessage,
                    onBack = {
                        initialComicTarget = null
                        closeSubPage()
                    },
                    onSelectChapter = { cid ->
                        initialComicTarget = null
                        onSelectComicChapter(cid)
                    },
                    onToggleFormat = onToggleComicFormat,
                    onSavePanel = onSaveComicPanel,
                    onReadingProgress = onComicReadingProgress,
                    onRegeneratePanel = onRegenerateComicPanel,
                    onRenderMissingPanels = onRenderMissingComicPanels,
                    onExportStrips = { onExportComic(activeComicChapter.id, false, false) },
                    onExportPdf = { onExportComic(activeComicChapter.id, true, false) },
                    onExportCbz = { onExportComic(activeComicChapter.id, false, true) },
                    isRightToLeft = activeComicChapter.readingDirection == ComicReadingDirection.RTL,
                    bookmarkedPages = activeComicChapter.bookmarkedPageIndices.toSet(),
                    initialPanelIndex = initialComicTarget?.resolvePanelIndex(activeComicChapter),
                    onToggleBookmark = onToggleComicBookmark,
                    onCreateNewChapter = { showComicCreationDialog = true },
                    onRenameChapter = onRenameComicChapter,
                    onDeleteChapter = { onDeleteComicChapter(activeComicChapter) },
                    onShareChapter = { onShareComic(activeComicChapter.id, activeComicChapter.exportPaths()) },
                    onConvertToMotionComic = { onConvertComicToMotion(activeComicChapter.id) },
                    onCancelBusy = onCancelComicBusy,
                    onChangePageLayout = onChangeComicPageLayout,
                    onMovePanelUp = onMoveComicPanelUp,
                    onMovePanelDown = onMoveComicPanelDown,
                    onDeletePanel = { onDeleteComicPanel(activeComicChapter, it) },
                    onSharePanel = onShareComicPanel,
                    onPublicationSettings = onComicPublicationSettings,
                    onInsertPanel = onInsertComicPanel,
                    onRestorePanelImage = onRestoreComicPanelImage,
                    onExportOmnibus = onExportComicOmnibus,
                    onReplacePanelImage = onReplaceComicPanelImage,
                    onToggleReadingDirection = onToggleComicReadingDirection,
                    onInspectChapterQuality = onInspectComicQuality,
                    studioCallbacks = comicStudioCallbacks,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(HuangguoColors.ObsidianBg)
                        .statusBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "← 返回",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(999.dp))
                                .clickable(onClick = closeSubPage)
                                .padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (isComicBusy) {
                                CircularProgressIndicator(
                                    color = HuangguoColors.MangoGold,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                            Text(
                                text = comicStatusMessage.ifBlank { "当前项目暂无漫画章节" },
                                color = HuangguoColors.TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center
                            )
                            if (isComicBusy) {
                                TextButton(onClick = onCancelComicBusy) { Text("取消漫画任务") }
                            } else {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (incompleteComicBatches.isNotEmpty() && onResumeIncompleteComicBatch != null) {
                                        val latestBatch = incompleteComicBatches.first()
                                        OutlinedButton(
                                            onClick = { onResumeIncompleteComicBatch(latestBatch, false) },
                                            shape = RoundedCornerShape(12.dp),
                                            border = BorderStroke(1.dp, HuangguoColors.MangoGold)
                                        ) {
                                            Text(
                                                text = "继续未完成任务 (${latestBatch.completedChapters}/${latestBatch.totalChapters} 话)",
                                                color = HuangguoColors.MangoGold,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Button(
                                        onClick = { showComicCreationDialog = true },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = HuangguoColors.MangoGold,
                                            contentColor = Color.White
                                        ),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Text("新建漫画章节")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showComicCreationDialog) key(sessionState.sessionId, sessionState.projectId, activeProject?.id) {
        val availableNumbers = remember(episodes, sessionState.projectId) {
            episodes.filter { it.projectId == sessionState.projectId && (it.sourceNovelText.isNotBlank() || it.synopsis.isNotBlank()) }
                .map { it.episodeNumber }.distinct().sorted()
        }
        ComicCreationDialog(
            projectTitle = activeProject?.title?.ifBlank { sessionState.projectTitle }
                ?: sessionState.projectTitle.ifBlank { "当前小说" },
            availableChapterNumbers = availableNumbers,
            availableCharacterNames = remember(characters, sessionState.projectId) {
                characters.filter { it.projectId == sessionState.projectId }.map { it.name }.filter { it.isNotBlank() }
            },
            incompleteBatches = incompleteComicBatches,
            loadTrash = comicStudioCallbacks.loadRecoverableDeleteBatches,
            onImportEditableBundle = comicStudioCallbacks.onImportEditableBundle,
            onBackupEditableBundle = comicStudioCallbacks.onBackupEditableBundle,
            onRestoreBatch = { id ->
                showComicCreationDialog = false
                comicStudioCallbacks.onRestoreDeletedChapters(id)
                activeSubPage = AgentSubPage.COMIC_READER
            },
            chapterTextPreviewProvider = comicStudioCallbacks.chapterTextProvider,
            estimatedImageCostPerPanelCny = comicStudioCallbacks.estimatedCostPerPanelCny,
            onOpenComicBible = { showComicBibleFromDirector = true },
            onResumeIncompleteBatch = onResumeIncompleteComicBatch?.let { resume ->
                { batch, background ->
                    showComicCreationDialog = false
                    resume(batch, background)
                    if (!background) activeSubPage = AgentSubPage.COMIC_READER
                }
            },
            onDiscardIncompleteBatch = onDiscardIncompleteComicBatch,
            onDismiss = { showComicCreationDialog = false },
            onConfirm = { chapterNumber, format, artStyle ->
                showComicCreationDialog = false
                onCreateComicChapter(chapterNumber, format, artStyle)
                activeSubPage = AgentSubPage.COMIC_READER
            },
            onConfirmRequest = if (onCreateComicRequest != null) {
                { request ->
                    onCreateComicRequest(request)
                    showComicCreationDialog = false
                    activeSubPage = AgentSubPage.COMIC_READER
                }
            } else {
                null
            }
        )
    }

    if (showComicBibleFromDirector) {
        ComicLibraryData(sessionState.projectId, onDismiss = { showComicBibleFromDirector = false },
            load = { checkNotNull(comicStudioCallbacks.loadComicBible()) { "无法读取角色和场景设定" } }) { bibleState ->
            ComicBibleSheet(
                initialState = bibleState,
                onDismiss = { showComicBibleFromDirector = false },
                onSave = comicStudioCallbacks.onSaveComicBible,
                onPickImageForTarget = comicStudioCallbacks.onPickAssetImage
            )
        }
    }

    if (showBibleSheet) {
        AgentNovelBibleSheet(
            activeProject = activeProject,
            characters = characters,
            scenes = scenes,
            episodes = episodes,
            onPlayVideo = onPlayVideo,
            onDismiss = { showBibleSheet = false }
        )
    }

    if (showPipelineSheet) {
        AgentPipelineStatusSheet(
            sessionState = sessionState,
            activeProject = activeProject,
            episodes = episodes,
            characters = characters,
            scenes = scenes,
            onDismiss = { showPipelineSheet = false },
            onPauseRun = onPauseRun,
            onOpenBible = {
                showPipelineSheet = false
                showBibleSheet = true
            },
            onOpenQueue = onOpenQueue?.let { openQ ->
                {
                    showPipelineSheet = false
                    openQ()
                }
            },
            onOpenLegacyStudio = onOpenLegacyStudio?.let { openS ->
                {
                    showPipelineSheet = false
                    openS()
                }
            },
            onTriggerQualityCheck = {
                showPipelineSheet = false
                if (!sessionState.isRunning) {
                    onSendMessage("请调用 preflight_check_production 和 inspect_episode_quality 对当前小说项目执行全面质检，并汇报缺失资产或直接定点重绘修复。") {}
                }
            }
        )
    }

    val detailTarget = inspectedToolInvocation
    if (detailTarget != null) {
        AgentToolDetailDialog(
            invocation = detailTarget,
            onDismiss = { inspectedToolInvocation = null },
            onCopyText = { textToCopy ->
                clipboardManager.setText(AnnotatedString(textToCopy))
                Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
            },
            onPlayVideo = { path ->
                inspectedToolInvocation = null
                onPlayVideo(path)
            }
        )
    }

    if (showPlusMenuDialog) {
        StudioBottomSheet(onDismiss = { showPlusMenuDialog = false }) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("快捷操作", color = HuangguoColors.TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                WarmPaperOptionItem(
                    title = "导入小说文件",
                    subtitle = "支持 TXT / EPUB / DOCX / MD，自动解析章节"
                ) {
                    showPlusMenuDialog = false
                    onImportNovelFile()
                }
                WarmPaperOptionItem(
                    title = "新建小说影视对话",
                    subtitle = "保留已有作品，开启新的长篇改编会话"
                ) {
                    showPlusMenuDialog = false
                    onCreateNewNovelChat()
                }
                WarmPaperOptionItem(
                    title = "生成小说漫画（条漫 / 页漫）",
                    subtitle = "将小说章节改编为多格漫画，支持矢量气泡编辑与 PDF / CBZ 导出"
                ) {
                    showPlusMenuDialog = false
                    showComicCreationDialog = true
                }
                WarmPaperOptionItem(
                    title = "模型与密钥",
                    subtitle = "配置总导演、绘图、视频与配音模型"
                ) {
                    showPlusMenuDialog = false
                    openModelSettings()
                }
                if (onOpenLegacyStudio != null) {
                    WarmPaperOptionItem(
                        title = "打开专业精细工作台",
                        subtitle = "进入时间轴、分镜微调与专业工程导出"
                    ) {
                        showPlusMenuDialog = false
                        onOpenLegacyStudio()
                    }
                }
                TextButton(onClick = { showPlusMenuDialog = false }, modifier = Modifier.align(Alignment.End)) { Text("关闭") }
            }
        }
    }
}
