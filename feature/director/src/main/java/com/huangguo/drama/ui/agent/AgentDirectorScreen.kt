package com.huangguo.drama.ui.agent

import com.huangguo.drama.agent.supportsSlot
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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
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
import com.huangguo.drama.agent.AgentChatMessage
import com.huangguo.drama.agent.AgentMessageRole
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentThinkingEffort
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentSessionState
import com.huangguo.drama.agent.AgentSessionSummary
import com.huangguo.drama.agent.ApprovalKind
import com.huangguo.drama.comic.ComicBookPlanner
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
import com.huangguo.drama.ui.comic.ComicCreationModels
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

private val ComicThumbnailStateSaver = Saver<MutableState<ComicThumbnail?>, List<String>>(
    save = { state ->
        state.value?.let {
            listOf(it.chapterId, it.path, it.panelId, it.panelIndex?.toString().orEmpty(), it.pageIndex?.toString().orEmpty(), it.kind)
        } ?: emptyList()
    },
    restore = { values ->
        mutableStateOf(if (values.isEmpty()) null else ComicThumbnail(
            chapterId = values[0], path = values[1], panelId = values[2],
            panelIndex = values[3].toIntOrNull(), pageIndex = values[4].toIntOrNull(), kind = values[5]
        ))
    }
)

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
    onDeleteProject: ((String) -> Unit)? = null,
    submittingApproval: Boolean,
    onRespondApproval: (requestId: String, approved: Boolean, feedback: String) -> Unit,
    onPauseRun: () -> Unit,
    onSelectProject: (String) -> Unit,
    onCreateNewNovelChat: () -> Unit,
    onOpenModelSettings: () -> Unit,
    onOpenWorkbenchEngines: (() -> Unit)? = null,
    onOpenProjectStudio: (() -> Unit)? = null,
    onOpenComicFile: (String) -> Unit,
    onShareComicFile: (String) -> Unit,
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
    onSaveSkill: suspend (AgentSkillUiItem) -> Result<Unit> = { Result.success(Unit) },
    onToggleSkillEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onDeleteSkill: (String) -> Unit = {},
    onResetBuiltInSkill: (String) -> Unit = {},
    onResetAllBuiltIns: (() -> Unit)? = null,
    onCompactContext: (() -> Unit)? = null,
    onThinkingChanged: ((Boolean, AgentThinkingEffort) -> Unit)? = null,
    comicChapters: List<ComicChapterSummary> = emptyList(),
    activeComicChapter: ComicChapter? = null,
    isComicBusy: Boolean = false,
    openComicExport: Boolean = false,
    openComicPanel: String? = null,
    openComicChapter: String? = null,
    onComicProjectOpened: () -> Unit = {},
    comicStatusMessage: String = "",
    onCreateComicRequest: suspend (ComicCreationRequest) -> Unit,
    onSelectComicChapter: (String) -> Unit = {},
    onToggleComicFormat: (ComicFormat) -> Unit = {},
    onSaveComicPanel: suspend (ComicPanel, ComicPanel) -> Result<Unit>,
    onComicReadingProgress: (String, Int, Int) -> Unit = { _, _, _ -> },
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
    onRegenerateComicPanel: (panelId: String, promptOverride: String?) -> Unit = { _, _ -> },
    onRenderMissingComicPanels: () -> Unit = {},
    onComposeComicPages: () -> Unit = {},
    onExportComic: (chapterId: String?, exportPdf: Boolean, exportCbz: Boolean) -> Unit = { _, _, _ -> },
    onComicPublicationSettings: (ComicChapter, String, Boolean) -> Unit = { _, _, _ -> },
    onInsertComicPanel: (ComicChapter, ComicPanel, Int) -> Unit = { _, _, _ -> },
    onRestoreComicPanelImage: (ComicChapter, String, String) -> Unit = { _, _, _ -> },
    onReplaceComicPanelImage: ((panelId: String) -> Unit)? = null,
    onToggleComicReadingDirection: (ComicReadingDirection) -> Unit = {},
    onInspectComicQuality: (autoHeal: Boolean, panelId: String?) -> Unit = { _, _ -> },
    incompleteComicBatches: List<ComicIncompleteBatch> = emptyList(),
    onResumeIncompleteComicBatch: ((ComicIncompleteBatch, Boolean) -> Unit)? = null,
    onDiscardIncompleteComicBatch: ((ComicIncompleteBatch) -> Unit)? = null,
    comicStudioCallbacks: ComicStudioCallbacks = ComicStudioCallbacks(),
    queuedMessageCount: Int = 0,
    onClearQueuedMessages: () -> Unit = {},
    streamingAssistantText: String = "",
) {
    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    var showThinkingControls by rememberSaveable { mutableStateOf(false) }
    var showBibleSheet by rememberSaveable { mutableStateOf(false) }
    var showPipelineSheet by rememberSaveable { mutableStateOf(false) }
    var inspectedToolInvocationId by rememberSaveable(sessionState.projectId, sessionState.sessionId) { mutableStateOf<String?>(null) }
    var activeSubPage by rememberSaveable(sessionState.projectId, sessionState.sessionId) { mutableStateOf(AgentSubPage.NONE) }
    var skillsOpenedFromHub by rememberSaveable(sessionState.projectId, sessionState.sessionId) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val drafts = rememberSaveable(saver = DirectorDrafts.saver) { DirectorDrafts() }
    val draftKey = sessionState.projectId to sessionState.sessionId
    val composerText = drafts[draftKey]
    var showPlusMenuDialog by rememberSaveable { mutableStateOf(false) }
    var showComicCreationDialog by rememberSaveable(sessionState.projectId, sessionState.sessionId) { mutableStateOf(false) }
    var showComicBibleFromDirector by rememberSaveable(sessionState.projectId, sessionState.sessionId) { mutableStateOf(false) }
    var showComicBibleInitialTab by rememberSaveable(sessionState.projectId, sessionState.sessionId) { mutableIntStateOf(0) }
    var initialComicTarget by rememberSaveable(sessionState.projectId, sessionState.sessionId, saver = ComicThumbnailStateSaver) { mutableStateOf<ComicThumbnail?>(null) }

    val openModelSettings: () -> Unit = {
        focusManager.clearFocus()
        activeSubPage = AgentSubPage.NONE
        onOpenModelSettings()
    }
    val openSettingsHub: () -> Unit = {
        focusManager.clearFocus()
        activeSubPage = AgentSubPage.SETTINGS_HUB
    }

    val readySlots = remember(registryState, configuredKeyAliases) {
        AgentModelSlot.entries.filter { slot ->
            val profile = registryState.profileFor(slot)
            profile != null && profile.supportsSlot(slot) && profile.credentialsReady(configuredKeyAliases)
        }.toSet()
    }
    val isDirectorReady = AgentModelSlot.DIRECTOR in readySlots
    val coreReadinessSlots = remember { AgentModelSlot.entries.filterNot { it == AgentModelSlot.IMAGE_FALLBACK } }
    val allSlotsReady = coreReadinessSlots.all { it in readySlots }
    val modelBannerSummary = remember(registryState, readySlots) {
        if (!allSlotsReady) {
            val labels = listOf(
                AgentModelSlot.DIRECTOR to "总导演", AgentModelSlot.IMAGE to "绘图",
                AgentModelSlot.VISION to "视觉质检", AgentModelSlot.SCRIPT to "编剧"
            )
            return@remember "点此配置 " + labels.filterNot { it.first in readySlots }.joinToString("、") { it.second }
        }
        fun slotShort(slot: AgentModelSlot): String {
            val profile = registryState.profileFor(slot) ?: return "未配置"
            val label = profile.name.ifBlank { profile.modelName }.ifBlank { "未配置" }
            val thinkingTag = if (slot == AgentModelSlot.DIRECTOR && profile.thinkingEnabled && profile.supportsThinkingConfig) {
                "[思考·${profile.thinkingEffort.shortLabel}]"
            } else {
                ""
            }
            return "$label$thinkingTag"
        }
        "总导演 ${slotShort(AgentModelSlot.DIRECTOR)} · 质检 ${slotShort(AgentModelSlot.VISION)} · 绘图 ${slotShort(AgentModelSlot.IMAGE)} ▸"
    }

    // 旧版费用确认（BUDGET_LIMIT）已退役：不再阻塞输入，用户直接发送新指令即可覆盖解除。
    val blockingApproval = sessionState.pendingApproval?.takeUnless { it.kind == ApprovalKind.BUDGET_LIMIT }
    val busy = sessionState.isRunning || isImportingNovel || isComicBusy || blockingApproval != null
    val inputEnabled = !isImportingNovel && !isComicBusy && blockingApproval == null
    fun stopTasks() {
        if (isComicBusy) onCancelComicBusy()
        if (sessionState.isRunning) onPauseRun()
    }
    fun sendPrompt(text: String, onQueued: () -> Unit = {}) {
        when {
            text.isBlank() -> return
            !inputEnabled -> Toast.makeText(context, "请先完成当前任务或确认待处理操作", Toast.LENGTH_SHORT).show()
            !isDirectorReady -> openModelSettings()
            else -> onSendMessage(text) {
                onQueued()
                if (sessionState.isRunning) {
                    Toast.makeText(context, "消息已加入队列", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val lastPrompt = remember(sessionState.messages) {
        val messages = sessionState.messages
        val index = messages.indexOfLast { it.role == AgentMessageRole.USER }
        messages.getOrNull(index)?.takeIf {
            it.content.isNotBlank() && messages.drop(index).none { m ->
                m.toolInvocations.isNotEmpty() || m.artifactPaths.isNotEmpty()
            }
        }
    }

    val completedEpisodes = validExports.filter { it.projectId == activeProject?.id }
    val latestExport = completedEpisodes.maxByOrNull { it.exportedAt }
    val availableComicChapterNumbers = remember(episodes, sessionState.projectId) {
        episodes.filter {
            it.projectId == sessionState.projectId && ComicBookPlanner.sourceText(it).isNotEmpty()
        }.map { it.episodeNumber }.distinct().sorted()
    }
    val activeComic = activeComicChapter?.takeIf { it.projectId == sessionState.projectId }
    val currentChapters = remember(comicChapters, sessionState.projectId) {
        comicChapters.filter { it.projectId == sessionState.projectId }
    }
    val panelProgress = if (currentChapters.isEmpty()) null else
        "${currentChapters.sumOf { it.readyPanelCount }}/${currentChapters.sumOf { it.panelCount }} 格"
    var openComicWorksHub by rememberSaveable(sessionState.projectId) { mutableStateOf(false) }
    val openOmnibus: (() -> Unit)? = if (busy || currentChapters.isEmpty()) null else ({
        openComicWorksHub = true
        if (activeComic == null) currentChapters.firstOrNull()?.id?.let(onSelectComicChapter)
        activeSubPage = AgentSubPage.COMIC_READER
    })
    val hasComicSourceText = activeProject != null && availableComicChapterNumbers.isNotEmpty()
    val comicWorkCount = maxOf(currentChapters.size, if (activeComic != null) 1 else 0)
    val hasComicWorks = comicWorkCount > 0
    val comicTargetSummary = remember(currentChapters) {
        currentChapters.minWithOrNull(compareBy<ComicChapterSummary>({ it.chapterNumber }, { it.updatedAtMs }))
    }
    val comicEntrySubtitle = when {
        activeComic != null -> {
            val label = activeComic.title.ifBlank { "第 ${activeComic.chapterNumber} 话" }
            "当前：$label · 继续阅读 / 出图 / 导出"
        }
        comicTargetSummary != null -> {
            val label = comicTargetSummary.title.ifBlank { "第 ${comicTargetSummary.chapterNumber} 话" }
            "点击打开：$label · 选章节 → 审分镜 → 出图 → 导出"
        }
        else -> "暂无作品 · 选章节 → 审分镜 → 出图 → 导出"
    }
    var delivering by remember { mutableStateOf(false) }
    fun deliver(episode: Episode, action: (String) -> Unit) {
        if (delivering) return
        delivering = true
        scope.launch {
            try {
                if (runCatchingCancellable { verifyExport(episode) }.getOrDefault(false)) {
                    action(episode.exportedComicPath)
                } else Toast.makeText(context, "漫画成品已失效，请重新导出", Toast.LENGTH_SHORT).show()
            } finally {
                delivering = false
            }
        }
    }

    val approvalShortLabel = remember(sessionState.approvalPolicy) {
        val p = sessionState.approvalPolicy
        when {
            p.pauseAfterCharacterPortraits && p.pauseAfterChapterStoryboard -> "定妆+分镜确认开"
            p.pauseAfterCharacterPortraits -> "定妆确认开"
            p.pauseAfterChapterStoryboard -> "分镜暂停开"
            else -> "审批确认关"
        }
    }

    val closeSubPage: () -> Unit = {
        focusManager.clearFocus()
        activeSubPage = when (activeSubPage) {
            AgentSubPage.SKILLS -> if (skillsOpenedFromHub) AgentSubPage.SETTINGS_HUB else AgentSubPage.NONE
            AgentSubPage.COMIC_READER -> AgentSubPage.NONE
            AgentSubPage.SETTINGS_HUB -> AgentSubPage.NONE
            AgentSubPage.NONE -> AgentSubPage.NONE
        }
    }
    val openComicEntry: () -> Unit = {
        focusManager.clearFocus()
        when {
            activeComic != null -> {
                initialComicTarget = null
                activeSubPage = AgentSubPage.COMIC_READER
            }
            currentChapters.isEmpty() -> {
                showComicCreationDialog = true
            }
            else -> {
                initialComicTarget = null
                if (!isComicBusy) {
                    val targetId = comicTargetSummary?.id ?: currentChapters.firstOrNull()?.id
                    if (targetId != null) onSelectComicChapter(targetId)
                }
                activeSubPage = AgentSubPage.COMIC_READER
            }
        }
    }
    LaunchedEffect(openComicExport, openComicPanel, openComicChapter, isComicBusy) {
        if ((openComicExport || openComicPanel != null || openComicChapter != null) && !isComicBusy) {
            if (activeComic == null && comicStatusMessage.isNotBlank()) {
                Toast.makeText(context, comicStatusMessage, Toast.LENGTH_LONG).show()
                onComicProjectOpened()
            } else {
                openComicEntry()
                if (openComicChapter != null || (currentChapters.isEmpty() && activeComic == null)) onComicProjectOpened()
            }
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
                    onImportNovelFile = onImportNovelFile,
                    onDeleteProject = onDeleteProject,
                    onOpenComicFile = onOpenComicFile,
                    onOpenOmnibus = openOmnibus,
                    panelProgress = panelProgress,
                    onOpenProjectStudio = onOpenProjectStudio,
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
                            color = if (allSlotsReady) HuangguoColors.TextMuted else HuangguoColors.WarningInk,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (allSlotsReady) HuangguoColors.SandContainer else HuangguoColors.WarningSoftBg
                                )
                                .clickable(onClick = openModelSettings)
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        )

                        val directorProfile = registryState.profileFor(AgentModelSlot.DIRECTOR)
                        if (directorProfile != null && directorProfile.supportsThinkingConfig && onThinkingChanged != null) {
                            TextButton(onClick = { showThinkingControls = !showThinkingControls }, enabled = !sessionState.isRunning) {
                                Text("思考：" + if (directorProfile.thinkingEnabled) directorProfile.thinkingEffort.shortLabel else "关闭")
                            }
                            if (showThinkingControls) ThinkingModeControlPanel(
                                enabled = directorProfile.thinkingEnabled,
                                effort = directorProfile.thinkingEffort,
                                onToggleEnabled = { onThinkingChanged(it, directorProfile.thinkingEffort) },
                                onSelectEffort = { onThinkingChanged(directorProfile.thinkingEnabled, it) }
                            )
                        }
                        // 3. 漫画主入口：独立卡片，不与审批/技能等普通工具胶囊混同
                        AgentComicEntryCard(
                            hasWorks = hasComicWorks,
                            workCount = comicWorkCount,
                            subtitle = comicEntrySubtitle,
                            isBusy = isComicBusy,
                            onOpenWorks = openComicEntry,
                            onCreateNew = { showComicCreationDialog = true }
                        )

                        // 4. 轻量横向工具条（新对话 / 审批开关 / 队列 / 进度 / 合订本）
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            WarmPaperSandChip(label = "新对话") {
                                onCreateNewNovelChat()
                            }
                            val anyApprovalGate = sessionState.approvalPolicy.pauseAfterCharacterPortraits ||
                                sessionState.approvalPolicy.pauseAfterChapterStoryboard
                            WarmPaperSandChip(
                                label = approvalShortLabel,
                                accentText = anyApprovalGate
                            ) {
                                val cur = sessionState.approvalPolicy
                                val gates = (if (cur.pauseAfterCharacterPortraits) 1 else 0) +
                                    (if (cur.pauseAfterChapterStoryboard) 2 else 0)
                                val next = (gates + 1) % 4
                                onUpdateApprovalPolicy(cur.copy(
                                    pauseAfterCharacterPortraits = (next and 1) != 0,
                                    pauseAfterChapterStoryboard = (next and 2) != 0
                                ))
                            }
                            WarmPaperSandChip(label = "技能") {
                                skillsOpenedFromHub = false
                                activeSubPage = AgentSubPage.SKILLS
                            }
                            WarmPaperSandChip(
                                label = panelProgress?.let { "监控($it)" } ?: "监控"
                            ) {
                                showPipelineSheet = true
                            }
                            if (onCompactContext != null && sessionState.messages.isNotEmpty()) {
                                WarmPaperSandChip(label = "压缩") { onCompactContext() }
                            }
                            if (sessionState.spentCny > 0.0) {
                                WarmPaperSandChip(
                                    label = "已用 ¥${String.format(Locale.US, "%.1f", sessionState.spentCny)}"
                                ) {
                                    openSettingsHub()
                                }
                            }
                            if (openOmnibus != null) {
                                WarmPaperSandChip(label = "导出合订本", accentText = true) { openOmnibus() }
                            }
                        }

                        if (sessionState.isRunning || isImportingNovel || isComicBusy) {
                            WarmPaperLiveRunCard(
                                title = if (isImportingNovel) {
                                    "正在解析并导入小说文件…"
                                } else if (isComicBusy) {
                                    comicStatusMessage.ifBlank { "正在处理漫画…" }
                                } else {
                                    sessionState.activeStatusText.ifBlank { "总导演正在调度执行…" }
                                },
                                badge = if (isImportingNovel) "导入中" else "执行中",
                                canStop = (sessionState.isRunning || isComicBusy) && !isImportingNovel,
                                onStop = ::stopTasks,
                                onClick = { showPipelineSheet = true }
                            )
                        }

                        // 6. 成品快捷阅读 / 分享导出栏（有漫画成品时自动浮现）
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
                                        .clickable { deliver(latestExport, onOpenComicFile) }
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "打开最新漫画",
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
                                        .clickable { deliver(latestExport, onShareComicFile) }
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "分享/导出漫画",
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
                        if (queuedMessageCount > 0) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("待发送 $queuedMessageCount 条消息", color = HuangguoColors.TextMuted, fontSize = 12.sp)
                                TextButton(onClick = onClearQueuedMessages) { Text("清空队列") }
                            }
                        }
                        AgentComposerBar(
                            text = composerText,
                            onTextChange = { drafts[draftKey] = it },
                            isRunning = sessionState.isRunning || isComicBusy,
                            isImportingNovel = isImportingNovel,
                            hasProject = activeProject != null,
                            hasCompletedEpisodes = completedEpisodes.isNotEmpty(),
                            onOpenPlusMenu = { showPlusMenuDialog = true },
                            onImportNovelFile = onImportNovelFile,
                            onQuickPrompt = { sendPrompt(it) },
                            onSend = {
                                val trimmed = drafts[draftKey].trim()
                                sendPrompt(trimmed) {
                                    if (drafts[draftKey].trim() == trimmed) drafts[draftKey] = ""
                                }
                            },
                            onPauseRun = ::stopTasks,
                            inputEnabled = inputEnabled
                        )
                        if (WindowInsets.ime.getBottom(LocalDensity.current) == 0) bottomNavigation()
                    }
                }
            ) { innerPadding ->
                val pendingApproval = sessionState.pendingApproval
                if (sessionState.messages.isEmpty() && pendingApproval == null) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        AgentWelcomeComicGuide(
                            hasProject = activeProject != null,
                            availableChapterCount = if (hasComicSourceText) availableComicChapterNumbers.size else 0,
                            comicWorkCount = comicWorkCount,
                            isImportingNovel = isImportingNovel,
                            onImportNovelFile = onImportNovelFile,
                            onCreateComic = { showComicCreationDialog = true },
                            onOpenWorks = openComicEntry
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        ) {
                            AgentEmptyWelcomeHero(
                                readySlotCount = coreReadinessSlots.count { it in readySlots },
                                isDirectorReady = isDirectorReady,
                                onImportNovelFile = onImportNovelFile,
                                onQuickPrompt = { sendPrompt(it) },
                                onOpenModelSettings = openModelSettings,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                } else {
                    val listState = rememberLazyListState()
                    val hasStreamingReply = sessionState.isRunning && streamingAssistantText.isNotBlank()
                    val totalItems = sessionState.messages.size +
                        (if (hasStreamingReply) 1 else 0) +
                        (if (pendingApproval != null) 1 else 0)
                    val showScrollToBottom by remember {
                        derivedStateOf { listState.canScrollForward }
                    }
                    LaunchedEffect(totalItems, pendingApproval?.id, streamingAssistantText.length) {
                        if (totalItems > 0) {
                            val layoutInfo = listState.layoutInfo
                            val lastVisibleIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                            val isNearBottom = layoutInfo.totalItemsCount <= 1 ||
                                lastVisibleIndex >= layoutInfo.totalItemsCount - 3
                            if (isNearBottom) {
                                if (streamingAssistantText.isNotEmpty()) {
                                    listState.scrollToItem(index = totalItems - 1, scrollOffset = 100_000)
                                } else {
                                    listState.animateScrollToItem(totalItems - 1)
                                }
                            }
                        }
                    }

                    com.huangguo.drama.ui.components.StudioColumns(Modifier.fillMaxSize().padding(innerPadding), rail = {
                        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
                            item {
                                Text("导演工作台", fontWeight = FontWeight.Bold)
                                TextButton(onClick = { showBibleSheet = true }) { Text("设定集与人物图谱") }
                                TextButton(enabled = !busy, onClick = openComicEntry) { Text("漫画作品") }
                            }
                            items(currentChapters, key = { "chapter:${it.id}" }) { chapter ->
                                TextButton(enabled = !busy, onClick = {
                                    focusManager.clearFocus()
                                    initialComicTarget = null
                                    onSelectComicChapter(chapter.id)
                                    activeSubPage = AgentSubPage.COMIC_READER
                                }) { Text("第${chapter.chapterNumber}话 · ${chapter.title}", maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            }
                            item { Text("项目", fontWeight = FontWeight.Bold) }
                            items(projects, key = { "project:${it.id}" }) { project ->
                                TextButton(enabled = !busy && project.id != sessionState.projectId,
                                    onClick = { onSelectProject(project.id) }) { Text(project.title) }
                            }
                        }
                    }) {
                    Box(Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(sessionState.messages, key = { it.id }) { message ->
                                when (message.role) {
                                    AgentMessageRole.USER -> {
                                        UserMessageBubble(
                                            message = message,
                                            onCopy = { clipboardManager.setText(AnnotatedString(message.content)); android.widget.Toast.makeText(context, "已复制", android.widget.Toast.LENGTH_SHORT).show() },
                                            onReuse = {
                                                val draft = drafts[draftKey]
                                                drafts[draftKey] = if (draft.isBlank()) message.content else "$draft\n${message.content}"
                                            },
                                            onRetry = if (!busy && message.id == lastPrompt?.id) {
                                                { sendPrompt(message.content) }
                                            } else null
                                        )
                                    }

                                    AgentMessageRole.SYSTEM -> {
                                        SystemNoticePill(content = message.content)
                                    }

                                    AgentMessageRole.ASSISTANT -> {
                                        DirectorMessageCard(
                                            message = message,
                                            onCopy = { clipboardManager.setText(AnnotatedString(message.content)); android.widget.Toast.makeText(context, "已复制", android.widget.Toast.LENGTH_SHORT).show() },
                                            onRegenerate = if (!busy && lastPrompt != null && sessionState.messages.lastOrNull()?.id == message.id) {
                                                { sendPrompt(lastPrompt.content) }
                                            } else null,
                                            onInspectTool = { inspectedToolInvocationId = it.id },
                                            onJumpToApproval = if (pendingApproval != null) {
                                                {
                                                    scope.launch {
                                                        listState.animateScrollToItem((totalItems - 1).coerceAtLeast(0))
                                                    }
                                                }
                                            } else null,
                                            liveChapters = currentChapters,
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
                                            onShareComic = onShareComic
                                        )
                                    }
                                }
                            }

                            if (hasStreamingReply) {
                                item(key = "streaming_assistant_reply") {
                                    DirectorMessageCard(
                                        message = AgentChatMessage(
                                            id = "streaming_assistant_reply",
                                            role = AgentMessageRole.ASSISTANT,
                                            content = streamingAssistantText
                                        ),
                                        onCopy = { clipboardManager.setText(AnnotatedString(streamingAssistantText)); android.widget.Toast.makeText(context, "已复制", android.widget.Toast.LENGTH_SHORT).show() },
                                        onRegenerate = null,
                                        onInspectTool = {},
                                        onJumpToApproval = null,
                                        liveChapters = currentChapters,
                                        onOpenComicReader = {},
                                        onOpenComicPanel = {},
                                        onExportComicPdf = {},
                                        onShareComic = { _, _ -> }
                                    )
                                }
                            }

                            if (pendingApproval != null) {
                                item(key = "pending_approval_${pendingApproval.id}") {
                                    AgentApprovalCard(
                                        approval = pendingApproval,
                                        isSubmittingApproval = submittingApproval,
                                        onRespondApproval = onRespondApproval,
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
                onOpenSkills = {
                    skillsOpenedFromHub = true
                    activeSubPage = AgentSubPage.SKILLS
                },
                enabledSkillCount = skills.count { it.enabled },
                totalSkillCount = skills.size,
                onOpenQueue = onOpenQueue?.let { openQ ->
                    {
                        activeSubPage = AgentSubPage.NONE
                        openQ()
                    }
                },
                onOpenProjectStudio = onOpenProjectStudio?.let { openS ->
                    {
                        activeSubPage = AgentSubPage.NONE
                        openS()
                    }
                },
                onOpenWorkbenchEngines = onOpenWorkbenchEngines?.let { openE ->
                    {
                        activeSubPage = AgentSubPage.NONE
                        openE()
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
                onResetAllBuiltIns = onResetAllBuiltIns,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 覆盖层：暖纸漫画阅读器与单格气泡编辑器（ComicReaderScreen）
        if (activeSubPage == AgentSubPage.COMIC_READER) {
            if (activeComic != null) {
                ComicReaderScreen(
                    chapter = activeComic,
                    projectTitle = activeProject?.title?.ifBlank { sessionState.projectTitle } ?: sessionState.projectTitle,
                    openPublication = openComicExport && !isComicBusy,
                    openPanelId = openComicPanel.takeUnless { isComicBusy },
                    openWorksHub = openComicWorksHub,
                    onReaderTargetOpened = {
                        openComicWorksHub = false
                        onComicProjectOpened()
                    },
                    chapters = currentChapters,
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
                    onComposePages = onComposeComicPages,
                    onExportStrips = { onExportComic(activeComic.id, false, false) },
                    onExportPdf = { onExportComic(activeComic.id, true, false) },
                    onExportCbz = { onExportComic(activeComic.id, false, true) },
                    isRightToLeft = activeComic.readingDirection == ComicReadingDirection.RTL,
                    bookmarkedPages = activeComic.bookmarkedPageIndices.toSet(),
                    initialPanelIndex = initialComicTarget?.resolvePanelIndex(activeComic),
                    onToggleBookmark = onToggleComicBookmark,
                    onCreateNewChapter = { showComicCreationDialog = true },
                    onRenameChapter = onRenameComicChapter,
                    onDeleteChapter = { onDeleteComicChapter(activeComic) },
                    onShareChapter = { onShareComic(activeComic.id, activeComic.exportPaths()) },
                    onCancelBusy = onCancelComicBusy,
                    onChangePageLayout = onChangeComicPageLayout,
                    onMovePanelUp = onMoveComicPanelUp,
                    onMovePanelDown = onMoveComicPanelDown,
                    onDeletePanel = { onDeleteComicPanel(activeComic, it) },
                    onSharePanel = onShareComicPanel,
                    onPublicationSettings = onComicPublicationSettings,
                    onInsertPanel = onInsertComicPanel,
                    onRestorePanelImage = onRestoreComicPanelImage,
                    onReplacePanelImage = onReplaceComicPanelImage,
                    onToggleReadingDirection = onToggleComicReadingDirection,
                    onInspectChapterQuality = onInspectComicQuality,
                    studioCallbacks = comicStudioCallbacks,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                AgentComicEmptyPage(
                    comicChapters = currentChapters,
                    isComicBusy = isComicBusy,
                    statusMessage = comicStatusMessage,
                    incompleteComicBatches = incompleteComicBatches,
                    onBack = closeSubPage,
                    onCancelBusy = onCancelComicBusy,
                    onSelectChapter = { chapterId ->
                        if (isComicBusy) {
                            Toast.makeText(context, "请等待当前漫画任务结束后切换话次", Toast.LENGTH_SHORT).show()
                        } else {
                            initialComicTarget = null
                            onSelectComicChapter(chapterId)
                        }
                    },
                    onCreateNew = { showComicCreationDialog = true },
                    onResumeBatch = onResumeIncompleteComicBatch?.let { resume ->
                        { batch ->
                            initialComicTarget = null
                            resume(batch, false)
                        }
                    }
                )
            }
        }
    }

    if (showComicCreationDialog) key(sessionState.sessionId, sessionState.projectId, activeProject?.id) {
        var creationModels by remember { mutableStateOf<ComicCreationModels?>(null) }
        val loadModels = comicStudioCallbacks.loadCreationModels
        LaunchedEffect(showComicBibleFromDirector, comicStudioCallbacks.estimatedCostPerPanelCny) {
            if (showComicBibleFromDirector || loadModels == null) return@LaunchedEffect
            creationModels = runCatchingCancellable { loadModels() }.getOrElse {
                ComicCreationModels("读取失败", "读取失败", "读取失败", 0.0)
            }
        }
        ComicCreationDialog(
            creationModels = creationModels,
            projectTitle = activeProject?.title?.ifBlank { sessionState.projectTitle }
                ?: sessionState.projectTitle.ifBlank { "当前小说" },
            availableChapterNumbers = availableComicChapterNumbers,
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
            onOpenComicBible = {
                showComicBibleInitialTab = 0
                showComicBibleFromDirector = true
            },
            onResumeIncompleteBatch = onResumeIncompleteComicBatch?.let { resume ->
                { batch, background ->
                    showComicCreationDialog = false
                    resume(batch, background)
                    if (!background) activeSubPage = AgentSubPage.COMIC_READER
                }
            },
            onDiscardIncompleteBatch = onDiscardIncompleteComicBatch,
            onDismiss = { showComicCreationDialog = false },
            onConfirmRequest = { request ->
                onCreateComicRequest(request)
                showComicCreationDialog = false
                activeSubPage = AgentSubPage.COMIC_READER
            }
        )
    }

    if (showComicBibleFromDirector) {
        ComicLibraryData(sessionState.projectId, onDismiss = { showComicBibleFromDirector = false },
            load = { checkNotNull(comicStudioCallbacks.loadComicBible()) { "无法读取角色和场景设定" } }) { bibleState ->
            ComicBibleSheet(
                initialState = bibleState,
                initialTab = showComicBibleInitialTab,
                defaultGlobalStylePrompt = activeProject?.visualStyle.orEmpty(),
                onDismiss = { showComicBibleFromDirector = false; showComicBibleInitialTab = 0 },
                onSave = comicStudioCallbacks.onSaveComicBible,
                onExtractStyle = comicStudioCallbacks.onExtractComicStyle,
                onExtractStyleProfile = comicStudioCallbacks.onExtractComicStyleProfile,
                onPickImageForTarget = comicStudioCallbacks.onPickAssetImage
            )
        }
    }

    if (showBibleSheet) {
        AgentNovelBibleSheet(
            studio = comicStudioCallbacks,
            onEditOutfits = { showBibleSheet = false; showComicBibleInitialTab = 0; showComicBibleFromDirector = true },
            onOpenGlobalStyle = { showBibleSheet = false; showComicBibleInitialTab = 3; showComicBibleFromDirector = true },
            activeProject = activeProject,
            characters = characters,
            scenes = scenes,
            episodes = episodes,
            onOpenComicFile = onOpenComicFile,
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
            onOpenProjectStudio = onOpenProjectStudio?.let { openS ->
                {
                    showPipelineSheet = false
                    openS()
                }
            },
            onInspectTool = {
                showPipelineSheet = false
                inspectedToolInvocationId = it.id
            },
            onTriggerQualityCheck = {
                showPipelineSheet = false
                sendPrompt("请调用 preflight_check_production 和 inspect_episode_quality 对当前漫画项目执行全面质检，并汇报缺失资产及修复建议。")
            }
        )
    }

    val detailTarget = remember(sessionState.messages, inspectedToolInvocationId) {
        sessionState.messages.asSequence().flatMap { it.toolInvocations.asSequence() }
            .firstOrNull { it.id == inspectedToolInvocationId }
    }
    if (detailTarget != null) {
        AgentToolDetailDialog(
            invocation = detailTarget,
            onDismiss = { inspectedToolInvocationId = null },
            onCopyText = { textToCopy ->
                clipboardManager.setText(AnnotatedString(textToCopy))
                Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
            },
            onOpenComicFile = { path ->
                inspectedToolInvocationId = null
                onOpenComicFile(path)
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
                    title = "新建小说漫改对话",
                    subtitle = "保留已有作品，开启新的长篇改编会话"
                ) {
                    showPlusMenuDialog = false
                    onCreateNewNovelChat()
                }
                WarmPaperOptionItem(
                    title = "制作小说漫画（条漫 / 页漫）",
                    subtitle = "选章节 → 审分镜 → 出图 → 导出，支持气泡校对与 PDF / CBZ 保存"
                ) {
                    showPlusMenuDialog = false
                    showComicCreationDialog = true
                }
                WarmPaperOptionItem(
                    title = "模型与密钥",
                    subtitle = "配置总导演、编剧、绘图与视觉质检模型"
                ) {
                    showPlusMenuDialog = false
                    openModelSettings()
                }
                if (onOpenProjectStudio != null) {
                    WarmPaperOptionItem(
                        title = "打开专业精细工作台",
                        subtitle = "进入分格排版、逐镜重绘与漫画成品导出"
                    ) {
                        showPlusMenuDialog = false
                        onOpenProjectStudio()
                    }
                }
                TextButton(onClick = { showPlusMenuDialog = false }, modifier = Modifier.align(Alignment.End)) { Text("关闭") }
            }
        }
    }
}

@Composable
private fun AgentComicEntryCard(
    hasWorks: Boolean,
    workCount: Int,
    subtitle: String,
    isBusy: Boolean,
    onOpenWorks: () -> Unit,
    onCreateNew: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.AccentSoftBg)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
            .clickable(onClick = onOpenWorks)
            .padding(start = 10.dp, top = 9.dp, bottom = 9.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.SurfaceCard)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "漫",
                color = HuangguoColors.MangoGold,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = if (hasWorks) "我的漫画" else "制作漫画",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                if (hasWorks) {
                    Text(
                        text = "已有 $workCount 话",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
                if (isBusy) {
                    Text(
                        text = "进行中",
                        color = HuangguoColors.WarningInk,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(HuangguoColors.WarningSoftBg)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = subtitle,
                color = HuangguoColors.TextSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (hasWorks) {
            Text(
                text = "制作漫画",
                color = HuangguoColors.MangoGold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
                    .clickable(onClick = onCreateNew)
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            )
        } else {
            Text(
                text = "新建 ›",
                color = HuangguoColors.MangoGold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}

@Composable
private fun AgentWelcomeComicGuide(
    hasProject: Boolean,
    availableChapterCount: Int,
    comicWorkCount: Int,
    isImportingNovel: Boolean,
    onImportNovelFile: () -> Unit,
    onCreateComic: () -> Unit,
    onOpenWorks: () -> Unit
) {
    val hasSourceText = availableChapterCount > 0
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.AccentSoftBg)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "导入小说后制作漫画",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (comicWorkCount > 0) {
                Text(
                    text = "我的漫画 · $comicWorkCount 话",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .clickable(onClick = onOpenWorks)
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }
        Text(
            text = when {
                isImportingNovel -> "正在解析并导入小说，完成后即可选择章节制作漫画"
                hasSourceText -> "已识别 $availableChapterCount 章可用正文，可选章节与画风开始制作"
                !hasProject -> "先导入 TXT / EPUB / DOCX / MD 小说，自动拆分章节后再制作漫画"
                else -> "当前项目缺少可用正文，先导入或补全小说章节后再制作漫画"
            },
            color = HuangguoColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        Text(
            text = "选章节 → 审分镜 → 出图 → 导出",
            color = HuangguoColors.MangoGold,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasSourceText) {
                Button(
                    onClick = onCreateComic,
                    enabled = !isImportingNovel,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.MangoGold,
                        contentColor = Color.White
                    )
                ) {
                    Text(
                        text = "制作漫画",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                TextButton(
                    onClick = onImportNovelFile,
                    enabled = !isImportingNovel
                ) {
                    Text(
                        text = "导入/更换小说",
                        color = if (isImportingNovel) HuangguoColors.TextMuted else HuangguoColors.TextSecondary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            } else {
                Button(
                    onClick = onImportNovelFile,
                    enabled = !isImportingNovel,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.MangoGold,
                        contentColor = Color.White
                    )
                ) {
                    Text(
                        text = if (isImportingNovel) "导入中…" else "导入小说",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentComicEmptyPage(
    comicChapters: List<ComicChapterSummary>,
    isComicBusy: Boolean,
    statusMessage: String,
    incompleteComicBatches: List<ComicIncompleteBatch>,
    onBack: () -> Unit,
    onCancelBusy: () -> Unit,
    onSelectChapter: (String) -> Unit,
    onCreateNew: () -> Unit,
    onResumeBatch: ((ComicIncompleteBatch) -> Unit)?
) {
    val sortedChapters = remember(comicChapters) {
        comicChapters.sortedWith(compareBy<ComicChapterSummary>({ it.chapterNumber }, { it.updatedAtMs }))
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(HuangguoColors.ObsidianBg)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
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
                    .clickable(onClick = onBack)
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            )
            Text(
                text = "漫画",
                color = HuangguoColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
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
                text = statusMessage.ifBlank {
                    when {
                        isComicBusy -> "漫画任务进行中…"
                        sortedChapters.isEmpty() -> "当前项目暂无漫画章节"
                        else -> "选择已有漫画话次继续"
                    }
                },
                color = HuangguoColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            )
            if (isComicBusy) {
                TextButton(onClick = onCancelBusy) { Text("取消漫画任务") }
            }
            if (sortedChapters.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "已有作品（${sortedChapters.size} 话）",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    sortedChapters.forEach { summary ->
                        AgentExistingComicRow(
                            summary = summary,
                            onClick = { onSelectChapter(summary.id) }
                        )
                    }
                }
            }
            if (!isComicBusy) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    onResumeBatch?.takeIf { incompleteComicBatches.isNotEmpty() }?.let { resume ->
                        Text(
                            text = "未完成任务 / 断点续作",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        incompleteComicBatches.forEach { batch ->
                            OutlinedButton(
                                onClick = { resume(batch) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, HuangguoColors.MangoGold)
                            ) {
                                Text(
                                    text = "继续未完成任务 (${batch.completedChapters}/${batch.totalChapters} 话)",
                                    color = HuangguoColors.MangoGold,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    Button(
                        onClick = onCreateNew,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("新建漫画章节")
                    }
                    Text(
                        text = "旧任务、回收站与工程包备份可在创建页顶部「恢复/备份」中处理",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
            Text(
                text = "选章节 → 审分镜 → 出图 → 导出",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        }
    }
}

@Composable
private fun AgentExistingComicRow(
    summary: ComicChapterSummary,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = summary.title.ifBlank { "第 ${summary.chapterNumber} 话" },
                color = HuangguoColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "第 ${summary.chapterNumber} 话 · ${summary.format.label} · ${summary.artStyle.label} · 已出图 ${summary.readyPanelCount}/${summary.panelCount} 格",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = "打开 ›",
            color = HuangguoColors.MangoGold,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}
